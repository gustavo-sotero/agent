import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { newId, sha256Hex } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { getRoomRow } from "./rooms";
import { getAgentRow } from "./agents";

export interface RoomMessageView {
  id: string;
  roomId: string;
  senderType: string;
  senderAgentId: string | null;
  channel: string;
  content: string;
  meta: unknown;
  createdAt: string;
  duplicate?: boolean;
}

export function mapMessage(row: any): RoomMessageView {
  return {
    id: row.id,
    roomId: row.room_id,
    senderType: row.sender_type,
    senderAgentId: row.sender_agent_id ?? null,
    channel: row.channel,
    content: row.content,
    meta: (() => {
      try {
        return JSON.parse(row.meta_json ?? "{}");
      } catch {
        return {};
      }
    })(),
    createdAt: row.created_at,
  };
}

function markDuplicate<T extends object>(view: T): T {
  Object.defineProperty(view, "duplicate", { value: true, enumerable: false, configurable: true });
  return view;
}

export function appendRoomMessage(
  db: Database,
  userId: string,
  roomId: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics; idempotencyKey?: string | null } = {},
): RoomMessageView {
  const room = getRoomRow(db, userId, roomId);
  if (!room) throw new HttpError(404, "room_not_found", "Room not found");
  if (room.status === "closed" || room.status === "cancelled") throw new HttpError(409, "room_not_active", `Room is ${room.status}`);
  if (!input || typeof input !== "object" || Array.isArray(input)) throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  const rawKey =
    typeof input.idempotencyKey === "string" && input.idempotencyKey.trim()
      ? input.idempotencyKey
      : typeof input.idempotency_key === "string" && input.idempotency_key.trim()
        ? input.idempotency_key
        : typeof opts.idempotencyKey === "string" && opts.idempotencyKey.trim()
          ? opts.idempotencyKey
          : "";
  const idempotencyKey = rawKey.trim();
  if (idempotencyKey.length > 256) throw new HttpError(422, "validation_error", "idempotencyKey is too long");
  if (idempotencyKey) {
    const existing = db.query("SELECT * FROM room_messages WHERE id = ? AND room_id = ? AND user_id = ?").get(
      `rmsg_${sha256Hex(`room_message:${userId}:${roomId}:${idempotencyKey}`).slice(0, 32)}`,
      roomId,
      userId,
    ) as any;
    if (existing) return markDuplicate(mapMessage(existing));
  }
  const content = typeof input.content === "string" ? input.content : typeof input.text === "string" ? input.text : "";
  if (!content.trim()) throw new HttpError(422, "validation_error", "content is required");
  if (content.length > 20_000) throw new HttpError(413, "payload_too_large", "content is too large");
  const senderType = ["user", "agent", "system"].includes(input.senderType) ? input.senderType : input.senderAgentId || input.sender_agent_id ? "agent" : "user";
  const senderAgentId = typeof input.senderAgentId === "string" ? input.senderAgentId : typeof input.sender_agent_id === "string" ? input.sender_agent_id : null;
  const channel = typeof input.channel === "string" && input.channel.trim() ? input.channel.trim().slice(0, 64) : "room";
  if (senderType === "agent") {
    if (!senderAgentId) throw new HttpError(422, "validation_error", "senderAgentId is required for agent messages");
    const agent = getAgentRow(db, userId, roomId, senderAgentId);
    if (!agent) throw new HttpError(422, "validation_error", "sender agent does not belong to this room");
    if (channel !== "room") {
      // Specialists (and agents in general) only communicate through the room channel.
      if (agent.role === "specialist") {
        throw new HttpError(403, "specialist_room_channel_only", "Specialist agents can only send messages to the room channel");
      }
      if (!["room"].includes(channel)) {
        throw new HttpError(403, "agent_room_channel_only", "Agents can only send messages to the room channel");
      }
    }
  } else if (!["room", "user", "system"].includes(channel)) {
    throw new HttpError(422, "validation_error", "channel is invalid");
  }
  const now = opts.now ?? new Date();
  const id = idempotencyKey
    ? `rmsg_${sha256Hex(`room_message:${userId}:${roomId}:${idempotencyKey}`).slice(0, 32)}`
    : newId("rmsg");
  const ts = now.toISOString();
  const meta = input.meta && typeof input.meta === "object" ? input.meta : {};
  try {
    db.query(
      "INSERT INTO room_messages (id, room_id, user_id, sender_type, sender_agent_id, channel, content, meta_json, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
    ).run(id, roomId, userId, senderType, senderAgentId, channel, content, JSON.stringify(meta), ts);
  } catch (err: any) {
    if (idempotencyKey && String(err?.message ?? err).toLowerCase().includes("unique")) {
      const raced = db.query("SELECT * FROM room_messages WHERE id = ? AND room_id = ? AND user_id = ?").get(id, roomId, userId) as any;
      if (raced) return markDuplicate(mapMessage(raced));
    }
    throw err;
  }
  const row = db.query("SELECT * FROM room_messages WHERE id = ?").get(id) as any;
  Audit.record(db, { userId, event: "room.message_appended", target: roomId, meta: { messageId: id, senderType, senderAgentId, channel } }, now);
  opts.metrics?.inc("room_messages_total", { sender: senderType, channel });
  return mapMessage(row);
}

export function listRoomMessages(db: Database, userId: string, roomId: string, opts: { limit?: number; channel?: string } = {}): RoomMessageView[] {
  const room = getRoomRow(db, userId, roomId);
  if (!room) throw new HttpError(404, "room_not_found", "Room not found");
  const limit = Math.max(1, Math.min(500, opts.limit ?? 200));
  const rows = opts.channel
    ? (db.query("SELECT * FROM room_messages WHERE room_id = ? AND user_id = ? AND channel = ? ORDER BY created_at ASC, id ASC LIMIT ?").all(roomId, userId, opts.channel, limit) as any[])
    : (db.query("SELECT * FROM room_messages WHERE room_id = ? AND user_id = ? ORDER BY created_at ASC, id ASC LIMIT ?").all(roomId, userId, limit) as any[]);
  return rows.map(mapMessage);
}
