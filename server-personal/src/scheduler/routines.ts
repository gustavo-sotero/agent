import type { Database } from "bun:sqlite";
import { withTransaction } from "../db/Db";
import { newId } from "../shared/ids";
import { HttpError } from "../shared/http";
import { insertChange, type NormalizedChange } from "../sync/changes";
import {
  formatSlot,
  nextSlotAfter,
  normalizeSchedule,
  parseStoredSchedule,
  type NormalizedSchedule,
} from "./slots";

export type RoutineLocation = "phone" | "server" | "auto";
export type RoutineExecutor = "model" | "script" | "http";

export interface NormalizedRoutineInput {
  routineId: string;
  name: string;
  prompt: string;
  location: RoutineLocation;
  schedule: NormalizedSchedule;
  predicate: unknown;
  enabled: boolean;
  executor: RoutineExecutor;
  payload: Record<string, unknown>;
}

export interface RoutineView {
  routineId: string;
  name: string;
  prompt: string;
  location: RoutineLocation;
  schedule: { kind: string; spec: string };
  predicate: unknown;
  enabled: boolean;
  deleted: boolean;
  executor: RoutineExecutor;
  payload: Record<string, unknown>;
  createdAt: string;
  updatedAt: string;
}

function parseJsonOrNull(text: string | null | undefined): unknown {
  if (text === null || text === undefined) return null;
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}

function parseBoolean(value: unknown, fallback: boolean): boolean {
  if (value === undefined || value === null) return fallback;
  if (typeof value === "boolean") return value;
  if (typeof value === "number") return value !== 0;
  if (typeof value === "string") {
    const v = value.trim().toLowerCase();
    if (["0", "false", "no", "off"].includes(v)) return false;
    if (["1", "true", "yes", "on"].includes(v)) return true;
  }
  return Boolean(value);
}

export function normalizeRoutineInput(raw: any, fallbackId?: string): NormalizedRoutineInput {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    throw new Error("routine definition must be an object");
  }
  const rawId = raw.routineId ?? raw.routine_id ?? raw.id ?? fallbackId;
  if (typeof rawId !== "string" && typeof rawId !== "number") throw new Error("routineId is required");
  const routineId = String(rawId).trim();
  if (!routineId || routineId.length > 128) throw new Error("routineId is required (max 128 chars)");

  const name = typeof raw.name === "string" && raw.name.trim() ? raw.name.trim().slice(0, 200) : "Routine";
  const prompt = typeof raw.prompt === "string" ? raw.prompt.slice(0, 32 * 1024) : "";

  const locRaw = raw.location === undefined || raw.location === null ? "phone" : String(raw.location).trim().toLowerCase();
  if (locRaw !== "phone" && locRaw !== "server" && locRaw !== "auto") {
    throw new Error("location must be phone, server or auto");
  }
  const location = locRaw as RoutineLocation;

  let scheduleInput = raw.schedule ?? raw.when;
  if (scheduleInput === undefined && raw.kind !== undefined && raw.spec !== undefined) {
    scheduleInput = { kind: raw.kind, spec: raw.spec };
  }
  const schedule = normalizeSchedule(scheduleInput);

  const predicate = raw.predicate ?? raw.predicates ?? null;
  const enabled = parseBoolean(raw.enabled, true);

  let executorRaw =
    raw.executor ??
    raw.executorKind ??
    (raw.action && typeof raw.action === "object" ? raw.action.kind : undefined) ??
    "model";
  let executorText = String(executorRaw).trim().toLowerCase();
  if (executorText === "agent") executorText = "model";
  if (executorText !== "model" && executorText !== "script" && executorText !== "http") {
    throw new Error("executor must be model, script or http");
  }
  const executor = executorText as RoutineExecutor;

  const payload: Record<string, unknown> =
    raw.payload && typeof raw.payload === "object" && !Array.isArray(raw.payload)
      ? { ...(raw.payload as Record<string, unknown>) }
      : {};
  // Accept the app's flat routine/payload shapes too.
  if (executor === "script") {
    const script = raw.script ?? raw.code ?? payload.script ?? payload.code;
    if (script !== undefined) payload.script = String(script);
    if (raw.args !== undefined && payload.args === undefined) payload.args = raw.args;
    if (raw.env !== undefined && payload.env === undefined) payload.env = raw.env;
    if (raw.timeoutMs !== undefined && payload.timeoutMs === undefined) payload.timeoutMs = raw.timeoutMs;
  } else if (executor === "http") {
    const url = raw.url ?? raw.httpUrl ?? payload.url;
    if (url !== undefined) payload.url = String(url);
    for (const k of ["method", "headers", "body", "timeoutMs", "maxBytes"]) {
      if (raw[k] !== undefined && payload[k] === undefined) payload[k] = raw[k];
    }
  } else {
    if (prompt === "" && typeof payload.prompt === "string") {
      // model prompt is stored in the routines column as well
    }
  }

  return {
    routineId,
    name,
    prompt,
    location,
    schedule,
    predicate,
    enabled,
    executor,
    payload,
  };
}

