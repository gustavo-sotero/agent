import { HttpError, type RequestContext } from "../shared/http";
import { pullOnce, type PullParams, type PullResult } from "./pull";
import { expireCommands } from "../commands/commands";

function assertDeviceActive(ctx: RequestContext): void {
  const auth = ctx.auth;
  if (!auth) throw new HttpError(401, "unauthorized", "Authentication required");
  const row = ctx.db
    .query("SELECT revoked_at FROM devices WHERE id = ? AND user_id = ?")
    .get(auth.deviceId, auth.userId) as { revoked_at: string | null } | null;
  if (!row || row.revoked_at !== null) {
    throw new HttpError(401, "unauthorized", "Invalid or revoked token");
  }
}

function expirePending(db: RequestContext["db"], userId: string, ctx: RequestContext): void {
  try {
    expireCommands(db, userId, new Date(), { metrics: ctx.metrics, notifier: ctx.notifier });
  } catch {
    // expiry scan must never break pull
  }
}

/**
 * Fetches changes after `since`. When `wait > 0` and nothing is pending, waits for a
 * new change (woken by the in-process notifier on push/revocation/expiry) or until a
 * pending command expires, re-checking device revocation on every wake and completion.
 */
export async function longPollPull(ctx: RequestContext, params: PullParams): Promise<PullResult> {
  assertDeviceActive(ctx);
  const userId = ctx.auth!.userId;
  expirePending(ctx.db, userId, ctx);
  assertDeviceActive(ctx);
  const first = pullOnce(ctx.db, userId, params);
  if (first.changes.length > 0 || params.wait <= 0) return first;

  const deadline = Date.now() + params.wait * 1000;
  while (true) {
    const remaining = deadline - Date.now();
    if (remaining <= 0) break;
    if (ctx.req.signal?.aborted) break;
    let waitMs = remaining;
    let nextExpiry: number | null = null;
    try {
      const row = ctx.db
        .query("SELECT MIN(expires_at) AS next FROM commands WHERE user_id = ? AND state = 'pending'")
        .get(userId) as { next: string | null } | null;
      if (row?.next) {
        const parsed = Date.parse(row.next);
        if (Number.isFinite(parsed)) nextExpiry = parsed;
      }
    } catch {
      nextExpiry = null;
    }
    if (nextExpiry !== null) {
      const untilExpiry = nextExpiry - Date.now();
      if (untilExpiry <= 0) {
        expirePending(ctx.db, userId, ctx);
        assertDeviceActive(ctx);
        const expiredPull = pullOnce(ctx.db, userId, params);
        if (expiredPull.changes.length > 0) return expiredPull;
        continue;
      }
      waitMs = Math.min(waitMs, Math.max(1, untilExpiry));
    }
    // Wait until a change/revoke notification, command expiry, or the deadline.
    if (ctx.notifier) await ctx.notifier.wait(userId, params.entity, waitMs);
    else await Bun.sleep(waitMs);
    if (ctx.req.signal?.aborted) break;
    assertDeviceActive(ctx);
    expirePending(ctx.db, userId, ctx);
    assertDeviceActive(ctx);
    const next = pullOnce(ctx.db, userId, params);
    if (next.changes.length > 0) return next;
  }
  assertDeviceActive(ctx);
  expirePending(ctx.db, userId, ctx);
  return pullOnce(ctx.db, userId, params);
}
