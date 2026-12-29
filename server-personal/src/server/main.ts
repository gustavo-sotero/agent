import { dirname, join } from "node:path";
import { existsSync, readdirSync, rmSync } from "node:fs";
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
import { RateLimiter } from "../shared/rateLimit";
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
import { registerMailRoutes } from "../routes/mail";
import { registerLibraryRoutes } from "../routes/library";
import { registerGuardianRoutes } from "../routes/guardian";
import { registerBrowserRoutes } from "../routes/browser";
import { registerOAuthRoutes } from "../routes/oauth";
import { registerMcpRoutes } from "../routes/mcp";
import { registerWatchRoutes } from "../routes/watch";
import { registerMeetingRoutes } from "../routes/meetings";
import { registerRoomRoutes } from "../routes/rooms";
import { startMonitorLoop } from "../monitors/scheduler";
import { startWatchLoop } from "../sentinels/scheduler";
import { dispatchDueObligationReminders } from "../guardian/obligations";
import { randomToken } from "../shared/ids";
import { Dispatcher } from "../jobs/dispatcher";
import { InternalClient } from "../jobs/internalClient";
import { Scheduler } from "../scheduler/scheduler";
import { runRetention, startRetentionLoop } from "../observability/retention";
import { createBackup, type BackupResult } from "../observability/backup";
import {
  createStreamHub,
  authorizeStreamRequest,
  handleStreamMessage,
  closeSessionStreams,
  type StreamConnection,
  type StreamHub,
} from "../browser/stream";
import { onSessionClosed } from "../browser/sessions";
import { BrowserStreamBridge, type BrowserStreamHostClient } from "../browser/bridge";
import { HostControlClient } from "../host/controlClient";
import { restoreTest } from "../observability/restore";
import { createWakeNotifier, flushWakeNotifier, type WakeNotifier } from "../fcm/wake";

export interface CapabilityDeps {
  fetchImpl?: typeof fetch;
  oauthFetchImpl?: typeof fetch;
  ocrEngine?: any;
  transcribeAdapter?: any;
  hostClient?: Pick<InternalClient, "runJob" | "cancelJob"> & Record<string, any>;
  extractModel?: any;
  modelText?: any;
  embeddingEngine?: string;
  embed?: (text: string) => Promise<number[]> | number[];
  gateDeps?: any;
  relay?: any;
  relayOverrides?: any;
  allowLoopback?: boolean;
  allowPorts?: number[];
  lookup?: any;
  issuerAdapter?: any;
  partnerConfig?: any;
  vaultFillHost?: (input: { grant: any; payloadBase64: string }) => Promise<{ filled: boolean; error?: string }>;
  sentinelModel?: any;
  sentinelSendEmail?: any;
  sentinelWakeCostCents?: number;
  browserEngineFactory?: any;
  notify?: any;
  roomModelProvider?: any;
}

