import type { Router } from "../shared/http";
import { jsonResponse } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { renderReport } from "../observability/report";
import { collectStatus } from "../observability/status";

export function registerObservabilityRoutes(router: Router): void {
  router.get("/metrics", (ctx) => {
    const text = renderReport(ctx.db, ctx.metrics, {
      dataDir: ctx.config.dataDir,
      dbPath: `${ctx.config.dataDir}/data.db`,
    });
    return new Response(text, {
      status: 200,
      headers: { "content-type": "text/plain; version=0.0.4; charset=utf-8" },
    });
  });

  router.get("/v1/status", (ctx) => {
    authenticate(ctx);
    const status = collectStatus(ctx.db, ctx.config, new Date());
    return jsonResponse(status, status.status === "ok" ? 200 : 503);
  });
}
