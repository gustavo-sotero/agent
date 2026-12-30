import { signInternalRequest } from "../security/hmac";
import type { HostToolReadiness } from "../host/tools";
import type { Config } from "../shared/config";
import { pinnedFetch, type PinnedFetchOptions } from "../net/pinnedFetch";

function isLoopbackInternalHost(hostname: string): boolean {
  const host = hostname.trim().toLowerCase().replace(/^\[|\]$/g, "");
  return host === "127.0.0.1" || host === "localhost" || host === "::1";
}

function parseInternalBaseUrl(baseUrl: string): URL {
  let parsed: URL;
  try {
    parsed = new URL(baseUrl);
  } catch {
    throw new Error("baseUrl must be a valid http(s) URL");
  }
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    throw new Error("baseUrl must use http or https");
  }
  if (!parsed.hostname) throw new Error("baseUrl host is required");
  return parsed;
}

/** Minimal host client surface used by jobs that cross the agent-server -> agent-host boundary. */
export interface HostJobClient {
  runJob(job: HostJobRequestEnvelope, timeoutMs?: number): Promise<HostRunResponse>;
}

/** Builds the host client from explicit deps or the configured AGENT_HOST_URL. */
export function hostClientForConfig(
  config: Pick<Config, "agentHostUrl" | "hostInternalSecret">,
  opts: { fetchImpl?: typeof fetch; timeoutMs?: number } = {},
): InternalClient {
  return new InternalClient({
    baseUrl: config.agentHostUrl,
    secret: config.hostInternalSecret,
    fetchImpl: opts.fetchImpl,
    timeoutMs: opts.timeoutMs,
    allowPrivateNetwork: true,
  });
}

export interface HostHealthResponse {
  status: string;
  service?: string;
  ok?: boolean;
  tools?: HostToolReadiness;
  browserStream?: boolean;
  sandbox?: "available" | "unavailable";
}

export interface InternalClientOptions {
  baseUrl: string;
  secret: string;
  fetchImpl?: typeof fetch;
  timeoutMs?: number;
  nowMs?: () => number;
  /** Extra pinnedFetch options (tests can inject lookup/resolver; defaults are derived from baseUrl). */
  pinnedFetchOptions?: Partial<PinnedFetchOptions>;
  /** Convenience DNS lookup/resolver injection for pinnedFetch. */
  lookup?: PinnedFetchOptions["lookup"];
  resolver?: PinnedFetchOptions["resolver"];
  /** Explicitly opt into loopback for a non-loopback base host (base 127.0.0.1/localhost/::1 is automatic). */
  allowLoopback?: boolean;
  /** Allow the trusted internal host to resolve into RFC1918/ULA private ranges (Docker compose DNS). */
  allowPrivateNetwork?: boolean;
  allowPorts?: number[];
  allowHosts?: string[];
}

export interface HostRunResponse {
  ok?: boolean;
  jobId?: string;
  kind?: string;
  state: "done" | "failed" | "cancelled";
  result?: unknown;
  error?: string;
  durationMs?: number;
}

export interface HostStreamFrame {
  seq: number;
  width: number;
  height: number;
  data: string;
  imageType: "jpeg";
  bytes: number;
}

export class InternalClientError extends Error {
  status?: number;
  code?: string;
  constructor(message: string, opts: { status?: number; code?: string } = {}) {
    super(message);
    this.name = "InternalClientError";
    this.status = opts.status;
    this.code = opts.code;
  }
}

export interface HostJobRequestEnvelope {
  id?: string;
  jobId?: string;
  kind: string;
  payload?: unknown;
  workspaceId?: string;
  userId?: string;
  files?: string[];
  network?: { mode: "none" | "proxy"; allowHosts?: string[] };
}

export class InternalClient {
  private readonly baseUrl: string;
  private readonly secret: string;
  private readonly fetchImpl: typeof fetch;
  private readonly timeoutMs: number;
  private readonly nowMs: () => number;

  constructor(opts: InternalClientOptions) {
    if (!opts.baseUrl) throw new Error("baseUrl is required");
    if (!opts.secret) throw new Error("secret is required");
    this.baseUrl = opts.baseUrl.replace(/\/+$/, "");
    this.secret = opts.secret;
    this.timeoutMs = opts.timeoutMs ?? 16 * 60 * 1000;
    this.nowMs = opts.nowMs ?? (() => Date.now());
    if (opts.fetchImpl) {
      // Injected fetch transports (tests/custom callers) keep their existing behavior.
      this.fetchImpl = opts.fetchImpl;
    } else {
      const parsed = parseInternalBaseUrl(this.baseUrl);
      const baseHost = parsed.hostname.trim().toLowerCase().replace(/^\[|\]$/g, "");
      const basePort = parsed.port ? Number(parsed.port) : parsed.protocol === "https:" ? 443 : 80;
      const pinnedOpts: PinnedFetchOptions = {
        ...(opts.pinnedFetchOptions ?? {}),
        allowHosts: [
          ...new Set([
            baseHost,
            ...(opts.pinnedFetchOptions?.allowHosts ?? []),
            ...(opts.allowHosts ?? []),
          ]),
        ],
        allowPorts: [
          ...new Set([
            ...(opts.pinnedFetchOptions?.allowPorts ?? []),
            ...(opts.allowPorts ?? []),
            basePort,
          ]),
        ],
        allowLoopback:
          opts.pinnedFetchOptions?.allowLoopback ?? opts.allowLoopback ?? isLoopbackInternalHost(baseHost),
        allowPrivateNetwork:
          opts.pinnedFetchOptions?.allowPrivateNetwork ?? opts.allowPrivateNetwork ?? false,
        lookup: opts.pinnedFetchOptions?.lookup ?? opts.lookup,
        resolver: opts.pinnedFetchOptions?.resolver ?? opts.resolver,
        timeoutMs: opts.pinnedFetchOptions?.timeoutMs ?? this.timeoutMs,
      };
      this.fetchImpl = ((input: any, init?: RequestInit) =>
        pinnedFetch(input as string | URL, init ?? {}, pinnedOpts)) as typeof fetch;
    }
  }

