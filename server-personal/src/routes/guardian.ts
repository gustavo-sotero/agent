import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { confirmReceipt, forgetAllGuardianDerived, forgetGuardianBySource, getReceipt, listReceipts } from "../guardian/confirm";
import { extractAndRecordReceipt, makeServerGuardianModel, normalizeGuardianModel } from "../guardian/extract";
import {
  createOrUpdateSubscription,
  getSubscription,
  listSubscriptions,
  updateSubscription,
} from "../guardian/subscriptions";
import {
  ackObligation,
  dispatchObligationReminders,
  getObligation,
  listObligations,
  snoozeObligation,
} from "../guardian/obligations";
import { computeMonthlyForecast } from "../guardian/forecast";
import { requestCancelOrDispute } from "../guardian/cancel";

export interface GuardianRouteDeps {
  gateDeps?: any;
  fetchImpl?: typeof fetch;
  model?: any;
}

export function registerGuardianRoutes(router: Router, deps: GuardianRouteDeps = {}): void {
  router.post("/v1/guardian/extract", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 64 * 1024);
    const source = body?.source ?? { kind: body?.sourceKind, id: body?.sourceId };
    if (!source || (source.kind !== "mail" && source.kind !== "library") || typeof source.id !== "string") {
      throw new HttpError(422, "validation_error", "source must be {kind:'mail'|'library', id}");
    }
    const model =
      normalizeGuardianModel(deps.model) ??
      (ctx.config.serverModelKey || ctx.config.serverModelKeyFile
        ? makeServerGuardianModel(ctx.db, ctx.config, auth.userId, { fetchImpl: deps.fetchImpl, metrics: ctx.metrics })
        : undefined);
    const result = await extractAndRecordReceipt(ctx.db, ctx.config, auth.userId, source, {
      now: new Date(),
      metrics: ctx.metrics,
      fetchImpl: deps.fetchImpl,
      model,
    });
    if (!result) throw new HttpError(404, "guardian_source_not_found", "Source mail/library item not found");
    return jsonResponse(result, result.duplicate ? 200 : 201);
  });

  router.get("/v1/receipts", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ receipts: listReceipts(ctx.db, ctx.config, auth.userId) });
  });

  router.get("/v1/receipts/:id", (ctx) => {
    const auth = authenticate(ctx);
    const receipt = getReceipt(ctx.db, ctx.config, auth.userId, ctx.params.id);
    if (!receipt) throw new HttpError(404, "receipt_not_found", "Receipt not found");
    return jsonResponse({ receipt });
  });

  router.post("/v1/receipts/:id/confirm", async (ctx) => {
    const auth = authenticate(ctx);
    await readJson<any>(ctx.req, 8 * 1024).catch(() => ({}));
    const result = await confirmReceipt(ctx.db, ctx.config, auth.userId, ctx.params.id, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse(result, result.duplicate ? 200 : 200);
  });

  router.post("/v1/guardian/forget", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 8 * 1024);
    if (body?.sourceKind && body?.sourceId) {
      const result = forgetGuardianBySource(ctx.db, auth.userId, String(body.sourceKind), String(body.sourceId), new Date());
      return jsonResponse({ ok: true, ...result });
    }
    const result = forgetAllGuardianDerived(ctx.db, ctx.config, auth.userId, new Date());
    return jsonResponse({ ok: true, ...result });
  });

  router.get("/v1/subscriptions", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ subscriptions: listSubscriptions(ctx.db, ctx.config, auth.userId) });
  });

  router.post("/v1/subscriptions", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 64 * 1024);
    const result = createOrUpdateSubscription(ctx.db, ctx.config, auth.userId, body ?? {}, {
      now: new Date(),
      metrics: ctx.metrics,
    });
    return jsonResponse(result, result.created ? 201 : 200);
  });

  router.get("/v1/subscriptions/:id", (ctx) => {
    const auth = authenticate(ctx);
    const sub = getSubscription(ctx.db, ctx.config, auth.userId, ctx.params.id);
    if (!sub) throw new HttpError(404, "subscription_not_found", "Subscription not found");
    return jsonResponse({ subscription: sub });
  });

  router.patch("/v1/subscriptions/:id", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 64 * 1024);
    const subscription = updateSubscription(ctx.db, ctx.config, auth.userId, ctx.params.id, body ?? {}, {
      now: new Date(),
      metrics: ctx.metrics,
    });
    return jsonResponse({ subscription });
  });

  router.get("/v1/obligations", (ctx) => {
    const auth = authenticate(ctx);
    const status = ctx.url.searchParams.get("status")?.trim() || undefined;
    return jsonResponse({ obligations: listObligations(ctx.db, auth.userId, { status }) });
  });

  router.get("/v1/obligations/:id", (ctx) => {
    const auth = authenticate(ctx);
    const obligation = getObligation(ctx.db, auth.userId, ctx.params.id);
    if (!obligation) throw new HttpError(404, "obligation_not_found", "Obligation not found");
    return jsonResponse({ obligation });
  });

  router.post("/v1/obligations/:id/ack", async (ctx) => {
    const auth = authenticate(ctx);
    await readJson<any>(ctx.req, 8 * 1024).catch(() => ({}));
    const result = ackObligation(ctx.db, auth.userId, ctx.params.id, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse(result, result.duplicate ? 200 : 200);
  });

  router.post("/v1/obligations/:id/snooze", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 8 * 1024);
    const result = snoozeObligation(ctx.db, auth.userId, ctx.params.id, body ?? {}, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse(result, 200);
  });

  router.post("/v1/obligations/reminders/dispatch", async (ctx) => {
    const auth = authenticate(ctx);
    await readJson<any>(ctx.req, 8 * 1024).catch(() => ({}));
    const result = dispatchObligationReminders(ctx.db, auth.userId, { now: new Date(), metrics: ctx.metrics, notifier: ctx.notifier });
    return jsonResponse({ ok: true, ...result });
  });

  router.get("/v1/guardian/forecast", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ forecast: computeMonthlyForecast(ctx.db, ctx.config, auth.userId, new Date()) });
  });

  const handleCancelLike = async (ctx: any, subscriptionId: string, kind: "cancel" | "dispute") => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 64 * 1024).catch(() => ({}));
    const result = await requestCancelOrDispute(
      ctx.db,
      ctx.config,
      auth.userId,
      {
        subscriptionId,
        kind,
        idempotencyKey: body?.idempotencyKey ?? ctx.req.headers.get("idempotency-key") ?? undefined,
        grantId: body?.grantId ?? body?.approvalId,
        approvedActionHash: body?.approvedActionHash ?? body?.actionHash,
        merchantUrl: body?.merchantUrl,
        actions: body?.actions,
      },
      { now: new Date(), metrics: ctx.metrics, gateDeps: deps.gateDeps },
    );
    if (!result.ok) {
      return jsonResponse(
        {
          ok: false,
          approvalRequired: result.approvalRequired,
          approvalId: result.approvalId,
          url: result.url,
          actionHash: result.actionHash,
          reason: result.reason,
          status: result.status,
        },
        result.approvalRequired ? 202 : 403,
      );
    }
    return jsonResponse({ ok: true, job: result.job, duplicate: result.duplicate }, result.duplicate ? 200 : 202);
  };

  router.post("/v1/subscriptions/:id/cancel", (ctx) => handleCancelLike(ctx, ctx.params.id, "cancel"));
  router.post("/v1/subscriptions/:id/dispute", (ctx) => handleCancelLike(ctx, ctx.params.id, "dispute"));

  router.post("/v1/guardian/cancel-request", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 64 * 1024);
    const kind = body?.kind === "dispute" ? "dispute" : "cancel";
    const result = await requestCancelOrDispute(
      ctx.db,
      ctx.config,
      auth.userId,
      {
        subscriptionId: body?.subscriptionId,
        kind,
        idempotencyKey: body?.idempotencyKey ?? ctx.req.headers.get("idempotency-key") ?? undefined,
        grantId: body?.grantId ?? body?.approvalId,
        approvedActionHash: body?.approvedActionHash ?? body?.actionHash,
        merchantUrl: body?.merchantUrl,
        actions: body?.actions,
      },
      { now: new Date(), metrics: ctx.metrics, gateDeps: deps.gateDeps },
    );
    if (!result.ok) {
      return jsonResponse(
        {
          ok: false,
          approvalRequired: result.approvalRequired,
          approvalId: result.approvalId,
          url: result.url,
          actionHash: result.actionHash,
          reason: result.reason,
          status: result.status,
        },
        result.approvalRequired ? 202 : 403,
      );
    }
    return jsonResponse({ ok: true, job: result.job, duplicate: result.duplicate }, result.duplicate ? 200 : 202);
  });
}