/** Keeps capability tokens in public URLs (/a/<token>, /p/<token>, /v1/library/content/<token>) out of logs and metrics. */
export function sanitizeLogPath(pathname: string): string {
  if (pathname.startsWith("/a/")) return "/a/[redacted]";
  if (pathname.startsWith("/p/")) return "/p/[redacted]";
  if (pathname.startsWith("/v1/library/content/")) return "/v1/library/content/[redacted]";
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
  hostClient?: Pick<InternalClient, "runJob" | "cancelJob"> &
    Partial<
      Pick<InternalClient, "vaultFill" | "browserStreamOpen" | "browserStreamPoll" | "browserStreamInput" | "browserStreamClose" | "runMonitor" | "browserSessionJob">
    >;
  hostUrl?: string;
  browserStreamPollIntervalMs?: number;
  deps?: CapabilityDeps;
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
  hostClient?: Partial<Pick<InternalClient, "runMonitor" | "browserSessionJob">>;
  hostControl?: HostControlClient;
  flushWakes: () => Promise<void>;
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
  const baseNotifier: ChangeNotifier = opts.notifier ?? new WaiterRegistry();
  const notifier: WakeNotifier = createWakeNotifier({ base: baseNotifier, db, config, metrics });
  const router = new Router();
  const hostUrl = opts.hostUrl ?? process.env.AGENT_HOST_URL ?? "http://agent-host:8081";
  const capabilityDeps: CapabilityDeps = opts.deps ?? {};
  const internalHost = opts.hostClient ?? new InternalClient({ baseUrl: hostUrl, secret: config.hostInternalSecret });
  const routeHostClient = (capabilityDeps.hostClient ?? internalHost) as any;
  const dispatcherHostClient = opts.hostClient
    ? opts.hostClient
    : capabilityDeps.hostClient
      ? capabilityDeps.hostClient
      : {
        runJob: (job: { id: string; kind: string; payload?: unknown }) => {
          let userId: string | undefined;
          try {
            const row = db.query("SELECT user_id FROM jobs WHERE id = ?").get(job.id) as { user_id?: string } | null;
            userId = row?.user_id;
          } catch {
            userId = undefined;
          }
          const payload =
            job.payload && typeof job.payload === "object" && !Array.isArray(job.payload)
              ? { ...(job.payload as Record<string, unknown>) }
              : {};
          if (userId) payload.__userId = userId;
          return internalHost.runJob({ id: job.id, kind: job.kind, payload });
        },
        cancelJob: (jobId: string) => internalHost.cancelJob(jobId),
        browserSessionJob: (input: any) => internalHost.browserSessionJob(input),
      };
  const injectedHostClient = opts.hostClient as any;
  const hostControl: HostControlClient =
    injectedHostClient &&
    typeof injectedHostClient.pause === "function" &&
    typeof injectedHostClient.resume === "function"
      ? ({
          pause: (input: any) => injectedHostClient.pause(input),
          resume: (input: any) => injectedHostClient.resume(input),
          sweepWorkspaces:
            typeof injectedHostClient.sweepWorkspaces === "function"
              ? (input: any) => injectedHostClient.sweepWorkspaces(input)
              : async (input: any) => ({ ok: true, cutoff: "", removed: [], count: 0, dryRun: Boolean(input?.dryRun) }),
        } as unknown as HostControlClient)
      : new HostControlClient({
          baseUrl: hostUrl,
          secret: config.hostInternalSecret,
          timeoutMs: 2_000,
        });
  const dispatcher =
    opts.dispatcher ??
    new Dispatcher({
      db,
      config,
      logger,
      metrics,
      notifier,
      hostClient: dispatcherHostClient,
      hostUrl: undefined,
      browserEngineFactory: capabilityDeps.browserEngineFactory,
      browserLookup: capabilityDeps.lookup,
      browserAllowLoopback: capabilityDeps.allowLoopback,
    });
  const streamHub: StreamHub = createStreamHub();
  const unregisterSessionClosed = onSessionClosed((userId, sessionId, reason) => {
    closeSessionStreams(streamHub, sessionId, 4401, `session_${reason}`, userId);
  });
  const publicLimiters = new Map<string, RateLimiter>();
  const publicLimiterFor = (key: string, limit: number, windowMs: number): RateLimiter => {
    let limiter = publicLimiters.get(key);
    if (!limiter) {
      limiter = new RateLimiter(limit, windowMs);
      publicLimiters.set(key, limiter);
    }
    return limiter;
  };
  const vaultHostClient =
    opts.hostClient ?? new InternalClient({ baseUrl: hostUrl, secret: config.hostInternalSecret });
  const browserStreamBridge = new BrowserStreamBridge({
    hub: streamHub,
    db,
    config,
    hostClient: (opts.hostClient ?? vaultHostClient) as Partial<BrowserStreamHostClient>,
    metrics,
    pollIntervalMs: opts.browserStreamPollIntervalMs,
  });

  registerHealthRoutes(router);
  registerAuthRoutes(router, config, db);
  registerDeviceRoutes(router, { streamHub });
  registerSyncRoutes(router);
  registerNotifyRoutes(router);
  registerRoutineRoutes(router);
  registerJobRoutes(router, () => dispatcher);
  registerObservabilityRoutes(router);
  registerInternalRoutes(router, () => dispatcher);
  registerPolicyRoutes(router);
  registerApprovalRoutes(router, config);
  registerControlRoutes(router, () => dispatcher, { hostControl, logger });
  registerActivityRoutes(router);
  registerWebhookRoutes(router, () => dispatcher);
  registerMailInboundRoutes(router);
  registerFileRoutes(router);
  registerPageRoutes(router);
  registerCommandRoutes(router);
  registerMonitorRoutes(router, {
    engineFactory: capabilityDeps.browserEngineFactory,
    lookup: capabilityDeps.lookup,
    allowLoopback: capabilityDeps.allowLoopback,
    gateDeps: capabilityDeps.gateDeps,
    hostClient: internalHost as any,
  });
  registerMailRoutes(router, {
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
    relay: capabilityDeps.relay,
    relayOverrides: capabilityDeps.relayOverrides,
  });
  registerLibraryRoutes(router, {
    ocrEngine: capabilityDeps.ocrEngine,
    transcribeAdapter: capabilityDeps.transcribeAdapter,
    hostClient: routeHostClient,
    fetchImpl: capabilityDeps.fetchImpl,
    embeddingEngine: capabilityDeps.embeddingEngine,
    dispatcher: () => dispatcher,
  });
  registerGuardianRoutes(router, {
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
    fetchImpl: capabilityDeps.fetchImpl,
  });
  registerBrowserRoutes(router, {
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
    allowLoopback: capabilityDeps.allowLoopback,
    allowPorts: capabilityDeps.allowPorts,
    lookup: capabilityDeps.lookup,
    dispatcher: () => dispatcher,
    streamHub,
    hostControl,
    logger,
  });
  registerOAuthRoutes(router, { fetchImpl: capabilityDeps.oauthFetchImpl ?? capabilityDeps.fetchImpl });
  registerMcpRoutes(router, {
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
    fetchImpl: capabilityDeps.fetchImpl,
  });
  registerWatchRoutes(router, {
    fetchImpl: capabilityDeps.fetchImpl,
    lookup: capabilityDeps.lookup,
    allowLoopback: capabilityDeps.allowLoopback,
    allowPorts: capabilityDeps.allowPorts,
    embed: capabilityDeps.embed,
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
    model: capabilityDeps.sentinelModel,
    sendEmail:
      capabilityDeps.sentinelSendEmail ??
      (async ({ userId, to, subject, text }: { userId?: string; to: string; subject: string; text: string }) => {
        if (!userId) throw new Error("sentinel_email_user_missing");
        const { sendMail } = await import("../mail/send");
        return sendMail(
          db,
          config,
          userId,
          { to: [to], subject, body: text },
          {
            now: new Date(),
            metrics,
            notifier,
            relay: capabilityDeps.relay,
            relayOverrides: capabilityDeps.relayOverrides,
            gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
            // The sentinel email effect was already gated with externalOutput/auto-review
            // immediately before this call; sendMail's own gate is satisfied by that grant.
            gate: async () => ({
              decision: "allow" as const,
              status: "allowed" as const,
              ruleId: "sentinel_email_gate",
              reason: "sentinel_email_preapproved",
              approvalRequired: false,
            }),
          },
        );
      }),
    wakeCostCents: capabilityDeps.sentinelWakeCostCents,
  });
  registerMeetingRoutes(router, {
    fetchImpl: capabilityDeps.fetchImpl,
    transcribeAdapter: capabilityDeps.transcribeAdapter,
    hostClient: routeHostClient,
    extractModel: capabilityDeps.extractModel,
    modelText: capabilityDeps.modelText,
    embeddingEngine: capabilityDeps.embeddingEngine,
  });
  registerRoomRoutes(router, {
    dispatcher: () => dispatcher,
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
    modelProvider: capabilityDeps.roomModelProvider,
    fetchImpl: capabilityDeps.fetchImpl,
    notifier,
  });
  registerVaultRoutes(router, {
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
    hostClient: vaultHostClient,
    vaultFillHost: capabilityDeps.vaultFillHost,
    issuerAdapter: capabilityDeps.issuerAdapter,
    partnerConfig: capabilityDeps.partnerConfig,
  });

  async function handle(req: Request): Promise<Response> {
    const started = performance.now();
    const requestId = randomToken(8);
    const url = new URL(req.url);
    let peer: string | undefined;
    try {
      peer = (serverRef as any)?.requestIP?.(req)?.address ?? undefined;
    } catch {
      peer = undefined;
    }
    const ctx: RequestContext = {
      req,
      url,
      params: {},
      requestId,
      ip: clientIp(req, { peer, trustedProxies: config.trustedProxies }),
      config,
      db,
      logger,
      metrics,
      notifier,
    };
    // Rate limit public (unauthenticated) endpoints by IP before routing.
    const publicRule =
      url.pathname.startsWith("/v1/webhooks/") && req.method === "POST"
        ? { key: "webhook_inbound", limit: 120, windowMs: 60_000 }
        : url.pathname === "/v1/mail/inbound"
          ? { key: "mail_inbound", limit: 60, windowMs: 60_000 }
          : url.pathname === "/v1/oauth/callback"
            ? { key: "oauth_callback", limit: 60, windowMs: 60_000 }
            : url.pathname.startsWith("/v1/library/content/")
              ? { key: "library_content", limit: 120, windowMs: 60_000 }
              : url.pathname.startsWith("/v1/sync/")
                ? { key: "sync", limit: 600, windowMs: 60_000 }
                : null;
    if (publicRule) {
      const hit = publicLimiterFor(publicRule.key, publicRule.limit, publicRule.windowMs).hit(ctx.ip);
      if (!hit.allowed) {
        metrics.inc("public_rate_limited_total", { route: publicRule.key });
        const res = errorResponse(429, "rate_limited", "Too many requests. Try again later.", {
          "Retry-After": String(hit.retryAfterSec),
        });
        res.headers.set("x-request-id", requestId);
        return res;
      }
    }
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

  type WsData = { sessionId: string; userId: string; deviceId: string; tokenHash: string; conn?: StreamConnection };
  const wsUpgrade = async (req: Request): Promise<Response | undefined> => {
    const url = new URL(req.url);
    const m = /^\/v1\/browser\/sessions\/([^/]+)\/stream$/.exec(url.pathname);
    if (req.method === "GET" && m && (req.headers.get("upgrade") ?? "").toLowerCase() === "websocket") {
      let sessionId: string;
      try {
        sessionId = decodeURIComponent(m[1]);
      } catch {
        sessionId = m[1];
      }
      try {
        const auth = authorizeStreamRequest(db, url, req.headers, sessionId, config, new Date());
        const upgraded = (serverRef as any)?.upgrade(req, { data: { sessionId, userId: auth.userId, deviceId: auth.deviceId, tokenHash: auth.tokenHash } });
        if (upgraded) return undefined;
        return errorResponse(400, "upgrade_failed", "WebSocket upgrade failed");
      } catch (err) {
        if (err instanceof HttpError) return errorResponse(err.status, err.code, err.message);
        return errorResponse(500, "internal_error", "Internal server error");
      }
    }
    return handle(req);
  };
  let serverRef: ReturnType<typeof Bun.serve> | null = null;
  const server = Bun.serve({
    port: opts.port ?? config.port,
    hostname: "0.0.0.0",
    fetch: wsUpgrade as any,
    websocket: {
      maxPayloadLength: 512 * 1024,
      perMessageDeflate: true,
      open(ws: any) {
        const data = ws.data as WsData;
        const state = {
          userId: data.userId,
          deviceId: data.deviceId,
          sessionId: data.sessionId,
          tokenHash: data.tokenHash,
          createdAt: Date.now(),
          lastActivityAt: Date.now(),
          messageTimes: [] as number[],
          closed: false,
        };
        const conn: StreamConnection = {
          state,
          send(text: string) {
            ws.send(text);
          },
          close(code?: number, reason?: string) {
            ws.close(code, reason);
          },
        };
        data.conn = conn;
        streamHub.register(conn);
        metrics.inc("browser_stream_connections_total", { outcome: "open" });
        conn.send(
          JSON.stringify({
            type: "ready",
            sessionId: data.sessionId,
            readOnly: true,
            maxFrameBytes: 256 * 1024,
            maxWidth: 1920,
            maxHeight: 1080,
            idleTimeoutMs: 30_000,
            message: "Read-only stream by default; takeover grant required for input.",
          }),
        );
        browserStreamBridge.connectionOpened(data.sessionId, data.userId);
      },
      message(ws: any, raw: any) {
        const data = ws.data as WsData;
        const conn = data.conn;
        if (!conn) return;
        handleStreamMessage(db, config, conn, raw, {
          hub: streamHub,
          metrics,
          now: new Date(),
          onInput: (input) =>
            browserStreamBridge.forwardInput({
              sessionId: input.sessionId,
              userId: input.userId,
              action: input.action,
            }),
        });
      },
      close(ws: any) {
        const data = ws.data as WsData;
        if (data?.conn) {
          data.conn.state.closed = true;
          streamHub.unregister(data.conn);
          browserStreamBridge.connectionClosed(data.sessionId);
          metrics.inc("browser_stream_connections_total", { outcome: "closed" });
        }
      },
    },
  });
  serverRef = server;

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
    hostClient: vaultHostClient as Partial<Pick<InternalClient, "runMonitor" | "browserSessionJob">>,
    hostControl,
    flushWakes: () => flushWakeNotifier(notifier),
    fetch: handle,
    stop: async () => {
      unregisterSessionClosed();
      await browserStreamBridge.dispose();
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
  restoreTestIntervalMs?: number;
  monitorIntervalMs?: number;
  watchIntervalMs?: number;
  obligationIntervalMs?: number;
}

function readKvJson(db: AppServer["db"], key: string): any {
  try {
    const row = db.query("SELECT value FROM kv_state WHERE key = ?").get(key) as { value: string } | null;
    if (!row?.value) return null;
    return JSON.parse(row.value);
  } catch {
    return null;
  }
}

export interface BackupMaintenanceResult {
  backup: BackupResult | null;
  restoreTest: { ok: boolean; backupPath: string; schemaVersion: number; testedAt: string } | null;
  restoreTestError?: string;
}

/**
 * One backup/restore-test cycle: creates a backup when the last success is older than
 * `backupDueMs`, then restores the newest encrypted backup when the last restore test
 * is older than `restoreTestDueMs`. Exported so tests can drive fake clocks directly.
 */
export function runBackupMaintenance(
  app: AppServer,
  opts: { now?: Date; backupDueMs?: number; restoreTestDueMs?: number } = {},
): BackupMaintenanceResult {
  const key = app.config.backupEncryptionKey;
  if (!key) return { backup: null, restoreTest: null };
  const now = opts.now ?? new Date();
  const backupDueMs = opts.backupDueMs ?? 24 * 60 * 60 * 1000;
  const restoreDueMs = opts.restoreTestDueMs ?? 24 * 60 * 60 * 1000;
  let backup: BackupResult | null = null;
  const lastSuccess = readKvJson(app.db, "backup.last_success");
  const lastSuccessAt = lastSuccess?.createdAt ? Date.parse(lastSuccess.createdAt) : Number.NaN;
  if (!Number.isFinite(lastSuccessAt) || now.getTime() - lastSuccessAt >= backupDueMs) {
    backup = createBackup(app.db, {
      dataDir: app.config.dataDir,
      key,
      now,
      offsiteDir: app.config.backupOffsiteDir,
      metrics: app.metrics,
      logger: app.logger,
    });
  }
  const lastRestore = readKvJson(app.db, "backup.last_restore_test");
  const lastRestoreAt = lastRestore?.checkedAt ? Date.parse(lastRestore.checkedAt) : Number.NaN;
  if (Number.isFinite(lastRestoreAt) && now.getTime() - lastRestoreAt < restoreDueMs) {
    return { backup, restoreTest: null };
  }
  const backupsDir = join(app.config.dataDir, "backups");
  let newest: string | null = null;
  if (existsSync(backupsDir)) {
    const names = readdirSync(backupsDir)
      .filter((name) => name.endsWith(".enc") && name.startsWith("backup-"))
      .sort();
    if (names.length > 0) newest = join(backupsDir, names[names.length - 1]);
  }
  if (!newest) return { backup, restoreTest: null };
  try {
    const result = restoreTest(newest, {
      key,
      dataDir: app.config.dataDir,
      tempRoot: join(app.config.dataDir, "restore-tests"),
      now,
      db: app.db,
      metrics: app.metrics,
      logger: app.logger,
    });
    try {
      rmSync(dirname(result.restoredDbPath), { recursive: true, force: true });
    } catch {
      // cleanup of restore temp dir is best-effort
    }
    return {
      backup,
      restoreTest: {
        ok: true,
        backupPath: result.backupPath,
        schemaVersion: result.schemaVersion,
        testedAt: result.testedAt,
      },
    };
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    app.logger.error("scheduled restore test failed", { backupPath: newest, error: message });
    return { backup, restoreTest: null, restoreTestError: message };
  }
}

export function startServerBackground(app: AppServer, opts: BackgroundOptions = {}): () => void {
  // Re-apply persisted pause flags to agent-host on startup (host state is in-memory).
  if (app.hostControl) {
    void (async () => {
      try {
        const rows = app.db
          .query("SELECT user_id, scope, target_id, reason FROM user_flags WHERE paused = 1")
          .all() as { user_id: string; scope: "global" | "agent" | "routine" | "job"; target_id: string; reason: string | null }[];
        for (const row of rows) {
          if (row.scope === "global") {
            await app.hostControl!.pause({ userId: row.user_id, scope: "global", reason: row.reason ?? undefined });
          } else if (row.target_id !== "*") {
            await app.hostControl!.pause({
              userId: row.user_id,
              scope: row.scope,
              id: row.target_id,
              reason: row.reason ?? undefined,
            });
          }
        }
      } catch (err) {
        app.logger.warn("host pause state sync failed", { error: err instanceof Error ? err.message : String(err) });
      }
    })();
  }
  const scheduler = new Scheduler({
    db: app.db,
    logger: app.logger,
    metrics: app.metrics,
    dispatch: (jobId) =>
      app.dispatcher.dispatchJob(jobId).then(
        () => undefined,
        (err) => {
          app.logger.error("scheduler dispatch failed", { jobId, error: err instanceof Error ? err.message : String(err) });
        },
      ),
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
    config: app.config,
    onAfterRun: async () => {
      if (!app.hostControl) return;
      try {
        const swept = await app.hostControl.sweepWorkspaces({ maxAgeDays: 90 });
        if (swept.count > 0) {
          app.metrics.inc("retention_purged_host_workspaces_total", {}, swept.count);
          app.logger.info("host workspace retention sweep removed old workspaces", { count: swept.count });
        }
      } catch (err) {
        app.logger.warn("host workspace retention sweep failed", { error: err instanceof Error ? err.message : String(err) });
      }
    },
  });

  const monitorLoop = startMonitorLoop(
    {
      db: app.db,
      config: app.config,
      logger: app.logger,
      metrics: app.metrics,
      notifier: app.notifier,
      hostClient: typeof (app.hostClient as any)?.runMonitor === "function" ? (app.hostClient as any) : undefined,
    },
    opts.monitorIntervalMs ?? 60_000,
  );
  const watchLoop = startWatchLoop(
    {
      db: app.db,
      config: app.config,
      logger: app.logger,
      metrics: app.metrics,
      notifier: app.notifier,
    },
    opts.watchIntervalMs ?? 60_000,
  );
  const obligationTimer = setInterval(() => {
    try {
      dispatchDueObligationReminders(app.db, {
        now: new Date(),
        metrics: app.metrics,
        notifier: app.notifier,
      });
    } catch (err) {
      app.logger.error("obligation reminder dispatch failed", { error: err instanceof Error ? err.message : String(err) });
    }
  }, opts.obligationIntervalMs ?? 60_000);
  (obligationTimer as any).unref?.();

  let backupTimer: ReturnType<typeof setInterval> | null = null;
  if (app.config.backupEncryptionKey) {
    backupTimer = setInterval(() => {
      try {
        runBackupMaintenance(app, {
          now: new Date(),
          restoreTestDueMs: opts.restoreTestIntervalMs ?? 24 * 60 * 60 * 1000,
        });
      } catch (err) {
        app.logger.error("scheduled backup failed", { error: err instanceof Error ? err.message : String(err) });
      }
    }, opts.backupIntervalMs ?? 60 * 60 * 1000);
    (backupTimer as any).unref?.();
  }

  return () => {
    clearInterval(schedulerTimer);
    clearInterval(dispatcherTimer);
    clearInterval(obligationTimer);
    if (backupTimer) clearInterval(backupTimer);
    retention.stop();
    monitorLoop.stop();
    watchLoop.stop();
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
