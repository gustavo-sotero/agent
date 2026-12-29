import type { Database } from "bun:sqlite";
import { withTransaction } from "../db/Db";
import { newId } from "../shared/ids";
import type { Metrics } from "../observability/metrics";
import { isPaused } from "../policy/killswitch";

export type JobState = "queued" | "running" | "done" | "failed" | "cancelled";

export const JOB_STATES: JobState[] = ["queued", "running", "done", "failed", "cancelled"];
export const DEFAULT_MAX_ATTEMPTS = 3;
export const DEFAULT_RETRY_BACKOFF_MS = 5000;
export const DEFAULT_STALE_MS = 60_000;

export interface JobRecord {
  id: string;
  userId: string;
  kind: string;
  idempotencyKey: string;
  state: JobState;
  payload: unknown;
  result: unknown;
  error: string | null;
  attempts: number;
  maxAttempts: number;
  deadLetter: boolean;
  createdAt: string;
  updatedAt: string;
  startedAt: string | null;
  endedAt: string | null;
  heartbeatAt: string | null;
  notBefore: string | null;
}

export interface EnqueueJobInput {
  userId: string;
  kind: string;
  idempotencyKey: string;
  payload?: unknown;
  maxAttempts?: number;
  now?: Date;
  metrics?: Metrics;
}

function parseJsonOrNull(text: string | null | undefined): unknown {
  if (text === null || text === undefined) return null;
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}

export function mapJobRow(row: any): JobRecord {
  return {
    id: row.id,
    userId: row.user_id,
    kind: row.kind,
    idempotencyKey: row.idempotency_key,
    state: row.state,
    payload: parseJsonOrNull(row.payload),
    result: parseJsonOrNull(row.result),
    error: row.error ?? null,
    attempts: Number(row.attempts ?? 0),
    maxAttempts: Number(row.max_attempts ?? DEFAULT_MAX_ATTEMPTS),
    deadLetter: Boolean(row.dead_letter),
    createdAt: row.created_at,
    updatedAt: row.updated_at,
    startedAt: row.started_at ?? null,
    endedAt: row.ended_at ?? null,
    heartbeatAt: row.heartbeat_at ?? null,
    notBefore: row.not_before ?? null,
  };
}

export function normalizeIdempotencyKey(key: unknown): string {
  if (typeof key !== "string" || key.trim() === "") throw new Error("idempotencyKey is required");
  const trimmed = key.trim();
  if (trimmed.length > 256) throw new Error("idempotencyKey is too long");
  return trimmed;
}

export function getJob(db: Database, id: string, userId?: string): JobRecord | null {
  const row = userId
    ? (db.query("SELECT * FROM jobs WHERE id = ? AND user_id = ?").get(id, userId) as any)
    : (db.query("SELECT * FROM jobs WHERE id = ?").get(id) as any);
  return row ? mapJobRow(row) : null;
}

export function findJobByIdempotencyKey(db: Database, userId: string, key: string): JobRecord | null {
  const row = db.query("SELECT * FROM jobs WHERE user_id = ? AND idempotency_key = ?").get(userId, key) as any;
  return row ? mapJobRow(row) : null;
}

export interface EnqueueResult {
  job: JobRecord;
  existing: boolean;
}

/** Transaction-safe insert; callers that already hold a write transaction should use this. */
export function enqueueJobTx(db: Database, input: EnqueueJobInput): EnqueueResult {
  const key = normalizeIdempotencyKey(input.idempotencyKey);
  if (!input.userId) throw new Error("userId is required");
  if (!input.kind || typeof input.kind !== "string") throw new Error("job kind is required");
  const existing = findJobByIdempotencyKey(db, input.userId, key);
  if (existing) return { job: existing, existing: true };
  const now = input.now ?? new Date();
  const ts = now.toISOString();
  const id = newId("job");
  const maxAttempts = Math.max(1, Math.min(10, Math.trunc(input.maxAttempts ?? DEFAULT_MAX_ATTEMPTS)));
  try {
    db.query(
      `INSERT INTO jobs (id, user_id, kind, idempotency_key, state, payload, result, error, attempts,
         max_attempts, dead_letter, created_at, updated_at, started_at, ended_at, heartbeat_at, not_before)
       VALUES (?, ?, ?, ?, 'queued', ?, NULL, NULL, 0, ?, 0, ?, ?, NULL, NULL, NULL, NULL)`,
    ).run(
      id,
      input.userId,
      input.kind,
      key,
      input.payload === undefined ? null : JSON.stringify(input.payload),
      maxAttempts,
      ts,
      ts,
    );
  } catch (err: any) {
    // Another writer inserted the same idempotency key concurrently.
    if (String(err?.message ?? err).toLowerCase().includes("unique")) {
      const raced = findJobByIdempotencyKey(db, input.userId, key);
      if (raced) return { job: raced, existing: true };
    }
    throw err;
  }
  input.metrics?.inc("jobs_enqueued_total", { kind: input.kind });
  return { job: getJob(db, id)!, existing: false };
}

