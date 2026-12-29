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
import { readFileSync } from "node:fs";
import { saveFileFromTemp } from "../files/store";
import { parseMultipartToTemp } from "../files/upload";
import { gateEffect, requireGrant, type GateResult } from "../policy/gate";

export const LIBRARY_MAX_BYTES = 500 * 1024 * 1024;

export interface LibraryRouteDeps {
  ocrEngine?: any;
  transcribeAdapter?: any;
  hostClient?: any;
  fetchImpl?: typeof fetch;
  embeddingEngine?: string;
  dispatcher?: () => any;
}

interface PendingUpload {
  tempPath: string;
  name: string;
  mime: string | null;
  sizeBytes: number;
  sha256: string;
  cleanup: () => void;
}

function requestGrantId(ctx: any, body?: any): string | undefined {
  const candidates = [
    body?.grantId,
    body?.approvalId,
    ctx.url.searchParams.get("grantId"),
    ctx.url.searchParams.get("approvalId"),
    ctx.req.headers.get("x-agent-grant-id"),
  ];
  for (const candidate of candidates) {
    if (typeof candidate === "string" && candidate.trim()) return candidate.trim();
  }
  return undefined;
}

async function gateLibraryAction(
  ctx: any,
  userId: string,
  action: string,
  opts: { target?: string; actionData?: unknown; grantId?: string } = {},
): Promise<GateResult> {
  return gateEffect(ctx.db, ctx.config, {
    userId,
    tool: "library",
    action,
    actionData: opts.actionData ?? {},
    scope: "tool",
    target: opts.target,
    context: { externalOutput: false, grantId: opts.grantId },
    metrics: ctx.metrics,
  });
}

function blockedLibraryResponse(action: string, gate: GateResult): Response {
  if (gate.decision === "deny") {
    throw new HttpError(403, "policy_denied", `Library ${action} blocked by policy: ${gate.reason}`);
  }
  return jsonResponse(
    {
      approvalRequired: true,
      approvalId: gate.approvalId,
      url: gate.url,
      gate: { decision: gate.decision, reason: gate.reason },
    },
    202,
  );
}

