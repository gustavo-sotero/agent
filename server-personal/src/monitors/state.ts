import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";

export type MonitorKind = "script" | "page";

export interface MonitorView {
  id: string;
  userId: string;
  name: string;
  kind: MonitorKind;
  enabled: boolean;
  config: Record<string, any>;
  state: Record<string, unknown>;
  intervalSeconds: number;
  nextRunAt: string | null;
  lastRunAt: string | null;
  lastStatus: string | null;
  lastError: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface MonitorRow {
  id: string;
  user_id: string;
  name: string;
  kind: MonitorKind;
  enabled: number;
  config_json: string;
  state_json: string;
  interval_seconds: number;
  next_run_at: string | null;
  last_run_at: string | null;
  last_status: string | null;
  last_error: string | null;
  created_at: string;
  updated_at: string;
}

function safeParse(text: string | null, fallback: any): any {
  if (!text) return fallback;
  try {
    return JSON.parse(text);
  } catch {
    return fallback;
  }
}

export function mapMonitor(row: MonitorRow): MonitorView {
  return {
    id: row.id,
    userId: row.user_id,
    name: row.name,
    kind: row.kind,
    enabled: Boolean(row.enabled),
    config: safeParse(row.config_json, {}),
    state: safeParse(row.state_json, {}),
    intervalSeconds: Number(row.interval_seconds ?? 900),
    nextRunAt: row.next_run_at ?? null,
    lastRunAt: row.last_run_at ?? null,
    lastStatus: row.last_status ?? null,
    lastError: row.last_error ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function computeNextRun(now: Date, intervalSeconds: number): string {
  const sec = Math.max(1, Math.trunc(intervalSeconds));
  return new Date(now.getTime() + sec * 1000).toISOString();
}

function validateConfig(kind: MonitorKind, input: any): Record<string, any> {
  const config: Record<string, any> = {};
  if (input.config !== undefined) {
    if (!input.config || typeof input.config !== "object" || Array.isArray(input.config)) {
      throw new HttpError(422, "validation_error", "config must be a JSON object");
    }
    Object.assign(config, input.config);
  }
  if (input.script !== undefined) config.script = input.script;
  if (input.actions !== undefined) config.actions = input.actions;
  if (input.fireOnText !== undefined) config.fireOnText = input.fireOnText;
  if (input.message !== undefined) config.message = input.message;
  if (kind === "script") {
    if (typeof config.script !== "string" || config.script.trim() === "") {
      throw new HttpError(422, "validation_error", "script monitor requires config.script");
    }
    if (Buffer.byteLength(config.script, "utf8") > 512 * 1024) {
      throw new HttpError(413, "payload_too_large", "script exceeds 512 KiB");
    }
  } else {
    if (!Array.isArray(config.actions) || config.actions.length === 0) {
      throw new HttpError(422, "validation_error", "page monitor requires config.actions");
    }
    if (config.actions.length > 64) throw new HttpError(422, "validation_error", "at most 64 actions are allowed");
  }
  if (config.timeoutMs !== undefined) {
    if (typeof config.timeoutMs !== "number" || !Number.isFinite(config.timeoutMs) || config.timeoutMs <= 0) {
      throw new HttpError(422, "validation_error", "config.timeoutMs must be positive");
    }
    config.timeoutMs = Math.min(Math.trunc(config.timeoutMs), 120_000);
  }
  return config;
}

export interface CreateMonitorInput {
  name?: unknown;
  kind?: unknown;
  config?: unknown;
  script?: unknown;
  actions?: unknown;
  intervalSeconds?: unknown;
  enabled?: unknown;
  nextRunAt?: unknown;
}

export function createMonitor(
  db: Database,
  userId: string,
  input: CreateMonitorInput,
  now: Date = new Date(),
): MonitorView {
  const name = typeof input.name === "string" ? input.name.trim().slice(0, 200) : "";
  if (!name) throw new HttpError(422, "validation_error", "name is required");
  if (input.kind !== "script" && input.kind !== "page") {
    throw new HttpError(422, "validation_error", "kind must be script or page");
  }
  const kind = input.kind as MonitorKind;
  const config = validateConfig(kind, input);
  let intervalSeconds = 900;
  if (input.intervalSeconds !== undefined) {
    if (typeof input.intervalSeconds !== "number" || !Number.isInteger(input.intervalSeconds) || input.intervalSeconds < 1) {
      throw new HttpError(422, "validation_error", "intervalSeconds must be a positive integer");
    }
    if (input.intervalSeconds > 7 * 24 * 3600) throw new HttpError(422, "validation_error", "intervalSeconds is too large");
    intervalSeconds = input.intervalSeconds;
  }
  let enabled = true;
  if (input.enabled !== undefined) {
    if (typeof input.enabled !== "boolean") throw new HttpError(422, "validation_error", "enabled must be a boolean");
    enabled = input.enabled;
  }
  let nextRunAt = computeNextRun(now, intervalSeconds);
  if (typeof input.nextRunAt === "string" && Number.isFinite(Date.parse(input.nextRunAt))) {
    nextRunAt = new Date(input.nextRunAt).toISOString();
  }
  const id = newId("mon");
  const ts = now.toISOString();
  db.query(
    `INSERT INTO monitors (id, user_id, name, kind, enabled, config_json, state_json, interval_seconds,
       next_run_at, last_run_at, last_status, last_error, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, '{}', ?, ?, NULL, NULL, NULL, ?, ?)`,
  ).run(id, userId, name, kind, enabled ? 1 : 0, JSON.stringify(config), intervalSeconds, nextRunAt, ts, ts);
  Audit.record(db, { userId, event: "monitor.created", target: id, meta: { kind, intervalSeconds, enabled } }, now);
  return mapMonitor(db.query("SELECT * FROM monitors WHERE id = ?").get(id) as MonitorRow);
}

export function getMonitorRow(db: Database, id: string): MonitorRow | null {
  return (db.query("SELECT * FROM monitors WHERE id = ?").get(id) as MonitorRow | null) ?? null;
}

export function getMonitor(db: Database, userId: string, id: string): MonitorView | null {
  const row = db.query("SELECT * FROM monitors WHERE id = ? AND user_id = ?").get(id, userId) as MonitorRow | null;
  return row ? mapMonitor(row) : null;
}

export function listMonitors(db: Database, userId: string): MonitorView[] {
  return (db.query("SELECT * FROM monitors WHERE user_id = ? ORDER BY created_at DESC, id DESC").all(userId) as MonitorRow[]).map(
    mapMonitor,
  );
}

export function listDueMonitors(db: Database, now: Date): MonitorRow[] {
  return db
    .query(
      "SELECT * FROM monitors WHERE enabled = 1 AND (next_run_at IS NULL OR next_run_at <= ?) ORDER BY created_at ASC, id ASC",
    )
    .all(now.toISOString()) as MonitorRow[];
}

export interface UpdateMonitorInput {
  name?: unknown;
  enabled?: unknown;
  intervalSeconds?: unknown;
  config?: unknown;
  script?: unknown;
  actions?: unknown;
}

export function updateMonitor(
  db: Database,
  userId: string,
  id: string,
  input: UpdateMonitorInput,
  now: Date = new Date(),
): MonitorView {
  const row = db.query("SELECT * FROM monitors WHERE id = ? AND user_id = ?").get(id, userId) as MonitorRow | null;
  if (!row) throw new HttpError(404, "monitor_not_found", "Monitor not found");
  const current = mapMonitor(row);
  const name = input.name === undefined ? current.name : typeof input.name === "string" ? input.name.trim().slice(0, 200) : current.name;
  if (!name) throw new HttpError(422, "validation_error", "name is required");
  let enabled = current.enabled;
  if (input.enabled !== undefined) {
    if (typeof input.enabled !== "boolean") throw new HttpError(422, "validation_error", "enabled must be a boolean");
    enabled = input.enabled;
  }
  let intervalSeconds = current.intervalSeconds;
  if (input.intervalSeconds !== undefined) {
    if (typeof input.intervalSeconds !== "number" || !Number.isInteger(input.intervalSeconds) || input.intervalSeconds < 1) {
      throw new HttpError(422, "validation_error", "intervalSeconds must be a positive integer");
    }
    intervalSeconds = input.intervalSeconds;
  }
  let config = current.config;
  if (input.config !== undefined || input.script !== undefined || input.actions !== undefined) {
    config = validateConfig(current.kind, {
      config: input.config !== undefined ? input.config : current.config,
      script: input.script,
      actions: input.actions,
    });
  }
  const ts = now.toISOString();
  const nextRunAt = input.intervalSeconds !== undefined ? computeNextRun(now, intervalSeconds) : row.next_run_at;
  db.query(
    `UPDATE monitors SET name = ?, enabled = ?, config_json = ?, interval_seconds = ?, next_run_at = ?, updated_at = ?
     WHERE id = ? AND user_id = ?`,
  ).run(name, enabled ? 1 : 0, JSON.stringify(config), intervalSeconds, nextRunAt, ts, id, userId);
  Audit.record(db, { userId, event: "monitor.updated", target: id, meta: { enabled, intervalSeconds } }, now);
  return mapMonitor(db.query("SELECT * FROM monitors WHERE id = ?").get(id) as MonitorRow);
}

export function deleteMonitor(db: Database, userId: string, id: string, now: Date = new Date()): boolean {
  const row = db.query("SELECT id FROM monitors WHERE id = ? AND user_id = ?").get(id, userId);
  if (!row) return false;
  db.query("DELETE FROM monitors WHERE id = ? AND user_id = ?").run(id, userId);
  Audit.record(db, { userId, event: "monitor.deleted", target: id, meta: {} }, now);
  return true;
}

export interface RecordMonitorRunInput {
  state?: Record<string, unknown>;
  status: "ok" | "error" | string;
  error?: string | null;
  now: Date;
}

export function recordMonitorRun(db: Database, monitor: MonitorRow, input: RecordMonitorRunInput): void {
  const ts = input.now.toISOString();
  const nextRunAt = computeNextRun(input.now, Number(monitor.interval_seconds ?? 900));
  if (input.state !== undefined) {
    db.query(
      `UPDATE monitors SET state_json = ?, last_status = ?, last_error = ?, last_run_at = ?, next_run_at = ?, updated_at = ?
       WHERE id = ?`,
    ).run(JSON.stringify(input.state), input.status, input.error ?? null, ts, nextRunAt, ts, monitor.id);
  } else {
    db.query(
      `UPDATE monitors SET last_status = ?, last_error = ?, last_run_at = ?, next_run_at = ?, updated_at = ?
       WHERE id = ?`,
    ).run(input.status, input.error ?? null, ts, nextRunAt, ts, monitor.id);
  }
}
