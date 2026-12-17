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
import { randomToken } from "../shared/ids";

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

  registerHealthRoutes(router);
  registerAuthRoutes(router, config, db);
  registerDeviceRoutes(router);
  registerSyncRoutes(router);
  registerNotifyRoutes(router);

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
    const routeKey = url.pathname;
    metrics.inc("http_requests_total", { method: req.method, route: routeKey, status: String(res.status) });
    metrics.setGauge("http_last_duration_ms", Math.round(performance.now() - started), {
      method: req.method,
      route: routeKey,
    });
    res.headers.set("x-request-id", requestId);
    logger.info("request", {
      requestId,
      method: req.method,
      path: url.pathname,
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

if (import.meta.main) {
  try {
    const config = loadConfig(process.env);
    const app = createServer(config);
    app.logger.info("agent-server listening", { port: app.port, publicUrl: config.publicUrl });
  } catch (err) {
    console.error(
      JSON.stringify({ level: "error", msg: "startup failed", error: err instanceof Error ? err.message : String(err) }),
    );
    process.exit(1);
  }
}
