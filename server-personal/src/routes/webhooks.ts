import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { Audit } from "../observability/audit";
import type { Dispatcher } from "../jobs/dispatcher";
import {
  createWebhook,
  deleteWebhook,
  getWebhook,
  getWebhookRow,
  listWebhooks,
  rotateWebhookSecret,
  updateWebhook,
  webhookView,
} from "../webhooks/store";
import { verifyWebhookSignature } from "../webhooks/verify";
import { decryptSecret } from "../webhooks/store";
import { recordReceipt, updateReceiptStatus } from "../webhooks/receipts";
import { acceptWebhookDelivery } from "../webhooks/dispatch";

export const WEBHOOK_BODY_LIMIT = 512 * 1024;

export function registerWebhookRoutes(router: Router, getDispatcher?: () => Dispatcher | undefined): void {
  router.post("/v1/webhooks", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 64 * 1024);
    if (!body || typeof body !== "object" || Array.isArray(body)) {
      throw new HttpError(422, "validation_error", "Request body must be a JSON object");
    }
    const created = createWebhook(ctx.db, auth.userId, body, ctx.config, {
      now: new Date(),
      metrics: ctx.metrics,
    });
    return jsonResponse({ webhook: created.webhook, secret: created.secret }, 201);
  });

  router.get("/v1/webhooks", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ webhooks: listWebhooks(ctx.db, auth.userId) });
  });

  router.get("/v1/webhooks/:id", (ctx) => {
    const auth = authenticate(ctx);
    const row = getWebhook(ctx.db, auth.userId, ctx.params.id);
    if (!row) throw new HttpError(404, "webhook_not_found", "Webhook not found");
    return jsonResponse({ webhook: webhookView(row) });
  });

  router.patch("/v1/webhooks/:id", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 64 * 1024);
    if (!body || typeof body !== "object" || Array.isArray(body)) {
      throw new HttpError(422, "validation_error", "Request body must be a JSON object");
    }
    if (body.rotate === true) {
      const rotated = rotateWebhookSecret(ctx.db, auth.userId, ctx.params.id, ctx.config, {
        now: new Date(),
        metrics: ctx.metrics,
      });
      return jsonResponse({ webhook: rotated.webhook, secret: rotated.secret });
    }
    const webhook = updateWebhook(ctx.db, auth.userId, ctx.params.id, body, {
      now: new Date(),
      metrics: ctx.metrics,
    });
    return jsonResponse({ webhook });
  });

  router.post("/v1/webhooks/:id/rotate", async (ctx) => {
    const auth = authenticate(ctx);
    await readJson<any>(ctx.req, 16 * 1024).catch(() => ({}));
    const rotated = rotateWebhookSecret(ctx.db, auth.userId, ctx.params.id, ctx.config, {
      now: new Date(),
      metrics: ctx.metrics,
    });
    return jsonResponse({ webhook: rotated.webhook, secret: rotated.secret });
  });

  router.delete("/v1/webhooks/:id", (ctx) => {
    const auth = authenticate(ctx);
    const deliveries = (
      ctx.db.query("SELECT delivery_id FROM webhook_receipts WHERE webhook_id = ?").all(ctx.params.id) as { delivery_id: string }[]
    ).map((r) => r.delivery_id);
    const found = deleteWebhook(ctx.db, auth.userId, ctx.params.id, { now: new Date() });
    if (!found) throw new HttpError(404, "webhook_not_found", "Webhook not found");
    try {
      const { cleanupWebhookPayloadFiles } = require("../observability/retention");
      cleanupWebhookPayloadFiles(ctx.config.dataDir, auth.userId, deliveries);
    } catch {
      // payload cleanup is best-effort; orphan scan/retention still owns leftovers
    }
    return jsonResponse({ ok: true, id: ctx.params.id });
  });

  // Public receive endpoint: signed with the endpoint secret, deduped by webhook-id.
  router.post("/v1/webhooks/:id", async (ctx) => {
    const declared = ctx.req.headers.get("content-length");
    if (declared && Number(declared) > WEBHOOK_BODY_LIMIT) {
      throw new HttpError(413, "payload_too_large", `Webhook body exceeds ${WEBHOOK_BODY_LIMIT} bytes`);
    }
    const buf = await ctx.req.arrayBuffer();
    if (buf.byteLength > WEBHOOK_BODY_LIMIT) {
      throw new HttpError(413, "payload_too_large", `Webhook body exceeds ${WEBHOOK_BODY_LIMIT} bytes`);
    }
    const rawBody = new TextDecoder().decode(buf);
    const webhook = getWebhookRow(ctx.db, ctx.params.id);
    if (!webhook) throw new HttpError(404, "webhook_not_found", "Webhook not found");
    if (!webhook.enabled) {
      throw new HttpError(410, "webhook_disabled", "Webhook is disabled");
    }
    const deliveryId = ctx.req.headers.get("webhook-id") ?? ctx.req.headers.get("x-webhook-id");
    const timestamp = ctx.req.headers.get("webhook-timestamp") ?? ctx.req.headers.get("x-webhook-timestamp");
    const signature = ctx.req.headers.get("webhook-signature") ?? ctx.req.headers.get("x-webhook-signature");
    if (!deliveryId || !timestamp || !signature) {
      throw new HttpError(400, "missing_signature_headers", "webhook-id, webhook-timestamp and webhook-signature headers are required");
    }
    if (deliveryId.length > 256) throw new HttpError(400, "invalid_delivery_id", "webhook-id is too long");
    const secret = decryptSecret(webhook, ctx.config);
    const verified = verifyWebhookSignature({
      secret,
      timestamp,
      deliveryId,
      signature,
      rawBody,
      nowMs: Date.now(),
    });
    if (!verified.ok) {
      Audit.record(
        ctx.db,
        { userId: webhook.user_id, event: "webhook.rejected", target: webhook.id, meta: { reason: verified.reason } },
        new Date(),
      );
      ctx.metrics.inc("webhook_rejected_total", { reason: verified.reason ?? "invalid" });
      throw new HttpError(verified.reason === "timestamp_out_of_range" ? 401 : 401, verified.reason ?? "invalid_signature", "Webhook signature is missing, invalid or expired");
    }
    let payload: any;
    try {
      payload = rawBody.trim() === "" ? null : JSON.parse(rawBody);
    } catch {
      throw new HttpError(400, "invalid_json", "Webhook body must be valid JSON");
    }
    if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
      throw new HttpError(400, "invalid_payload", "Webhook body must be a JSON object");
    }

    const receipt = recordReceipt(ctx.db, webhook.id, deliveryId, "received", new Date());
    const continuationGrant = ctx.req.headers.get("x-agent-grant-id")?.trim() || "";
    if (receipt.duplicate && !(receipt.status === "pending_approval" && continuationGrant)) {
      ctx.metrics.inc("webhook_duplicates_total");
      Audit.record(
        ctx.db,
        { userId: webhook.user_id, event: "webhook.duplicate", target: webhook.id, meta: { deliveryId } },
        new Date(),
      );
      return jsonResponse({ ok: true, duplicate: true, deliveryId, accepted: true }, 200);
    }
    Audit.record(
      ctx.db,
      { userId: webhook.user_id, event: "webhook.received", target: webhook.id, meta: { deliveryId } },
      new Date(),
    );
    ctx.metrics.inc("webhook_deliveries_received_total");

    const result = await acceptWebhookDelivery(ctx.db, ctx.config, webhook, payload, {
      now: new Date(),
      metrics: ctx.metrics,
      rawBody,
      deliveryId,
      grantId: ctx.req.headers.get("x-agent-grant-id") ?? undefined,
    });
    let status = "dispatched";
    if (result.filtered) status = "filtered";
    else if (result.decision === "deny") status = "denied";
    else if (result.decision === "ask") status = "pending_approval";
    updateReceiptStatus(ctx.db, webhook.id, deliveryId, status);
    return jsonResponse({ accepted: true, duplicate: false, deliveryId, ...result }, 202);
  });
}
