import { assertSafeHttpUrl, SsrfError, ssrfFetch, type SsrfOptions } from "../security/ssrf";
import { signWebhook } from "./verify";
import { randomToken } from "../shared/ids";

export const WEBHOOK_RETRY_BASE_MS = 1000;
export const WEBHOOK_RETRY_MAX_MS = 5 * 60 * 1000;

export function computeBackoffMs(attempt: number, baseMs: number = WEBHOOK_RETRY_BASE_MS, maxMs: number = WEBHOOK_RETRY_MAX_MS): number {
  const n = Math.max(1, Math.trunc(attempt));
  return Math.min(maxMs, baseMs * Math.pow(2, n - 1));
}

export function retrySchedule(maxAttempts = 4, baseMs = WEBHOOK_RETRY_BASE_MS, maxMs = WEBHOOK_RETRY_MAX_MS): number[] {
  const delays: number[] = [];
  for (let attempt = 1; attempt < maxAttempts; attempt++) delays.push(computeBackoffMs(attempt, baseMs, maxMs));
  return delays;
}

export interface OutboundDeliveryInput {
  url: string;
  payload: unknown;
  /** Optional exact raw JSON body to sign/send (forwarded unchanged from accepted deliveries). */
  rawBody?: string;
  secret?: string;
  deliveryId?: string;
  attempt?: number;
  maxAttempts?: number;
  baseDelayMs?: number;
  maxDelayMs?: number;
  timeoutMs?: number;
  ssrf?: SsrfOptions;
  fetchImpl?: typeof fetch;
  nowMs?: number;
}

export interface OutboundDeliveryResult {
  ok: boolean;
  status?: number;
  attempt: number;
  retryable: boolean;
  retry?: boolean;
  nextDelayMs?: number;
  error?: string;
  code?: string;
  ssrfBlocked?: boolean;
}

function ssrfBlockedResult(err: unknown, attempt: number): OutboundDeliveryResult {
  const code = err instanceof SsrfError ? err.code : "invalid_url";
  return {
    ok: false,
    attempt,
    retryable: false,
    error: err instanceof Error ? err.message : String(err),
    code,
    ssrfBlocked: true,
  };
}

export async function deliverOutboundWebhook(
  input: OutboundDeliveryInput,
): Promise<OutboundDeliveryResult> {
  const attempt = input.attempt ?? 1;
  const maxAttempts = Math.max(1, input.maxAttempts ?? 4);
  let url: URL | null = null;
  if (input.fetchImpl) {
    // Injected fetch hooks (tests) keep the explicit validation; the production path uses
    // ssrfFetch below, which validates and pins the validated address in one resolution.
    try {
      url = await assertSafeHttpUrl(input.url, input.ssrf);
    } catch (err) {
      return ssrfBlockedResult(err, attempt);
    }
  }
  const rawBody = input.rawBody !== undefined ? String(input.rawBody) : JSON.stringify(input.payload ?? {});
  const deliveryId = input.deliveryId ?? `whd_${randomToken(12)}`;
  const timestamp = String(Math.floor((input.nowMs ?? Date.now()) / 1000));
  const headers: Record<string, string> = {
    "content-type": "application/json",
    "webhook-id": deliveryId,
    "webhook-timestamp": timestamp,
  };
  if (input.secret) headers["webhook-signature"] = signWebhook(input.secret, timestamp, deliveryId, rawBody);
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), Math.max(1, input.timeoutMs ?? 15_000));
  let res: Response;
  try {
    const init: RequestInit = {
      method: "POST",
      headers,
      body: rawBody,
      redirect: "manual",
      signal: controller.signal,
    };
    res = input.fetchImpl
      ? await input.fetchImpl(url!.toString(), init)
      : await ssrfFetch(input.url, init, input.ssrf ?? {});
  } catch (err) {
    clearTimeout(timer);
    if (!input.fetchImpl && err instanceof SsrfError) {
      return ssrfBlockedResult(err, attempt);
    }
    const aborted = (err as any)?.name === "AbortError" || controller.signal.aborted;
    const retryable = true;
    return {
      ok: false,
      attempt,
      retryable,
      retry: attempt < maxAttempts,
      nextDelayMs: attempt < maxAttempts ? computeBackoffMs(attempt, input.baseDelayMs, input.maxDelayMs) : undefined,
      error: aborted ? "timeout" : err instanceof Error ? err.message : String(err),
      code: aborted ? "timeout" : "network_error",
    };
  }
  clearTimeout(timer);
  if (res.body) {
    try {
      await res.body.cancel();
    } catch {
      // ignore
    }
  }
  if (res.status >= 200 && res.status < 300) {
    return { ok: true, status: res.status, attempt, retryable: false };
  }
  if (res.status >= 500 || res.status === 429) {
    const retry = attempt < maxAttempts;
    return {
      ok: false,
      status: res.status,
      attempt,
      retryable: true,
      retry,
      nextDelayMs: retry ? computeBackoffMs(attempt, input.baseDelayMs, input.maxDelayMs) : undefined,
      error: `destination_${res.status}`,
      code: res.status === 429 ? "rate_limited" : "destination_error",
    };
  }
  return {
    ok: false,
    status: res.status,
    attempt,
    retryable: false,
    error: `destination_${res.status}`,
    code: res.status === 404 ? "not_found" : res.status === 401 || res.status === 403 ? "unauthorized" : "destination_rejected",
  };
}

