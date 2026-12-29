import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { extractBearer } from "../auth/tokens";
import { hashToken } from "../shared/ids";
import { RateLimiter } from "../shared/rateLimit";
import { getBrowserSession } from "./sessions";
import { validateInputGrant } from "./takeover";
import { isPaused } from "../policy/killswitch";

export const MAX_STREAM_FRAME_BYTES = 256 * 1024;
export const MAX_STREAM_WIDTH = 1920;
export const MAX_STREAM_HEIGHT = 1080;
export const STREAM_IDLE_TIMEOUT_MS = 30_000;
export const STREAM_MAX_MESSAGES_PER_SEC = 30;

const STREAM_ERROR_MESSAGES: Record<string, string> = {
  idle_timeout: "Stream closed after inactivity.",
  invalid_json: "Message must be valid JSON.",
  invalid_message: "Message must be a JSON object.",
  rate_limited: "Message rate limit exceeded.",
  invalid_frame: "Frame payload is invalid.",
  frame_too_large: "Frame exceeds the 256 KiB limit.",
  invalid_resolution: "Frame resolution is invalid.",
  resolution_limit: "Frame resolution exceeds 1920x1080.",
  input_paused: "Input is paused while the agent holds control.",
  input_grant_required: "An active takeover grant is required for input.",
  input_grant_expired: "The takeover grant has expired.",
  input_grant_released: "The takeover grant was released.",
  input_stream_unavailable: "The browser stream input path is unavailable.",
  input_action_forbidden: "This input action is not allowed.",
  unsupported_message: "Unsupported message type.",
  session_revoked: "Browser session was revoked.",
  session_revoked_by_user: "Browser session was revoked.",
  device_revoked: "Device was revoked.",
  stream_unavailable: "Browser stream is unavailable.",
};

/** Safe, code-only derived text for the public `{type:"error", code, message}` protocol. */
export function streamErrorMessage(code?: string): string {
  if (code && STREAM_ERROR_MESSAGES[code]) return STREAM_ERROR_MESSAGES[code];
  if (code && code.startsWith("input_grant_")) return "The takeover grant is not valid.";
  return "Browser stream request failed.";
}

export interface StreamConnectionState {
  userId: string;
  deviceId: string;
  sessionId: string;
  createdAt: number;
  lastActivityAt: number;
  messageTimes: number[];
  lastFrameWidth?: number;
  lastFrameHeight?: number;
  closed: boolean;
  paused?: boolean;
  inputChain?: Promise<void>;
}

export function isValidBase64(data: string): boolean {
  if (typeof data !== "string" || data.length === 0 || data.length % 4 !== 0) return false;
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(data)) return false;
  try {
    return Buffer.from(data, "base64").toString("base64") === data;
  } catch {
    return false;
  }
}

export function allowStreamMessage(state: StreamConnectionState, nowMs: number): boolean {
  const times = state.messageTimes.filter((t) => nowMs - t < 1000);
  if (times.length >= STREAM_MAX_MESSAGES_PER_SEC) {
    state.messageTimes = times;
    return false;
  }
  times.push(nowMs);
  state.messageTimes = times;
  return true;
}

export interface StreamConnection {
  send(data: string): void;
  close(code?: number, reason?: string): void;
  state: StreamConnectionState;
}

export interface FrameValidation {
  ok: boolean;
  code?: string;
  frame?: { type: "frame"; data?: string; width?: number; height?: number; compressed: boolean; bytes: number };
}

export function validateStreamFrame(msg: any, state: StreamConnectionState, nowMs: number, rateLimit = true): FrameValidation {
  if (!msg || typeof msg !== "object") return { ok: false, code: "invalid_frame" };
  if (msg.width !== undefined) {
    if (typeof msg.width !== "number" || !Number.isFinite(msg.width) || msg.width <= 0) return { ok: false, code: "invalid_resolution" };
    if (Math.round(msg.width) > MAX_STREAM_WIDTH) return { ok: false, code: "resolution_limit" };
  }
  if (msg.height !== undefined) {
    if (typeof msg.height !== "number" || !Number.isFinite(msg.height) || msg.height <= 0) return { ok: false, code: "invalid_resolution" };
    if (Math.round(msg.height) > MAX_STREAM_HEIGHT) return { ok: false, code: "resolution_limit" };
  }
  const data = msg.data;
  let bytes = 0;
  if (data !== undefined) {
    if (typeof data !== "string" || !isValidBase64(data)) return { ok: false, code: "invalid_frame" };
    bytes = Buffer.from(data, "base64").byteLength;
    if (bytes > MAX_STREAM_FRAME_BYTES) return { ok: false, code: "frame_too_large" };
  }
  if (rateLimit && !allowStreamMessage(state, nowMs)) return { ok: false, code: "rate_limited" };
  return {
    ok: true,
    frame: {
      type: "frame",
      data,
      width: msg.width !== undefined ? Math.round(msg.width) : undefined,
      height: msg.height !== undefined ? Math.round(msg.height) : undefined,
      compressed: Boolean(msg.compressed),
      bytes,
    },
  };
}

