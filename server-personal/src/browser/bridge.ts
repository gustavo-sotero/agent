import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { Metrics } from "../observability/metrics";
import type { HostStreamFramePayload, HostStreamOpenResponse, HostStreamPollResponse } from "../jobs/internalClient";
import { getBrowserProfile } from "./profiles";
import { getBrowserSession } from "./sessions";
import { MAX_STREAM_FRAME_BYTES, MAX_STREAM_HEIGHT, MAX_STREAM_WIDTH, type StreamHub } from "./stream";

export interface BrowserStreamHostClient {
  browserStreamOpen(input: {
    sessionId: string;
    userId: string;
    origin: string;
    profile?: { cookies?: unknown[]; storage?: Record<string, unknown> } | null;
  }): Promise<HostStreamOpenResponse>;
  browserStreamPoll(streamId: string, afterSeq: number): Promise<HostStreamPollResponse>;
  browserStreamInput(streamId: string, action: Record<string, unknown>): Promise<{ ok: boolean; error?: string }>;
  browserStreamClose(streamId: string): Promise<{ ok: boolean; closed?: boolean }>;
}

export interface BrowserStreamBridgeOptions {
  hub: StreamHub;
  db: Database;
  config: Config;
  hostClient?: Partial<BrowserStreamHostClient> | null;
  metrics?: Metrics;
  pollIntervalMs?: number;
  maxConsecutiveErrors?: number;
}

interface SessionStreamState {
  sessionId: string;
  userId: string;
  refs: number;
  streamId: string | null;
  seq: number;
  starting: boolean;
  stopping: boolean;
  pollTimer: ReturnType<typeof setTimeout> | null;
  pollInFlight: boolean;
  consecutiveErrors: number;
}

function frameWithinLimits(frame: HostStreamFramePayload | null | undefined): frame is HostStreamFramePayload {
  if (!frame || typeof frame !== "object") return false;
  if (typeof frame.data !== "string" || frame.data.length === 0) return false;
  if (Buffer.byteLength(frame.data, "utf8") > MAX_STREAM_FRAME_BYTES) return false;
  if (typeof frame.width !== "number" || typeof frame.height !== "number") return false;
  if (!Number.isFinite(frame.width) || !Number.isFinite(frame.height)) return false;
  if (frame.width <= 0 || frame.height <= 0) return false;
  if (Math.round(frame.width) > MAX_STREAM_WIDTH || Math.round(frame.height) > MAX_STREAM_HEIGHT) return false;
  return true;
}

/**
 * Connects server-side browser stream WebSockets to the persistent Chromium
 * stream hosted in agent-host. Polls only while at least one client is
 * attached, broadcasts bounded frames through the StreamHub, forwards
 * grant-validated input actions to the host and closes the host stream as soon
 * as the last client disconnects.
 */
export class BrowserStreamBridge {
  private readonly hub: StreamHub;
  private readonly db: Database;
  private readonly config: Config;
  private readonly hostClient: BrowserStreamHostClient | null;
  private readonly metrics?: Metrics;
  private readonly pollIntervalMs: number;
  private readonly maxConsecutiveErrors: number;
  private readonly sessions = new Map<string, SessionStreamState>();

  constructor(opts: BrowserStreamBridgeOptions) {
    this.hub = opts.hub;
    this.db = opts.db;
    this.config = opts.config;
    this.metrics = opts.metrics;
    this.pollIntervalMs = Math.max(25, Math.trunc(opts.pollIntervalMs ?? 150));
    this.maxConsecutiveErrors = Math.max(1, Math.trunc(opts.maxConsecutiveErrors ?? 5));
    const client = opts.hostClient;
    if (
      client &&
      typeof client.browserStreamOpen === "function" &&
      typeof client.browserStreamPoll === "function" &&
      typeof client.browserStreamInput === "function" &&
      typeof client.browserStreamClose === "function"
    ) {
      this.hostClient = client as BrowserStreamHostClient;
    } else {
      this.hostClient = null;
    }
  }

  get enabled(): boolean {
    return this.hostClient !== null;
  }

  activeStreamCount(): number {
    let count = 0;
    for (const state of this.sessions.values()) {
      if (state.streamId) count += 1;
    }
    return count;
  }

  connectionOpened(sessionId: string, userId: string): void {
    if (!this.hostClient) return;
    let state = this.sessions.get(sessionId);
    if (!state) {
      state = {
        sessionId,
        userId,
        refs: 0,
        streamId: null,
        seq: 0,
        starting: false,
        stopping: false,
        pollTimer: null,
        pollInFlight: false,
        consecutiveErrors: 0,
      };
      this.sessions.set(sessionId, state);
    }
    state.refs += 1;
    state.stopping = false;
    void this.ensureStarted(state);
  }

