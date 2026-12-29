import type { Router } from "../shared/http";
import { jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { Audit } from "../observability/audit";
import { pushChanges } from "../sync/push";
import { parsePullParams } from "../sync/pull";
import { longPollPull } from "../sync/longpoll";
import { expireCommands } from "../commands/commands";
import { sendSyncWake } from "../fcm/send";
import { flushWakeNotifier, hasWakeFlush } from "../fcm/wake";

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
    const result = pushChanges(ctx.db, auth.userId, body, ctx.notifier, new Date());
    const count = result.changes.length;
    if (count > 0) {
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
      try {
        // createServer wraps the notifier so pushChanges() already scheduled the wake;
        // await it here to preserve the previous response-before-return behavior.
        if (hasWakeFlush(ctx.notifier)) await flushWakeNotifier(ctx.notifier);
        else await sendSyncWake(ctx.db, ctx.config, auth.userId, { metrics: ctx.metrics });
      } catch {
        // optional FCM wake never fails sync push
      }
    }
    return jsonResponse(result);
  });
}