export function enqueueJob(db: Database, input: EnqueueJobInput): EnqueueResult {
  return withTransaction(db, () => enqueueJobTx(db, input));
}

function dueForRunning(nowIso: string): string {
  return nowIso;
}

function jobPauseTargets(row: any): { jobId: string; routineId: string | null; agentId: string | null } {
  let payload: any = {};
  try {
    payload = row.payload ? JSON.parse(row.payload) : {};
  } catch {
    payload = {};
  }
  return {
    jobId: row.id,
    routineId: typeof payload?.routineId === "string" ? payload.routineId : null,
    agentId:
      typeof payload?.agentId === "string"
        ? payload.agentId
        : typeof payload?.agent === "string"
          ? payload.agent
          : typeof payload?.sessionId === "string"
            ? payload.sessionId
            : null,
  };
}

export function isJobPaused(db: Database, row: any): boolean {
  const targets = jobPauseTargets(row);
  return isPaused(db, row.user_id, { jobId: targets.jobId, routineId: targets.routineId, agentId: targets.agentId }).paused;
}

export function claimNextJob(db: Database, now: Date = new Date()): JobRecord | null {
  const nowIso = dueForRunning(now.toISOString());
  return withTransaction(db, () => {
    const candidates = db
      .query(
        `SELECT * FROM jobs
         WHERE state = 'queued' AND (not_before IS NULL OR not_before <= ?)
         ORDER BY created_at ASC, id ASC LIMIT 200`,
      )
      .all(nowIso) as any[];
    for (const row of candidates) {
      if (isJobPaused(db, row)) continue;
      const res = db
        .query(
          `UPDATE jobs SET state = 'running', attempts = attempts + 1, started_at = ?, heartbeat_at = ?,
             updated_at = ?, error = NULL
           WHERE id = ? AND state = 'queued'`,
        )
        .run(nowIso, nowIso, nowIso, row.id);
      if (res.changes !== 1) continue;
      return getJob(db, row.id);
    }
    return null;
  });
}

export function claimJobById(db: Database, id: string, now: Date = new Date()): JobRecord | null {
  const nowIso = now.toISOString();
  return withTransaction(db, () => {
    const row = db.query("SELECT * FROM jobs WHERE id = ?").get(id) as any;
    if (!row || row.state !== "queued") return null;
    if (row.not_before && row.not_before > nowIso) return null;
    if (isJobPaused(db, row)) return null;
    const res = db
      .query(
        `UPDATE jobs SET state = 'running', attempts = attempts + 1, started_at = ?, heartbeat_at = ?,
           updated_at = ?, error = NULL
         WHERE id = ? AND state = 'queued'`,
      )
      .run(nowIso, nowIso, nowIso, id);
    if (res.changes !== 1) return null;
    return getJob(db, id);
  });
}

export function heartbeatJob(db: Database, id: string, now: Date = new Date()): boolean {
  const ts = now.toISOString();
  const res = db
    .query("UPDATE jobs SET heartbeat_at = ?, updated_at = ? WHERE id = ? AND state = 'running'")
    .run(ts, ts, id);
  return res.changes === 1;
}

export interface CompleteJobInput {
  state: "done" | "failed" | "cancelled";
  result?: unknown;
  error?: string | null;
  now?: Date;
}

