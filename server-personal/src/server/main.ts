import { join } from "node:path";
import type { Config } from "../shared/config";
import { loadConfig } from "../shared/config";
import { createLogger } from "../shared/log";
import type { Logger } from "../shared/log";
import { Router, clientIp, errorResponse, HttpError } from "../shared/http";
import type { ChangeNotifier, RequestContext } from "../shared/http";
import { Metrics, metrics as defaultMetrics } from "../observability/metrics";
import { openDb } from "../db/Db";
import { migrationsDir, runMigrations } from "../db/migrate";
import { registerHealthRoutes } from "../routes/health";
import { registerAuthRoutes } from "../routes/auth";
import { registerDeviceRoutes } from "../routes/devices";
import { registerSyncRoutes } from "../routes/sync";
import { registerNotifyRoutes } from "../routes/notify";
import { registerRoutineRoutes } from "../routes/routines";
import { registerJobRoutes } from "../routes/jobs";
import { registerObservabilityRoutes } from "../routes/observability";
import { registerInternalRoutes } from "../routes/internal";
import { registerPolicyRoutes } from "../routes/policies";
import { registerApprovalRoutes } from "../routes/approvals";
import { registerControlRoutes } from "../routes/control";
import { registerActivityRoutes } from "../routes/activity";
import { registerWebhookRoutes } from "../routes/webhooks";
import { registerMailInboundRoutes } from "../routes/mailInbound";
import { registerFileRoutes } from "../files/routes";
import { registerPageRoutes } from "../routes/pages";
import { registerVaultRoutes } from "../routes/vault";
import { registerCommandRoutes } from "../routes/commands";
import { registerMonitorRoutes } from "../routes/monitors";
import { startMonitorLoop } from "../monitors/scheduler";
import { randomToken } from "../shared/ids";
import { Dispatcher } from "../jobs/dispatcher";
import type { InternalClient } from "../jobs/internalClient";
import { Scheduler } from "../scheduler/scheduler";
import { runRetention, startRetentionLoop } from "../observability/retention";
import { createBackup } from "../observability/backup";

/** Keeps capability tokens in public URLs (/a/<token>, /p/<token>) out of logs and metrics. */
export function sanitizeLogPath(pathname: string): string {
  if (pathname.startsWith("/a/")) return "/a/[redacted]";
  if (pathname.startsWith("/p/")) return "/p/[redacted]";
  return pathname;
}

export class WaiterRegistry implements ChangeNotifier {
  private waiters = new Map<string, Set<{ entity?: string; resolve: () => void }>>();

  notify(userId: string): void {
    const set = this.waiters.get(userId);
    if (!set) return;
    for (const waiter of [...set]) {
      set.delete(waiter);
      waiter.resolve();
    }
  }

  wait(userId: string, entity: string | undefined, timeoutMs: number): Promise<void> {
    return new Promise((resolve) => {
      let set = this.waiters.get(userId);
      if (!set) {
        set = new Set();
        this.waiters.set(userId, set);
      }
      const finish = () => {
        clearTimeout(timer);
        set!.delete(waiter);
        if (set!.size === 0) this.waiters.delete(userId);
        resolve();
      };
      const waiter = {
        entity,
        resolve: () => finish(),
      };
      const timer = setTimeout(finish, Math.max(0, timeoutMs));
      set.add(waiter);
    });
  }
}

export interface ServerOptions {
  port?: number;
  dbPath?: string;
  logger?: Logger;
  metrics?: Metrics;
  notifier?: ChangeNotifier;
  dispatcher?: Dispatcher;
  hostClient?: Pick<InternalClient, "runJob" | "cancelJob">;
  hostUrl?: string;
}

export interface AppServer {
  server: ReturnType<typeof Bun.serve>;
  port: number;
  url: string;
  db: ReturnType<typeof openDb>;
  config: Config;
  logger: Logger;
  metrics: Metrics;
  router: Router;
  notifier: ChangeNotifier;
  dispatcher: Dispatcher;
  fetch: (req: Request) => Promise<Response>;
  stop: () => Promise<void>;
}

