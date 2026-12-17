import type { RequestContext } from "../shared/http";
import { pullOnce, type PullParams, type PullResult } from "./pull";

/**
 * Fetches changes after `since`. When `wait > 0` and nothing is pending, waits for a
 * new change (woken by the in-process notifier on push, with a short Bun.sleep-style
 * bounded wait fallback) until `wait` seconds elapse (max 25s, enforced by parser).
 */
export async function longPollPull(ctx: RequestContext, params: PullParams): Promise<PullResult> {
  const userId = ctx.auth!.userId;
  const first = pullOnce(ctx.db, userId, params);
  if (first.changes.length > 0 || params.wait <= 0) return first;

  const deadline = Date.now() + params.wait * 1000;
  while (true) {
    const remaining = deadline - Date.now();
    if (remaining <= 0) break;
    if (ctx.req.signal?.aborted) break;
    // Wait until a change notification or the deadline, never a 50ms busy poll.
    if (ctx.notifier) await ctx.notifier.wait(userId, params.entity, remaining);
    else await Bun.sleep(remaining);
    if (ctx.req.signal?.aborted) break;
    const next = pullOnce(ctx.db, userId, params);
    if (next.changes.length > 0) return next;
  }
  return pullOnce(ctx.db, userId, params);
}
