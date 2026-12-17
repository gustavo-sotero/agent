import type { Router } from "../shared/http";
import { HttpError, jsonResponse } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { buildActivityReport, parseActivityQuery } from "../policy/activity";

export function registerActivityRoutes(router: Router): void {
  router.get("/v1/activity", (ctx) => {
    const auth = authenticate(ctx);
    let query;
    try {
      query = parseActivityQuery(ctx.url, new Date());
    } catch (err) {
      throw new HttpError(422, "validation_error", err instanceof Error ? err.message : String(err));
    }
    const report = buildActivityReport(ctx.db, auth.userId, query, ctx.config);
    return jsonResponse(report);
  });
}
