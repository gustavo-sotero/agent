import { signInternalRequest } from "../security/hmac";
import type { HostToolReadiness } from "../host/tools";

export interface HostHealthResponse {
  status: string;
  service?: string;
  ok?: boolean;
  tools?: HostToolReadiness;
  browserStream?: boolean;
}

export interface InternalClientOptions {
  baseUrl: string;
  secret: string;
  fetchImpl?: typeof fetch;
  timeoutMs?: number;
  nowMs?: () => number;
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
    this.fetchImpl = opts.fetchImpl ?? fetch;
    this.timeoutMs = opts.timeoutMs ?? 16 * 60 * 1000;
    this.nowMs = opts.nowMs ?? (() => Date.now());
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

  async runJob(job: { id: string; kind: string; payload?: unknown }, timeoutMs?: number): Promise<HostRunResponse> {
    return this.request<HostRunResponse>(
      "POST",
      "/internal/run",
      { jobId: job.id, kind: job.kind, payload: job.payload ?? {} },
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

  async streamClose(streamId: string, exportProfile = true): Promise<{ ok: true; profile?: unknown }> {
    return this.request("POST", "/internal/browser/stream/close", { streamId, exportProfile }, 15_000);
  }
}
