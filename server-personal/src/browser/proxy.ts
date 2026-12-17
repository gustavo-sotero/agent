import type { StreamHub, StreamConnection } from "./stream";
import { defaultStreamHub } from "./stream";

/** Minimal proxy helper bridging host frame messages to connected client streams. */
export function forwardHostFrame(hub: StreamHub, sessionId: string, frame: unknown): number {
  return hub.broadcast(sessionId, { type: "frame", ...(frame as object) });
}

export function registerProxyConnection(hub: StreamHub, conn: StreamConnection): () => void {
  hub.register(conn);
  return () => hub.unregister(conn);
}

export function disconnectSession(hub: StreamHub = defaultStreamHub, sessionId: string): number {
  return hub.closeSession(sessionId, 4401, "session_revoked");
}
