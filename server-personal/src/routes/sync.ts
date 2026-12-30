import type { Router } from "../shared/http";
import { jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { Audit } from "../observability/audit";
import { pushChanges } from "../sync/push";
import { parsePullParams } from "../sync/pull";
import { longPollPull } from "../sync/longpoll";
import { expireCommands } from "../commands/commands";

export function registerSyncRoutes(router: Router): void {
  router.get("/v1/sync/pull", async (ctx) => {
    const auth = authenticate(ctx);
    const params = parsePullParams(ctx.url);
    try {
      expireCommands(ctx.db, auth.userId, new Date(), { metrics: ctx.metrics, notifier: ctx.notifier });
    } catch {
      // expiry scan must never break pull
    }
    const page = await longPollPull(ctx, params);
    ctx.metrics.inc("sync_pull_requests_total");
    if (page.changes.length > 0) {
      ctx.metrics.inc("sync_changes_pulled_total", {}, page.changes.length);
      Audit.record(ctx.db, {
        userId: auth.userId,
        event: "sync.pull",
        target: auth.deviceId,
        ip: ctx.ip,
        meta: { count: page.changes.length, since: params.since, entity: params.entity ?? null, cursor: page.cursor },
      });
    }
    return jsonResponse(page);
  });

  router.post("/v1/sync/push", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req);
    const idempotencyKey = ctx.req.headers.get("idempotency-key") ?? undefined;
    const result = pushChanges(ctx.db, auth.userId, body, ctx.notifier, {
      idempotencyKey,
      now: new Date(),
      metrics: ctx.metrics,
    });
    const count = result.changes.length;
    if (result.replayed) {
      Audit.record(ctx.db, {
        userId: auth.userId,
        event: "sync.replay",
        target: auth.deviceId,
        ip: ctx.ip,
        meta: { count, cursor: result.cursor, hasKey: Boolean(idempotencyKey) },
      });
      ctx.metrics.inc("sync_push_requests_total");
    } else if (count > 0) {
      const entities = [...new Set(result.changes.map((c) => c.entity))];
      Audit.record(ctx.db, {
        userId: auth.userId,
        event: "sync.push",
        target: auth.deviceId,
        ip: ctx.ip,
        meta: { count, entities, cursor: result.cursor },
      });
      ctx.metrics.inc("sync_changes_pushed_total", {}, count);
      ctx.metrics.inc("sync_push_requests_total");
    }
    return jsonResponse(result);
  });
}