  connectionClosed(sessionId: string): void {
    const state = this.sessions.get(sessionId);
    if (!state) return;
    state.refs = Math.max(0, state.refs - 1);
    if (state.refs === 0) {
      void this.stopSession(sessionId);
    }
  }

  async forwardInput(input: {
    sessionId: string;
    userId?: string;
    action: Record<string, unknown>;
  }): Promise<boolean> {
    if (!this.hostClient) return false;
    let state = this.sessions.get(input.sessionId);
    if (!state && input.userId) {
      state = {
        sessionId: input.sessionId,
        userId: input.userId,
        refs: 0,
        streamId: null,
        seq: 0,
        starting: false,
        stopping: false,
        pollTimer: null,
        pollInFlight: false,
        consecutiveErrors: 0,
      };
      this.sessions.set(input.sessionId, state);
    }
    if (!state || !state.streamId) return true;
    const streamId = state.streamId;
    try {
      const result = await this.hostClient.browserStreamInput(streamId, input.action);
      if (!result?.ok) {
        this.metrics?.inc("browser_input_host_failed_total", { code: String(result?.error ?? "failed").slice(0, 48) });
        return false;
      }
      return true;
    } catch {
      this.metrics?.inc("browser_input_host_failed_total", { code: "transport" });
      return false;
    }
  }

  private broadcastFrame(sessionId: string, frame: HostStreamFramePayload, fallbackSeq: number): void {
    if (!frameWithinLimits(frame)) return;
    const seq = typeof frame.seq === "number" && Number.isFinite(frame.seq) ? Math.trunc(frame.seq) : fallbackSeq;
    const message: Record<string, unknown> = {
      type: "frame",
      sessionId,
      data: frame.data,
      width: Math.round(frame.width),
      height: Math.round(frame.height),
      compressed: Boolean(frame.compressed),
      seq,
    };
    if (typeof frame.viewportWidth === "number" && Number.isFinite(frame.viewportWidth) && frame.viewportWidth >= 1 && frame.viewportWidth <= 4096) {
      message.viewportWidth = Math.round(frame.viewportWidth);
    }
    if (typeof frame.viewportHeight === "number" && Number.isFinite(frame.viewportHeight) && frame.viewportHeight >= 1 && frame.viewportHeight <= 4096) {
      message.viewportHeight = Math.round(frame.viewportHeight);
    }
    if (typeof frame.capturedAt === "number" && Number.isFinite(frame.capturedAt)) message.capturedAt = Math.trunc(frame.capturedAt);
    const sent = this.hub.broadcast(sessionId, message);
    if (sent > 0) {
      this.metrics?.inc("browser_stream_frames_total", { compressed: String(Boolean(frame.compressed)) });
    }
  }

  private broadcastError(sessionId: string, code: string): void {
    const safe = String(code || "stream_failed").replace(/[^a-zA-Z0-9_:-]/g, "_").slice(0, 64);
    this.hub.broadcast(sessionId, { type: "error", code: safe, message: "Remote browser stream unavailable" });
  }

  private async ensureStarted(state: SessionStreamState): Promise<void> {
    if (!this.hostClient || state.starting || state.streamId || state.refs === 0) return;
    state.starting = true;
    let opened: HostStreamOpenResponse | null = null;
    try {
      const session = getBrowserSession(this.db, this.config, state.userId, state.sessionId, {
        metrics: this.metrics,
        touch: false,
      });
      if (!session || session.status !== "active") {
        this.broadcastError(state.sessionId, "session_unavailable");
        return;
      }
      if (this.sessions.get(state.sessionId) !== state || state.refs === 0) return;
      const profile = getBrowserProfile(this.db, this.config, state.userId, state.sessionId);
      opened = await this.hostClient.browserStreamOpen({
        sessionId: state.sessionId,
        userId: state.userId,
        origin: session.origin,
        profile: profile ? { cookies: Array.isArray(profile.cookies) ? profile.cookies : [], storage: profile.storage ?? {} } : null,
      });
      if (!opened?.ok || typeof opened.streamId !== "string" || !opened.streamId) {
        this.metrics?.inc("browser_stream_open_failed_total", { code: String(opened?.error ?? "open_failed").slice(0, 48) });
        this.broadcastError(state.sessionId, String(opened?.error ?? "stream_open_failed"));
        return;
      }
      if (this.sessions.get(state.sessionId) !== state || state.refs === 0 || state.stopping) {
        void this.hostClient.browserStreamClose(opened.streamId).catch(() => undefined);
        return;
      }
      state.streamId = opened.streamId;
      state.seq = typeof opened.seq === "number" && Number.isFinite(opened.seq) ? Math.trunc(opened.seq) : 0;
      state.consecutiveErrors = 0;
      if (opened.frame) {
        const frameSeq = typeof opened.frame.seq === "number" ? opened.frame.seq : state.seq;
        if (frameSeq > 0) state.seq = Math.max(state.seq, Math.trunc(frameSeq));
        this.broadcastFrame(state.sessionId, opened.frame, state.seq);
      }
      this.metrics?.inc("browser_stream_opened_total");
      this.schedulePoll(state, this.pollIntervalMs);
    } catch {
      this.metrics?.inc("browser_stream_open_failed_total", { code: "transport" });
      this.broadcastError(state.sessionId, "stream_open_failed");
    } finally {
      state.starting = false;
    }
  }

