import { assertSafeHttpUrl, SsrfError } from "../../security/ssrf";
import { pinnedFetch } from "../../net/pinnedFetch";
import type { JobLimits } from "../limits";
import type { WorkerResult } from "../runner";
import { sandboxSkipDns } from "../sandboxRuntime";

export interface HttpPayload {
  url?: string;
  method?: string;
  headers?: Record<string, string>;
  body?: unknown;
  timeoutMs?: number;
  maxBytes?: number;
}

export interface HttpWorkerContext {
  jobId: string;
  payload: HttpPayload;
  limits: JobLimits;
  timeoutMs: number;
  signal: AbortSignal;
  allowLoopback?: boolean;
  nowMs: () => number;
  fetchImpl?: typeof fetch;
  lookup?: (hostname: string) => Promise<{ address: string; family?: number }[]>;
}

const ALLOWED_METHODS = new Set(["GET", "POST", "PUT", "PATCH", "DELETE", "HEAD"]);
const MAX_REDIRECTS = 5;

function cleanHeaders(input: unknown): Record<string, string> {
  const out: Record<string, string> = {};
  if (!input || typeof input !== "object" || Array.isArray(input)) return out;
  for (const [key, value] of Object.entries(input as Record<string, unknown>)) {
    if (typeof value !== "string") continue;
    if (!/^[A-Za-z0-9-]{1,64}$/.test(key)) continue;
    if (/^(host|content-length|connection|transfer-encoding)$/i.test(key)) continue;
    if (key.length > 64 || value.length > 4096) continue;
    out[key] = value;
    if (Object.keys(out).length >= 32) break;
  }
  return out;
}

function formatError(err: unknown): string {
  if (err instanceof SsrfError) return `${err.code}: ${err.message}`;
  if (err && typeof err === "object" && (err as any).name === "AbortError") return "aborted";
  const message = err instanceof Error ? err.message : String(err);
  return message.length > 500 ? message.slice(0, 500) : message;
}

export async function runHttpWorker(ctx: HttpWorkerContext): Promise<WorkerResult> {
  const payload = ctx.payload ?? {};
  if (typeof payload.url !== "string" || payload.url.trim() === "") {
    return { state: "failed", error: "url_required: payload.url must be a string" };
  }
  const method = (payload.method ?? "GET").toString().toUpperCase();
  if (!ALLOWED_METHODS.has(method)) return { state: "failed", error: `method_not_allowed: ${method}` };
  const headers = cleanHeaders(payload.headers);
  let requestBody: string | undefined;
  if (payload.body !== undefined && payload.body !== null && method !== "GET" && method !== "HEAD") {
    if (typeof payload.body === "string") requestBody = payload.body;
    else {
      requestBody = JSON.stringify(payload.body);
      if (!Object.keys(headers).some((k) => k.toLowerCase() === "content-type")) {
        headers["content-type"] = "application/json";
      }
    }
    if (Buffer.byteLength(requestBody, "utf8") > 1024 * 1024) {
      return { state: "failed", error: "request_too_large: request body exceeds 1 MiB" };
    }
  }

  const maxBytesLimit = ctx.limits.maxResponseBytes ?? 10 * 1024 * 1024;
  const requestedMax = typeof payload.maxBytes === "number" && Number.isFinite(payload.maxBytes) ? Math.trunc(payload.maxBytes) : maxBytesLimit;
  const maxBytes = Math.max(1, Math.min(maxBytesLimit, requestedMax));
  const started = ctx.nowMs();

  const controller = new AbortController();
  let timedOut = false;
  const onAbort = () => {
    const reason = ctx.signal.reason;
    if (reason && typeof reason === "object" && (reason as any).message === "timeout") timedOut = true;
    controller.abort();
  };
  if (ctx.signal.aborted) onAbort();
  else ctx.signal.addEventListener("abort", onAbort, { once: true });
  const timer = setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, ctx.timeoutMs);

  const fetchFn = ctx.fetchImpl;

  try {
    let currentUrl = await assertSafeHttpUrl(payload.url, {
      allowLoopback: ctx.allowLoopback,
      lookup: ctx.lookup,
      skipDns: sandboxSkipDns(),
    });
    let response: Response | null = null;
    for (let hop = 0; hop <= MAX_REDIRECTS; hop++) {
      const requestInit: RequestInit = {
        method,
        headers,
        body: requestBody,
        redirect: "manual",
        signal: controller.signal,
      };
      const res = fetchFn
        ? await fetchFn(currentUrl.toString(), requestInit)
        : await pinnedFetch(currentUrl.toString(), requestInit, {
            resolver: ctx.lookup,
            allowLoopback: ctx.allowLoopback,
            timeoutMs: ctx.timeoutMs,
            maxBytes: maxBytesLimit,
            skipDns: sandboxSkipDns(),
          });
      if (res.status >= 300 && res.status < 400 && res.headers.get("location")) {
        const location = res.headers.get("location")!;
        if (hop === MAX_REDIRECTS) throw new Error("too_many_redirects: redirect limit exceeded");
        // Drain/cancel redirect body before following.
        try {
          await res.body?.cancel();
        } catch {
          // ignore
        }
        const nextRaw = new URL(location, currentUrl);
        currentUrl = await assertSafeHttpUrl(nextRaw, {
          allowLoopback: ctx.allowLoopback,
          lookup: ctx.lookup,
          skipDns: sandboxSkipDns(),
        });
        continue;
      }
      response = res;
      break;
    }
    if (!response) throw new Error("too_many_redirects: redirect limit exceeded");

    const declaredLength = Number(response.headers.get("content-length") ?? "");
    if (Number.isFinite(declaredLength) && declaredLength > maxBytes) {
      try {
        await response.body?.cancel();
      } catch {
        // ignore
      }
      throw new Error(`response_too_large: ${declaredLength} bytes exceeds ${maxBytes}`);
    }

    const reader = response.body?.getReader();
    const chunks: Uint8Array[] = [];
    let total = 0;
    if (reader) {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        if (!value) continue;
        total += value.byteLength;
        if (total > maxBytes) {
          try {
            await reader.cancel();
          } catch {
            // ignore
          }
          throw new Error(`response_too_large: response exceeds ${maxBytes} bytes`);
        }
        chunks.push(Buffer.from(value));
      }
    }
    const buffer = Buffer.concat(chunks);
    const bodyText = method === "HEAD" ? "" : buffer.toString("utf8");
    const durationMs = ctx.nowMs() - started;
    return {
      state: "done",
      result: {
        status: response.status,
        ok: response.ok,
        finalUrl: currentUrl.toString(),
        contentType: response.headers.get("content-type"),
        headers: {
          "content-type": response.headers.get("content-type"),
          "content-length": response.headers.get("content-length"),
        },
        body: bodyText,
        bytes: buffer.byteLength,
        truncated: false,
        durationMs,
      },
    };
  } catch (err) {
    const durationMs = ctx.nowMs() - started;
    if (timedOut || (err as any)?.name === "AbortError") {
      return { state: "failed", error: "timeout", result: { durationMs, timedOut: true } };
    }
    if (ctx.signal.aborted) {
      return { state: "cancelled", error: "cancelled", result: { durationMs } };
    }
    return { state: "failed", error: formatError(err), result: { durationMs } };
  } finally {
    clearTimeout(timer);
    ctx.signal.removeEventListener("abort", onAbort);
  }
}