  private async request<T>(method: string, path: string, body?: unknown, timeoutMs?: number): Promise<T> {
    const bodyText = body === undefined ? "" : JSON.stringify(body);
    const timestampMs = this.nowMs();
    const { timestamp, signature } = signInternalRequest(this.secret, {
      method,
      path,
      body: bodyText,
      timestampMs,
    });
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs ?? this.timeoutMs);
    let res: Response;
    try {
      res = await this.fetchImpl(`${this.baseUrl}${path}`, {
        method,
        headers: {
          "content-type": "application/json",
          "x-agent-timestamp": timestamp,
          "x-agent-signature": signature,
        },
        body: bodyText === "" ? undefined : bodyText,
        signal: controller.signal,
      });
    } finally {
      clearTimeout(timer);
    }
    let parsed: any = null;
    try {
      parsed = await res.json();
    } catch {
      parsed = null;
    }
    if (!res.ok) {
      const code = parsed?.error?.code ?? `http_${res.status}`;
      const message = parsed?.error?.message ?? `Internal request failed with HTTP ${res.status}`;
      throw new InternalClientError(message, { status: res.status, code });
    }
    return parsed as T;
  }

  async runJob(job: HostJobRequestEnvelope, timeoutMs?: number): Promise<HostRunResponse> {
    const jobId = job.jobId ?? job.id ?? "";
    return this.request<HostRunResponse>(
      "POST",
      "/internal/run",
      {
        jobId,
        workspaceId: job.workspaceId,
        userId: job.userId,
        kind: job.kind,
        files: job.files,
        network: job.network ?? { mode: "none" },
        payload: job.payload ?? {},
      },
      timeoutMs,
    );
  }

  async cancelJob(jobId: string): Promise<{ ok: boolean; cancelled: boolean }> {
    return this.request("POST", "/internal/cancel", { jobId }, 10_000);
  }

  async vaultFill(input: {
    grantId: string;
    userId: string;
    deviceId: string;
    browserSessionId: string;
    origin: string;
    selector: string;
    kind: string;
    valueBase64: string;
  }): Promise<{ filled: boolean; error?: string }> {
    return this.request("POST", "/internal/vault/fill", input, 30_000);
  }

  /** Signed internal WebSocket URL for the agent-host browser proxy bridge. */
  browserProxyUrl(sessionId: string): string {
    const path = `/internal/browser/proxy/${encodeURIComponent(sessionId)}`;
    const { timestamp, signature } = signInternalRequest(this.secret, {
      method: "GET",
      path,
      timestampMs: this.nowMs(),
    });
    const wsBase = this.baseUrl.replace(/^http/i, "ws");
    return `${wsBase}${path}?timestamp=${encodeURIComponent(timestamp)}&signature=${encodeURIComponent(signature)}`;
  }

  async health(): Promise<HostHealthResponse> {
    const res = await this.fetchImpl(`${this.baseUrl}/health`);
    if (!res.ok) throw new InternalClientError(`Host health failed with HTTP ${res.status}`, { status: res.status });
    return (await res.json()) as HostHealthResponse;
  }

  async streamOpen(input: {
    streamId: string;
    userId: string;
    sessionId: string;
    site: string;
    storageState?: unknown;
  }): Promise<{ ok: true; width: number; height: number }> {
    return this.request("POST", "/internal/browser/stream/open", input, 20_000);
  }

  async streamFrame(streamId: string, waitMs = 250): Promise<{ frame: HostStreamFrame | null }> {
    const path = `/internal/browser/stream/frame?streamId=${encodeURIComponent(streamId)}&waitMs=${encodeURIComponent(String(Math.max(0, Math.trunc(waitMs))))}`;
    const raw = await this.request<any>("GET", path, undefined, 10_000);
    if (raw && typeof raw.seq === "number" && typeof raw.data === "string") {
      return { frame: raw as HostStreamFrame };
    }
    return { frame: raw?.frame && typeof raw.frame.seq === "number" ? (raw.frame as HostStreamFrame) : null };
  }

  async streamInput(streamId: string, action: unknown): Promise<{ ok: true }> {
    return this.request("POST", "/internal/browser/stream/input", { streamId, action }, 10_000);
  }

  async streamClose(streamId: string, exportProfile = true, wipeProfile = false): Promise<{ ok: true; profile?: unknown }> {
    return this.request("POST", "/internal/browser/stream/close", { streamId, exportProfile, wipeProfile }, 15_000);
  }

  async streamWipeProfile(userId: string, sessionId: string): Promise<{ ok: true }> {
    return this.request("POST", "/internal/browser/stream/wipe-profile", { userId, sessionId }, 15_000);
  }
}
