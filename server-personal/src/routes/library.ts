import type { Router } from "../shared/http";
import { HttpError, jsonResponse } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { createLibraryItem, getLibraryItem, listLibraryItems } from "../library/items";
import { retryLibraryItems } from "../library/jobs";
import { parseMultipartStream, readJsonStream } from "../files/multipart";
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
import { gateEffect, requireGrant, type GateInput } from "../policy/gate";
import { hashFileStreaming } from "../files/store";
import { sha256Hex } from "../shared/ids";
import { normalizeIdempotencyKey } from "../jobs/queue";

export const LIBRARY_MAX_BYTES = 500 * 1024 * 1024;

interface UploadIdempotencyRow {
  payload_hash: string;
  status_code: number;
  response_json: string;
}

function stableStringify(value: unknown): string {
  if (value === null || typeof value !== "object") return JSON.stringify(value);
  if (Array.isArray(value)) return `[${value.map(stableStringify).join(",")}]`;
  const obj = value as Record<string, unknown>;
  return `{${Object.keys(obj)
    .sort()
    .map((k) => `${JSON.stringify(k)}:${stableStringify(obj[k])}`)
    .join(",")}}`;
}

function uploadIdempotencyKey(ctx: any): string | null {
  const raw = ctx.req.headers.get("idempotency-key");
  if (raw === null) return null;
  try {
    return normalizeIdempotencyKey(raw);
  } catch (err) {
    throw new HttpError(400, "invalid_idempotency_key", err instanceof Error ? err.message : "Invalid Idempotency-Key");
  }
}

function findUploadIdempotency(db: any, userId: string, key: string): UploadIdempotencyRow | null {
  return (
    (db.query("SELECT payload_hash, status_code, response_json FROM library_upload_idempotency WHERE user_id = ? AND idempotency_key = ?").get(userId, key) as UploadIdempotencyRow | null) ??
    null
  );
}

function checkUploadIdempotency(row: UploadIdempotencyRow | null, payloadHash: string): { status: number; body: any } | null {
  if (!row) return null;
  if (row.payload_hash !== payloadHash) {
    throw new HttpError(409, "idempotency_conflict", "Idempotency-Key was already used with a different payload");
  }
  return { status: Number(row.status_code), body: JSON.parse(row.response_json) };
}

function recordUploadIdempotency(
  db: any,
  userId: string,
  key: string,
  payloadHash: string,
  status: number,
  body: unknown,
  now: Date,
): { status: number; body: any } {
  const existing = findUploadIdempotency(db, userId, key);
  if (existing) {
    const replay = checkUploadIdempotency(existing, payloadHash);
    if (replay) return replay;
  }
  try {
    db.query(
      `INSERT INTO library_upload_idempotency (user_id, idempotency_key, payload_hash, status_code, response_json, created_at)
       VALUES (?, ?, ?, ?, ?, ?)`,
    ).run(userId, key, payloadHash, status, JSON.stringify(body), now.toISOString());
  } catch (err: any) {
    if (String(err?.message ?? err).toLowerCase().includes("unique")) {
      const raced = findUploadIdempotency(db, userId, key);
      const replay = checkUploadIdempotency(raced, payloadHash);
      if (replay) return replay;
    }
    throw err;
  }
  return { status, body };
}

export interface LibraryRouteDeps {
  ocrEngine?: any;
  transcribeAdapter?: any;
  fetchImpl?: typeof fetch;
  embeddingEngine?: string;
  dispatcher?: () => any;
  gateDeps?: any;
}

