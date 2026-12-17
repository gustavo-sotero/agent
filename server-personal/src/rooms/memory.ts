import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { getAgentRow } from "./agents";

export function memoryNamespace(roomId: string, agentId: string): string {
  return `room:${roomId}:agent:${agentId}`;
}

export function setAgentMemory(
  db: Database,
  userId: string,
  roomId: string,
  agentId: string,
  key: string,
  value: string,
  now: Date = new Date(),
): { namespace: string; key: string; value: string; updatedAt: string } {
  if (!getAgentRow(db, userId, roomId, agentId)) throw new HttpError(404, "room_agent_not_found", "Room agent not found");
  if (typeof key !== "string" || !/^[A-Za-z0-9_.:-]{1,128}$/.test(key)) throw new HttpError(422, "validation_error", "key is invalid");
  if (typeof value !== "string" || value.length > 16_000) throw new HttpError(422, "validation_error", "value is invalid");
  const ts = now.toISOString();
  db.query(
    `INSERT INTO room_agent_memory (room_id, agent_id, user_id, key, value, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(room_id, agent_id, key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at`,
  ).run(roomId, agentId, userId, key, value, ts, ts);
  return { namespace: memoryNamespace(roomId, agentId), key, value, updatedAt: ts };
}

export function getAgentMemory(db: Database, userId: string, roomId: string, agentId: string, key: string): string | null {
  if (!getAgentRow(db, userId, roomId, agentId)) return null;
  const row = db.query("SELECT value FROM room_agent_memory WHERE room_id = ? AND agent_id = ? AND user_id = ? AND key = ?").get(
    roomId,
    agentId,
    userId,
    key,
  ) as { value: string } | null;
  return row?.value ?? null;
}

/** Returns only this agent's isolated namespace; no cross-room or cross-agent memory. */
export function listAgentMemory(db: Database, userId: string, roomId: string, agentId: string): Record<string, string> {
  if (!getAgentRow(db, userId, roomId, agentId)) return {};
  const rows = db.query("SELECT key, value FROM room_agent_memory WHERE room_id = ? AND agent_id = ? AND user_id = ? ORDER BY key ASC").all(
    roomId,
    agentId,
    userId,
  ) as { key: string; value: string }[];
  const out: Record<string, string> = {};
  for (const row of rows) out[row.key] = row.value;
  return out;
}
