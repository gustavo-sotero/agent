import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import type { Dispatcher } from "../jobs/dispatcher";
import {
  KillSwitchError,
  PAUSE_SCOPES,
  cancelJobsForPause,
  listFlags,
  normalizeTarget,
  pauseFlag,
  resumeFlag,
  type PauseScope,
} from "../policy/killswitch";

function parseScopeBody(body: any): { scope: PauseScope; id?: string; reason?: string } {
  const scope = body?.scope;
  if (typeof scope !== "string" || !PAUSE_SCOPES.includes(scope as PauseScope)) {
    throw new HttpError(422, "validation_error", "scope must be global, agent, routine or job");
  }
  const id = body?.id ?? body?.target ?? body?.targetId;
  const reason = typeof body?.reason === "string" ? body.reason : undefined;
  if (scope !== "global") normalizeTarget(scope as PauseScope, id);
  return { scope: scope as PauseScope, id: typeof id === "string" ? id : undefined, reason };
}

export interface ControlRouteDeps {
  hostControl?: {
    pause(input: { userId?: string; scope: PauseScope; id?: string; reason?: string }): Promise<unknown>;
    resume(input: { userId?: string; scope: PauseScope; id?: string }): Promise<unknown>;
  };
  logger?: { warn(msg: string, meta?: Record<string, unknown>): void };
}

export function registerControlRoutes(
  router: Router,
  getDispatcher?: () => Dispatcher | undefined,
  deps: ControlRouteDeps = {},
): void {
  router.post("/v1/control/pause", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 16 * 1024);
    let parsed: { scope: PauseScope; id?: string; reason?: string };
    try {
      parsed = parseScopeBody(body);
    } catch (err) {
      if (err instanceof KillSwitchError) throw new HttpError(err.status, err.code, err.message);
      throw err;
    }
    const now = new Date();
    const flag = pauseFlag(ctx.db, {
      userId: auth.userId,
      scope: parsed.scope,
      id: parsed.id,
      reason: parsed.reason,
      now,
      metrics: ctx.metrics,
    });
    let hostSynced = false;
    if (deps.hostControl) {
      try {
        await deps.hostControl.pause({
          userId: auth.userId,
          scope: parsed.scope,
          id: parsed.scope === "global" ? undefined : flag.targetId,
          reason: parsed.reason,
        });
        hostSynced = true;
      } catch (err) {
        // Host may be down or still starting; the flag and queued-job cancellation below
        // still take effect and a future host call re-checks via /internal/cancel.
        deps.logger?.warn("host pause sync failed", {
          scope: parsed.scope,
          error: err instanceof Error ? err.message : String(err),
        });
      }
    }
    const result = await cancelJobsForPause(ctx.db, auth.userId, parsed.scope, parsed.id, {
      now,
      dispatcher: getDispatcher?.(),
    });
    ctx.metrics.inc("killswitch_active_flags", {}, 0);
    return jsonResponse({ ok: true, flag, cancelledJobs: result.cancelled, hostSynced }, 200);
  });

  router.post("/v1/control/resume", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 16 * 1024);
    let parsed: { scope: PauseScope; id?: string; reason?: string };
    try {
      parsed = parseScopeBody(body);
    } catch (err) {
      if (err instanceof KillSwitchError) throw new HttpError(err.status, err.code, err.message);
      throw err;
    }
    const flag = resumeFlag(ctx.db, {
      userId: auth.userId,
      scope: parsed.scope,
      id: parsed.id,
      now: new Date(),
      metrics: ctx.metrics,
    });
    let hostSynced = false;
    if (deps.hostControl) {
      try {
        await deps.hostControl.resume({
          userId: auth.userId,
          scope: parsed.scope,
          id: parsed.scope === "global" ? undefined : flag?.targetId ?? parsed.id,
        });
        hostSynced = true;
      } catch (err) {
        deps.logger?.warn("host resume sync failed", {
          scope: parsed.scope,
          error: err instanceof Error ? err.message : String(err),
        });
      }
    }
    return jsonResponse({ ok: true, flag, hostSynced });
  });

  router.get("/v1/control/flags", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ flags: listFlags(ctx.db, auth.userId) });
  });
}
