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

export function registerControlRoutes(
  router: Router,
  getDispatcher?: () => Dispatcher | undefined,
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
    const result = await cancelJobsForPause(ctx.db, auth.userId, parsed.scope, parsed.id, {
      now,
      dispatcher: getDispatcher?.(),
    });
    ctx.metrics.inc("killswitch_active_flags", {}, 0);
    return jsonResponse({ ok: true, flag, cancelledJobs: result.cancelled }, 200);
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
    return jsonResponse({ ok: true, flag });
  });

  router.get("/v1/control/flags", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ flags: listFlags(ctx.db, auth.userId) });
  });
}
