import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { newId, sha256Hex } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { getRoomRow } from "./rooms";
import { getAgentRow } from "./agents";

export interface RoomTaskView {
  id: string;
  roomId: string;
  title: string;
  description: string;
  ownerAgentId: string;
  status: string;
  parentTaskId: string | null;
  createdByAgentId: string | null;
  result: string | null;
  createdAt: string;
  updatedAt: string;
  duplicate?: boolean;
}

export function mapTask(row: any): RoomTaskView {
  return {
    id: row.id,
    roomId: row.room_id,
    title: row.title,
    description: row.description ?? "",
    ownerAgentId: row.owner_agent_id,
    status: row.status,
    parentTaskId: row.parent_task_id ?? null,
    createdByAgentId: row.created_by_agent_id ?? null,
    result: row.result ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

function markDuplicate<T extends object>(view: T): T {
  Object.defineProperty(view, "duplicate", { value: true, enumerable: false, configurable: true });
  return view;
}

export function createRoomTask(
  db: Database,
  userId: string,
  roomId: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics; allowAnyOwner?: boolean; idempotencyKey?: string | null } = {},
): RoomTaskView {
  const room = getRoomRow(db, userId, roomId);
  if (!room) throw new HttpError(404, "room_not_found", "Room not found");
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
  const id = idempotencyKey
    ? `rt_${sha256Hex(`room_task:${userId}:${roomId}:${idempotencyKey}`).slice(0, 32)}`
    : newId("rt");
  if (idempotencyKey) {
    const existing = db.query("SELECT * FROM room_tasks WHERE id = ? AND room_id = ? AND user_id = ?").get(id, roomId, userId) as any;
    if (existing) return markDuplicate(mapTask(existing));
  }
  const title = typeof input.title === "string" ? input.title.trim().slice(0, 256) : typeof input.description === "string" ? input.description.trim().slice(0, 256) : "";
  if (!title) throw new HttpError(422, "validation_error", "title is required");
  const description = typeof input.description === "string" ? input.description.slice(0, 8000) : "";
  // A task has exactly one owner; reject multiple-owner payloads.
  const ownerCandidates = [input.ownerAgentId, input.owner_agent_id, input.ownerId, input.owner, input.agentId, input.agent_id, input.assignee].filter(
    (v) => v !== undefined && v !== null && v !== "",
  );
  if (Array.isArray(input.owners) && input.owners.length > 1) throw new HttpError(422, "validation_error", "A task can have only one unique owner");
  if (ownerCandidates.some((v) => Array.isArray(v) && v.length > 1)) throw new HttpError(422, "validation_error", "A task can have only one unique owner");
  let ownerRaw: unknown = ownerCandidates[0];
  if (Array.isArray(ownerRaw)) ownerRaw = ownerRaw[0];
  if (typeof ownerRaw !== "string" || !ownerRaw.trim()) {
    throw new HttpError(422, "validation_error", "ownerAgentId is required (a task has exactly one owner)");
  }
  let owner = getAgentRow(db, userId, roomId, ownerRaw.trim());
  if (!owner) {
    // Allow owner by agent name for model/API convenience.
    owner = db.query("SELECT * FROM room_agents WHERE room_id = ? AND user_id = ? AND name = ?").get(roomId, userId, ownerRaw.trim()) as any;
  }
  if (!owner) throw new HttpError(422, "validation_error", "ownerAgentId does not belong to this room");
  const now = opts.now ?? new Date();
  const ts = now.toISOString();
  try {
    db.query(
      `INSERT INTO room_tasks (id, room_id, user_id, title, description, owner_agent_id, status, parent_task_id, created_by_agent_id, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, 'assigned', ?, ?, ?, ?)`,
    ).run(
      id,
      roomId,
      userId,
      title,
      description,
      owner.id,
      typeof input.parentTaskId === "string" ? input.parentTaskId : null,
      typeof input.createdByAgentId === "string" ? input.createdByAgentId : null,
      ts,
      ts,
    );
  } catch (err: any) {
    if (idempotencyKey && String(err?.message ?? err).toLowerCase().includes("unique")) {
      const raced = db.query("SELECT * FROM room_tasks WHERE id = ? AND room_id = ? AND user_id = ?").get(id, roomId, userId) as any;
      if (raced) return markDuplicate(mapTask(raced));
    }
    throw err;
  }
  const row = db.query("SELECT * FROM room_tasks WHERE id = ?").get(id) as any;
  Audit.record(db, { userId, event: "room.task_assigned", target: id, meta: { roomId, ownerAgentId: owner.id } }, now);
  opts.metrics?.inc("room_tasks_created_total");
  return mapTask(row);
}

export function listRoomTasks(db: Database, userId: string, roomId: string): RoomTaskView[] {
  const room = getRoomRow(db, userId, roomId);
  if (!room) throw new HttpError(404, "room_not_found", "Room not found");
  return (db.query("SELECT * FROM room_tasks WHERE room_id = ? AND user_id = ? ORDER BY created_at ASC, id ASC").all(roomId, userId) as any[]).map(mapTask);
}

export function updateRoomTask(
  db: Database,
  userId: string,
  roomId: string,
  taskId: string,
  input: any,
  opts: { now?: Date } = {},
): RoomTaskView {
  const row = db.query("SELECT * FROM room_tasks WHERE id = ? AND room_id = ? AND user_id = ?").get(taskId, roomId, userId) as any;
  if (!row) throw new HttpError(404, "room_task_not_found", "Room task not found");
  const now = opts.now ?? new Date();
  let ownerId = row.owner_agent_id;
  const ownerRaw = input?.ownerAgentId ?? input?.owner_agent_id ?? input?.ownerId;
  if (ownerRaw !== undefined) {
    if (Array.isArray(ownerRaw)) throw new HttpError(422, "validation_error", "A task can have only one unique owner");
    const owner = getAgentRow(db, userId, roomId, String(ownerRaw));
    if (!owner) throw new HttpError(422, "validation_error", "ownerAgentId does not belong to this room");
    ownerId = owner.id;
  }
  const status = input?.status !== undefined ? String(input.status) : row.status;
  if (!["assigned", "in_progress", "done", "blocked", "cancelled"].includes(status)) throw new HttpError(422, "validation_error", "status is invalid");
  const result = input?.result !== undefined ? String(input.result).slice(0, 8000) : row.result;
  db.query("UPDATE room_tasks SET owner_agent_id = ?, status = ?, result = ?, updated_at = ? WHERE id = ? AND room_id = ? AND user_id = ?").run(
    ownerId,
    status,
    result,
    now.toISOString(),
    taskId,
    roomId,
    userId,
  );
  return mapTask(db.query("SELECT * FROM room_tasks WHERE id = ?").get(taskId));
}