/** Terminal transition from running. Returns the current row even if already terminal. */
export function completeJob(db: Database, id: string, input: CompleteJobInput): JobRecord | null {
  const now = input.now ?? new Date();
  const ts = now.toISOString();
  const resultText = input.result === undefined ? null : JSON.stringify(input.result);
  return withTransaction(db, () => {
    const current = db.query("SELECT * FROM jobs WHERE id = ?").get(id) as any;
    if (!current) return null;
    if (current.state !== "running") return mapJobRow(current);
    db.query(
      `UPDATE jobs SET state = ?, result = ?, error = ?, ended_at = ?, updated_at = ?, heartbeat_at = ?
       WHERE id = ? AND state = 'running'`,
    ).run(input.state, resultText, input.error ?? null, ts, ts, ts, id);
    return getJob(db, id);
  });
}

/** Terminal transition from running that reports whether this call won the transition. */
export function completeRunningJob(
  db: Database,
  id: string,
  input: CompleteJobInput,
): { job: JobRecord | null; transitioned: boolean } {
  const now = input.now ?? new Date();
  const ts = now.toISOString();
  const resultText = input.result === undefined ? null : JSON.stringify(input.result);
  return withTransaction(db, () => {
    const current = db.query("SELECT * FROM jobs WHERE id = ?").get(id) as any;
    if (!current) return { job: null, transitioned: false };
    if (current.state !== "running") return { job: mapJobRow(current), transitioned: false };
    const res = db
      .query(
        `UPDATE jobs SET state = ?, result = ?, error = ?, ended_at = ?, updated_at = ?, heartbeat_at = ?
         WHERE id = ? AND state = 'running'`,
      )
      .run(input.state, resultText, input.error ?? null, ts, ts, ts, id);
    return { job: getJob(db, id), transitioned: res.changes === 1 };
  });
}

export interface FailJobInput {
  error: string;
  now?: Date;
  backoffBaseMs?: number;
  maxBackoffMs?: number;
}

/** Failed attempt: schedules a retry with exponential backoff, or dead-letters at max attempts. */
export function failJobOrRetry(
  db: Database,
  id: string,
  input: FailJobInput,
): { job: JobRecord; retried: boolean; deadLettered: boolean } | null {
  const now = input.now ?? new Date();
  const ts = now.toISOString();
  const base = input.backoffBaseMs ?? DEFAULT_RETRY_BACKOFF_MS;
  const maxBackoff = input.maxBackoffMs ?? 60 * 60 * 1000;
  return withTransaction(db, () => {
    const row = db.query("SELECT * FROM jobs WHERE id = ?").get(id) as any;
    if (!row) return null;
    if (row.state !== "running") return { job: mapJobRow(row), retried: false, deadLettered: Boolean(row.dead_letter) };
    const attempts = Number(row.attempts ?? 0);
    const maxAttempts = Number(row.max_attempts ?? DEFAULT_MAX_ATTEMPTS);
    if (attempts >= maxAttempts) {
      db.query(
        `UPDATE jobs SET state = 'failed', error = ?, dead_letter = 1, ended_at = ?, updated_at = ?, heartbeat_at = ?
         WHERE id = ? AND state = 'running'`,
      ).run(input.error, ts, ts, ts, id);
      return { job: getJob(db, id)!, retried: false, deadLettered: true };
    }
    const delay = Math.min(maxBackoff, base * Math.pow(2, Math.max(0, attempts - 1)));
    const notBefore = new Date(now.getTime() + delay).toISOString();
    db.query(
      `UPDATE jobs SET state = 'queued', error = ?, not_before = ?, updated_at = ?, heartbeat_at = ?
       WHERE id = ? AND state = 'running'`,
    ).run(input.error, notBefore, ts, ts, id);
    return { job: getJob(db, id)!, retried: true, deadLettered: false };
  });
}

export interface ReclaimResult {
  reclaimed: JobRecord[];
  deadLettered: JobRecord[];
}

