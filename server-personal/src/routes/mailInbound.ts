import type { Router } from "../shared/http";
import { HttpError, jsonResponse } from "../shared/http";
import { Audit } from "../observability/audit";
import {
  MAIL_INBOUND_BODY_LIMIT,
  MailInboundError,
  storeInboundMail,
  verifyMailInboundSignature,
} from "../mail/inbound";

export function registerMailInboundRoutes(router: Router): void {
  router.post("/v1/mail/inbound", async (ctx) => {
    const secret = ctx.config.mailInboundSecret?.trim();
    if (!secret) {
      throw new HttpError(503, "mail_inbound_not_configured", "MAIL_INBOUND_SECRET is not configured; inbound mail is disabled");
    }
    const declared = ctx.req.headers.get("content-length");
    if (declared && Number(declared) > MAIL_INBOUND_BODY_LIMIT) {
      throw new HttpError(413, "payload_too_large", `Inbound mail body exceeds ${MAIL_INBOUND_BODY_LIMIT} bytes`);
    }
    const buf = await ctx.req.arrayBuffer();
    if (buf.byteLength > MAIL_INBOUND_BODY_LIMIT) {
      throw new HttpError(413, "payload_too_large", `Inbound mail body exceeds ${MAIL_INBOUND_BODY_LIMIT} bytes`);
    }
    const rawBody = new TextDecoder().decode(buf);
    const timestamp = ctx.req.headers.get("x-mail-timestamp") ?? ctx.req.headers.get("x-timestamp");
    const signature = ctx.req.headers.get("x-mail-signature") ?? ctx.req.headers.get("x-signature");
    const verified = verifyMailInboundSignature({
      secret,
      timestamp,
      signature,
      rawBody,
      nowMs: Date.now(),
    });
    if (!verified.ok) {
      Audit.record(
        ctx.db,
        { userId: null, event: "mail.inbound_rejected", target: "/v1/mail/inbound", ip: ctx.ip, meta: { reason: verified.reason } },
        new Date(),
      );
      ctx.metrics.inc("mail_inbound_rejected_total", { reason: verified.reason ?? "invalid" });
      throw new HttpError(401, verified.reason ?? "invalid_signature", "Inbound mail signature is missing, invalid or expired");
    }
    let payload: any;
    try {
      payload = rawBody.trim() === "" ? null : JSON.parse(rawBody);
    } catch {
      throw new HttpError(400, "invalid_json", "Inbound mail body must be valid JSON");
    }
    try {
      const stored = storeInboundMail(ctx.db, ctx.config, payload, { now: new Date(), metrics: ctx.metrics });
      if (!stored.duplicate) {
        try {
          const { ingestInboundMail } = await import("../mail/ingest");
          const row = ctx.db.query("SELECT user_id FROM mail_inbound_messages WHERE id = ?").get(stored.id) as { user_id: string } | null;
          if (row?.user_id) {
            await ingestInboundMail(ctx.db, ctx.config, payload, {
              userId: row.user_id,
              now: new Date(),
              metrics: ctx.metrics,
            });
          }
        } catch {
          // Threading/attachment indexing is additive; raw inbound storage remains authoritative fallback.
        }
      }
      const status = 202;
      return jsonResponse(
        {
          accepted: true,
          duplicate: stored.duplicate,
          message: {
            messageId: stored.normalized.messageId,
            from: stored.normalized.from,
            to: stored.normalized.to,
            subject: stored.normalized.subject,
            preview: stored.preview,
            truncated: stored.truncated,
            bodyFile: stored.bodyFile,
            untrusted: true,
            trust: "external_data",
          },
        },
        status,
      );
    } catch (err) {
      if (err instanceof MailInboundError) throw new HttpError(err.status, err.code, err.message);
      throw err;
    }
  });
}