export function createServer(config: Config, opts: ServerOptions = {}): AppServer {
  const dbPath = opts.dbPath ?? join(config.dataDir, "data.db");
  const db = openDb(dbPath);
  const migrations = runMigrations(db, { dir: migrationsDir, dbPath });
  if (migrations.currentVersion !== migrations.latestVersion) {
    throw new Error(`Database migrations incomplete: at ${migrations.currentVersion}, expected ${migrations.latestVersion}`);
  }
  const logger = opts.logger ?? createLogger({ canaries: config.redactValues, service: "agent-server" });
  const metrics = opts.metrics ?? defaultMetrics;
  const notifier: ChangeNotifier = opts.notifier ?? new WaiterRegistry();
  const router = new Router();
  const hostUrl = opts.hostUrl ?? process.env.AGENT_HOST_URL ?? "http://agent-host:8081";
  const dispatcher =
    opts.dispatcher ??
    new Dispatcher({
      db,
      config,
      logger,
      metrics,
      notifier,
      hostClient: opts.hostClient,
      hostUrl: opts.hostClient ? undefined : hostUrl,
    });

  registerHealthRoutes(router);
  registerAuthRoutes(router, config, db);
  registerDeviceRoutes(router);
  registerSyncRoutes(router);
  registerNotifyRoutes(router);
  registerRoutineRoutes(router);
  registerJobRoutes(router, () => dispatcher);
  registerObservabilityRoutes(router);
  registerInternalRoutes(router, () => dispatcher);
  registerPolicyRoutes(router);
  registerApprovalRoutes(router, config);
  registerControlRoutes(router, () => dispatcher);
  registerActivityRoutes(router);
  registerWebhookRoutes(router, () => dispatcher);
  registerMailInboundRoutes(router);
  registerFileRoutes(router);
  registerPageRoutes(router);
  registerVaultRoutes(router);
  registerCommandRoutes(router);
  registerMonitorRoutes(router);

  async function handle(req: Request): Promise<Response> {
    const started = performance.now();
    const requestId = randomToken(8);
    const url = new URL(req.url);
    const ctx: RequestContext = {
      req,
      url,
      params: {},
      requestId,
      ip: clientIp(req),
      config,
      db,
      logger,
      metrics,
      notifier,
    };
    let res: Response;
    try {
      res = await router.handle(ctx);
    } catch (err) {
      if (err instanceof HttpError) {
        res = errorResponse(err.status, err.code, err.message, err.headers);
      } else {
        logger.error("unhandled request error", { requestId, method: req.method, path: url.pathname, error: err });
        res = errorResponse(500, "internal_error", "Internal server error");
      }
    }
    const routeKey = sanitizeLogPath(url.pathname);
    metrics.inc("http_requests_total", { method: req.method, route: routeKey, status: String(res.status) });
    if (res.status >= 400) {
      metrics.inc("http_errors_total", { method: req.method, route: routeKey, status: String(res.status) });
    }
    metrics.setGauge("http_last_duration_ms", Math.round(performance.now() - started), {
      method: req.method,
      route: routeKey,
    });
    res.headers.set("x-request-id", requestId);
    logger.info("request", {
      requestId,
      method: req.method,
      path: routeKey,
      status: res.status,
      ms: Math.round(performance.now() - started),
      ip: ctx.ip,
    });
    return res;
  }

  const server = Bun.serve({
    port: opts.port ?? config.port,
    hostname: "0.0.0.0",
    fetch: handle,
  });

  return {
    server,
    port: server.port ?? opts.port ?? config.port,
    url: `http://127.0.0.1:${server.port}`,
    db,
    config,
    logger,
    metrics,
    router,
    notifier,
    dispatcher,
    fetch: handle,
    stop: async () => {
      await server.stop(true);
      try {
        db.close();
      } catch {
        // ignore
      }
    },
  };
}

