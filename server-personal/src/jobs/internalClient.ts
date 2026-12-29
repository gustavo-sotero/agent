import { signInternalRequest } from "../security/hmac";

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

export interface HostStreamFramePayload {
  data: string;
  width: number;
  height: number;
  compressed: boolean;
  seq: number;
  capturedAt?: number;
  viewportWidth?: number;
  viewportHeight?: number;
}

export interface HostStreamOpenResponse {
  ok: boolean;
  streamId?: string;
  frame?: HostStreamFramePayload | null;
  seq?: number;
  error?: string;
}

export interface HostStreamPollResponse {
  ok: boolean;
  closed?: boolean;
  seq?: number;
  frame?: HostStreamFramePayload | null;
  error?: string;
}

export interface HostMonitorRunResponse {
  ok: boolean;
  fire?: boolean;
  message?: string;
  state?: Record<string, unknown>;
  error?: string;
  texts?: string[];
  lastText?: string;
  steps?: number;
  durationMs?: number;
  [key: string]: unknown;
}

export interface HostBrowserSessionJobResponse {
  ok: boolean;
  state?: "done" | "failed" | "cancelled";
  result?: {
    texts: string[];
    lastText: string | null;
    screenshots: unknown[];
    steps: number;
    durationMs?: number;
  };
  profile?: { cookies: unknown[]; storage: Record<string, unknown> } | null;
  error?: string;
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
    profile?: { cookies?: unknown[]; storage?: Record<string, unknown> } | null;
  }): Promise<{ filled: boolean; error?: string }> {
    return this.request("POST", "/internal/vault/fill", input, 30_000);
  }

  async browserStreamOpen(input: {
    sessionId: string;
    userId: string;
    origin: string;
    profile?: { cookies?: unknown[]; storage?: Record<string, unknown> } | null;
  }): Promise<HostStreamOpenResponse> {
    return this.request("POST", "/internal/browser/stream/open", input, 20_000);
  }

  async browserStreamPoll(streamId: string, afterSeq: number): Promise<HostStreamPollResponse> {
    return this.request("POST", "/internal/browser/stream/poll", { streamId, afterSeq }, 8_000);
  }

  async browserStreamInput(streamId: string, action: Record<string, unknown>): Promise<{ ok: boolean; error?: string }> {
    return this.request("POST", "/internal/browser/stream/input", { streamId, action }, 15_000);
  }

  async browserStreamClose(streamId: string): Promise<{ ok: boolean; closed?: boolean }> {
    return this.request("POST", "/internal/browser/stream/close", { streamId }, 5_000);
  }

  async runMonitor(input: {
    kind: "script" | "page";
    script?: string;
    state?: Record<string, unknown>;
    actions?: unknown[];
    timeoutMs?: number;
  }): Promise<HostMonitorRunResponse> {
    return this.request("POST", "/internal/monitor/run", input, 130_000);
  }

  async browserSessionJob(input: {
    origin: string;
    actions: unknown[];
    profile?: { cookies?: unknown[]; storage?: Record<string, unknown> };
    timeoutMs?: number;
    jobId?: string;
    userId?: string;
    sessionId?: string;
    routineId?: string | null;
    agentId?: string;
  }): Promise<HostBrowserSessionJobResponse> {
    const body: Record<string, unknown> = {
      origin: input.origin,
      actions: input.actions,
      profile: input.profile,
      timeoutMs: input.timeoutMs,
    };
    if (input.jobId !== undefined) body.jobId = input.jobId;
    if (input.userId !== undefined) body.userId = input.userId;
    if (input.sessionId !== undefined) body.sessionId = input.sessionId;
    if (input.routineId !== undefined) body.routineId = input.routineId;
    if (input.agentId !== undefined) body.agentId = input.agentId;
    return this.request("POST", "/internal/browser/session-job", body, 130_000);
  }

  async health(): Promise<{ status: string; service?: string }> {
    const res = await this.fetchImpl(`${this.baseUrl}/health`);
    if (!res.ok) throw new InternalClientError(`Host health failed with HTTP ${res.status}`, { status: res.status });
    return (await res.json()) as { status: string; service?: string };
  }
}
