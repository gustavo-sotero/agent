import type { Router, RequestContext } from "../shared/http";
import { HttpError, jsonResponse } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { extractBearer } from "../auth/tokens";
import { constantTimeEqual } from "../shared/ids";
import { renderReport } from "../observability/report";
import { collectStatus, type StatusReadiness } from "../observability/status";

export type ReadinessProvider = () => Promise<StatusReadiness | undefined>;

export function registerObservabilityRoutes(router: Router, readinessProvider?: ReadinessProvider): void {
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

  router.get("/v1/status", async (ctx) => {
    authenticate(ctx);
    let readiness: StatusReadiness | undefined;
    if (readinessProvider) {
      try {
        readiness = await readinessProvider();
      } catch {
        readiness = undefined;
      }
    }
    const status = collectStatus(ctx.db, ctx.config, new Date(), readiness);
    return jsonResponse(status, status.status === "ok" ? 200 : 503);
  });
}
