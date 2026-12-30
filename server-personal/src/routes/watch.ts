import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import {
  createWatchTopic,
  getWatchTopic,
  listWatchTopics,
  mapTopic,
  pauseWatchTopic,
  resumeWatchTopic,
  updateWatchTopic,
} from "../sentinels/topics";
import { listEvidence } from "../sentinels/evidence";
import { deleteWatchTopic } from "../sentinels/delete";
import { WatchScheduler, type WatchRuntimeOptions } from "../sentinels/scheduler";
import { gateEffect, requireGrant, type GateInput } from "../policy/gate";

export interface WatchRouteDeps {
  fetchImpl?: typeof fetch;
  lookup?: WatchRuntimeOptions["lookup"];
  allowLoopback?: boolean;
  embed?: WatchRuntimeOptions["embed"];
  hostClient?: WatchRuntimeOptions["hostClient"];
  gateDeps?: any;
  model?: WatchRuntimeOptions["model"];
  sendEmail?: WatchRuntimeOptions["sendEmail"];
  wakeCostCents?: number;
}

export function registerWatchRoutes(router: Router, deps: WatchRouteDeps = {}): void {
  router.get("/v1/watch-topics", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ topics: listWatchTopics(ctx.db, auth.userId) });
  });

  router.post("/v1/watch-topics", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 128 * 1024);
    const topic = createWatchTopic(ctx.db, ctx.config, auth.userId, body ?? {}, {
      now: new Date(),
      metrics: ctx.metrics,
      lookup: deps.lookup,
      allowLoopback: deps.allowLoopback,
    });
    return jsonResponse({ topic }, 201);
  });

  router.get("/v1/watch-topics/:id", (ctx) => {
    const auth = authenticate(ctx);
    const topic = getWatchTopic(ctx.db, auth.userId, ctx.params.id);
    if (!topic) throw new HttpError(404, "watch_topic_not_found", "Watch topic not found");
    return jsonResponse({ topic });
  });

  router.patch("/v1/watch-topics/:id", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 128 * 1024);
    const topic = updateWatchTopic(ctx.db, ctx.config, auth.userId, ctx.params.id, body ?? {}, {
      now: new Date(),
      metrics: ctx.metrics,
      lookup: deps.lookup,
      allowLoopback: deps.allowLoopback,
    });
    return jsonResponse({ topic });
  });

  router.delete("/v1/watch-topics/:id", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 16 * 1024).catch(() => ({}));
    const grantId = typeof body?.grantId === "string" ? body.grantId : typeof body?.approvalId === "string" ? body.approvalId : undefined;
    const approvedActionHash = typeof body?.approvedActionHash === "string" ? body.approvedActionHash : typeof body?.actionHash === "string" ? body.actionHash : undefined;
    const now = new Date();
    const gateInput: GateInput = {
      userId: auth.userId,
      tool: "watch_topic_delete",
      action: "delete",
      actionData: { id: ctx.params.id },
      scope: "watch_topic",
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
    const res = deleteWatchTopic(ctx.db, ctx.config, auth.userId, ctx.params.id, { now, metrics: ctx.metrics });
    if (!res) throw new HttpError(404, "watch_topic_not_found", "Watch topic not found");
    return jsonResponse(res);
  });

  router.post("/v1/watch-topics/:id/pause", async (ctx) => {
    const auth = authenticate(ctx);
    await readJson<any>(ctx.req, 8 * 1024).catch(() => ({}));
    const topic = pauseWatchTopic(ctx.db, auth.userId, ctx.params.id, new Date(), ctx.metrics);
    return jsonResponse({ ok: true, topic });
  });

  router.post("/v1/watch-topics/:id/resume", async (ctx) => {
    const auth = authenticate(ctx);
    await readJson<any>(ctx.req, 8 * 1024).catch(() => ({}));
    const topic = resumeWatchTopic(ctx.db, auth.userId, ctx.params.id, new Date(), ctx.metrics);
    return jsonResponse({ ok: true, topic });
  });

  router.get("/v1/watch-topics/:id/evidence", (ctx) => {
    const auth = authenticate(ctx);
    const topic = getWatchTopic(ctx.db, auth.userId, ctx.params.id);
    if (!topic) throw new HttpError(404, "watch_topic_not_found", "Watch topic not found");
    const limit = Number(ctx.url.searchParams.get("limit") ?? "100");
    const evidence = listEvidence(ctx.db, auth.userId, ctx.params.id, { limit: Number.isFinite(limit) ? limit : 100 });
    return jsonResponse({ topic, evidence, timeline: evidence });
  });

  const runHandler = async (ctx: any) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 16 * 1024).catch(() => ({}));
    const row = ctx.db.query("SELECT * FROM watch_topics WHERE id = ? AND user_id = ?").get(ctx.params.id, auth.userId) as any;
    if (!row) throw new HttpError(404, "watch_topic_not_found", "Watch topic not found");
    const scheduler = new WatchScheduler({
      db: ctx.db,
      config: ctx.config,
      logger: ctx.logger,
      metrics: ctx.metrics,
      notifier: ctx.notifier,
      now: () => new Date(),
      fetchImpl: deps.fetchImpl,
      lookup: deps.lookup,
      allowLoopback: deps.allowLoopback,
      embed: deps.embed,
      hostClient: deps.hostClient,
      gateDeps: deps.gateDeps,
      model: deps.model,
      sendEmail: deps.sendEmail,
      wakeCostCents: deps.wakeCostCents,
      grantId: typeof body?.grantId === "string" ? body.grantId : typeof body?.approvalId === "string" ? body.approvalId : undefined,
    });
    const result = await scheduler.runTopic(ctx.params.id, new Date());
    const topic = mapTopic(ctx.db.query("SELECT * FROM watch_topics WHERE id = ?").get(ctx.params.id));
    return jsonResponse({ ok: true, result, topic });
  };
  router.post("/v1/watch-topics/:id/collect", runHandler);
  router.post("/v1/watch-topics/:id/run", runHandler);
}
