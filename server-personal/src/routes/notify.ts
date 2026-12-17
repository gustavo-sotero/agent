import type { Router } from "../shared/http";
import { jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { Audit } from "../observability/audit";

export function registerNotifyRoutes(router: Router): void {
  router.post("/v1/notify", async (ctx) => {
    const auth = authenticate(ctx);
    // Minimal authenticated stub for Phase A; body is parsed/validated but no push provider yet.
    await readJson<any>(ctx.req);
    Audit.record(ctx.db, { userId: auth.userId, event: "notify.received", target: auth.deviceId, ip: ctx.ip });
    ctx.metrics.inc("notify_requests_total");
    return jsonResponse({ ok: true });
  });
}
