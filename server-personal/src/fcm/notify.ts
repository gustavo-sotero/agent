import type { ChangeNotifier } from "../shared/http";
import type { Logger } from "../shared/log";

/** Extracts only a safe machine code from an error; never its message (could contain secrets). */
export function errorCodeOnly(err: unknown): string {
  if (err && typeof err === "object") {
    const code = (err as { code?: unknown }).code;
    if (typeof code === "string" && /^[A-Za-z0-9_.:-]{1,64}$/.test(code)) return code;
    const name = (err as { name?: unknown }).name;
    if (typeof name === "string" && /^[A-Za-z0-9_.:-]{1,64}$/.test(name)) return name;
  }
  return "internal_error";
}

/**
 * Resolves long-poll waiters synchronously and triggers an optional FCM wake fire-and-forget.
 * Wake failures are swallowed and logged by code only so mutations never fail and secrets
 * never reach logs.
 */
export class FcmAwareNotifier implements ChangeNotifier {
  constructor(
    private readonly inner: ChangeNotifier,
    private readonly wake: (userId: string) => Promise<void>,
    private readonly logger?: Logger,
  ) {}

  notify(userId: string): void {
    this.inner.notify(userId);
    let pending: Promise<void>;
    try {
      pending = Promise.resolve(this.wake(userId));
    } catch (err) {
      this.logFailure(err);
      return;
    }
    void pending.catch((err) => this.logFailure(err));
  }

  wait(userId: string, entity: string | undefined, timeoutMs: number): Promise<void> {
    return this.inner.wait(userId, entity, timeoutMs);
  }

  private logFailure(err: unknown): void {
    this.logger?.warn("fcm.wake_failed", { code: errorCodeOnly(err) });
  }
}
