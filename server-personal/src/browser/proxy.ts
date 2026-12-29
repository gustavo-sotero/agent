import type { StreamConnection, StreamConnectionState, StreamHub } from "./stream";
import { defaultStreamHub, streamErrorMessage, validateStreamFrame } from "./stream";
import type { Metrics } from "../observability/metrics";

/**
 * Internal agent-host browser proxy bridge. Host proxies are not client streams (they
 * never receive broadcast frames); they are registered per session so host frames can
 * be validated/forwarded to connected client streams and validated client input can be
 * forwarded to the host that owns the browser page.
 */
const hostProxies = new WeakMap<StreamHub, Map<string, Set<StreamConnection>>>();

function hostMap(hub: StreamHub): Map<string, Set<StreamConnection>> {
  let map = hostProxies.get(hub);
  if (!map) {
    map = new Map();
    hostProxies.set(hub, map);
  }
  return map;
}

/** Registers an internal host proxy connection for a session. Returns an idempotent unregister. */
export function registerProxyConnection(hub: StreamHub, conn: StreamConnection): () => void {
  const map = hostMap(hub);
  const sessionId = conn.state.sessionId;
  let set = map.get(sessionId);
  if (!set) {
    set = new Set();
    map.set(sessionId, set);
  }
  set.add(conn);
  let active = true;
  return () => {
    if (!active) return;
    active = false;
    const current = map.get(sessionId);
    if (!current) return;
    current.delete(conn);
    if (current.size === 0) map.delete(sessionId);
  };
}

export function hasHostProxy(hub: StreamHub, sessionId: string): boolean {
  const set = hostMap(hub).get(sessionId);
  return Boolean(set && set.size > 0);
}

/** Minimal proxy helper bridging validated host frame messages to connected client streams. */
export function forwardHostFrame(hub: StreamHub, sessionId: string, frame: unknown): number {
  return hub.broadcast(sessionId, { type: "frame", ...(frame as object) });
}

export interface HostInputForward {
  grantId: string;
  action: any;
  userId: string;
  deviceId: string;
  sessionId: string;
}

export interface HostInputResult {
  ok: boolean;
  code?: string;
  delivered: number;
}

/**
 * Forwards a validated takeover input action to the registered host proxy. Fails explicitly
 * with input_stream_unavailable when no live host proxy is connected for the session.
 */
export function forwardInputToHostProxy(
  hub: StreamHub,
  sessionId: string,
  input: HostInputForward,
): HostInputResult {
  const set = hostMap(hub).get(sessionId);
  if (!set || set.size === 0) return { ok: false, code: "input_stream_unavailable", delivered: 0 };
  const payload = JSON.stringify({
    type: "input",
    grantId: input.grantId,
    action: input.action,
    userId: input.userId,
    deviceId: input.deviceId,
    sessionId: input.sessionId,
  });
  let delivered = 0;
  for (const conn of [...set]) {
    if (conn.state.closed) continue;
    try {
      conn.send(payload);
      delivered += 1;
    } catch {
      // A broken host connection must not make the client believe input was delivered.
    }
  }
  if (delivered === 0) return { ok: false, code: "input_stream_unavailable", delivered: 0 };
  return { ok: true, delivered };
}

export interface HostProxyMessageResult {
  ok: boolean;
  code?: string;
  delivered?: number;
}

/**
 * Handles one JSON message from the internal host browser proxy WebSocket. Only validated
 * stream frames are broadcast to client streams; pings are acknowledged.
 */
export function handleHostProxyMessage(
  conn: StreamConnection,
  raw: string | Uint8Array | Buffer,
  opts: { hub: StreamHub; nowMs?: number; metrics?: Metrics },
): HostProxyMessageResult {
  const nowMs = opts.nowMs ?? Date.now();
  const state: StreamConnectionState = conn.state;
  const send = (payload: unknown) => {
    try {
      conn.send(JSON.stringify(payload));
    } catch {
      // host gone
    }
  };
  if (state.closed) return { ok: false, code: "closed" };
  let msg: any;
  try {
    msg = JSON.parse(typeof raw === "string" ? raw : Buffer.from(raw as Uint8Array).toString("utf8"));
  } catch {
    send({ type: "error", code: "invalid_json", message: streamErrorMessage("invalid_json") });
    opts.metrics?.inc("browser_stream_rejected_total", { reason: "invalid_json" });
    return { ok: false, code: "invalid_json" };
  }
  state.lastActivityAt = nowMs;
  if (!msg || typeof msg !== "object" || Array.isArray(msg)) {
    send({ type: "error", code: "invalid_message", message: streamErrorMessage("invalid_message") });
    return { ok: false, code: "invalid_message" };
  }
  if (msg.type === "ping" || msg.type === "keepalive") {
    send({ type: "pong" });
    return { ok: true };
  }
  if (msg.type === "frame") {
    const frameInput = msg.frame && typeof msg.frame === "object" && !Array.isArray(msg.frame) ? msg.frame : msg;
    const validated = validateStreamFrame(frameInput, state, nowMs);
    if (!validated.ok || !validated.frame) {
      const code = validated.code ?? "invalid_frame";
      send({ type: "error", code, message: streamErrorMessage(code) });
      opts.metrics?.inc("browser_stream_rejected_total", { reason: code });
      return { ok: false, code };
    }
    state.lastFrameWidth = validated.frame.width;
    state.lastFrameHeight = validated.frame.height;
    const delivered = forwardHostFrame(opts.hub, state.sessionId, validated.frame);
    opts.metrics?.inc("browser_stream_frames_total", {
      source: "host",
      compressed: String(Boolean(validated.frame.compressed)),
    });
    send({ type: "frame_ack", bytes: validated.frame.bytes, delivered });
    return { ok: true, delivered };
  }
  send({ type: "error", code: "unsupported_message", message: streamErrorMessage("unsupported_message") });
  return { ok: false, code: "unsupported_message" };
}

/** Closes client streams and internal host proxy connections for a revoked session. */
export function disconnectSession(hub: StreamHub = defaultStreamHub, sessionId: string): number {
  const map = hostMap(hub);
  const proxies = map.get(sessionId);
  const closedClients = hub.closeSession(sessionId, 4401, "session_revoked");
  if (proxies) {
    for (const conn of [...proxies]) {
      try {
        conn.send(JSON.stringify({ type: "error", code: "session_revoked", message: streamErrorMessage("session_revoked") }));
      } catch {
        // ignore
      }
      try {
        conn.close(4401, "session_revoked");
      } catch {
        // ignore
      }
      conn.state.closed = true;
    }
    map.delete(sessionId);
  }
  return closedClients;
}