export const MAX_STREAM_INPUT_ACTION_BYTES = 64 * 1024;
export const MAX_STREAM_INPUT_TEXT = 16_000;

export function validateStreamInputAction(input: unknown): { ok: boolean; code?: string; action?: any } {
  if (!input || typeof input !== "object" || Array.isArray(input)) return { ok: false, code: "invalid_input" };
  const action = input as any;
  let bytes = 0;
  try {
    bytes = Buffer.byteLength(JSON.stringify(action), "utf8");
  } catch {
    return { ok: false, code: "invalid_input" };
  }
  if (bytes > MAX_STREAM_INPUT_ACTION_BYTES) return { ok: false, code: "input_too_large" };
  const type = typeof action.type === "string" ? action.type : "";
  if (!type) return { ok: false, code: "invalid_input" };
  if (["download", "fileChooser", "uploadFile", "script", "evaluate"].includes(type)) {
    return { ok: false, code: "input_action_forbidden" };
  }
  if (!["click", "type", "key", "pointer", "scroll", "mouseMove", "mouseDown", "mouseUp"].includes(type)) {
    return { ok: false, code: "invalid_input_type" };
  }
  if (action.selector !== undefined && (typeof action.selector !== "string" || action.selector.length === 0 || action.selector.length > 512)) {
    return { ok: false, code: "invalid_selector" };
  }
  if (action.text !== undefined && (typeof action.text !== "string" || action.text.length > MAX_STREAM_INPUT_TEXT)) {
    return { ok: false, code: "input_text_too_large" };
  }
  if (action.key !== undefined && (typeof action.key !== "string" || action.key.length > 64)) {
    return { ok: false, code: "invalid_key" };
  }
  for (const coord of ["x", "y", "deltaX", "deltaY"]) {
    if (action[coord] !== undefined && (typeof action[coord] !== "number" || !Number.isFinite(action[coord]) || Math.abs(action[coord]) > 100_000)) {
      return { ok: false, code: "invalid_coordinates" };
    }
  }
  return { ok: true, action };
}

export interface StreamHub {
  connections: Map<string, Set<StreamConnection>>;
  register(conn: StreamConnection): void;
  unregister(conn: StreamConnection): void;
  closeSession(sessionId: string, code: number, reason: string): number;
  broadcast(sessionId: string, message: unknown): number;
}

export function disconnectDeviceStreams(hub: StreamHub, userId: string, deviceId: string, code = 4401, reason = "device_revoked"): number {
  let count = 0;
  for (const set of [...hub.connections.values()]) {
    for (const conn of [...set]) {
      if (conn.state.userId !== userId || conn.state.deviceId !== deviceId) continue;
      try {
        conn.send(JSON.stringify({ type: "error", code: reason, message: streamErrorMessage(reason) }));
      } catch {
        // ignore
      }
      try {
        conn.close(code, reason);
      } catch {
        // ignore
      }
      conn.state.closed = true;
      hub.unregister(conn);
      count += 1;
    }
  }
  return count;
}

export function createStreamHub(): StreamHub {
  const connections = new Map<string, Set<StreamConnection>>();
  return {
    connections,
    register(conn) {
      let set = connections.get(conn.state.sessionId);
      if (!set) {
        set = new Set();
        connections.set(conn.state.sessionId, set);
      }
      set.add(conn);
    },
    unregister(conn) {
      const set = connections.get(conn.state.sessionId);
      if (!set) return;
      set.delete(conn);
      if (set.size === 0) connections.delete(conn.state.sessionId);
    },
    closeSession(sessionId, code, reason) {
      const set = connections.get(sessionId);
      if (!set) return 0;
      let count = 0;
      for (const conn of [...set]) {
        try {
          conn.send(JSON.stringify({ type: "error", code: reason, message: streamErrorMessage(reason) }));
        } catch {
          // ignore
        }
        try {
          conn.close(code, reason);
        } catch {
          // ignore
        }
        conn.state.closed = true;
        count += 1;
      }
      connections.delete(sessionId);
      return count;
    },
    broadcast(sessionId, message) {
      const set = connections.get(sessionId);
      if (!set) return 0;
      const data = typeof message === "string" ? message : JSON.stringify(message);
      let count = 0;
      for (const conn of set) {
        try {
          conn.send(data);
          count += 1;
        } catch {
          // ignore
        }
      }
      return count;
    },
  };
}