function consumeLibraryGrant(ctx: any, userId: string, gate: GateResult, grantId: string | undefined): void {
  if (!grantId) return;
  const consumed = requireGrant(ctx.db, {
    grantId,
    actionHash: gate.actionHash ?? "",
    userId,
    now: new Date(),
    metrics: ctx.metrics,
  });
  if (!consumed.ok) throw new HttpError(403, "grant_invalid", `Approval grant rejected: ${consumed.reason ?? "invalid"}`);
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
    let pendingUpload: PendingUpload | null = null;
    let grantId: string | undefined;
    try {
      if (contentType.startsWith("multipart/form-data")) {
        const upload = await parseMultipartToTemp(ctx.req, { maxBytes: LIBRARY_MAX_BYTES, dataDir: ctx.config.dataDir });
        let keepTemp = false;
        try {
          const file = upload.file;
          if (!file) throw new HttpError(422, "validation_error", "A file part is required");
          const fields = upload.fields;
          grantId = requestGrantId(ctx, { grantId: fields.grantId, approvalId: fields.approvalId });
          const title = String(fields.title ?? fields.name ?? file.name ?? "Upload");
          const origin = fields.origin ?? "upload";
          const mime = fields.mime ?? file.mime ?? null;
          const sensitive = fields.sensitive === "true" || fields.sensitive === "1";
          heavy = file.sizeBytes > 1024 * 1024;
          if (heavy && !sensitive) {
            // Heavy non-sensitive uploads stream from the temp file after the policy gate,
            // so a denied/ask request never stores a file row or blob.
            pendingUpload = {
              tempPath: file.tempPath,
              name: file.name || title,
              mime,
              sizeBytes: file.sizeBytes,
              sha256: file.sha256,
              cleanup: upload.cleanup,
            };
            keepTemp = true;
            input = { title, origin, mime, sensitive };
          } else {
            const data = new Uint8Array(readFileSync(file.tempPath));
            input = { title, origin, mime, sensitive, data };
          }
        } finally {
          if (!keepTemp) upload.cleanup();
        }
      } else {
        const body = await readJson<any>(ctx.req, 32 * 1024 * 1024);
        if (!body || typeof body !== "object" || Array.isArray(body)) {
          throw new HttpError(422, "validation_error", "Request body must be a JSON object");
        }
        grantId = requestGrantId(ctx, body);
        const cleaned: Record<string, any> = {};
        for (const [key, value] of Object.entries(body)) {
          // Server-internal routing flags/grant ids cannot come from external payloads.
          if (key === "grantId" || key === "approvalId" || key.startsWith("_")) continue;
          cleaned[key] = value;
        }
        input = { ...cleaned };
        if (body.async === true || body.async === "1") heavy = true;
        if (typeof body.content === "string" && body.content.length > 1024 * 1024) heavy = true;
        if (typeof body.contentBase64 === "string" && body.contentBase64.length > 1024 * 1024) heavy = true;
        if (typeof body.text === "string" && body.text.length > 1024 * 1024) heavy = true;
        if (typeof body.data === "string" && body.data.length > 1024 * 1024) heavy = true;
        if (body.fileId && !body.data && typeof body.text !== "string") {
          input.fileId = body.fileId;
        } else if (typeof body.contentBase64 === "string") {
          input.data = Buffer.from(body.contentBase64, "base64");
        } else if (typeof body.content === "string") {
          input.data = Buffer.from(body.content, "utf8");
        } else if (typeof body.text === "string") {
          input.data = Buffer.from(body.text, "utf8");
        } else if (typeof body.data === "string") {
          input.data = Buffer.from(body.data, "utf8");
        }
      }

      const originForGate =
        typeof input.origin === "string" && input.origin.trim() ? input.origin.trim().toLowerCase() : "upload";
      const rawTitle = input.title ?? input.name;
      const titleForGate =
        typeof rawTitle === "string" && rawTitle.trim() ? rawTitle.trim().slice(0, 256) : "Library item";
      const sizeForGate =
        input.data && typeof input.data.byteLength === "number"
          ? input.data.byteLength
          : pendingUpload?.sizeBytes ?? null;
      const mimeForGate = typeof input.mime === "string" ? input.mime.trim().slice(0, 128) : null;
      const sensitiveForGate =
        input.sensitive === true || input.sensitive === "true" || input.sensitive === 1 || input.sensitive === "1";
      const gate = await gateLibraryAction(ctx, auth.userId, "create", {
        target: originForGate,
        actionData: {
          title: titleForGate,
          origin: originForGate,
          mime: mimeForGate || null,
          sensitive: sensitiveForGate,
          sizeBytes: sizeForGate,
        },
        grantId,
      });
      if (gate.decision !== "allow") return blockedLibraryResponse("create", gate);
      consumeLibraryGrant(ctx, auth.userId, gate, grantId);

      if (pendingUpload) {
        const saved = saveFileFromTemp(
          ctx.db,
          auth.userId,
          {
            name: pendingUpload.name || titleForGate,
            mime: pendingUpload.mime,
            tempPath: pendingUpload.tempPath,
            sizeBytes: pendingUpload.sizeBytes,
            sha256: pendingUpload.sha256,
          },
          {
            dataDir: ctx.config.dataDir,
            now: new Date(),
            metrics: ctx.metrics,
            maxFileBytes: LIBRARY_MAX_BYTES,
            maxUserBytes: 5 * 1024 * 1024 * 1024,
          },
        );
        input = { title: input.title, origin: input.origin, mime: input.mime, sensitive: input.sensitive, fileId: saved.id };
      }

      const asyncMode = wantsAsync || heavy;
      const { item, existing } = await createLibraryItem(ctx.db, ctx.config, auth.userId, input, {
        now: new Date(),
        metrics: ctx.metrics,
        ocrEngine: deps.ocrEngine,
        transcribeAdapter: deps.transcribeAdapter,
        hostClient: deps.hostClient,
        fetchImpl: deps.fetchImpl,
        embeddingEngine: deps.embeddingEngine,
        process: !asyncMode,
      });
      if (asyncMode && !existing) {
        const { enqueueJob } = await import("../jobs/queue");
        // Trusted server-created index job: the caller already passed the library gate above.
        const enqueued = enqueueJob(ctx.db, {
          userId: auth.userId,
          kind: "index",
          idempotencyKey: `library:${item.id}`,
          payload: { libraryItemId: item.id, _gatePassed: true },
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
    } finally {
      if (pendingUpload) pendingUpload.cleanup();
    }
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
    const body = await readJson<any>(ctx.req, 8 * 1024).catch(() => ({}));
    const existing = getLibraryItem(ctx.db, auth.userId, ctx.params.id);
    if (!existing) throw new HttpError(404, "library_item_not_found", "Library item not found");
    const grantId = requestGrantId(ctx, body);
    const gate = await gateLibraryAction(ctx, auth.userId, "retry", {
      target: ctx.params.id,
      actionData: { itemId: ctx.params.id, status: existing.status },
      grantId,
    });
    if (gate.decision !== "allow") return blockedLibraryResponse("retry", gate);
    consumeLibraryGrant(ctx, auth.userId, gate, grantId);
    const result = await retryLibraryItems(ctx.db, ctx.config, auth.userId, {
      now: new Date(),
      metrics: ctx.metrics,
      ocrEngine: deps.ocrEngine,
      transcribeAdapter: deps.transcribeAdapter,
      hostClient: deps.hostClient,
      fetchImpl: deps.fetchImpl,
      embeddingEngine: deps.embeddingEngine,
    });
    const item = getLibraryItem(ctx.db, auth.userId, ctx.params.id);
    if (!item) throw new HttpError(404, "library_item_not_found", "Library item not found");
    return jsonResponse({ ok: true, item, ...result });
  });

  router.delete("/v1/library/items/:id", async (ctx) => {
    const auth = authenticate(ctx);
    const existing = getLibraryItem(ctx.db, auth.userId, ctx.params.id);
    if (!existing) throw new HttpError(404, "library_item_not_found", "Library item not found");
    const grantId = requestGrantId(ctx);
    const gate = await gateLibraryAction(ctx, auth.userId, "delete", {
      target: ctx.params.id,
      actionData: { itemId: ctx.params.id, title: existing.title, origin: existing.origin },
      grantId,
    });
    if (gate.decision !== "allow") return blockedLibraryResponse("delete", gate);
    consumeLibraryGrant(ctx, auth.userId, gate, grantId);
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
    const input = body && typeof body === "object" && !Array.isArray(body) ? body : {};
    const existing = getLibraryItem(ctx.db, auth.userId, ctx.params.id);
    if (!existing) throw new HttpError(404, "library_item_not_found", "Library item not found");
    if (input.ttlSeconds !== undefined) {
      if (typeof input.ttlSeconds !== "number" || !Number.isInteger(input.ttlSeconds) || input.ttlSeconds < 1) {
        throw new HttpError(422, "validation_error", "ttlSeconds must be a positive integer");
      }
      if (input.ttlSeconds > 10 * 365 * 24 * 3600) throw new HttpError(422, "validation_error", "ttlSeconds is too large");
    }
    const grantId = requestGrantId(ctx, input);
    const gate = await gateLibraryAction(ctx, auth.userId, "share", {
      target: ctx.params.id,
      actionData: {
        itemId: ctx.params.id,
        ttlSeconds: input.ttlSeconds ?? ctx.config.shareLinkTtlSeconds,
      },
      grantId,
    });
    if (gate.decision !== "allow") return blockedLibraryResponse("share", gate);
    consumeLibraryGrant(ctx, auth.userId, gate, grantId);
    const created = createLibraryShare(ctx.db, ctx.config, auth.userId, ctx.params.id, input, {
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

  router.delete("/v1/library/shares/:tokenHash", async (ctx) => {
    const auth = authenticate(ctx);
    const param = ctx.params.tokenHash;
    const row = (ctx.db
      .query("SELECT id, item_id, share_token_hash FROM library_shares WHERE user_id = ? AND share_token_hash = ?")
      .get(auth.userId, param) ??
      ctx.db
        .query("SELECT id, item_id, share_token_hash FROM library_shares WHERE user_id = ? AND id = ?")
        .get(auth.userId, param)) as { id: string; item_id: string; share_token_hash: string } | null;
    if (!row) throw new HttpError(404, "library_share_not_found", "Library share not found");
    const grantId = requestGrantId(ctx);
    const gate = await gateLibraryAction(ctx, auth.userId, "revoke", {
      target: row.item_id,
      actionData: { shareId: row.id, itemId: row.item_id },
      grantId,
    });
    if (gate.decision !== "allow") return blockedLibraryResponse("revoke", gate);
    consumeLibraryGrant(ctx, auth.userId, gate, grantId);
    const found = revokeLibraryShareByHash(ctx.db, auth.userId, row.share_token_hash, new Date());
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
    const grantId = requestGrantId(ctx, body);
    const gate = await gateLibraryAction(ctx, auth.userId, "purge", {
      target: origin,
      actionData: { origin },
      grantId,
    });
    if (gate.decision !== "allow") return blockedLibraryResponse("purge", gate);
    consumeLibraryGrant(ctx, auth.userId, gate, grantId);
    const result = purgeLibraryByOrigin(ctx.db, ctx.config, auth.userId, origin, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ ok: result.pending === 0, ...result }, result.pending > 0 ? 202 : 200);
  };
  router.post("/v1/library/purge", purgeHandler);
  router.post("/v1/library/purge-by-origin", purgeHandler);

  router.post("/v1/library/retry-deletes", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 8 * 1024).catch(() => ({}));
    const grantId = requestGrantId(ctx, body);
    const gate = await gateLibraryAction(ctx, auth.userId, "retry_deletes", {
      target: "pending",
      actionData: {},
      grantId,
    });
    if (gate.decision !== "allow") return blockedLibraryResponse("retry_deletes", gate);
    consumeLibraryGrant(ctx, auth.userId, gate, grantId);
    const result = retryPendingLibraryDeletes(ctx.db, ctx.config, auth.userId, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ ok: result.stillPending === 0, ...result });
  });
}