function scheduleSpecJson(schedule: NormalizedSchedule): string {
  return JSON.stringify({ kind: schedule.kind, spec: schedule.spec });
}

function scheduleKind(schedule: NormalizedSchedule): string {
  return schedule.kind;
}

/** Transaction-free upsert used both standalone and by sync push. */
export function upsertRoutineCore(
  db: Database,
  userId: string,
  input: NormalizedRoutineInput,
  now: Date = new Date(),
): RoutineView {
  const ts = now.toISOString();
  const scheduleJson = scheduleSpecJson(input.schedule);
  const existing = db
    .query("SELECT created_at FROM routines WHERE user_id = ? AND routine_id = ?")
    .get(userId, input.routineId) as { created_at: string } | null;
  const createdAt = existing?.created_at ?? ts;
  const predicateJson = input.predicate === null || input.predicate === undefined
    ? null
    : typeof input.predicate === "string"
      ? input.predicate
      : JSON.stringify(input.predicate);
  const payloadJson = JSON.stringify(input.payload);

  if (existing) {
    db.query(
      `UPDATE routines SET name = ?, prompt = ?, location = ?, schedule_kind = ?, schedule_spec = ?,
         schedule_json = ?, predicate = ?, enabled = ?, deleted = 0, executor = ?, executor_json = ?, updated_at = ?
       WHERE user_id = ? AND routine_id = ?`,
    ).run(
      input.name,
      input.prompt,
      input.location,
      scheduleKind(input.schedule),
      input.schedule.spec,
      scheduleJson,
      predicateJson,
      input.enabled ? 1 : 0,
      input.executor,
      payloadJson,
      ts,
      userId,
      input.routineId,
    );
  } else {
    db.query(
      `INSERT INTO routines (routine_id, user_id, name, prompt, location, schedule_kind, schedule_spec,
         schedule_json, predicate, enabled, deleted, executor, executor_json, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?)`,
    ).run(
      input.routineId,
      userId,
      input.name,
      input.prompt,
      input.location,
      scheduleKind(input.schedule),
      input.schedule.spec,
      scheduleJson,
      predicateJson,
      input.enabled ? 1 : 0,
      input.executor,
      payloadJson,
      ts,
      ts,
    );
  }

  const nextRun = input.enabled
    ? nextSlotAfter(input.schedule, now.getTime(), Date.parse(createdAt))
    : null;
  const nextRunIso = nextRun === null ? null : formatSlot(nextRun);
  const mirror = db
    .query("SELECT id FROM schedules WHERE user_id = ? AND routine_id = ? ORDER BY created_at ASC LIMIT 1")
    .get(userId, input.routineId) as { id: string } | null;
  if (mirror) {
    db.query(
      `UPDATE schedules SET kind = ?, spec = ?, enabled = ?, name = ?, location = ?, next_run_at = ?, updated_at = ?
       WHERE id = ?`,
    ).run(
      scheduleKind(input.schedule),
      scheduleJson,
      input.enabled ? 1 : 0,
      input.name,
      input.location,
      nextRunIso,
      ts,
      mirror.id,
    );
  } else {
    db.query(
      `INSERT INTO schedules (id, user_id, routine_id, kind, spec, enabled, created_at, updated_at,
         name, location, next_run_at, last_run_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)`,
    ).run(
      newId("sch"),
      userId,
      input.routineId,
      scheduleKind(input.schedule),
      scheduleJson,
      input.enabled ? 1 : 0,
      ts,
      ts,
      input.name,
      input.location,
      nextRunIso,
    );
  }
  return getRoutine(db, userId, input.routineId)!;
}

export function upsertRoutine(
  db: Database,
  userId: string,
  raw: any,
  now: Date = new Date(),
  fallbackId?: string,
): RoutineView {
  let input: NormalizedRoutineInput;
  try {
    input = normalizeRoutineInput(raw, fallbackId);
  } catch (err) {
    throw new HttpError(422, "validation_error", err instanceof Error ? err.message : String(err));
  }
  return withTransaction(db, () => upsertRoutineCore(db, userId, input, now));
}