/** Requeues running jobs whose heartbeat/start times are stale, keeping the same row and idempotency key. */
export function reclaimStaleJobs(
  db: Database,
  opts: { now?: Date; staleMs?: number; metrics?: Metrics } = {},
): ReclaimResult {
  const now = opts.now ?? new Date();
  const staleMs = opts.staleMs ?? DEFAULT_STALE_MS;
  const cutoff = new Date(now.getTime() - staleMs).toISOString();
  const ts = now.toISOString();
  const reclaimed: JobRecord[] = [];
  const deadLettered: JobRecord[] = [];
  withTransaction(db, () => {
    const rows = db
      .query(
        `SELECT * FROM jobs
         WHERE state = 'running' AND COALESCE(heartbeat_at, started_at, updated_at) <= ?`,
      )
      .all(cutoff) as any[];
    for (const row of rows) {
      const attempts = Number(row.attempts ?? 0);
      const maxAttempts = Number(row.max_attempts ?? DEFAULT_MAX_ATTEMPTS);
      if (attempts >= maxAttempts) {
        db.query(
          `UPDATE jobs SET state = 'failed', error = ?, dead_letter = 1, ended_at = ?, updated_at = ?
           WHERE id = ? AND state = 'running'`,
        ).run("reclaimed stale job at max attempts", ts, ts, row.id);
        deadLettered.push(getJob(db, row.id)!);
        opts.metrics?.inc("jobs_dead_letter_total", { kind: row.kind });
      } else {
        const previousError = row.error ? `${row.error}; ` : "";
        db.query(
          `UPDATE jobs SET state = 'queued', not_before = ?, error = ?, updated_at = ?
           WHERE id = ? AND state = 'running'`,
        ).run(ts, `${previousError}reclaimed stale job`, ts, row.id);
        reclaimed.push(getJob(db, row.id)!);
        opts.metrics?.inc("jobs_reclaimed_total", { kind: row.kind });
      }
    }
  });
  return { reclaimed, deadLettered };
}

export function cancelJob(
  db: Database,
  id: string,
  opts: { now?: Date; userId?: string } = {},
): { found: boolean; job?: JobRecord; cancelled: boolean } {
  const now = opts.now ?? new Date();
  const ts = now.toISOString();
  return withTransaction(db, () => {
    const row = opts.userId
      ? (db.query("SELECT * FROM jobs WHERE id = ? AND user_id = ?").get(id, opts.userId) as any)
      : (db.query("SELECT * FROM jobs WHERE id = ?").get(id) as any);
    if (!row) return { found: false, cancelled: false };
    if (row.state === "queued" || row.state === "running") {
      db.query(
        "UPDATE jobs SET state = 'cancelled', ended_at = ?, updated_at = ?, heartbeat_at = ?, error = COALESCE(error, 'cancelled') WHERE id = ?",
      ).run(ts, ts, ts, id);
      return { found: true, job: getJob(db, id)!, cancelled: true };
    }
    return { found: true, job: mapJobRow(row), cancelled: false };
  });
}

export function listJobs(
  db: Database,
  userId: string,
  opts: { state?: JobState; limit?: number } = {},
): JobRecord[] {
  const limit = Math.max(1, Math.min(opts.limit ?? 50, 200));
  if (opts.state) {
    const rows = db
      .query("SELECT * FROM jobs WHERE user_id = ? AND state = ? ORDER BY created_at DESC, id DESC LIMIT ?")
      .all(userId, opts.state, limit) as any[];
    return rows.map(mapJobRow);
  }
  const rows = db
    .query("SELECT * FROM jobs WHERE user_id = ? ORDER BY created_at DESC, id DESC LIMIT ?")
    .all(userId, limit) as any[];
  return rows.map(mapJobRow);
}

export function queueStats(db: Database, now: Date = new Date()): {
  queued: number;
  running: number;
  failed: number;
  cancelled: number;
  done: number;
  deadLetter: number;
  oldestQueuedAgeSec: number;
} {
  const counts = db
    .query("SELECT state, COUNT(*) AS n, SUM(dead_letter) AS dl FROM jobs GROUP BY state")
    .all() as { state: JobState; n: number; dl: number }[];
  const map: Record<string, number> = { queued: 0, running: 0, failed: 0, cancelled: 0, done: 0 };
  let deadLetter = 0;
  for (const row of counts) {
    map[row.state] = Number(row.n);
    deadLetter += Number(row.dl ?? 0);
  }
  const oldest = db
    .query("SELECT MIN(created_at) AS ts FROM jobs WHERE state = 'queued'")
    .get() as { ts: string | null };
  let oldestAge = 0;
  if (oldest?.ts) {
    const ms = now.getTime() - Date.parse(oldest.ts);
    if (Number.isFinite(ms) && ms > 0) oldestAge = Math.floor(ms / 1000);
  }
  return {
    queued: map.queued,
    running: map.running,
    failed: map.failed,
    cancelled: map.cancelled,
    done: map.done,
    deadLetter,
    oldestQueuedAgeSec: oldestAge,
  };
}