export const defaultStreamHub = createStreamHub();

export interface HandleStreamMessageOptions {
  now?: Date;
  nowMs?: number;
  metrics?: Metrics;
  hub?: StreamHub;
  idleTimeoutMs?: number;
  onInput?: (input: {
    grantId: string;
    action: any;
    userId: string;
    deviceId: string;
    sessionId: string;
  }) => void | boolean | { ok?: boolean; code?: string } | Promise<void | boolean | { ok?: boolean; code?: string }>;
}

export function handleStreamMessage(
  db: Database,
  config: Config,
  conn: StreamConnection,
  raw: string | Uint8Array | Buffer,
  opts: HandleStreamMessageOptions = {},
): { ok: boolean; code?: string; response?: any; close?: boolean } {
  const nowMs = opts.nowMs ?? (opts.now ?? new Date()).getTime();
  const now = opts.now ?? new Date(nowMs);
  const hub = opts.hub ?? defaultStreamHub;
  const idleTimeoutMs = opts.idleTimeoutMs ?? STREAM_IDLE_TIMEOUT_MS;
  const state = conn.state;
  const send = (payload: any) => {
    try {
      conn.send(JSON.stringify(payload));
    } catch {
      // ignore client gone
    }
  };
  if (state.closed) return { ok: false, code: "closed" };
  const fail = (code: string, options: { close?: boolean } = {}) => {
    send({ type: "error", code, message: streamErrorMessage(code) });
    opts.metrics?.inc("browser_stream_rejected_total", { reason: code });
    if (options.close) {
      state.closed = true;
      hub.unregister(conn);
      try {
        conn.close(options.close === true && code === "idle_timeout" ? 4408 : 4400, options.close === true && code === "idle_timeout" ? code : "invalid_message");
      } catch {
        // ignore
      }
    }
    return { ok: false, code, ...(options.close ? { close: true } : {}) };
  };
  const rejectInput = (
    code: string,
    reason: string,
    extra: { grantId?: string | null; actionType?: string } = {},
  ): { ok: false; code: string } => {
    send({ type: "error", code, message: streamErrorMessage(code) });
    opts.metrics?.inc("browser_input_rejected_total", { reason });
    opts.metrics?.inc("browser_stream_input_rejected_total", { code });
    try {
      Audit.record(
        db,
        {
          userId: state.userId,
          event: "browser.input_rejected",
          target: state.sessionId,
          meta: {
            ...(extra.grantId ? { grantId: extra.grantId } : {}),
            actionType: String(extra.actionType ?? "").slice(0, 32),
            reason: code.slice(0, 64),
          },
        },
        now,
      );
    } catch {
      // audit failures must never turn a rejected input into an acceptance
    }
    return { ok: false, code };
  };
  if (nowMs - state.lastActivityAt > idleTimeoutMs) {
    return fail("idle_timeout", { close: true });
  }
  let msg: any;
  try {
    msg = JSON.parse(typeof raw === "string" ? raw : Buffer.from(raw as Uint8Array).toString("utf8"));
  } catch {
    return fail("invalid_json", { close: true });
  }
  state.lastActivityAt = nowMs;
  if (!allowStreamMessage(state, nowMs)) {
    return fail("rate_limited");
  }
  if (!msg || typeof msg !== "object" || Array.isArray(msg)) {
    return fail("invalid_message", { close: true });
  }
  if (msg.type === "ping" || msg.type === "keepalive") {
    send({ type: "pong" });
    return { ok: true, response: { type: "pong" } };
  }
  if (msg.type === "frame" || msg.type === "frame_ack" || msg.type === "resize") {
    // Server-to-client frame metadata validation path (used by host/proxy and tests).
    if (msg.type === "frame") {
      const v = validateStreamFrame(msg, state, nowMs, false);
      if (!v.ok) {
        return fail(v.code ?? "invalid_frame");
      }
      state.lastFrameWidth = v.frame?.width;
      state.lastFrameHeight = v.frame?.height;
      opts.metrics?.inc("browser_stream_frames_total", { compressed: String(Boolean(v.frame?.compressed)) });
      return { ok: true, response: v.frame };
    }
    send({ type: "ack", type_: msg.type });
    return { ok: true, response: { type: "ack" } };
  }
  if (msg.type === "input" || msg.type === "pointer" || msg.type === "key" || msg.type === "type" || msg.type === "click") {
    const inputNow = (): Date => (opts.nowMs !== undefined ? new Date(opts.nowMs) : opts.now ?? new Date());
    const sessionInactiveCode = (at: Date): string | null => {
      const row = db
        .query("SELECT status, expires_at FROM browser_sessions WHERE id = ? AND user_id = ?")
        .get(state.sessionId, state.userId) as { status: string; expires_at: string | null } | null;
      if (!row || row.status !== "active") return "session_revoked";
      if (row.expires_at) {
        const expiresMs = Date.parse(row.expires_at);
        if (Number.isFinite(expiresMs) && at.getTime() >= expiresMs) return "session_revoked";
      }
      return null;
    };
    const isHardPaused = (): boolean => {
      const pausedFlags = db
        .query(
          "SELECT reason FROM user_flags WHERE user_id = ? AND paused = 1 AND ((scope = 'global') OR (scope IN ('agent','routine') AND (target_id = ? OR target_id = '*')))",
        )
        .all(state.userId, state.sessionId) as { reason: string | null }[];
      return Boolean(state.paused) || pausedFlags.some((f) => f.reason !== "browser_takeover");
    };
    const closeRevoked = () => {
      state.closed = true;
      hub.unregister(conn);
      try {
        conn.close(4401, "session_revoked");
      } catch {
        // ignore
      }
    };
    const initialInactive = sessionInactiveCode(now);
    if (initialInactive) {
      const rejected = rejectInput(initialInactive, initialInactive, { actionType: typeof msg.action?.type === "string" ? msg.action.type : msg.type });
      closeRevoked();
      return rejected;
    }
    if (isHardPaused()) {
      return rejectInput("input_paused", "paused", { actionType: typeof msg.action?.type === "string" ? msg.action.type : msg.type });
    }
    const grantId = typeof msg.grantId === "string" ? msg.grantId : typeof msg.grant_id === "string" ? msg.grant_id : null;
    const validation = validateInputGrant(db, grantId, { userId: state.userId, deviceId: state.deviceId, sessionId: state.sessionId }, now);
    if (!validation.ok) {
      const code = validation.code === "grant_required" ? "input_grant_required" : `input_${validation.code}`;
      return rejectInput(code, validation.code ?? "invalid", {
        grantId,
        actionType: typeof msg.action?.type === "string" ? msg.action.type : msg.type,
      });
    }
    if (msg.type === "input") {
      const frameCheck = validateStreamFrame({ width: msg.width, height: msg.height, data: msg.data }, state, nowMs, false);
      if (!frameCheck.ok) {
        const code = frameCheck.code ?? "invalid_frame";
        return rejectInput(code, code, { grantId, actionType: typeof msg.action?.type === "string" ? msg.action.type : msg.type });
      }
    }
    const action = msg.action ?? {
      type: msg.type,
      selector: msg.selector,
      text: msg.text,
      x: msg.x,
      y: msg.y,
      key: msg.key,
    };
    const actionCheck = validateStreamInputAction(action);
    if (!actionCheck.ok) {
      const code = actionCheck.code ?? "invalid_input";
      return rejectInput(code, code, {
        grantId,
        actionType: typeof (action as any)?.type === "string" ? (action as any).type : msg.type,
      });
    }
    const checkedAction = actionCheck.action;
    const actionType = String(checkedAction?.type ?? msg.type).slice(0, 32);
    const finish = (forwardResult: void | boolean | { ok?: boolean; code?: string }) => {
      if (state.closed) return { ok: false as const, code: "closed" };
      const forwardFailed =
        forwardResult === false ||
        (forwardResult !== undefined && typeof forwardResult === "object" && (forwardResult as any)?.ok === false) ||
        !opts.onInput;
      if (forwardFailed) {
        const code =
          forwardResult && typeof forwardResult === "object" && typeof (forwardResult as any).code === "string" && (forwardResult as any).code
            ? (forwardResult as any).code
            : "input_stream_unavailable";
        const rejected = rejectInput(code, code, { grantId, actionType });
        if (code === "session_revoked") closeRevoked();
        return rejected;
      }
      Audit.record(
        db,
        { userId: state.userId, event: "browser.input_accepted", target: state.sessionId, meta: { grantId: grantId, actionType: String(checkedAction?.type ?? "input").slice(0, 32) } },
        now,
      );
      opts.metrics?.inc("browser_input_accepted_total");
      send({ type: "input_ack", grantId, actionType: checkedAction?.type ?? msg.type });
      return { ok: true, response: { type: "input_ack" } };
    };
    const revalidateBeforeForward = (): { ok: true } | { ok: false; code: string } => {
      if (state.closed) return { ok: false, code: "closed" };
      const at = inputNow();
      const inactive = sessionInactiveCode(at);
      if (inactive) return { ok: false, code: inactive };
      if (isHardPaused()) return { ok: false, code: "input_paused" };
      const current = validateInputGrant(
        db,
        grantId,
        { userId: state.userId, deviceId: state.deviceId, sessionId: state.sessionId },
        at,
      );
      if (!current.ok) {
        return {
          ok: false,
          code: current.code === "grant_required" ? "input_grant_required" : `input_${current.code}`,
        };
      }
      return { ok: true };
    };
    const input = { grantId: grantId!, action: checkedAction, userId: state.userId, deviceId: state.deviceId, sessionId: state.sessionId };
    const forward = (): void | boolean | { ok?: boolean; code?: string } | Promise<void | boolean | { ok?: boolean; code?: string }> => {
      try {
        return opts.onInput ? opts.onInput(input) : { ok: false, code: "input_stream_unavailable" };
      } catch {
        return { ok: false, code: "input_stream_unavailable" };
      }
    };
    // While an async host call is in flight, defer starting the next host call so
    // acks/errors are emitted in strict per-connection FIFO order and host invocations
    // are serialized (no overlapping input execution).
    if (state.inputChain) {
      const chained = state.inputChain.then(async () => {
        if (state.closed) return;
        const revalidated = revalidateBeforeForward();
        if (!revalidated.ok) {
          finish({ ok: false, code: revalidated.code });
          return;
        }
        let resolved: any;
        try {
          resolved = await forward();
        } catch {
          resolved = { ok: false, code: "input_stream_unavailable" };
        }
        finish(resolved);
      });
      state.inputChain = chained;
      void chained.finally(() => {
        if (state.inputChain === chained) state.inputChain = null;
      });
      return { ok: true, pending: true } as any;
    }
    const precheck = revalidateBeforeForward();
    if (!precheck.ok) return finish({ ok: false, code: precheck.code });
    const forwardResult = forward();
    if (forwardResult && typeof (forwardResult as any).then === "function") {
      const chained = Promise.resolve(forwardResult).then(
        (resolved) => {
          finish(resolved);
        },
        () => {
          finish({ ok: false, code: "input_stream_unavailable" });
        },
      );
      state.inputChain = chained;
      void chained.finally(() => {
        if (state.inputChain === chained) state.inputChain = null;
      });
      // Ack/error is emitted asynchronously only after the host accepts/rejects the input,
      // in strict per-connection FIFO order.
      return { ok: true, pending: true } as any;
    }
    return finish(forwardResult as any);
  }
  send({ type: "error", code: "unsupported_message", message: streamErrorMessage("unsupported_message") });
  return { ok: false, code: "unsupported_message" };
}

