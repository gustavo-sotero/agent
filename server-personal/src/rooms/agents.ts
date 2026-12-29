import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { gateEffect, requireGrant, type GateDeps, type GateInput, type GateResult } from "../policy/gate";
import { getRoomRow, agentCountForRoom, recordRoomSummarySync } from "./rooms";
import { ensureRoomWorkspace, roomWorkspaceDir } from "./workspace";

export interface RoomAgentView {
  id: string;
  roomId: string;
  name: string;
  role: string;
  instructions: string;
  memoryScope: string;
  model: string | null;
  status: string;
  budgetCents: number;
  costCents: number;
  tokens: number;
  turns: number;
  workspace: string;
  createdAt: string;
  updatedAt: string;
}

export function mapAgent(row: any): RoomAgentView {
  return {
    id: row.id,
    roomId: row.room_id,
    name: row.name,
    role: row.role,
    instructions: row.instructions ?? "",
    memoryScope: row.memory_scope ?? "room",
    model: row.model ?? null,
    status: row.status,
    budgetCents: Number(row.budget_cents ?? 0),
    costCents: Number(row.cost_cents ?? 0),
    tokens: Number(row.tokens ?? 0),
    turns: Number(row.turns ?? 0),
    workspace: `/data/rooms/${row.room_id}/${row.id}`,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function getAgentRow(db: Database, userId: string, roomId: string, agentId: string): any | null {
  return (
    (db.query("SELECT * FROM room_agents WHERE id = ? AND room_id = ? AND user_id = ?").get(agentId, roomId, userId) as any) ?? null
  );
}

export function listAgents(db: Database, userId: string, roomId: string): RoomAgentView[] {
  const room = getRoomRow(db, userId, roomId);
  if (!room) throw new HttpError(404, "room_not_found", "Room not found");
  return (db.query("SELECT * FROM room_agents WHERE room_id = ? AND user_id = ? ORDER BY created_at ASC, id ASC").all(roomId, userId) as any[]).map(mapAgent);
}

export function addRoomAgent(
  db: Database,
  config: Config,
  userId: string,
  roomId: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics } = {},
): RoomAgentView {
  const room = getRoomRow(db, userId, roomId);
  if (!room) throw new HttpError(404, "room_not_found", "Room not found");
  if (room.status === "closed" || room.status === "cancelled") throw new HttpError(409, "room_not_active", `Room is ${room.status}`);
  if (!input || typeof input !== "object" || Array.isArray(input)) throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  const now = opts.now ?? new Date();
  const existingCount = agentCountForRoom(db, roomId);
  const cap = Math.max(3, Math.min(4, Number(room.max_agents ?? 4)));
  if (existingCount >= cap) {
    throw new HttpError(422, "room_agent_cap", `Room agent cap (${cap}) reached; a 5th agent is not allowed`);
  }
  const name = typeof input.name === "string" ? input.name.trim().slice(0, 128) : "";
  if (!name) throw new HttpError(422, "validation_error", "name is required");
  if (input.role !== undefined && input.role !== "leader" && input.role !== "specialist") {
    throw new HttpError(422, "validation_error", "role must be leader or specialist");
  }
  const existingLeader = db.query("SELECT id FROM room_agents WHERE room_id = ? AND role = 'leader'").get(roomId) as { id: string } | null;
  let role: string;
  if (input.role === "leader") {
    if (existingLeader) throw new HttpError(409, "room_leader_exists", "Room already has a leader");
    role = "leader";
  } else if (input.role === "specialist") {
    role = "specialist";
  } else {
    role = existingLeader ? "specialist" : "leader";
  }
  const instructions = typeof input.instructions === "string" ? input.instructions.slice(0, 8000) : "";
  const memoryScopeRaw = input.memoryScope ?? input.memory_scope;
  const memoryScope = typeof memoryScopeRaw === "string" && memoryScopeRaw.trim() ? memoryScopeRaw.trim().slice(0, 64) : "room";
  const model = typeof input.model === "string" ? input.model.trim().slice(0, 128) : null;
  let budgetCents = 0;
  if (input.budgetCents !== undefined || input.budget_cents !== undefined) {
    const n = Number(input.budgetCents ?? input.budget_cents);
    if (!Number.isFinite(n) || !Number.isInteger(n) || n < 0) {
      throw new HttpError(422, "validation_error", "budgetCents must be a non-negative integer");
    }
    budgetCents = n;
  }
  if (db.query("SELECT id FROM room_agents WHERE room_id = ? AND name = ?").get(roomId, name)) {
    throw new HttpError(409, "room_agent_exists", "An agent with that name already exists in this room");
  }
  const id = newId("rag");
  const ts = now.toISOString();
  db.query(
    `INSERT INTO room_agents (id, room_id, user_id, name, role, instructions, memory_scope, model, status, budget_cents, cost_cents, tokens, turns, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'active', ?, 0, 0, 0, ?, ?)`,
  ).run(id, roomId, userId, name, role, instructions, memoryScope, model, budgetCents, ts, ts);
  ensureRoomWorkspace(config.dataDir, roomId, id);
  const fresh = getRoomRow(db, userId, roomId)!;
  recordRoomSummarySync(db, userId, fresh, now);
  Audit.record(db, { userId, event: "room.agent_added", target: id, meta: { roomId, role, memoryScope } }, now);
  opts.metrics?.inc("room_agents_added_total", { role });
  return mapAgent(getAgentRow(db, userId, roomId, id));
}

export interface UpdateAgentResult {
  ok: boolean;
  approvalRequired?: boolean;
  status: string;
  reason?: string;
  approvalId?: string;
  url?: string;
  actionHash?: string;
  agent?: RoomAgentView;
}

function isExpansion(current: any, patch: any): boolean {
  if (patch.memoryScope !== undefined && patch.memoryScope !== current.memory_scope) return true;
  if (patch.model !== undefined && patch.model !== current.model) return true;
  if (patch.role !== undefined && patch.role !== current.role) return true;
  if (patch.instructions !== undefined && patch.instructions !== current.instructions) return true;
  if (patch.budgetCents !== undefined) return true;
  return false;
}

export async function updateRoomAgent(
  db: Database,
  config: Config,
  userId: string,
  roomId: string,
  agentId: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics; gateDeps?: GateDeps; gate?: (i: GateInput) => Promise<GateResult> | GateResult } = {},
): Promise<UpdateAgentResult> {
  const row = getAgentRow(db, userId, roomId, agentId);
  if (!row) throw new HttpError(404, "room_agent_not_found", "Room agent not found");
  if (!input || typeof input !== "object" || Array.isArray(input)) throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  const now = opts.now ?? new Date();
  const patch: any = {};
  if (input.name !== undefined) {
    const name = String(input.name).trim().slice(0, 128);
    if (!name) throw new HttpError(422, "validation_error", "name is required");
    const conflict = db.query("SELECT id FROM room_agents WHERE room_id = ? AND name = ? AND id != ?").get(roomId, name, agentId);
    if (conflict) throw new HttpError(409, "room_agent_exists", "An agent with that name already exists in this room");
    patch.name = name;
  }
  if (input.instructions !== undefined) patch.instructions = String(input.instructions).slice(0, 8000);
  if (input.memoryScope !== undefined || input.memory_scope !== undefined) {
    patch.memoryScope = String(input.memoryScope ?? input.memory_scope).trim().slice(0, 64) || "room";
  }
  if (input.model !== undefined) patch.model = input.model === null ? null : String(input.model).trim().slice(0, 128);
  if (input.role !== undefined) {
    if (input.role !== "leader" && input.role !== "specialist") throw new HttpError(422, "validation_error", "role must be leader or specialist");
    patch.role = input.role;
  }
  if (input.status !== undefined) {
    if (!["active", "paused", "disabled"].includes(String(input.status))) throw new HttpError(422, "validation_error", "status is invalid");
    patch.status = String(input.status);
  } else if (typeof input.enabled === "boolean") {
    patch.status = input.enabled ? "active" : "disabled";
  }
  if (input.budgetCents !== undefined || input.budget_cents !== undefined) {
    const n = Number(input.budgetCents ?? input.budget_cents);
    if (!Number.isFinite(n) || !Number.isInteger(n) || n < 0) throw new HttpError(422, "validation_error", "budgetCents must be a non-negative integer");
    patch.budgetCents = n;
  }
  const expanding = isExpansion(row, patch);
  const grantId = typeof input.grantId === "string" ? input.grantId : typeof input.approvalId === "string" ? input.approvalId : undefined;
  if (expanding) {
    const actionData = { roomId, agentId, changes: patch };
    const gateInput: GateInput = {
      userId,
      tool: "rooms",
      action: "expand_scope",
      actionData,
      scope: "room_agent",
      target: agentId,
      context: { externalOutput: false, grantId, approvedActionHash: input.approvedActionHash ?? input.actionHash },
      forceApproval: true,
      now,
      metrics: opts.metrics,
    };
    const gate = opts.gate ? await opts.gate(gateInput) : await gateEffect(db, config, gateInput, opts.gateDeps ?? {});
    if (gate.decision !== "allow") {
      Audit.record(
        db,
        { userId, event: "room.agent_update_blocked", target: agentId, meta: { roomId, decision: gate.decision, reason: gate.reason, approvalId: gate.approvalId ?? null } },
        now,
      );
      return {
        ok: false,
        approvalRequired: gate.decision === "ask",
        status: gate.status,
        reason: gate.reason,
        approvalId: gate.approvalId,
        url: gate.url,
        actionHash: gate.actionHash,
      };
    }
    if (grantId) {
      const consumed = requireGrant(db, { grantId, actionHash: gate.actionHash ?? "", userId, now, metrics: opts.metrics });
      if (!consumed.ok) return { ok: false, status: "denied", reason: `grant_${consumed.reason ?? "invalid"}` };
    }
  }
  const next = {
    name: patch.name ?? row.name,
    role: patch.role ?? row.role,
    instructions: patch.instructions ?? row.instructions,
    memory_scope: patch.memoryScope ?? row.memory_scope,
    model: patch.model !== undefined ? patch.model : row.model,
    status: patch.status ?? row.status,
    budget_cents: patch.budgetCents !== undefined ? patch.budgetCents : Number(row.budget_cents ?? 0),
  };
  if (next.role === "leader") {
    const otherLeader = db.query("SELECT id FROM room_agents WHERE room_id = ? AND role = 'leader' AND id != ?").get(roomId, agentId);
    if (otherLeader) throw new HttpError(409, "room_leader_exists", "Room already has a leader");
  }
  if (patch.model !== undefined) {
    db.query("UPDATE rooms SET updated_at = ? WHERE id = ?").run(now.toISOString(), roomId);
  }
  db.query(
    `UPDATE room_agents SET name = ?, role = ?, instructions = ?, memory_scope = ?, model = ?, status = ?, budget_cents = ?, updated_at = ?
     WHERE id = ? AND room_id = ? AND user_id = ?`,
  ).run(next.name, next.role, next.instructions, next.memory_scope, next.model, next.status, next.budget_cents, now.toISOString(), agentId, roomId, userId);
  const fresh = getAgentRow(db, userId, roomId, agentId)!;
  const room = getRoomRow(db, userId, roomId)!;
  recordRoomSummarySync(db, userId, room, now);
  Audit.record(db, { userId, event: "room.agent_updated", target: agentId, meta: { roomId, expanding, role: next.role, status: next.status } }, now);
  opts.metrics?.inc("room_agents_updated_total");
  return { ok: true, status: "allowed", agent: mapAgent(fresh) };
}
