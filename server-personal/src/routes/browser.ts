import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import type { Dispatcher } from "../jobs/dispatcher";
import { enqueueJob } from "../jobs/queue";
import { gateIfPolicyExists } from "../policy/gate";
import { cancelJobsForPause, resumeFlag } from "../policy/killswitch";
import { sha256Hex } from "../shared/ids";
import { Audit } from "../observability/audit";
import {
  createBrowserSession,
  getBrowserSession,
  listBrowserSessions,
  revokeBrowserSession,
  updateBrowserSessionProfile,
} from "../browser/sessions";
import { getBrowserProfile } from "../browser/profiles";
import { closeBrowserStreams, authorizeStreamRequest, defaultStreamHub, type StreamHub } from "../browser/stream";
import { releaseBrowserTakeover, startBrowserTakeover } from "../browser/takeover";
import { validateSessionActions, validateSessionJobInput } from "../browser/worker";

export interface BrowserRouteDeps {
  gateDeps?: any;
  allowLoopback?: boolean;
  allowPorts?: number[];
  lookup?: any;
  dispatcher?: () => Dispatcher | undefined;
  streamHub?: StreamHub;
  hostControl?: {
    pause(input: { userId?: string; scope: "global" | "agent" | "routine" | "job"; id?: string; reason?: string }): Promise<unknown>;
    resume(input: { userId?: string; scope: "global" | "agent" | "routine" | "job"; id?: string; reason?: string }): Promise<unknown>;
  };
  logger?: { warn(msg: string, meta?: Record<string, unknown>): void };
}