export interface DeliverWithRetryResult extends OutboundDeliveryResult {
  attempts: number;
  delays: number[];
  /** True when beforeAttempt stopped delivery (disabled/deleted webhook, cancelled job, ...). */
  stopped?: boolean;
}

export interface AttemptGateResult {
  stop?: boolean;
  code?: string;
  error?: string;
  /** Dynamic per-attempt overrides (e.g. current destination URL / rotated secret). */
  url?: string;
  secret?: string;
}

export interface DeliverRetryDeps {
  sleep?: (ms: number) => Promise<void>;
  /** Called before every attempt; may stop delivery or supply current URL/secret. */
  beforeAttempt?: (attempt: number) => Promise<AttemptGateResult | void> | AttemptGateResult | void;
}

export async function deliverWebhookWithRetry(
  input: OutboundDeliveryInput,
  deps: DeliverRetryDeps = {},
): Promise<DeliverWithRetryResult> {
  const maxAttempts = Math.max(1, input.maxAttempts ?? 4);
  const delays: number[] = [];
  let last: OutboundDeliveryResult = { ok: false, attempt: 0, retryable: false, error: "not_attempted" };
  let attemptsMade = 0;
  let current: OutboundDeliveryInput = input;
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    if (deps.beforeAttempt) {
      let gate: AttemptGateResult | void;
      try {
        gate = await deps.beforeAttempt(attempt);
      } catch (err) {
        return {
          ok: false,
          attempt: attemptsMade,
          retryable: false,
          stopped: true,
          error: err instanceof Error ? err.message : String(err),
          code: "attempt_gate_error",
          attempts: attemptsMade,
          delays,
        };
      }
      if (gate?.stop) {
        return {
          ok: false,
          attempt: attemptsMade,
          retryable: false,
          stopped: true,
          error: gate.error ?? gate.code ?? "stopped",
          code: gate.code ?? "stopped",
          attempts: attemptsMade,
          delays,
        };
      }
      if (gate?.url !== undefined || gate?.secret !== undefined) {
        current = {
          ...current,
          url: gate.url !== undefined ? gate.url : current.url,
          secret: gate.secret !== undefined ? gate.secret : current.secret,
        };
      }
    }
    attemptsMade += 1;
    last = await deliverOutboundWebhook({ ...current, attempt, maxAttempts });
    if (last.ok || !last.retryable || !last.retry) break;
    const delay = last.nextDelayMs ?? computeBackoffMs(attempt, current.baseDelayMs, current.maxDelayMs);
    delays.push(delay);
    if (deps.sleep) await deps.sleep(delay);
  }
  return { ...last, attempts: attemptsMade, delays };
}
