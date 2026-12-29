import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import {
  createMonitor,
  deleteMonitor,
  getMonitor,
  getMonitorRow,
  listMonitors,
  updateMonitor,
} from "../monitors/state";
import { MonitorScheduler, type MonitorRuntimeOptions } from "../monitors/scheduler";

export function registerMonitorRoutes(
  router: Router,
  runtime?: Partial<Pick<MonitorRuntimeOptions, "engineFactory" | "lookup" | "allowLoopback" | "gateDeps" | "hostClient">>,
): void {
  router.get("/v1/monitors", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ monitors: listMonitors(ctx.db, auth.userId) });
  });

  router.post("/v1/monitors", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 1024 * 1024);
    if (!body || typeof body !== "object" || Array.isArray(body)) {
      throw new HttpError(422, "validation_error", "Request body must be a JSON object");
    }
    const monitor = createMonitor(ctx.db, auth.userId, body, new Date());
    ctx.metrics.inc("monitors_created_total", { kind: monitor.kind });
    return jsonResponse({ monitor }, 201);
  });

  router.get("/v1/monitors/:id", (ctx) => {
    const auth = authenticate(ctx);
    const monitor = getMonitor(ctx.db, auth.userId, ctx.params.id);
    if (!monitor) throw new HttpError(404, "monitor_not_found", "Monitor not found");
    return jsonResponse({ monitor });
  });

  router.patch("/v1/monitors/:id", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 1024 * 1024);
    const monitor = updateMonitor(ctx.db, auth.userId, ctx.params.id, body ?? {}, new Date());
    return jsonResponse({ monitor });
  });

  router.delete("/v1/monitors/:id", (ctx) => {
    const auth = authenticate(ctx);
    const found = deleteMonitor(ctx.db, auth.userId, ctx.params.id, new Date());
    if (!found) throw new HttpError(404, "monitor_not_found", "Monitor not found");
    try {
      const { cleanupMonitorWorkspace } = require("../observability/retention");
      cleanupMonitorWorkspace(ctx.config.dataDir, ctx.params.id);
    } catch {
      // workspace cleanup is best-effort; orphan scan/retention still owns leftovers
    }
    return jsonResponse({ ok: true, id: ctx.params.id });
  });

  router.post("/v1/monitors/:id/run", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 16 * 1024).catch(() => ({}));
    const row = getMonitorRow(ctx.db, ctx.params.id);
    if (!row || row.user_id !== auth.userId) throw new HttpError(404, "monitor_not_found", "Monitor not found");
    const scheduler = new MonitorScheduler({
      db: ctx.db,
      config: ctx.config,
      logger: ctx.logger,
      metrics: ctx.metrics,
      notifier: ctx.notifier,
      now: () => new Date(),
      engineFactory: runtime?.engineFactory,
      lookup: runtime?.lookup,
      allowLoopback: runtime?.allowLoopback,
      gateDeps: runtime?.gateDeps,
      hostClient: runtime?.hostClient,
      grantId: typeof body?.grantId === "string" ? body.grantId : typeof body?.approvalId === "string" ? body.approvalId : undefined,
    });
    const result = await scheduler.runMonitor(row, new Date());
    return jsonResponse({ ok: true, result });
  });
}
