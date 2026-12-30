import { assertSafeHttpUrl, assertSafeHttpUrlSync, SsrfError, type SsrfOptions } from "../security/ssrf";
import { pinnedFetch } from "../net/pinnedFetch";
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

export async function deliverOutboundWebhook(
  input: OutboundDeliveryInput,
): Promise<OutboundDeliveryResult> {
  const attempt = input.attempt ?? 1;
  const maxAttempts = Math.max(1, input.maxAttempts ?? 4);
  let url: URL;
  try {
    // Production (no injected transport) always resolves and validates DNS; an injected
    // test transport without an explicit lookup still gets literal/private URL checks.
    if (input.fetchImpl && !input.ssrf?.lookup) {
      url = assertSafeHttpUrlSync(input.url, input.ssrf);
    } else {
      url = await assertSafeHttpUrl(input.url, input.ssrf);
    }
  } catch (err) {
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
  const rawBody = JSON.stringify(input.payload ?? {});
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
  const requestInit: RequestInit = {
    method: "POST",
    headers,
    body: rawBody,
    redirect: "manual",
    signal: controller.signal,
  };
  try {
    res = input.fetchImpl
      ? await input.fetchImpl(url.toString(), requestInit)
      : await pinnedFetch(url.toString(), requestInit, {
          resolver: input.ssrf?.lookup,
          allowLoopback: input.ssrf?.allowLoopback,
          allowPorts: input.ssrf?.allowPorts,
          timeoutMs: input.timeoutMs ?? 15_000,
          maxBytes: 1024 * 1024,
        });
  } catch (err) {
    clearTimeout(timer);
    if (err instanceof SsrfError) {
      return {
        ok: false,
        attempt,
        retryable: false,
        error: err.message,
        code: err.code,
        ssrfBlocked: true,
      };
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
}

export async function deliverWebhookWithRetry(
  input: OutboundDeliveryInput,
  deps: { sleep?: (ms: number) => Promise<void> } = {},
): Promise<DeliverWithRetryResult> {
  const maxAttempts = Math.max(1, input.maxAttempts ?? 4);
  const delays: number[] = [];
  let last: OutboundDeliveryResult = { ok: false, attempt: 0, retryable: false, error: "not_attempted" };
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    last = await deliverOutboundWebhook({ ...input, attempt, maxAttempts });
    if (last.ok || !last.retryable || !last.retry) break;
    const delay = last.nextDelayMs ?? computeBackoffMs(attempt, input.baseDelayMs, input.maxDelayMs);
    delays.push(delay);
    if (deps.sleep) await deps.sleep(delay);
  }
  return { ...last, attempts: last.attempt, delays };
}
