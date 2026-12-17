import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { getMailIdentity, putMailIdentity } from "../mail/identities";
import { deleteMailThread, getMailThread, listMailThreads } from "../mail/threads";
import { cancelMailDraft, createMailDraft, listMailDrafts } from "../mail/drafts";
import { sendMail } from "../mail/send";

export interface MailRouteDeps {
  gateDeps?: any;
  relay?: any;
  relayOverrides?: any;
  sendMail?: typeof sendMail;
}

export function registerMailRoutes(router: Router, deps: MailRouteDeps = {}): void {
  router.get("/v1/mail/identity", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ identity: getMailIdentity(ctx.db, auth.userId, ctx.config) });
  });

  router.put("/v1/mail/identity", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 128 * 1024);
    const identity = putMailIdentity(ctx.db, ctx.config, auth.userId, body ?? {}, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ identity });
  });

  router.get("/v1/mail/threads", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ threads: listMailThreads(ctx.db, auth.userId) });
  });

  router.get("/v1/mail/threads/:id", (ctx) => {
    const auth = authenticate(ctx);
    const thread = getMailThread(ctx.db, auth.userId, ctx.params.id, ctx.config);
    if (!thread) throw new HttpError(404, "mail_thread_not_found", "Mail thread not found");
    return jsonResponse({ thread });
  });

  router.delete("/v1/mail/threads/:id", (ctx) => {
    const auth = authenticate(ctx);
    const res = deleteMailThread(ctx.db, ctx.config, auth.userId, ctx.params.id, { now: new Date(), metrics: ctx.metrics });
    if (!res) throw new HttpError(404, "mail_thread_not_found", "Mail thread not found");
    return jsonResponse(res);
  });

  router.get("/v1/mail/drafts", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ drafts: listMailDrafts(ctx.db, auth.userId, ctx.config) });
  });

  router.post("/v1/mail/drafts", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 2 * 1024 * 1024);
    const result = createMailDraft(ctx.db, ctx.config, auth.userId, body ?? {}, {
      now: new Date(),
      metrics: ctx.metrics,
      idempotencyKey: ctx.req.headers.get("idempotency-key"),
    });
    return jsonResponse({ draft: result.draft, duplicate: result.duplicate }, result.duplicate ? 200 : 201);
  });

  router.delete("/v1/mail/drafts/:id", (ctx) => {
    const auth = authenticate(ctx);
    const draft = cancelMailDraft(ctx.db, auth.userId, ctx.params.id, new Date(), ctx.config);
    return jsonResponse({ ok: true, draft });
  });

  router.post("/v1/mail/drafts/:id/cancel", (ctx) => {
    const auth = authenticate(ctx);
    const draft = cancelMailDraft(ctx.db, auth.userId, ctx.params.id, new Date(), ctx.config);
    return jsonResponse({ ok: true, draft });
  });

  router.post("/v1/mail/send", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 2 * 1024 * 1024);
    const sender = deps.sendMail ?? sendMail;
    const result = await sender(ctx.db, ctx.config, auth.userId, body ?? {}, {
      now: new Date(),
      metrics: ctx.metrics,
      notifier: ctx.notifier,
      idempotencyKey: ctx.req.headers.get("idempotency-key"),
      gateDeps: deps.gateDeps,
      relay: deps.relay,
      relayOverrides: deps.relayOverrides,
    });
    if (!result.ok) {
      return jsonResponse(
        {
          ok: false,
          status: result.status,
          approvalRequired: result.approvalRequired,
          approvalId: result.approvalId,
          url: result.url,
          actionHash: result.actionHash,
          reason: result.reason,
          recipients: result.gate?.evaluation ? undefined : undefined,
        },
        result.approvalRequired ? 202 : 403,
      );
    }
    return jsonResponse(result, result.duplicate ? 200 : 201);
  });
}
