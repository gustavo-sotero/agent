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
import { createBackup } from "../observability/backup";
import { createStreamHub, authorizeStreamRequest, disconnectDeviceStreams, handleStreamMessage, type StreamConnection, type StreamHub } from "../browser/stream";
import { HostStreamBridge, hasStreamHostClient } from "../browser/streamBridge";
import {
  forwardInputToHostProxy,
  handleHostProxyMessage,
  registerProxyConnection,
} from "../browser/proxy";
import { verifyInternalRequest } from "../security/hmac";
import { sendSyncWake } from "../fcm/send";
import { FcmAwareNotifier } from "../fcm/notify";
import type { FcmTokenProvider } from "../fcm/auth";

export interface CapabilityDeps {
  fetchImpl?: typeof fetch;
  oauthFetchImpl?: typeof fetch;
  ocrEngine?: any;
  transcribeAdapter?: any;
  extractModel?: any;
  modelText?: any;
  guardianModel?: any;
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
  fcmTokenProvider?: FcmTokenProvider;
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
    Partial<Pick<InternalClient, "vaultFill" | "health" | "streamOpen" | "streamFrame" | "streamInput" | "streamClose">>;
  hostUrl?: string;
  deps?: CapabilityDeps;
  /** Optional test/tuning seam for the public browser stream idle watchdog. */
  streamIdleTimeoutMs?: number;
  streamIdleCheckIntervalMs?: number;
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
  /** Shared host client used by browser/sentinel internal jobs. */
  hostClient?: any;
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
  const capabilityDeps: CapabilityDeps = opts.deps ?? {};
  const notifier: ChangeNotifier =
    opts.notifier ??
    new FcmAwareNotifier(
      new WaiterRegistry(),
      (userId) =>
        sendSyncWake(db, config, userId, {
          metrics,
          fetchImpl: capabilityDeps.fetchImpl,
          tokenProvider: capabilityDeps.fcmTokenProvider,
        }),
      logger,
    );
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
      browserEngineFactory: capabilityDeps.browserEngineFactory,
      browserLookup: capabilityDeps.lookup,
      browserAllowLoopback: capabilityDeps.allowLoopback,
    });
  const streamHub: StreamHub = createStreamHub();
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
    opts.hostClient ??
    new InternalClient({
      baseUrl: hostUrl,
      secret: config.hostInternalSecret,
      fetchImpl: capabilityDeps.fetchImpl,
      allowPrivateNetwork: true,
    });
  const readinessHost = (opts.hostClient as any)?.health ? opts.hostClient : vaultHostClient;
  const streamHostClient = opts.hostClient ? (hasStreamHostClient(opts.hostClient) ? opts.hostClient : null) : vaultHostClient;
  const streamBridge = streamHostClient
    ? new HostStreamBridge({ db, config, client: streamHostClient, hub: streamHub, logger, metrics })
    : null;
  const streamIdleTimeoutMs = Math.max(1, Math.trunc(opts.streamIdleTimeoutMs ?? 30_000));
  const streamIdleCheckIntervalMs = Math.max(1, Math.trunc(opts.streamIdleCheckIntervalMs ?? 1_000));

  const collectReadiness = async (): Promise<{ hostReachable?: boolean; tools?: any; browserStream?: boolean; sandbox?: "available" | "unavailable" }> => {
    const healthFn = (readinessHost as any)?.health;
    if (typeof healthFn !== "function") return { hostReachable: false };
    let timer: ReturnType<typeof setTimeout> | undefined;
    try {
      const health = await Promise.race([
        healthFn.call(readinessHost),
        new Promise<never>((_, reject) => {
          timer = setTimeout(() => reject(new Error("host_health_timeout")), 500);
        }),
      ]);
      if (!health || health.status !== "ok") return { hostReachable: false };
      return {
        hostReachable: true,
        tools: health.tools,
        browserStream: health.browserStream === true,
        ...(health.sandbox ? { sandbox: health.sandbox === "available" ? ("available" as const) : ("unavailable" as const) } : {}),
      };
    } catch {
      return { hostReachable: false };
    } finally {
      if (timer) clearTimeout(timer);
    }
  };
  registerHealthRoutes(router, { readiness: collectReadiness });
  registerAuthRoutes(router, config, db);
  registerDeviceRoutes(router, {
    onDeviceRevoked: (userId, deviceId) => {
      disconnectDeviceStreams(streamHub, userId, deviceId);
    },
  });
  registerSyncRoutes(router);
  registerNotifyRoutes(router);
  registerRoutineRoutes(router);
  registerJobRoutes(router, () => dispatcher);
  registerObservabilityRoutes(router, collectReadiness);
  registerInternalRoutes(router, () => dispatcher);
  registerPolicyRoutes(router);
  registerApprovalRoutes(router, config);
  registerControlRoutes(router, () => dispatcher);
  registerActivityRoutes(router);
  registerWebhookRoutes(router, () => dispatcher);
  registerMailInboundRoutes(router);
  registerFileRoutes(router);
  registerPageRoutes(router);
  registerCommandRoutes(router);
  registerMonitorRoutes(router);
  registerMailRoutes(router, {
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
    relay: capabilityDeps.relay,
    relayOverrides: capabilityDeps.relayOverrides,
  });
  registerLibraryRoutes(router, {
    ocrEngine: capabilityDeps.ocrEngine,
    transcribeAdapter: capabilityDeps.transcribeAdapter,
    fetchImpl: capabilityDeps.fetchImpl,
    embeddingEngine: capabilityDeps.embeddingEngine,
    dispatcher: () => dispatcher,
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
  });
  registerGuardianRoutes(router, {
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
    fetchImpl: capabilityDeps.fetchImpl,
    model: capabilityDeps.guardianModel,
  });
  registerBrowserRoutes(router, {
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
    allowLoopback: capabilityDeps.allowLoopback,
    allowPorts: capabilityDeps.allowPorts,
    lookup: capabilityDeps.lookup,
    dispatcher: () => dispatcher,
    streamHub,
    streamBridge: streamBridge ?? undefined,
  });
  registerOAuthRoutes(router, { fetchImpl: capabilityDeps.oauthFetchImpl ?? capabilityDeps.fetchImpl });
  registerMcpRoutes(router, {
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
    fetchImpl: capabilityDeps.fetchImpl,
    hostClient: vaultHostClient,
  });
  registerWatchRoutes(router, {
    fetchImpl: capabilityDeps.fetchImpl,
    lookup: capabilityDeps.lookup,
    allowLoopback: capabilityDeps.allowLoopback,
    embed: capabilityDeps.embed,
    hostClient: vaultHostClient,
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
            // The sentinel fire already emitted its single wake via writeHandoffResult;
            // sending the email must not emit a second push wake for the same event.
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
    extractModel: capabilityDeps.extractModel,
    modelText: capabilityDeps.modelText,
    embeddingEngine: capabilityDeps.embeddingEngine,
    hostClient: vaultHostClient,
  });
  registerRoomRoutes(router, {
    dispatcher: () => dispatcher,
    gateDeps: capabilityDeps.gateDeps ?? { fetchImpl: capabilityDeps.fetchImpl },
    fetchImpl: capabilityDeps.fetchImpl,
    modelProvider: capabilityDeps.roomModelProvider,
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

  type ClientWsData = {
    kind: "client";
    sessionId: string;
    userId: string;
    deviceId: string;
    tokenHash: string;
    conn?: StreamConnection;
    idleWatchdog?: ReturnType<typeof setInterval>;
  };
  type HostProxyWsData = {
    kind: "host-proxy";
    sessionId: string;
    conn?: StreamConnection;
    cleanup?: () => void;
    idleWatchdog?: ReturnType<typeof setInterval>;
  };
  type WsData = ClientWsData | HostProxyWsData;
  const wsUpgrade = async (req: Request): Promise<Response | undefined> => {
    const url = new URL(req.url);
    const upgradeHeader = (req.headers.get("upgrade") ?? "").toLowerCase();
    const proxyMatch = /^\/internal\/browser\/proxy\/([^/]+)$/.exec(url.pathname);
    if (req.method === "GET" && proxyMatch && upgradeHeader === "websocket") {
      let sessionId: string;
      try {
        sessionId = decodeURIComponent(proxyMatch[1]);
      } catch {
        sessionId = proxyMatch[1];
      }
      const timestamp = req.headers.get("x-agent-timestamp") ?? url.searchParams.get("timestamp");
      const signature = req.headers.get("x-agent-signature") ?? url.searchParams.get("signature");
      const verification = verifyInternalRequest({
        secret: config.hostInternalSecret,
        method: req.method,
        path: url.pathname,
        timestamp,
        signature,
        nowMs: Date.now(),
      });
      if (!verification.ok) {
        logger.warn("internal browser proxy rejected", {
          reason: verification.reason ?? "invalid_signature",
          path: "/internal/browser/proxy/[redacted]",
        });
        metrics.inc("browser_proxy_rejected_total", { reason: verification.reason ?? "invalid_signature" });
        return errorResponse(401, "invalid_signature", "Internal request signature is missing or invalid");
      }
      const row = db.query("SELECT id, status FROM browser_sessions WHERE id = ?").get(sessionId) as
        | { id: string; status: string }
        | null;
      if (!row) return errorResponse(404, "browser_session_not_found", "Browser session not found");
      if (row.status !== "active") return errorResponse(410, "browser_session_inactive", `Browser session is ${row.status}`);
      try {
        const upgraded = (serverRef as any)?.upgrade(req, {
          data: { kind: "host-proxy", sessionId } satisfies HostProxyWsData,
        });
        if (upgraded) return undefined;
        return errorResponse(400, "upgrade_failed", "WebSocket upgrade failed");
      } catch {
        return errorResponse(500, "internal_error", "Internal server error");
      }
    }
    const m = /^\/v1\/browser\/sessions\/([^/]+)\/stream$/.exec(url.pathname);
    if (req.method === "GET" && m && upgradeHeader === "websocket") {
      let sessionId: string;
      try {
        sessionId = decodeURIComponent(m[1]);
      } catch {
        sessionId = m[1];
      }
      try {
        const auth = authorizeStreamRequest(db, url, req.headers, sessionId, config, new Date());
        const upgraded = (serverRef as any)?.upgrade(req, {
          data: { kind: "client", sessionId, userId: auth.userId, deviceId: auth.deviceId, tokenHash: auth.tokenHash } satisfies ClientWsData,
        });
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
        if (data.kind === "host-proxy") {
          const state = {
            userId: "internal-host",
            deviceId: "agent-host",
            sessionId: data.sessionId,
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
          data.cleanup = registerProxyConnection(streamHub, conn);
          metrics.inc("browser_proxy_connections_total", { outcome: "open" });
          conn.send(
            JSON.stringify({
              type: "ready",
              role: "host_proxy",
              sessionId: data.sessionId,
            }),
          );
          return;
        }
        const state = {
          userId: data.userId,
          deviceId: data.deviceId,
          sessionId: data.sessionId,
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
        const readyMessage = JSON.stringify({
          type: "ready",
          sessionId: data.sessionId,
          seq: 0,
          readOnly: true,
          maxFrameBytes: 256 * 1024,
          maxWidth: 1920,
          maxHeight: 1080,
          idleTimeoutMs: streamIdleTimeoutMs,
          message: "Read-only stream by default; takeover grant required for input.",
        });
        const idleWatchdog = setInterval(() => {
          if (state.closed) return;
          if (Date.now() - state.lastActivityAt > streamIdleTimeoutMs) {
            state.closed = true;
            try {
              conn.send(JSON.stringify({ type: "error", code: "idle_timeout", message: "Stream closed after inactivity." }));
            } catch {
              // client gone
            }
            streamHub.unregister(conn);
            metrics.inc("browser_stream_rejected_total", { reason: "idle_timeout" });
            const remaining = streamHub.connections.get(data.sessionId)?.size ?? 0;
            if (remaining === 0 && streamBridge) {
              void streamBridge.close(data.sessionId, { exportProfile: true }).catch(() => undefined);
            }
            try {
              conn.close(4408, "idle_timeout");
            } catch {
              // already closed
            }
          }
        }, streamIdleCheckIntervalMs);
        idleWatchdog.unref?.();
        data.idleWatchdog = idleWatchdog;
        if (streamBridge) {
          const sessionRow = db
            .query("SELECT id, user_id, site, status FROM browser_sessions WHERE id = ? AND user_id = ?")
            .get(data.sessionId, data.userId) as { id: string; user_id: string; site: string; status: string } | null;
          if (sessionRow && sessionRow.status === "active") {
            void streamBridge
              .open({ id: sessionRow.id, userId: sessionRow.user_id, site: sessionRow.site })
              .then(() => {
                conn.send(readyMessage);
                streamBridge.pump(data.sessionId);
              })
              .catch((err: any) => {
                const code = typeof err?.code === "string" && /^[a-z0-9_]{1,64}$/.test(err.code) ? err.code : "stream_open_failed";
                logger.warn("browser stream open failed", { code });
                try {
                  conn.send(JSON.stringify({ type: "error", code: "stream_unavailable", message: "Browser stream is unavailable." }));
                } catch {
                  // client gone
                }
                state.closed = true;
                try {
                  conn.close(1011, "stream_unavailable");
                } catch {
                  // client gone
                }
              });
          } else {
            conn.send(JSON.stringify({ type: "error", code: "stream_unavailable", message: "Browser stream is unavailable." }));
            state.closed = true;
            try {
              conn.close(1011, "stream_unavailable");
            } catch {
              // client gone
            }
          }
        } else {
          conn.send(readyMessage);
        }
      },
      message(ws: any, raw: any) {
        const data = ws.data as WsData;
        const conn = data.conn;
        if (!conn) return;
        if (data.kind === "host-proxy") {
          handleHostProxyMessage(conn, raw, { hub: streamHub, metrics, nowMs: Date.now() });
          return;
        }
        handleStreamMessage(db, config, conn, raw, {
          hub: streamHub,
          metrics,
          idleTimeoutMs: streamIdleTimeoutMs,
          now: new Date(),
          onInput: (input) =>
            streamBridge && streamBridge.isReady(input.sessionId)
              ? streamBridge.input(input.sessionId, input.action)
              : forwardInputToHostProxy(streamHub, input.sessionId, input),
        });
      },
      close(ws: any) {
        const data = ws.data as WsData;
        if (data?.conn) {
          data.conn.state.closed = true;
          if (data.idleWatchdog) {
            clearInterval(data.idleWatchdog);
            data.idleWatchdog = undefined;
          }
          if (data.kind === "host-proxy") {
            data.cleanup?.();
            delete data.cleanup;
            metrics.inc("browser_proxy_connections_total", { outcome: "closed" });
          } else {
            streamHub.unregister(data.conn);
            metrics.inc("browser_stream_connections_total", { outcome: "closed" });
            const remaining = streamHub.connections.get(data.sessionId)?.size ?? 0;
            if (remaining === 0 && streamBridge) {
              void streamBridge.close(data.sessionId, { exportProfile: true }).catch(() => undefined);
            }
          }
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
    hostClient: vaultHostClient,
    fetch: handle,
    stop: async () => {
      if (streamBridge) await streamBridge.closeAll().catch(() => undefined);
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
  watchIntervalMs?: number;
  obligationIntervalMs?: number;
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
    config: app.config,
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
  const watchLoop = startWatchLoop(
    {
      db: app.db,
      config: app.config,
      logger: app.logger,
      metrics: app.metrics,
      notifier: app.notifier,
      hostClient: app.hostClient,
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
