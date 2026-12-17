import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { createLibraryItem, getLibraryItem, listLibraryItems } from "../library/items";
import { retryLibraryItems } from "../library/jobs";
import { searchLibrary, type SearchMode } from "../library/search";
import {
  createLibraryShare,
  listLibraryShares,
  resolveLibraryShare,
  revokeLibraryShareByHash,
} from "../library/share";
import {
  deleteLibraryItem,
  libraryUsage,
  purgeLibraryByOrigin,
  retryPendingLibraryDeletes,
} from "../library/retention";

export const LIBRARY_MAX_BYTES = 500 * 1024 * 1024;

export interface LibraryRouteDeps {
  ocrEngine?: any;
  transcribeAdapter?: any;
  fetchImpl?: typeof fetch;
  embeddingEngine?: string;
  dispatcher?: () => any;
}

export function registerLibraryRoutes(router: Router, deps: LibraryRouteDeps = {}): void {
  router.post("/v1/library/items", async (ctx) => {
    const auth = authenticate(ctx);
    const contentType = (ctx.req.headers.get("content-type") ?? "").toLowerCase();
    const declared = Number(ctx.req.headers.get("content-length") ?? "");
    if (Number.isFinite(declared) && declared > LIBRARY_MAX_BYTES + 1024 * 1024) {
      throw new HttpError(413, "file_too_large", "File exceeds the 500 MB limit");
    }
    const wantsAsync = ctx.url.searchParams.get("async") === "1" || ctx.url.searchParams.get("async") === "true";
    let heavy = false;
    let input: any = {};
    if (contentType.startsWith("multipart/form-data")) {
      let form: FormData;
      try {
        form = await ctx.req.formData();
      } catch {
        throw new HttpError(400, "invalid_multipart", "Request body must be valid multipart form data");
      }
      const entry =
        form.get("file") ??
        [...form.values()].find((v) => typeof v !== "string" && typeof (v as any).arrayBuffer === "function");
      if (!entry || typeof entry === "string" || typeof (entry as any).arrayBuffer !== "function") {
        throw new HttpError(422, "validation_error", "A file part is required");
      }
      const file = entry as File;
      if (file.size > LIBRARY_MAX_BYTES) throw new HttpError(413, "file_too_large", "File exceeds the 500 MB limit");
      const data = new Uint8Array(await file.arrayBuffer());
      heavy = data.byteLength > 1024 * 1024;
      input = {
        title: String(form.get("title") ?? form.get("name") ?? file.name ?? "Upload"),
        origin: form.get("origin") ?? "upload",
        mime: form.get("mime") ?? file.type ?? null,
        sensitive: form.get("sensitive") === "true" || form.get("sensitive") === "1",
        data,
      };
    } else {
      const body = await readJson<any>(ctx.req, 32 * 1024 * 1024);
      if (!body || typeof body !== "object" || Array.isArray(body)) {
        throw new HttpError(422, "validation_error", "Request body must be a JSON object");
      }
      input = { ...body };
      if (body.async === true || body.async === "1") heavy = true;
      if (typeof body.content === "string" && body.content.length > 1024 * 1024) heavy = true;
      if (typeof body.contentBase64 === "string" && body.contentBase64.length > 1024 * 1024) heavy = true;
      if (body.fileId && !body.data) {
        input.fileId = body.fileId;
      } else if (typeof body.contentBase64 === "string") {
        input.data = Buffer.from(body.contentBase64, "base64");
      } else if (typeof body.content === "string") {
        input.data = Buffer.from(body.content, "utf8");
      }
    }
    const asyncMode = wantsAsync || heavy;
    const { item, existing } = await createLibraryItem(ctx.db, ctx.config, auth.userId, input, {
      now: new Date(),
      metrics: ctx.metrics,
      ocrEngine: deps.ocrEngine,
      transcribeAdapter: deps.transcribeAdapter,
      fetchImpl: deps.fetchImpl,
      embeddingEngine: deps.embeddingEngine,
      process: !asyncMode,
    });
    if (asyncMode && !existing) {
      const { enqueueJob } = await import("../jobs/queue");
      const enqueued = enqueueJob(ctx.db, {
        userId: auth.userId,
        kind: "index",
        idempotencyKey: `library:${item.id}`,
        payload: { libraryItemId: item.id },
        now: new Date(),
        metrics: ctx.metrics,
      });
      const dispatcher = deps.dispatcher?.();
      if (!enqueued.existing && dispatcher) {
        void dispatcher.dispatchJob(enqueued.job.id).catch(() => undefined);
      }
      return jsonResponse({ item, existing, deduped: existing, queued: true, jobId: enqueued.job.id, job: enqueued.job }, 202);
    }
    return jsonResponse({ item, existing, deduped: existing }, existing ? 200 : 201);
  });

  router.get("/v1/library/items", (ctx) => {
    const auth = authenticate(ctx);
    const origin = ctx.url.searchParams.get("origin")?.trim() || undefined;
    return jsonResponse({ items: listLibraryItems(ctx.db, auth.userId, { origin }) });
  });

  router.get("/v1/library/items/:id", (ctx) => {
    const auth = authenticate(ctx);
    const item = getLibraryItem(ctx.db, auth.userId, ctx.params.id);
    if (!item) throw new HttpError(404, "library_item_not_found", "Library item not found");
    return jsonResponse({ item });
  });

  router.post("/v1/library/items/:id/retry", async (ctx) => {
    const auth = authenticate(ctx);
    await readJson<any>(ctx.req, 8 * 1024).catch(() => ({}));
    const result = await retryLibraryItems(ctx.db, ctx.config, auth.userId, {
      now: new Date(),
      metrics: ctx.metrics,
      ocrEngine: deps.ocrEngine,
      transcribeAdapter: deps.transcribeAdapter,
      fetchImpl: deps.fetchImpl,
      embeddingEngine: deps.embeddingEngine,
    });
    const item = getLibraryItem(ctx.db, auth.userId, ctx.params.id);
    if (!item) throw new HttpError(404, "library_item_not_found", "Library item not found");
    return jsonResponse({ ok: true, item, ...result });
  });

  router.delete("/v1/library/items/:id", (ctx) => {
    const auth = authenticate(ctx);
    const result = deleteLibraryItem(ctx.db, ctx.config, auth.userId, ctx.params.id, {
      now: new Date(),
      metrics: ctx.metrics,
    });
    if (!result.ok && !result.pendingDelete) throw new HttpError(404, "library_item_not_found", "Library item not found");
    if (result.pendingDelete) {
      return jsonResponse({ ok: false, id: result.id, pendingDelete: true, retryable: true }, 202);
    }
    return jsonResponse(result);
  });

  router.get("/v1/library/search", async (ctx) => {
    const auth = authenticate(ctx);
    const q = ctx.url.searchParams.get("q") ?? "";
    if (q.length > 4096) throw new HttpError(422, "validation_error", "q is too long");
    const mode = (ctx.url.searchParams.get("mode") ?? "hybrid") as SearchMode;
    const topK = Number(ctx.url.searchParams.get("topK") ?? ctx.url.searchParams.get("limit") ?? "10");
    const result = await searchLibrary(ctx.db, ctx.config, auth.userId, q, {
      mode,
      topK: Number.isFinite(topK) ? topK : 10,
      embeddingEngine: deps.embeddingEngine,
      fetchImpl: deps.fetchImpl,
    });
    ctx.metrics.inc("library_search_total", { mode: result.mode });
    return jsonResponse(result);
  });

  router.post("/v1/library/items/:id/share", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 16 * 1024);
    const created = createLibraryShare(ctx.db, ctx.config, auth.userId, ctx.params.id, body ?? {}, {
      now: new Date(),
      metrics: ctx.metrics,
    });
    return jsonResponse(created, 201);
  });

  router.get("/v1/library/shares", (ctx) => {
    const auth = authenticate(ctx);
    const itemId = ctx.url.searchParams.get("itemId")?.trim() || undefined;
    return jsonResponse({ shares: listLibraryShares(ctx.db, auth.userId, itemId) });
  });

  router.delete("/v1/library/shares/:tokenHash", (ctx) => {
    const auth = authenticate(ctx);
    const param = ctx.params.tokenHash;
    let found = revokeLibraryShareByHash(ctx.db, auth.userId, param, new Date());
    if (!found) {
      const row = ctx.db.query("SELECT share_token_hash FROM library_shares WHERE id = ? AND user_id = ?").get(param, auth.userId) as
        | { share_token_hash: string }
        | null;
      if (row) found = revokeLibraryShareByHash(ctx.db, auth.userId, row.share_token_hash, new Date());
    }
    if (!found) throw new HttpError(404, "library_share_not_found", "Library share not found");
    return jsonResponse({ ok: true, revoked: true });
  });

  router.get("/v1/library/content/:token", (ctx) => {
    const resolved = resolveLibraryShare(ctx.db, ctx.params.token, ctx.config, new Date());
    if (resolved.status === "not_found") throw new HttpError(404, "library_share_not_found", "Library share not found");
    if (resolved.status === "revoked") throw new HttpError(410, "library_share_revoked", "Library share was revoked");
    if (resolved.status === "expired") throw new HttpError(410, "library_share_expired", "Library share has expired");
    ctx.metrics.inc("library_share_views_total");
    return jsonResponse(
      { item: resolved.item, share: resolved.share },
      200,
      { "cache-control": "no-store" },
    );
  });

  router.get("/v1/library/usage", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ usage: libraryUsage(ctx.db, auth.userId) });
  });

  router.get("/v1/library/retention", (ctx) => {
    const auth = authenticate(ctx);
    const usage = libraryUsage(ctx.db, auth.userId);
    return jsonResponse({
      retention: {
        shareLinkTtlSeconds: ctx.config.shareLinkTtlSeconds,
        purgeByOrigin: true,
        quotaBytes: usage.quotaBytes,
      },
      usage,
    });
  });

  const purgeHandler = async (ctx: any) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 16 * 1024);
    const origin = typeof body?.origin === "string" ? body.origin.trim().toLowerCase() : "";
    if (!origin) throw new HttpError(422, "validation_error", "origin is required");
    const result = purgeLibraryByOrigin(ctx.db, ctx.config, auth.userId, origin, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ ok: result.pending === 0, ...result }, result.pending > 0 ? 202 : 200);
  };
  router.post("/v1/library/purge", purgeHandler);
  router.post("/v1/library/purge-by-origin", purgeHandler);

  router.post("/v1/library/retry-deletes", async (ctx) => {
    const auth = authenticate(ctx);
    await readJson<any>(ctx.req, 8 * 1024).catch(() => ({}));
    const result = retryPendingLibraryDeletes(ctx.db, ctx.config, auth.userId, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ ok: result.stillPending === 0, ...result });
  });
}