export interface StreamAuth {
  userId: string;
  deviceId: string;
  tokenHash: string;
}

/**
 * Authenticates a browser stream request (Authorization Bearer header only; query tokens
 * are never accepted), checks session ownership and active state. No caching.
 */
export function authorizeStreamRequest(
  db: Database,
  url: URL,
  headers: Headers,
  sessionId: string,
  config: Config,
  now: Date = new Date(),
): StreamAuth {
  const token = extractBearer(new Request(url.toString(), { headers }));
  if (!token) throw new HttpError(401, "unauthorized", "Authentication required");
  const computed = hashToken(token);
  const row = db
    .query(
      `SELECT d.id AS device_id, d.user_id AS user_id, d.revoked_at AS revoked_at
       FROM devices d WHERE d.token_hash = ?`,
    )
    .get(computed) as { device_id: string; user_id: string; revoked_at: string | null } | null;
  if (!row || row.revoked_at !== null) throw new HttpError(401, "unauthorized", "Invalid or revoked token");
  const session = getBrowserSession(db, config, row.user_id, sessionId, { now });
  if (!session) throw new HttpError(404, "browser_session_not_found", "Browser session not found");
  if (session.status !== "active") throw new HttpError(410, "browser_session_inactive", `Browser session is ${session.status}`);
  return { userId: row.user_id, deviceId: row.device_id, tokenHash: computed };
}

export function closeBrowserStreams(sessionId: string, hub: StreamHub = defaultStreamHub): number {
  return hub.closeSession(sessionId, 4401, "session_revoked");
}

export function streamRateLimiter(): RateLimiter {
  return new RateLimiter(30, 1000);
}
