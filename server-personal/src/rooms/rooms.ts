import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { insertChange } from "../sync/changes";
import { ensureRoomWorkspace } from "./workspace";

export interface RoomView {
  id: string;
  title: string;
  objective: string;
  status: string;
  maxAgents: number;
  agentCount: number;
  budgetCents: number;
  spentCents: number;
  maxTurns: number;
  turnsUsed: number;
  timeLimitMs: number;
  startedAt: string | null;
  closedAt: string | null;
  createdAt: string;
  updatedAt: string;
}

export function mapRoom(row: any, agentCount?: number): RoomView {
  const count =
    agentCount !== undefined
      ? agentCount
      : 0;
  return {
    id: row.id,
    title: row.title,
    objective: row.objective ?? "",
    status: row.status,
    maxAgents: Number(row.max_agents ?? 4),
    agentCount: count,
    budgetCents: Number(row.budget_cents ?? 0),
    spentCents: Number(row.spent_cents ?? 0),
    maxTurns: Number(row.max_turns ?? 0),
    turnsUsed: Number(row.turns_used ?? 0),
    timeLimitMs: Number(row.time_limit_ms ?? 0),
    startedAt: row.started_at ?? null,
    closedAt: row.closed_at ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function agentCountForRoom(db: Database, roomId: string): number {
  const row = db.query("SELECT COUNT(*) AS n FROM room_agents WHERE room_id = ?").get(roomId) as { n: number };
  return Number(row?.n ?? 0);
}

export function roomSummarySyncPayload(db: Database, row: any, now: Date): Record<string, unknown> {
  return {
    id: row.id,
    title: row.title,
    agentCount: agentCountForRoom(db, row.id),
    maxAgents: Number(row.max_agents ?? 4),
    status: row.status,
    budgetCents: Number(row.budget_cents ?? 0),
    spentCents: Number(row.spent_cents ?? 0),
    updatedAt: now.toISOString(),
  };
}

export function recordRoomSummarySync(db: Database, userId: string, row: any, now: Date, deleted = false): void {
  try {
    insertChange(
      db,
      userId,
      {
        entity: "room_summary",
        id: row.id,
        deleted,
        stamp: now.toISOString(),
        payload: deleted
          ? { id: row.id, deleted: true, updatedAt: now.toISOString() }
          : roomSummarySyncPayload(db, row, now),
      },
      now,
    );
  } catch {
    // sync summary best-effort
  }
}

function nonNegativeInt(value: unknown, label: string, fallback: number): number {
  if (value === undefined || value === null) return fallback;
  const n = Number(value);
  if (!Number.isFinite(n) || !Number.isInteger(n) || n < 0) throw new HttpError(422, "validation_error", `${label} must be a non-negative integer`);
  return n;
}

export function createRoom(
  db: Database,
  config: Config,
  userId: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics } = {},
): RoomView {
  if (!input || typeof input !== "object" || Array.isArray(input)) throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  const now = opts.now ?? new Date();
  const titleRaw = input.title ?? input.name;
  const title = typeof titleRaw === "string" ? titleRaw.trim().slice(0, 256) : "";
  if (!title) throw new HttpError(422, "validation_error", "title is required");
  const objective = typeof input.objective === "string" ? input.objective.slice(0, 4000) : "";
  const maxAgentsRaw = input.maxAgents ?? input.max_agents ?? 4;
  const maxAgents = Number(maxAgentsRaw);
  if (!Number.isInteger(maxAgents) || maxAgents < 3 || maxAgents > 4) {
    throw new HttpError(422, "validation_error", "maxAgents must be 3 or 4 (hard cap 4)");
  }
  const budgetCents = nonNegativeInt(input.budgetCents ?? input.budget_cents, "budgetCents", 0);
  const maxTurns = nonNegativeInt(input.maxTurns ?? input.max_turns, "maxTurns", 0);
  const timeLimitMs = nonNegativeInt(input.timeLimitMs ?? input.time_limit_ms ?? input.timeLimit, "timeLimitMs", 0);
  const id = newId("room");
  const ts = now.toISOString();
  db.query(
    `INSERT INTO rooms (id, user_id, title, objective, status, max_agents, budget_cents, spent_cents, max_turns, turns_used, time_limit_ms, created_at, updated_at)
     VALUES (?, ?, ?, ?, 'active', ?, ?, 0, ?, 0, ?, ?, ?)`,
  ).run(id, userId, title, objective, maxAgents, budgetCents, maxTurns, timeLimitMs, ts, ts);
  ensureRoomWorkspace(config.dataDir, id);
  const row = db.query("SELECT * FROM rooms WHERE id = ?").get(id) as any;
  recordRoomSummarySync(db, userId, row, now);
  Audit.record(db, { userId, event: "room.created", target: id, meta: { maxAgents, budgetCents, maxTurns, timeLimitMs } }, now);
  opts.metrics?.inc("rooms_created_total");
  return mapRoom(row, 0);
}

export function getRoomRow(db: Database, userId: string, id: string): any | null {
  return (db.query("SELECT * FROM rooms WHERE id = ? AND user_id = ?").get(id, userId) as any) ?? null;
}

export function getRoom(db: Database, userId: string, id: string): RoomView | null {
  const row = getRoomRow(db, userId, id);
  return row ? mapRoom(row, agentCountForRoom(db, id)) : null;
}

export function listRooms(db: Database, userId: string): RoomView[] {
  const rows = db.query("SELECT * FROM rooms WHERE user_id = ? ORDER BY created_at DESC, id DESC").all(userId) as any[];
  return rows.map((row) => mapRoom(row, agentCountForRoom(db, row.id)));
}

export function pauseRoom(
  db: Database,
  userId: string,
  roomId: string,
  opts: { now?: Date; metrics?: Metrics; dispatcher?: { cancelJob?: (jobId: string, o?: any) => Promise<any> }; hostCancel?: (jobId: string) => Promise<any> } = {},
): RoomView {
  const now = opts.now ?? new Date();
  const row = getRoomRow(db, userId, roomId);
  if (!row) throw new HttpError(404, "room_not_found", "Room not found");
  if (row.status === "closed" || row.status === "cancelled") throw new HttpError(409, "room_not_active", `Room is ${row.status}`);
  db.query("UPDATE rooms SET status = 'paused', updated_at = ? WHERE id = ? AND user_id = ?").run(now.toISOString(), roomId, userId);
  const fresh = getRoomRow(db, userId, roomId)!;
  recordRoomSummarySync(db, userId, fresh, now);
  Audit.record(db, { userId, event: "room.paused", target: roomId, meta: {} }, now);
  opts.metrics?.inc("rooms_paused_total");
  return mapRoom(fresh, agentCountForRoom(db, roomId));
}

export function resumeRoom(
  db: Database,
  userId: string,
  roomId: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): RoomView {
  const now = opts.now ?? new Date();
  const row = getRoomRow(db, userId, roomId);
  if (!row) throw new HttpError(404, "room_not_found", "Room not found");
  if (row.status === "closed" || row.status === "cancelled") throw new HttpError(409, "room_not_active", `Room is ${row.status}`);
  db.query("UPDATE rooms SET status = 'active', updated_at = ? WHERE id = ? AND user_id = ?").run(now.toISOString(), roomId, userId);
  const fresh = getRoomRow(db, userId, roomId)!;
  recordRoomSummarySync(db, userId, fresh, now);
  Audit.record(db, { userId, event: "room.resumed", target: roomId, meta: {} }, now);
  opts.metrics?.inc("rooms_resumed_total");
  return mapRoom(fresh, agentCountForRoom(db, roomId));
}

export function cancelRoom(
  db: Database,
  userId: string,
  roomId: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): RoomView {
  const now = opts.now ?? new Date();
  const row = getRoomRow(db, userId, roomId);
  if (!row) throw new HttpError(404, "room_not_found", "Room not found");
  db.query("UPDATE rooms SET status = 'cancelled', closed_at = COALESCE(closed_at, ?), updated_at = ? WHERE id = ? AND user_id = ?").run(
    now.toISOString(),
    now.toISOString(),
    roomId,
    userId,
  );
  const fresh = getRoomRow(db, userId, roomId)!;
  recordRoomSummarySync(db, userId, fresh, now);
  Audit.record(db, { userId, event: "room.cancelled", target: roomId, meta: {} }, now);
  opts.metrics?.inc("rooms_cancelled_total");
  return mapRoom(fresh, agentCountForRoom(db, roomId));
}

import { abortRoomRun } from "./active";

export function closeRoom(
  db: Database,
  userId: string,
  roomId: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): RoomView {
  const now = opts.now ?? new Date();
  const row = getRoomRow(db, userId, roomId);
  if (!row) throw new HttpError(404, "room_not_found", "Room not found");
  abortRoomRun(roomId, "room_closed");
  db.query("UPDATE rooms SET status = 'closed', closed_at = COALESCE(closed_at, ?), updated_at = ? WHERE id = ? AND user_id = ?").run(
    now.toISOString(),
    now.toISOString(),
    roomId,
    userId,
  );
  const fresh = getRoomRow(db, userId, roomId)!;
  recordRoomSummarySync(db, userId, fresh, now);
  Audit.record(db, { userId, event: "room.closed", target: roomId, meta: { retentionDays: 90 } }, now);
  return mapRoom(fresh, agentCountForRoom(db, roomId));
}

export function updateRoom(
  db: Database,
  config: Config,
  userId: string,
  roomId: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics; gateDeps?: any } = {},
): RoomView {
  const row = getRoomRow(db, userId, roomId);
  if (!row) throw new HttpError(404, "room_not_found", "Room not found");
  if (!input || typeof input !== "object") throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  const now = opts.now ?? new Date();
  let maxAgents = Number(row.max_agents);
  if (input.maxAgents !== undefined || input.max_agents !== undefined) {
    const n = Number(input.maxAgents ?? input.max_agents);
    if (!Number.isInteger(n) || n < 3 || n > 4) throw new HttpError(422, "validation_error", "maxAgents must be 3 or 4");
    if (n < agentCountForRoom(db, roomId)) throw new HttpError(409, "room_agent_cap", "Cannot lower maxAgents below current agent count");
    if (n > maxAgents) maxAgents = n;
    else maxAgents = n;
  }
  const budgetCents = input.budgetCents !== undefined || input.budget_cents !== undefined
    ? nonNegativeInt(input.budgetCents ?? input.budget_cents, "budgetCents", Number(row.budget_cents))
    : Number(row.budget_cents);
  const maxTurns = input.maxTurns !== undefined || input.max_turns !== undefined
    ? nonNegativeInt(input.maxTurns ?? input.max_turns, "maxTurns", Number(row.max_turns))
    : Number(row.max_turns);
  const timeLimitMs = input.timeLimitMs !== undefined || input.time_limit_ms !== undefined
    ? nonNegativeInt(input.timeLimitMs ?? input.time_limit_ms, "timeLimitMs", Number(row.time_limit_ms))
    : Number(row.time_limit_ms);
  const titleRaw = input.title ?? input.name;
  const title = titleRaw !== undefined ? String(titleRaw).trim().slice(0, 256) : row.title;
  if (!title) throw new HttpError(422, "validation_error", "title is required");
  const objective = input.objective !== undefined ? String(input.objective).slice(0, 4000) : row.objective;
  db.query(
    "UPDATE rooms SET title = ?, objective = ?, max_agents = ?, budget_cents = ?, max_turns = ?, time_limit_ms = ?, updated_at = ? WHERE id = ? AND user_id = ?",
  ).run(title, objective, maxAgents, budgetCents, maxTurns, timeLimitMs, now.toISOString(), roomId, userId);
  const fresh = getRoomRow(db, userId, roomId)!;
  recordRoomSummarySync(db, userId, fresh, now);
  return mapRoom(fresh, agentCountForRoom(db, roomId));
}

export function deleteRoom(db: Database, userId: string, roomId: string, now: Date = new Date()): boolean {
  const row = getRoomRow(db, userId, roomId);
  if (!row) return false;
  abortRoomRun(roomId, "room_deleted");
  db.query("DELETE FROM rooms WHERE id = ? AND user_id = ?").run(roomId, userId);
  recordRoomSummarySync(db, userId, row, now, true);
  try {
    const { purgeDerivativesForTargets } = require("../sync/derivatives");
    purgeDerivativesForTargets(db, userId, [{ entity: "room_summary", id: roomId }]);
  } catch {
    // derivative cleanup best-effort
  }
  Audit.record(db, { userId, event: "room.deleted", target: roomId, meta: {} }, now);
  return true;
}
