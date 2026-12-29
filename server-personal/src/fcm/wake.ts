import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { ChangeNotifier } from "../shared/http";
import type { Metrics } from "../observability/metrics";
import { isFcmConfigured, sendSyncWake, type FcmSendDeps, type FcmWakeResult } from "./send";

export interface WakeNotifier extends ChangeNotifier {
  /** Best-effort data-only FCM wake for a user (unconfigured is a no-op). */
  wake(userId: string): Promise<void>;
  /** Resolves once all wakes scheduled by `notify`/`wake` have settled. */
  flush(): Promise<void>;
}

/**
 * Wraps a ChangeNotifier so every server-authored change notification also sends a
 * best-effort data-only FCM sync hint (never payload/secrets, never throws).
 */
export function createWakeNotifier(opts: {
  base: ChangeNotifier;
  db: Database;
  config: Config;
  metrics?: Metrics;
  sendDeps?: Omit<FcmSendDeps, "metrics">;
}): WakeNotifier {
  const pending = new Set<Promise<void>>();
  const wake = (userId: string): Promise<void> => {
    if (!isFcmConfigured(opts.config)) return Promise.resolve();
    // Invoke immediately (not in a deferred .then) so sendSyncWake starts the request
    // synchronously before yielding; still tracked for flush()/error swallowing.
    let promise: Promise<void>;
    promise = (async () => {
      try {
        await sendSyncWake(opts.db, opts.config, userId, { ...(opts.sendDeps ?? {}), metrics: opts.metrics });
      } catch {
        // optional FCM wake must never fail the triggering request/change
      }
    })().finally(() => {
      pending.delete(promise);
    });
    pending.add(promise);
    return promise;
  };
  return {
    notify(userId: string): void {
      opts.base.notify(userId);
      void wake(userId);
    },
    wait(userId: string, entity: string | undefined, timeoutMs: number): Promise<void> {
      return opts.base.wait(userId, entity, timeoutMs);
    },
    wake,
    async flush(): Promise<void> {
      while (pending.size > 0) {
        await Promise.all([...pending]);
      }
    },
  };
}

export function hasWakeFlush(notifier: ChangeNotifier | undefined): notifier is WakeNotifier {
  return Boolean(notifier && typeof (notifier as any).flush === "function");
}

export async function flushWakeNotifier(notifier: ChangeNotifier | undefined): Promise<void> {
  if (hasWakeFlush(notifier)) {
    try {
      await notifier.flush();
    } catch {
      // ignore wake flush errors
    }
  }
}

/** Direct best-effort wake for callers without a notifier (e.g. MCP/app-data commands). */
export async function wakeSyncBestEffort(
  db: Database,
  config: Config,
  userId: string,
  deps: FcmSendDeps = {},
): Promise<FcmWakeResult | null> {
  try {
    return await sendSyncWake(db, config, userId, deps);
  } catch {
    return null;
  }
}