export interface BackgroundOptions {
  schedulerIntervalMs?: number;
  dispatcherIntervalMs?: number;
  retentionIntervalMs?: number;
  backupIntervalMs?: number;
  monitorIntervalMs?: number;
}

export function startServerBackground(app: AppServer, opts: BackgroundOptions = {}): () => void {
  const scheduler = new Scheduler({
    db: app.db,
    logger: app.logger,
    metrics: app.metrics,
    dispatch: (jobId) => {
      void app.dispatcher.dispatchJob(jobId).catch((err) => {
        app.logger.error("scheduler dispatch failed", { jobId, error: err instanceof Error ? err.message : String(err) });
      });
    },
  });
  const schedulerTimer = setInterval(() => {
    void scheduler.tick().catch((err) => {
      app.logger.error("scheduler tick failed", { error: err instanceof Error ? err.message : String(err) });
    });
  }, opts.schedulerIntervalMs ?? 30_000);
  (schedulerTimer as any).unref?.();

  const dispatcherTimer = setInterval(() => {
    void app.dispatcher.runDueJobs().catch((err) => {
      app.logger.error("dispatcher run failed", { error: err instanceof Error ? err.message : String(err) });
    });
  }, opts.dispatcherIntervalMs ?? 5_000);
  (dispatcherTimer as any).unref?.();

  const retention = startRetentionLoop(app.db, {
    intervalMs: opts.retentionIntervalMs ?? 24 * 60 * 60 * 1000,
    metrics: app.metrics,
    logger: app.logger,
  });

  const monitorLoop = startMonitorLoop(
    {
      db: app.db,
      config: app.config,
      logger: app.logger,
      metrics: app.metrics,
      notifier: app.notifier,
    },
    opts.monitorIntervalMs ?? 60_000,
  );

  let backupTimer: ReturnType<typeof setInterval> | null = null;
  if (app.config.backupEncryptionKey) {
    backupTimer = setInterval(() => {
      try {
        const last = app.db.query("SELECT value FROM kv_state WHERE key = 'backup.last_success'").get() as
          | { value: string }
          | null;
        let due = true;
        if (last) {
          try {
            const parsed = JSON.parse(last.value);
            const at = Date.parse(parsed.createdAt);
            if (Number.isFinite(at) && Date.now() - at < 24 * 60 * 60 * 1000) due = false;
          } catch {
            due = true;
          }
        }
        if (due) {
          createBackup(app.db, {
            dataDir: app.config.dataDir,
            key: app.config.backupEncryptionKey!,
            metrics: app.metrics,
            logger: app.logger,
          });
        }
      } catch (err) {
        app.logger.error("scheduled backup failed", { error: err instanceof Error ? err.message : String(err) });
      }
    }, opts.backupIntervalMs ?? 60 * 60 * 1000);
    (backupTimer as any).unref?.();
  }

  return () => {
    clearInterval(schedulerTimer);
    clearInterval(dispatcherTimer);
    if (backupTimer) clearInterval(backupTimer);
    retention.stop();
    monitorLoop.stop();
  };
}

if (import.meta.main) {
  try {
    const config = loadConfig(process.env);
    const app = createServer(config);
    const stopBackground = startServerBackground(app);
    app.logger.info("agent-server listening", { port: app.port, publicUrl: config.publicUrl });
    const shutdown = () => {
      stopBackground();
      void app.stop().finally(() => process.exit(0));
    };
    process.on("SIGINT", shutdown);
    process.on("SIGTERM", shutdown);
  } catch (err) {
    console.error(
      JSON.stringify({ level: "error", msg: "startup failed", error: err instanceof Error ? err.message : String(err) }),
    );
    process.exit(1);
  }
}