export function registerLibraryRoutes(router: Router, deps: LibraryRouteDeps = {}): void {
  const hostClient = () => deps.dispatcher?.()?.hostClient;
  router.post("/v1/library/items", async (ctx) => {
    const auth = authenticate(ctx);
    const contentType = (ctx.req.headers.get("content-type") ?? "").toLowerCase();
    const declared = Number(ctx.req.headers.get("content-length") ?? "");
    if (Number.isFinite(declared) && declared > LIBRARY_MAX_BYTES + 16 * 1024 * 1024) {
      throw new HttpError(413, "file_too_large", "File exceeds the 500 MB limit");
    }
    const wantsAsync = ctx.url.searchParams.get("async") === "1" || ctx.url.searchParams.get("async") === "true";
    const idemKey = uploadIdempotencyKey(ctx);
    let idemHash: string | null = null;
    let idemReplay: { status: number; body: any } | null = null;
    const finalize = (body: any, status: number) => {
      if (!idemKey || !idemHash) return jsonResponse(body, status);
      const saved = recordUploadIdempotency(ctx.db, auth.userId, idemKey, idemHash, status, body, new Date());
      return jsonResponse(saved.body, saved.status);
    };
    let heavy = false;
    let input: any = {};
    let created: { item: any; existing: boolean } | null = null;
    if (contentType.startsWith("multipart/form-data")) {
      await parseMultipartStream(
        ctx.req,
        {
          maxBytes: LIBRARY_MAX_BYTES + 16 * 1024 * 1024,
          maxFileBytes: LIBRARY_MAX_BYTES,
          maxParts: 16,
        },
        async (part, parsed) => {
          if (part.type === "field") return;
          if (created || idemReplay) return;
          const fields = parsed.fields;
          const title = String(fields.title ?? fields.name ?? part.filename ?? "Upload");
          const origin = fields.origin ?? "upload";
          const mime = fields.mime ?? part.contentType ?? null;
          const sensitive = fields.sensitive === "true" || fields.sensitive === "1";
          if (idemKey && !idemHash) {
            const fileHash = hashFileStreaming(part.tempPath).sha256;
            idemHash = sha256Hex(
              stableStringify({
                kind: "multipart",
                name: part.name,
                filename: part.filename ?? "upload.bin",
                contentType: part.contentType ?? null,
                size: part.size,
                sha256: fileHash,
                fields,
              }),
            );
            const existingIdem = findUploadIdempotency(ctx.db, auth.userId, idemKey);
            const replay = checkUploadIdempotency(existingIdem, idemHash);
            if (replay) {
              idemReplay = replay;
              return;
            }
          }
          heavy = part.size > 1024 * 1024;
          created = await createLibraryItem(
            ctx.db,
            ctx.config,
            auth.userId,
            {
              title,
              origin,
              mime,
              sensitive,
              tempFilePath: part.tempPath,
              fileSize: part.size,
              process: false,
            },
            {
              now: new Date(),
              metrics: ctx.metrics,
              process: false,
              fetchImpl: deps.fetchImpl,
              embeddingEngine: deps.embeddingEngine,
              hostClient: hostClient(),
            },
          );
        },
      );
      if (idemReplay) return jsonResponse(idemReplay.body, idemReplay.status);
      if (!created) throw new HttpError(422, "validation_error", "A file part is required");
      // Multipart uploads that arrive here are persisted with process=false above; decide
      // sync vs async from the actual size now that the part was consumed.
      input = { title: created.item.title, origin: created.item.origin, mime: created.item.mime, sensitive: created.item.sensitive };
      if (!heavy && !wantsAsync && !created.existing) {
        const { processLibraryItem } = await import("../library/ingest");
        await processLibraryItem(ctx.db, ctx.config, auth.userId, created.item.id, {
          now: new Date(),
          metrics: ctx.metrics,
          fetchImpl: deps.fetchImpl,
          embeddingEngine: deps.embeddingEngine,
          hostClient: hostClient(),
        });
        const refreshed = getLibraryItem(ctx.db, auth.userId, created.item.id);
        if (refreshed) created = { ...created, item: refreshed };
      }
      if (!created.existing && (heavy || wantsAsync)) {
        const { enqueueJob } = await import("../jobs/queue");
        const enqueued = enqueueJob(ctx.db, {
          userId: auth.userId,
          kind: "index",
          idempotencyKey: `library:${created.item.id}`,
          payload: { libraryItemId: created.item.id },
          now: new Date(),
          metrics: ctx.metrics,
        });
        const dispatcher = deps.dispatcher?.();
        if (dispatcher) void dispatcher.dispatchJob(enqueued.job.id).catch(() => undefined);
        return finalize(
          { item: created.item, existing: created.existing, deduped: created.existing, queued: true, jobId: enqueued.job.id, job: enqueued.job },
          202,
        );
      }
      return finalize(
        { item: created.item, existing: created.existing, deduped: created.existing },
        created.existing ? 200 : 201,
      );
    } else {
      const body = await readJsonStream<any>(ctx.req, 2 * 1024 * 1024);
      if (!body || typeof body !== "object" || Array.isArray(body)) {
        throw new HttpError(422, "validation_error", "Request body must be a JSON object");
      }
      if (idemKey) {
        idemHash = sha256Hex(stableStringify(body));
        const existingIdem = findUploadIdempotency(ctx.db, auth.userId, idemKey);
        const replay = checkUploadIdempotency(existingIdem, idemHash);
        if (replay) return jsonResponse(replay.body, replay.status);
      }
      input = { ...body };
      if (body.async === true || body.async === "1") heavy = true;
      let decodedPayload: Buffer | null = null;
      if (typeof body.contentBase64 === "string") {
        decodedPayload = Buffer.from(body.contentBase64, "base64");
      } else if (typeof body.content === "string") {
        decodedPayload = Buffer.from(body.content, "utf8");
      } else if (typeof body.raw === "string") {
        decodedPayload = Buffer.from(body.raw, "utf8");
      }
      if (decodedPayload && decodedPayload.byteLength > 1024 * 1024) {
        throw new HttpError(413, "payload_too_large", "JSON library content is limited to 1 MiB; use multipart for files");
      }
      if (body.fileId && !decodedPayload) {
        input.fileId = body.fileId;
      } else if (decodedPayload) {
        input.data = decodedPayload;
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
      hostClient: hostClient(),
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
      if (dispatcher) void dispatcher.dispatchJob(enqueued.job.id).catch(() => undefined);
      return finalize({ item, existing, deduped: existing, queued: true, jobId: enqueued.job.id, job: enqueued.job }, 202);
    }
    return finalize({ item, existing, deduped: existing }, existing ? 200 : 201);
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
    await readJsonStream<any>(ctx.req, 8 * 1024).catch(() => ({}));
    const result = await retryLibraryItems(ctx.db, ctx.config, auth.userId, {
      now: new Date(),
      metrics: ctx.metrics,
      ocrEngine: deps.ocrEngine,
      transcribeAdapter: deps.transcribeAdapter,
      fetchImpl: deps.fetchImpl,
      embeddingEngine: deps.embeddingEngine,
      hostClient: hostClient(),
    });
    const item = getLibraryItem(ctx.db, auth.userId, ctx.params.id);
    if (!item) throw new HttpError(404, "library_item_not_found", "Library item not found");
    return jsonResponse({ ok: true, item, ...result });
  });

  router.delete("/v1/library/items/:id", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJsonStream<any>(ctx.req, 16 * 1024).catch(() => ({}));
    const grantId = typeof body?.grantId === "string" ? body.grantId : typeof body?.approvalId === "string" ? body.approvalId : undefined;
    const approvedActionHash = typeof body?.approvedActionHash === "string" ? body.approvedActionHash : typeof body?.actionHash === "string" ? body.actionHash : undefined;
    const now = new Date();
    const gateInput: GateInput = {
      userId: auth.userId,
      tool: "library_delete",
      action: "delete",
      actionData: { id: ctx.params.id },
      scope: "library_item",
      target: ctx.params.id,
      context: { externalOutput: false, grantId, approvedActionHash },
      forceApproval: true,
      now,
      metrics: ctx.metrics,
    };
    const gate = await gateEffect(ctx.db, ctx.config, gateInput, deps.gateDeps ?? {});
    if (gate.decision !== "allow") {
      return jsonResponse({ ok: false, approvalRequired: gate.decision === "ask", approvalId: gate.approvalId, url: gate.url, actionHash: gate.actionHash, reason: gate.reason, status: gate.status }, gate.decision === "ask" ? 202 : 403);
    }
    if (grantId) {
      const consumed = requireGrant(ctx.db, { grantId, actionHash: gate.actionHash ?? "", userId: auth.userId, now, metrics: ctx.metrics });
      if (!consumed.ok) {
        return jsonResponse({ ok: false, approvalRequired: false, status: "denied", reason: `grant_${consumed.reason ?? "invalid"}` }, 403);
      }
    }
    const result = deleteLibraryItem(ctx.db, ctx.config, auth.userId, ctx.params.id, {
      now,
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
      hostClient: hostClient(),
    });
    ctx.metrics.inc("library_search_total", { mode: result.mode });
    return jsonResponse(result);
  });

  router.post("/v1/library/items/:id/share", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJsonStream<any>(ctx.req, 16 * 1024);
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
    const body = await readJsonStream<any>(ctx.req, 16 * 1024);
    const origin = typeof body?.origin === "string" ? body.origin.trim().toLowerCase() : "";
    if (!origin) throw new HttpError(422, "validation_error", "origin is required");
    const result = purgeLibraryByOrigin(ctx.db, ctx.config, auth.userId, origin, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ ok: result.pending === 0, ...result }, result.pending > 0 ? 202 : 200);
  };
  router.post("/v1/library/purge", purgeHandler);
  router.post("/v1/library/purge-by-origin", purgeHandler);

  router.post("/v1/library/retry-deletes", async (ctx) => {
    const auth = authenticate(ctx);
    await readJsonStream<any>(ctx.req, 8 * 1024).catch(() => ({}));
    const result = retryPendingLibraryDeletes(ctx.db, ctx.config, auth.userId, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ ok: result.stillPending === 0, ...result });
  });
}