  private schedulePoll(state: SessionStreamState, delayMs: number): void {
    if (!this.hostClient || !state.streamId || state.refs === 0 || state.stopping) return;
    if (state.pollTimer) return;
    state.pollTimer = setTimeout(() => {
      state.pollTimer = null;
      void this.pollOnce(state).then(() => {
        if (this.sessions.get(state.sessionId) === state) {
          this.schedulePoll(state, this.pollIntervalMs);
        }
      });
    }, Math.max(0, delayMs));
  }

  private async pollOnce(state: SessionStreamState): Promise<void> {
    if (!this.hostClient || !state.streamId || state.pollInFlight) return;
    const streamId = state.streamId;
    state.pollInFlight = true;
    try {
      // Expiry/revocation while a client is attached stops the host browser and closes the stream.
      const session = getBrowserSession(this.db, this.config, state.userId, state.sessionId, {
        metrics: this.metrics,
        touch: false,
      });
      if (!session || session.status !== "active") {
        await this.releaseHostStream(state);
        this.hub.closeSession(state.sessionId, 4401, session?.status === "expired" ? "session_expired" : "session_revoked");
        return;
      }
      const result = await this.hostClient.browserStreamPoll(streamId, state.seq);
      if (this.sessions.get(state.sessionId) !== state || state.streamId !== streamId || state.refs === 0) return;
      if (!result || result.ok === false || result.closed) {
        const code = typeof result?.error === "string" && result.error ? result.error : result?.closed ? "stream_closed" : "stream_failed";
        await this.releaseHostStream(state);
        this.broadcastError(state.sessionId, code);
        return;
      }
      state.consecutiveErrors = 0;
      if (result.frame && frameWithinLimits(result.frame)) {
        const seq = typeof result.frame.seq === "number" ? Math.trunc(result.frame.seq) : Math.trunc(Number(result.seq ?? 0));
        if (seq > state.seq) {
          state.seq = seq;
          this.broadcastFrame(state.sessionId, result.frame, state.seq);
        }
      } else if (typeof result.seq === "number" && result.seq > state.seq) {
        state.seq = Math.trunc(result.seq);
      }
    } catch {
      state.consecutiveErrors += 1;
      if (state.consecutiveErrors >= this.maxConsecutiveErrors) {
        await this.releaseHostStream(state);
        this.broadcastError(state.sessionId, "stream_unavailable");
      }
    } finally {
      state.pollInFlight = false;
    }
  }

  private async releaseHostStream(state: SessionStreamState): Promise<void> {
    const streamId = state.streamId;
    state.streamId = null;
    if (state.pollTimer) {
      clearTimeout(state.pollTimer);
      state.pollTimer = null;
    }
    if (streamId && this.hostClient) {
      try {
        await this.hostClient.browserStreamClose(streamId);
      } catch {
        // host may already have dropped the idle stream
      }
    }
  }

  async stopSession(sessionId: string): Promise<void> {
    const state = this.sessions.get(sessionId);
    if (!state) return;
    state.stopping = true;
    this.sessions.delete(sessionId);
    if (state.pollTimer) {
      clearTimeout(state.pollTimer);
      state.pollTimer = null;
    }
    const streamId = state.streamId;
    state.streamId = null;
    if (streamId && this.hostClient) {
      try {
        await this.hostClient.browserStreamClose(streamId);
      } catch {
        // best effort
      }
    }
  }

  async dispose(): Promise<void> {
    const ids = [...this.sessions.keys()];
    await Promise.all(ids.map((id) => this.stopSession(id)));
  }
}
