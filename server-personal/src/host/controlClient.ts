import { signInternalRequest } from "../security/hmac";

export interface HostControlClientOptions {
  baseUrl: string;
  secret: string;
  fetchImpl?: typeof fetch;
  timeoutMs?: number;
  nowMs?: () => number;
}

export interface HostPausePayload {
  userId?: string;
  scope: "global" | "agent" | "routine" | "job";
  id?: string;
  reason?: string;
  ttlSeconds?: number;
}

export interface HostResumePayload {
  userId?: string;
  scope: "global" | "agent" | "routine" | "job";
  id?: string;
}

export interface HostRetentionPayload {
  maxAgeDays?: number;
  olderThanMs?: number;
  cutoffIso?: string;
  jobIds?: string[];
  dryRun?: boolean;
}

export interface HostRetentionResponse {
  ok: boolean;
  cutoff: string;
  removed: string[];
  count: number;
  dryRun: boolean;
}

/**
 * Signed client for agent-host control/retention endpoints. Kept separate from the
 * job InternalClient so existing job dispatch interfaces stay unchanged.
 */
export class HostControlClient {
  private readonly baseUrl: string;
  private readonly secret: string;
  private readonly fetchImpl: typeof fetch;
  private readonly timeoutMs: number;
  private readonly nowMs: () => number;

  constructor(opts: HostControlClientOptions) {
    if (!opts.baseUrl) throw new Error("baseUrl is required");
    if (!opts.secret) throw new Error("secret is required");
    this.baseUrl = opts.baseUrl.replace(/\/+$/, "");
    this.secret = opts.secret;
    this.fetchImpl = opts.fetchImpl ?? fetch;
    this.timeoutMs = opts.timeoutMs ?? 5_000;
    this.nowMs = opts.nowMs ?? (() => Date.now());
  }

  private async request<T>(path: string, body: unknown, timeoutMs?: number): Promise<T> {
    const bodyText = JSON.stringify(body);
    const { timestamp, signature } = signInternalRequest(this.secret, {
      method: "POST",
      path,
      body: bodyText,
      timestampMs: this.nowMs(),
    });
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(new Error("host_control_timeout")), timeoutMs ?? this.timeoutMs);
    let res: Response;
    try {
      res = await this.fetchImpl(`${this.baseUrl}${path}`, {
        method: "POST",
        headers: {
          "content-type": "application/json",
          "x-agent-timestamp": timestamp,
          "x-agent-signature": signature,
        },
        body: bodyText,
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
      const message = parsed?.error?.message ?? `Host control request failed with HTTP ${res.status}`;
      throw new Error(message);
    }
    return parsed as T;
  }

  async pause(input: HostPausePayload): Promise<{ ok: boolean; cancelledJobs?: string[]; cancelledActivities?: string[] }> {
    return this.request("/internal/pause", input);
  }

  async resume(input: HostResumePayload): Promise<{ ok: boolean; removed?: number }> {
    return this.request("/internal/resume", input);
  }

  async sweepWorkspaces(input: HostRetentionPayload): Promise<HostRetentionResponse> {
    return this.request("/internal/retention", input, 60_000);
  }
}
