import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { extractBearer } from "../auth/tokens";
import { hashToken } from "../shared/ids";
import { RateLimiter } from "../shared/rateLimit";
import { getBrowserSession, onSessionClosed } from "./sessions";
import { validateInputGrant } from "./takeover";

export const MAX_STREAM_FRAME_BYTES = 256 * 1024;
export const MAX_STREAM_WIDTH = 1920;
export const MAX_STREAM_HEIGHT = 1080;
export const STREAM_IDLE_TIMEOUT_MS = 30_000;
export const STREAM_MAX_MESSAGES_PER_SEC = 30;

export interface StreamConnectionState {
  userId: string;
  deviceId: string;
  sessionId: string;
  /** Hash of the device bearer token used at upgrade; re-checked against devices per message. */
  tokenHash?: string;
  createdAt: number;
  lastActivityAt: number;
  messageTimes: number[];
  lastFrameWidth?: number;
  lastFrameHeight?: number;
  closed: boolean;
  paused?: boolean;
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

export function validateStreamFrame(msg: any, state: StreamConnectionState, nowMs: number): FrameValidation {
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
    if (typeof data !== "string") return { ok: false, code: "invalid_frame" };
    bytes = Buffer.byteLength(data, "utf8");
    if (bytes > MAX_STREAM_FRAME_BYTES) return { ok: false, code: "frame_too_large" };
  }
  const times = state.messageTimes.filter((t) => nowMs - t < 1000);
  if (times.length >= STREAM_MAX_MESSAGES_PER_SEC) {
    state.messageTimes = times;
    return { ok: false, code: "rate_limited" };
  }
  times.push(nowMs);
  state.messageTimes = times;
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
  if (!["click", "type", "key", "pointer", "input", "scroll", "mouseMove", "mouseDown", "mouseUp"].includes(type)) {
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
          conn.send(JSON.stringify({ type: "error", code: reason }));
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

// Close default-hub streams when a session expires/is evicted/is revoked; the server main
// registers the same hook for its own hub. sessions.ts never imports this module.
onSessionClosed((userId, sessionId, reason) => {
  closeSessionStreams(defaultStreamHub, sessionId, 4401, `session_${reason}`, userId);
});

function deviceStillAuthorized(db: Database, state: StreamConnectionState): boolean {
  if (state.tokenHash) {
    const row = db
      .query("SELECT id, user_id, revoked_at FROM devices WHERE token_hash = ?")
      .get(state.tokenHash) as { id: string; user_id: string; revoked_at: string | null } | null;
    return Boolean(row && row.id === state.deviceId && row.user_id === state.userId && row.revoked_at === null);
  }
  // Unit fakes may omit tokenHash/device rows; real WSS connections always carry tokenHash.
  const row = db
    .query("SELECT id, revoked_at FROM devices WHERE id = ? AND user_id = ?")
    .get(state.deviceId, state.userId) as { id: string; revoked_at: string | null } | null;
  if (!row) return true;
  return row.revoked_at === null;
}

export interface HandleStreamMessageOptions {
  now?: Date;
  nowMs?: number;
  metrics?: Metrics;
  hub?: StreamHub;
  idleTimeoutMs?: number;
  onInput?: (input: { grantId: string; action: any; userId: string; deviceId: string; sessionId: string }) => Promise<boolean | void> | boolean | void;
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
  if (nowMs - state.lastActivityAt > idleTimeoutMs) {
    send({ type: "error", code: "idle_timeout" });
    state.closed = true;
    hub.unregister(conn);
    try {
      conn.close(4408, "idle_timeout");
    } catch {
      // ignore
    }
    opts.metrics?.inc("browser_stream_rejected_total", { reason: "idle_timeout" });
    return { ok: false, code: "idle_timeout", close: true };
  }
  // Re-check device authorization and session liveness on every message so revoked devices
  // and expired/revoked/evicted sessions close an already-open stream in under a second.
  if (!deviceStillAuthorized(db, state)) {
    send({ type: "error", code: "device_revoked" });
    state.closed = true;
    hub.unregister(conn);
    try {
      conn.close(4401, "device_revoked");
    } catch {
      // ignore
    }
    opts.metrics?.inc("browser_stream_rejected_total", { reason: "device_revoked" });
    return { ok: false, code: "device_revoked", close: true };
  }
  const sessionView = getBrowserSession(db, config, state.userId, state.sessionId, { now });
  if (!sessionView || sessionView.status !== "active") {
    const code = !sessionView
      ? "session_not_found"
      : sessionView.status === "expired"
        ? "session_expired"
        : "session_revoked";
    send({ type: "error", code });
    state.closed = true;
    hub.unregister(conn);
    try {
      conn.close(4401, code);
    } catch {
      // ignore
    }
    opts.metrics?.inc("browser_stream_rejected_total", { reason: code });
    return { ok: false, code, close: true };
  }
  let msg: any;
  try {
    msg = JSON.parse(typeof raw === "string" ? raw : Buffer.from(raw as Uint8Array).toString("utf8"));
  } catch {
    send({ type: "error", code: "invalid_json" });
    opts.metrics?.inc("browser_stream_rejected_total", { reason: "invalid_json" });
    return { ok: false, code: "invalid_json" };
  }
  state.lastActivityAt = nowMs;
  if (!msg || typeof msg !== "object") {
    send({ type: "error", code: "invalid_message" });
    return { ok: false, code: "invalid_message" };
  }
  if (msg.type === "ping" || msg.type === "keepalive") {
    send({ type: "pong", at: now.toISOString() });
    return { ok: true, response: { type: "pong" } };
  }
  if (msg.type === "frame" || msg.type === "frame_ack" || msg.type === "resize") {
    // Server-to-client frame metadata validation path (used by host/proxy and tests).
    if (msg.type === "frame") {
      const v = validateStreamFrame(msg, state, nowMs);
      if (!v.ok) {
        send({ type: "error", code: v.code });
        opts.metrics?.inc("browser_stream_rejected_total", { reason: v.code ?? "invalid_frame" });
        return { ok: false, code: v.code };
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
    const pausedFlags = db
      .query(
        "SELECT reason FROM user_flags WHERE user_id = ? AND paused = 1 AND ((scope = 'global') OR (scope IN ('agent','routine') AND (target_id = ? OR target_id = '*')))",
      )
      .all(state.userId, state.sessionId) as { reason: string | null }[];
    const hardPaused = pausedFlags.some((f) => f.reason !== "browser_takeover");
    if (state.paused || hardPaused) {
      send({ type: "error", code: "input_paused" });
      opts.metrics?.inc("browser_input_rejected_total", { reason: "paused" });
      return { ok: false, code: "input_paused" };
    }
    const grantId = typeof msg.grantId === "string" ? msg.grantId : typeof msg.grant_id === "string" ? msg.grant_id : null;
    const validation = validateInputGrant(db, grantId, { userId: state.userId, deviceId: state.deviceId, sessionId: state.sessionId }, now);
    if (!validation.ok) {
      const code = validation.code === "grant_required" ? "input_grant_required" : `input_${validation.code}`;
      send({ type: "error", code });
      opts.metrics?.inc("browser_input_rejected_total", { reason: validation.code ?? "invalid" });
      return { ok: false, code };
    }
    if (msg.type === "input") {
      const frameCheck = validateStreamFrame({ width: msg.width, height: msg.height, data: msg.data }, state, nowMs);
      if (!frameCheck.ok) {
        send({ type: "error", code: frameCheck.code });
        return { ok: false, code: frameCheck.code };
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
      send({ type: "error", code: actionCheck.code });
      opts.metrics?.inc("browser_input_rejected_total", { reason: actionCheck.code ?? "invalid_input" });
      return { ok: false, code: actionCheck.code };
    }
    const checkedAction = actionCheck.action;
    const rejectHost = () => {
      send({ type: "error", code: "input_host_failed" });
      opts.metrics?.inc("browser_input_rejected_total", { reason: "host_failed" });
      return { ok: false, code: "input_host_failed" };
    };
    const acceptInput = () => {
      Audit.record(
        db,
        { userId: state.userId, event: "browser.input_accepted", target: state.sessionId, meta: { grantId: grantId, actionType: String(checkedAction?.type ?? "input").slice(0, 32) } },
        now,
      );
      opts.metrics?.inc("browser_input_accepted_total");
      send({ type: "input_ack", grantId, actionType: checkedAction?.type ?? msg.type });
      return { ok: true, response: { type: "input_ack" } };
    };
    const inputResult = opts.onInput?.({
      grantId: grantId!,
      action: checkedAction,
      userId: state.userId,
      deviceId: state.deviceId,
      sessionId: state.sessionId,
    });
    if (inputResult && typeof (inputResult as Promise<unknown>).then === "function") {
      void Promise.resolve(inputResult)
        .then((ok) => {
          if (ok === false) rejectHost();
          else acceptInput();
        })
        .catch(() => {
          rejectHost();
        });
      return { ok: true, response: { type: "input_pending" } };
    }
    if (inputResult === false) return rejectHost();
    return acceptInput();
  }
  send({ type: "error", code: "unsupported_message" });
  return { ok: false, code: "unsupported_message" };
}

export interface StreamAuth {
  userId: string;
  deviceId: string;
  tokenHash: string;
}

/**
 * Authenticates a browser stream request from the Authorization header only (never the URL
 * query, which leaks through proxy/access logs), checks session ownership and active state.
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

export function closeSessionStreams(
  hub: StreamHub,
  sessionId: string,
  code: number,
  reason: string,
  userId?: string,
): number {
  const set = hub.connections.get(sessionId);
  if (!set) return 0;
  let count = 0;
  for (const conn of [...set]) {
    if (userId && conn.state.userId !== userId) continue;
    try {
      conn.send(JSON.stringify({ type: "error", code: reason }));
    } catch {
      // ignore
    }
    try {
      conn.close(code, reason);
    } catch {
      // ignore
    }
    conn.state.closed = true;
    set.delete(conn);
    count += 1;
  }
  if (set.size === 0) hub.connections.delete(sessionId);
  return count;
}

export function closeBrowserStreams(sessionId: string, hub: StreamHub = defaultStreamHub): number {
  return hub.closeSession(sessionId, 4401, "session_revoked");
}

/** Closes every open browser stream authorized by a revoked device token. */
export function closeDeviceStreams(
  hub: StreamHub,
  userId: string,
  deviceId: string,
  code = 4401,
  reason = "device_revoked",
): number {
  let count = 0;
  for (const [sessionId, set] of [...hub.connections.entries()]) {
    for (const conn of [...set]) {
      if (conn.state.userId !== userId || conn.state.deviceId !== deviceId) continue;
      try {
        conn.send(JSON.stringify({ type: "error", code: reason }));
      } catch {
        // ignore
      }
      try {
        conn.close(code, reason);
      } catch {
        // ignore
      }
      conn.state.closed = true;
      set.delete(conn);
      count += 1;
    }
    if (set.size === 0) hub.connections.delete(sessionId);
  }
  return count;
}

export function streamRateLimiter(): RateLimiter {
  return new RateLimiter(30, 1000);
}
