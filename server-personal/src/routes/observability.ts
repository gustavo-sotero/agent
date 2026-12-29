import type { Router, RequestContext } from "../shared/http";
import { HttpError, jsonResponse } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { extractBearer } from "../auth/tokens";
import { constantTimeEqual } from "../shared/ids";
import { renderReport } from "../observability/report";
import { collectStatus } from "../observability/status";
import { insertChange } from "../sync/changes";

export function registerObservabilityRoutes(router: Router): void {
  router.get("/metrics", (ctx) => {
    // Restricted: either the configured static METRICS_TOKEN or a valid device bearer token.
    const bearer = extractBearer(ctx.req);
    const headerToken = ctx.req.headers.get("x-metrics-token")?.trim() || "";
    const presented = bearer || headerToken;
    let allowed = false;
    if (ctx.config.metricsToken && presented && constantTimeEqual(presented, ctx.config.metricsToken)) {
      allowed = true;
    } else if (bearer) {
      try {
        authenticate(ctx);
        allowed = true;
      } catch {
        allowed = false;
      }
    }
    if (!allowed) throw new HttpError(401, "unauthorized", "Authentication required for metrics");
    const text = renderReport(ctx.db, ctx.metrics, {
      dataDir: ctx.config.dataDir,
      dbPath: `${ctx.config.dataDir}/data.db`,
    });
    return new Response(text, {
      status: 200,
      headers: { "content-type": "text/plain; version=0.0.4; charset=utf-8", "cache-control": "no-store" },
    });
  });

  router.get("/v1/status", (ctx) => {
    const auth = authenticate(ctx);
    const now = new Date();
    const status = collectStatus(ctx.db, ctx.config, now);
    try {
      const key = `server_health_sync:${auth.userId}`;
      const row = ctx.db.query("SELECT updated_at FROM kv_state WHERE key = ?").get(key) as { updated_at: string } | null;
      const last = row ? Date.parse(row.updated_at) : 0;
      if (!Number.isFinite(last) || now.getTime() - last >= 60_000) {
        insertChange(
          ctx.db,
          auth.userId,
          {
            entity: "server_health",
            id: "status",
            deleted: false,
            stamp: now.toISOString(),
            payload: {
              status: status.status,
              version: status.version,
              queue: status.queue,
              health: { db: status.health.db, migrations: status.health.migrations, features: status.health.features },
            },
          },
          now,
        );
        ctx.db
          .query(
            "INSERT INTO kv_state (key, value, updated_at) VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
          )
          .run(key, JSON.stringify({ at: now.toISOString() }), now.toISOString());
      }
    } catch {
      // Status must stay available even if the sync summary cannot be written.
    }
    return jsonResponse(status, status.status === "ok" ? 200 : 503);
  });
}