export function deleteRoutineCore(db: Database, userId: string, routineId: string, now: Date = new Date()): boolean {
  const existing = db
    .query("SELECT routine_id FROM routines WHERE user_id = ? AND routine_id = ?")
    .get(userId, routineId);
  const ts = now.toISOString();
  if (existing) {
    db.query(
      "UPDATE routines SET deleted = 1, enabled = 0, updated_at = ? WHERE user_id = ? AND routine_id = ?",
    ).run(ts, userId, routineId);
  }
  db.query("UPDATE schedules SET enabled = 0, updated_at = ? WHERE user_id = ? AND routine_id = ?").run(
    ts,
    userId,
    routineId,
  );
  return Boolean(existing);
}

export function deleteRoutine(
  db: Database,
  userId: string,
  routineId: string,
  now: Date = new Date(),
): boolean {
  return withTransaction(db, () => deleteRoutineCore(db, userId, routineId, now));
}

export function mapRoutineRow(row: any): RoutineView {
  let schedule: { kind: string; spec: string };
  try {
    const parsed = parseStoredSchedule(row.schedule_json);
    schedule = { kind: parsed.kind, spec: parsed.spec };
  } catch {
    schedule = { kind: row.schedule_kind ?? "daily", spec: row.schedule_spec ?? "" };
  }
  const predicate = parseJsonOrNull(row.predicate);
  const payloadRaw = parseJsonOrNull(row.executor_json);
  const payload = payloadRaw && typeof payloadRaw === "object" && !Array.isArray(payloadRaw)
    ? (payloadRaw as Record<string, unknown>)
    : {};
  return {
    routineId: row.routine_id,
    name: row.name,
    prompt: row.prompt ?? "",
    location: row.location as RoutineLocation,
    schedule,
    predicate,
    enabled: Boolean(row.enabled),
    deleted: Boolean(row.deleted),
    executor: row.executor as RoutineExecutor,
    payload,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function getRoutine(db: Database, userId: string, routineId: string): RoutineView | null {
  const row = db
    .query("SELECT * FROM routines WHERE user_id = ? AND routine_id = ?")
    .get(userId, routineId) as any;
  return row ? mapRoutineRow(row) : null;
}

export function listRoutines(db: Database, userId: string, opts: { includeDeleted?: boolean } = {}): RoutineView[] {
  const rows = opts.includeDeleted
    ? (db.query("SELECT * FROM routines WHERE user_id = ? ORDER BY routine_id ASC").all(userId) as any[])
    : (db.query("SELECT * FROM routines WHERE user_id = ? AND deleted = 0 ORDER BY routine_id ASC").all(userId) as any[]);
  return rows.map(mapRoutineRow);
}

export interface PreparedRoutineChange {
  entity: "routine" | "schedule";
  changeId: string;
  deleted: boolean;
  input?: NormalizedRoutineInput;
}

export function prepareRoutineChange(change: NormalizedChange): PreparedRoutineChange | null {
  if (change.entity !== "routine" && change.entity !== "schedule") return null;
  if (change.deleted) {
    return {
      entity: change.entity,
      changeId: change.id,
      deleted: true,
    };
  }
  const payload =
    change.payload && typeof change.payload === "object" && !Array.isArray(change.payload)
      ? (change.payload as Record<string, any>)
      : {};
  let input: NormalizedRoutineInput;
  try {
    input = normalizeRoutineInput(
      { ...payload, routineId: payload.routineId ?? payload.routine_id ?? payload.id ?? change.id },
      change.id,
    );
  } catch (err) {
    throw new HttpError(422, "validation_error", err instanceof Error ? err.message : String(err));
  }
  return {
    entity: change.entity,
    changeId: String(input.routineId),
    deleted: false,
    input,
  };
}

export function applyPreparedRoutineChange(
  db: Database,
  userId: string,
  prepared: PreparedRoutineChange,
  now: Date = new Date(),
): void {
  if (prepared.deleted) {
    deleteRoutineCore(db, userId, prepared.changeId, now);
  } else if (prepared.input) {
    upsertRoutineCore(db, userId, prepared.input, now);
  }
}

export function emitRoutineChange(
  db: Database,
  userId: string,
  routine: RoutineView | null,
  routineId: string,
  deleted: boolean,
  now: Date = new Date(),
): number {
  const payload = deleted
    ? { routineId, deleted: true, enabled: false }
    : {
        routineId: routine!.routineId,
        name: routine!.name,
        prompt: routine!.prompt,
        location: routine!.location,
        schedule: routine!.schedule,
        predicate: routine!.predicate,
        enabled: routine!.enabled,
        deleted: false,
        executor: routine!.executor,
        payload: routine!.payload,
      };
  return insertChange(
    db,
    userId,
    {
      entity: "routine",
      id: routineId,
      deleted,
      stamp: now.toISOString(),
      payload,
    },
    now,
  );
}