export function registerBrowserRoutes(router: Router, deps: BrowserRouteDeps = {}): void {
  router.get("/v1/browser/sessions", (ctx) => {
    const auth = authenticate(ctx);
    const sessions = listBrowserSessions(ctx.db, ctx.config, auth.userId, new Date(), ctx.metrics);
    return jsonResponse({
      sessions,
      maxSessions: ctx.config.browserMaxSessions,
    });
  });

  router.post("/v1/browser/sessions", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 32 * 1024);
    const result = createBrowserSession(ctx.db, ctx.config, auth.userId, body ?? {}, {
      now: new Date(),
      metrics: ctx.metrics,
      allowLoopback: deps.allowLoopback,
      allowPorts: deps.allowPorts,
      lookup: deps.lookup,
    });
    return jsonResponse(result, 201);
  });

  router.get("/v1/browser/sessions/:id", (ctx) => {
    const auth = authenticate(ctx);
    const session = getBrowserSession(ctx.db, ctx.config, auth.userId, ctx.params.id, { now: new Date(), metrics: ctx.metrics });
    if (!session) throw new HttpError(404, "browser_session_not_found", "Browser session not found");
    return jsonResponse({ session });
  });

  router.delete("/v1/browser/sessions/:id", async (ctx) => {
    const auth = authenticate(ctx);
    const now = new Date();
    // Cancel queued/running session jobs (through the dispatcher so host-side browsers abort)
    // before revoking the session and its grants/profile.
    await cancelJobsForPause(ctx.db, auth.userId, "agent", ctx.params.id, {
      now,
      dispatcher: deps.dispatcher?.(),
    });
    const res = revokeBrowserSession(ctx.db, ctx.config, auth.userId, ctx.params.id, { now, metrics: ctx.metrics });
    if (!res) throw new HttpError(404, "browser_session_not_found", "Browser session not found");
    closeBrowserStreams(ctx.params.id, deps.streamHub ?? defaultStreamHub);
    resumeFlag(ctx.db, { userId: auth.userId, scope: "agent", id: ctx.params.id, now, metrics: ctx.metrics });
    if (deps.hostControl) {
      try {
        await deps.hostControl.resume({ userId: auth.userId, scope: "agent", id: ctx.params.id });
      } catch (err) {
        deps.logger?.warn("host resume sync failed", { error: err instanceof Error ? err.message : String(err) });
      }
    }
    return jsonResponse(res);
  });

  router.post("/v1/browser/sessions/:id/profile", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 512 * 1024);
    const cookies = Array.isArray(body?.cookies) ? body.cookies.slice(0, 500) : [];
    const storage = body?.storage && typeof body.storage === "object" && !Array.isArray(body.storage) ? body.storage : {};
    const session = updateBrowserSessionProfile(ctx.db, ctx.config, auth.userId, ctx.params.id, { cookies, storage }, new Date());
    return jsonResponse({ ok: true, stored: true, session: { id: session.id, updatedAt: session.updatedAt } });
  });

  // Non-upgrade GET on the stream path: authenticated check then ask for WebSocket upgrade.
  router.get("/v1/browser/sessions/:id/stream", (ctx) => {
    authorizeStreamRequest(ctx.db, ctx.url, ctx.req.headers, ctx.params.id, ctx.config, new Date());
    ctx.metrics.inc("browser_stream_upgrade_required_total");
    throw new HttpError(426, "websocket_upgrade_required", "Connect with a WebSocket upgrade to stream browser frames");
  });

  router.post("/v1/browser/sessions/:id/takeover", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 32 * 1024).catch(() => ({}));
    const result = await startBrowserTakeover(
      ctx.db,
      ctx.config,
      auth.userId,
      auth.deviceId,
      ctx.params.id,
      {
        grantId: body?.grantId ?? body?.approvalId,
        approvedActionHash: body?.approvedActionHash ?? body?.actionHash,
        ttlSeconds: body?.ttlSeconds,
      },
      { now: new Date(), metrics: ctx.metrics, gateDeps: deps.gateDeps, dispatcher: deps.dispatcher?.() },
    );
    if (result.ok && deps.hostControl) {
      try {
        await deps.hostControl.pause({
          userId: auth.userId,
          scope: "agent",
          id: ctx.params.id,
          reason: "browser_takeover",
        });
      } catch (err) {
        deps.logger?.warn("host pause sync failed", { error: err instanceof Error ? err.message : String(err) });
      }
    }
    if (!result.ok) {
      return jsonResponse(
        {
          ok: false,
          approvalRequired: Boolean(result.approvalRequired),
          approvalId: result.approvalId,
          url: result.url,
          actionHash: result.actionHash,
          reason: result.reason,
          status: result.status,
        },
        result.approvalRequired ? 202 : 403,
      );
    }
    return jsonResponse({
      ok: true,
      grant: result.grant,
      paused: result.paused,
      cancelledJobs: result.cancelledJobs ?? [],
      readOnly: false,
    });
  });

  router.post("/v1/browser/sessions/:id/release", async (ctx) => {
    const auth = authenticate(ctx);
    await readJson<any>(ctx.req, 8 * 1024).catch(() => ({}));
    const res = releaseBrowserTakeover(ctx.db, auth.userId, ctx.params.id, { now: new Date(), metrics: ctx.metrics });
    if (deps.hostControl) {
      try {
        await deps.hostControl.resume({ userId: auth.userId, scope: "agent", id: ctx.params.id });
      } catch (err) {
        deps.logger?.warn("host resume sync failed", { error: err instanceof Error ? err.message : String(err) });
      }
    }
    return jsonResponse(res);
  });

  router.post("/v1/browser/jobs", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 512 * 1024);
    const { sessionId, actions } = validateSessionJobInput(body);
    const session = getBrowserSession(ctx.db, ctx.config, auth.userId, sessionId, { now: new Date(), metrics: ctx.metrics });
    if (!session) throw new HttpError(404, "browser_session_not_found", "Browser session not found");
    if (session.status !== "active") throw new HttpError(410, "browser_session_inactive", `Browser session is ${session.status}`);
    validateSessionActions(actions, session.origin, ctx.config, {
      allowLoopback: deps.allowLoopback,
      allowPorts: deps.allowPorts,
      lookup: deps.lookup,
    });
    const gate = await gateIfPolicyExists(ctx.db, ctx.config, {
      userId: auth.userId,
      tool: "browser",
      action: "session_job",
      actionData: { sessionId, actions, site: session.site },
      scope: "tool",
      target: sessionId,
      context: {
        externalOutput: false,
        grantId: typeof body?.grantId === "string" && body.grantId ? body.grantId : undefined,
      },
      metrics: ctx.metrics,
    }, deps.gateDeps ?? {});
    if (gate.decision !== "allow") {
      if (gate.decision === "deny") throw new HttpError(403, "policy_denied", `Browser job blocked by policy: ${gate.reason}`);
      return jsonResponse({ approvalRequired: true, approvalId: gate.approvalId, url: gate.url, gate: { decision: gate.decision, reason: gate.reason } }, 202);
    }
    const grantId = typeof body?.grantId === "string" && body.grantId ? body.grantId : undefined;
    const idempotencyKey =
      typeof body?.idempotencyKey === "string" && body.idempotencyKey.trim()
        ? body.idempotencyKey.trim()
        : typeof body?.clientMessageId === "string" && body.clientMessageId.trim()
          ? body.clientMessageId.trim()
          : `browser_job_${sessionId}_${sha256Hex(JSON.stringify(actions)).slice(0, 16)}`;
    const enqueued = enqueueJob(ctx.db, {
      userId: auth.userId,
      kind: "browser",
      idempotencyKey,
      payload: { actions, sessionId, site: session.site, ...(grantId ? { _grantId: grantId } : {}) },
      now: new Date(),
      metrics: ctx.metrics,
    });
    if (!enqueued.existing) {
      Audit.record(
        ctx.db,
        { userId: auth.userId, event: "browser.job_requested", target: sessionId, ip: ctx.ip, meta: { jobId: enqueued.job.id, actions: actions.length } },
        new Date(),
      );
      const dispatcher = deps.dispatcher?.();
      if (dispatcher && body?.dispatch !== false) {
        void dispatcher.dispatchJob(enqueued.job.id).catch(() => undefined);
      }
    }
    return jsonResponse({ job: enqueued.job, existing: enqueued.existing }, enqueued.existing ? 200 : 202);
  });

  // Internal-only profile status check without returning profile contents.
  router.get("/v1/browser/sessions/:id/profile/status", (ctx) => {
    const auth = authenticate(ctx);
    const session = getBrowserSession(ctx.db, ctx.config, auth.userId, ctx.params.id, { now: new Date() });
    if (!session) throw new HttpError(404, "browser_session_not_found", "Browser session not found");
    const profile = getBrowserProfile(ctx.db, ctx.config, auth.userId, ctx.params.id);
    return jsonResponse({
      hasProfile: Boolean(profile),
      cookieCount: profile?.cookies?.length ?? 0,
      storageKeys: profile ? Object.keys(profile.storage ?? {}).length : 0,
    });
  });
}
