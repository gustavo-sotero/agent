import type { Database } from "bun:sqlite";
import { withTransaction } from "../db/Db";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";

export type PauseScope = "global" | "agent" | "routine" | "job";
export const PAUSE_SCOPES: PauseScope[] = ["global", "agent", "routine", "job"];

export interface FlagView {
  userId: string;
  scope: PauseScope;
  targetId: string;
  paused: boolean;
  pausedAt: string | null;
  reason: string | null;
  updatedAt: string;
}

export interface PauseCheck {
  paused: boolean;
  scope?: PauseScope;
  targetId?: string;
}

export class KillSwitchError extends Error {
  status: number;
  code: string;
  constructor(status: number, code: string, message: string) {
    super(message);
    this.name = "KillSwitchError";
    this.status = status;
    this.code = code;
  }
}

export function normalizeTarget(scope: PauseScope, id?: unknown): string {
  if (scope === "global") return "*";
  if (typeof id !== "string" || id.trim() === "") {
    throw new KillSwitchError(422, "validation_error", `id is required for ${scope} pause scope`);
  }
  const target = id.trim();
  if (!/^[A-Za-z0-9_.:*-]{1,128}$/.test(target)) {
    throw new KillSwitchError(422, "validation_error", "id is invalid");
  }
  return target;
}

function mapFlag(row: any): FlagView {
  return {
    userId: row.user_id,
    scope: row.scope,
    targetId: row.target_id,
    paused: Boolean(row.paused),
    pausedAt: row.paused_at ?? null,
    reason: row.reason ?? null,
    updatedAt: row.updated_at,
  };
}

export function getFlag(db: Database, userId: string, scope: PauseScope, targetId: string): FlagView | null {
  const row = db
    .query("SELECT * FROM user_flags WHERE user_id = ? AND scope = ? AND target_id = ?")
    .get(userId, scope, targetId) as any;
  return row ? mapFlag(row) : null;
}

export function pauseFlag(
  db: Database,
  input: { userId: string; scope: PauseScope; id?: string; reason?: string; now?: Date; metrics?: Metrics; actor?: string },
): FlagView {
  const now = input.now ?? new Date();
  const targetId = normalizeTarget(input.scope, input.id);
  const reason = typeof input.reason === "string" ? input.reason.trim().slice(0, 256) : null;
  const ts = now.toISOString();
  db.query(
    `INSERT INTO user_flags (user_id, scope, target_id, paused, paused_at, reason, updated_at)
     VALUES (?, ?, ?, 1, ?, ?, ?)
     ON CONFLICT(user_id, scope, target_id)
     DO UPDATE SET paused = 1, paused_at = excluded.paused_at, reason = excluded.reason, updated_at = excluded.updated_at`,
  ).run(input.userId, input.scope, targetId, ts, reason, ts);
  Audit.record(
    db,
    {
      userId: input.userId,
      event: "control.paused",
      target: `${input.scope}:${targetId}`,
      meta: { scope: input.scope, targetId, reason },
    },
    now,
  );
  input.metrics?.inc("killswitch_pauses_total", { scope: input.scope });
  return getFlag(db, input.userId, input.scope, targetId)!;
}

export function resumeFlag(
  db: Database,
  input: { userId: string; scope: PauseScope; id?: string; now?: Date; metrics?: Metrics; actor?: string },
): FlagView | null {
  const now = input.now ?? new Date();
  const targetId = normalizeTarget(input.scope, input.id);
  const existing = getFlag(db, input.userId, input.scope, targetId);
  const ts = now.toISOString();
  db.query(
    `INSERT INTO user_flags (user_id, scope, target_id, paused, paused_at, reason, updated_at)
     VALUES (?, ?, ?, 0, NULL, NULL, ?)
     ON CONFLICT(user_id, scope, target_id)
     DO UPDATE SET paused = 0, paused_at = NULL, reason = NULL, updated_at = excluded.updated_at`,
  ).run(input.userId, input.scope, targetId, ts);
  Audit.record(
    db,
    {
      userId: input.userId,
      event: "control.resumed",
      target: `${input.scope}:${targetId}`,
      meta: { scope: input.scope, targetId, wasPaused: Boolean(existing?.paused) },
    },
    now,
  );
  input.metrics?.inc("killswitch_resumes_total", { scope: input.scope });
  return getFlag(db, input.userId, input.scope, targetId);
}

export function listFlags(db: Database, userId: string): FlagView[] {
  const rows = db.query("SELECT * FROM user_flags WHERE user_id = ? ORDER BY scope, target_id").all(userId) as any[];
  return rows.map(mapFlag);
}

/**
 * Resolves whether new work for a user/target is paused. Global pause always wins;
 * scoped flags match exact target id or '*' wildcard.
 */
export function isPaused(
  db: Database,
  userId: string,
  opts: { agentId?: string | null; routineId?: string | null; jobId?: string | null } = {},
): PauseCheck {
  const rows = db
    .query("SELECT scope, target_id FROM user_flags WHERE user_id = ? AND paused = 1")
    .all(userId) as { scope: PauseScope; target_id: string }[];
  if (rows.length === 0) return { paused: false };
  for (const row of rows) {
    if (row.scope === "global") return { paused: true, scope: "global", targetId: row.target_id };
  }
  for (const row of rows) {
    if (row.scope === "agent" && opts.agentId && (row.target_id === opts.agentId || row.target_id === "*")) {
      return { paused: true, scope: "agent", targetId: row.target_id };
    }
    if (row.scope === "routine" && opts.routineId && (row.target_id === opts.routineId || row.target_id === "*")) {
      return { paused: true, scope: "routine", targetId: row.target_id };
    }
    if (row.scope === "job" && opts.jobId && row.target_id === opts.jobId) {
      return { paused: true, scope: "job", targetId: row.target_id };
    }
  }
  return { paused: false };
}

export function isPausedScope(db: Database, userId: string, scope: PauseScope, id?: string): boolean {
  if (scope === "global") return Boolean(getFlag(db, userId, "global", "*")?.paused);
  const target = id && id.trim() ? id.trim() : "*";
  const flag = getFlag(db, userId, scope, target);
  if (flag?.paused) return true;
  if (scope === "agent") {
    const wildcard = getFlag(db, userId, "agent", "*");
    if (wildcard?.paused) return true;
  }
  if (scope === "routine") {
    const wildcard = getFlag(db, userId, "routine", "*");
    if (wildcard?.paused) return true;
  }
  return false;
}

export interface CancelPausedResult {
  cancelled: string[];
  jobIds: string[];
}

/**
 * Cancels queued/running jobs matching a pause scope. Running jobs are cancelled through the
 * injected dispatcher (which forwards cancel to agent-host and kills child processes).
 */
export async function cancelJobsForPause(
  db: Database,
  userId: string,
  scope: PauseScope,
  id: string | undefined,
  opts: { now?: Date; dispatcher?: { cancelJob: (jobId: string, opts?: { userId?: string }) => Promise<any> } } = {},
): Promise<CancelPausedResult> {
  const now = opts.now ?? new Date();
  const targetId = scope === "global" ? "*" : normalizeTarget(scope, id);
  const rows = db
    .query("SELECT * FROM jobs WHERE user_id = ? AND state IN ('queued','running') ORDER BY created_at ASC")
    .all(userId) as any[];
  const matching = rows.filter((row) => {
    if (scope === "global") return true;
    if (scope === "job") return row.id === targetId;
    let payload: any = {};
    try {
      payload = row.payload ? JSON.parse(row.payload) : {};
    } catch {
      payload = {};
    }
    if (scope === "routine") {
      return targetId === "*" || payload?.routineId === targetId || payload?.monitorId === targetId;
    }
    if (scope === "agent") {
      if (targetId === "*") return true;
      const agentId = payload?.agentId ?? payload?.agent ?? payload?.sessionId;
      return agentId === targetId;
    }
    return false;
  });
  const jobIds: string[] = [];
  const cancelled: string[] = [];
  for (const row of matching) {
    let res: any;
    if (opts.dispatcher) {
      res = await opts.dispatcher.cancelJob(row.id, { userId });
    } else {
      const queue = await import("../jobs/queue");
      res = queue.cancelJob(db, row.id, { userId, now });
    }
    if (res?.cancelled) {
      cancelled.push(row.id);
    }
    jobIds.push(row.id);
  }
  if (jobIds.length > 0) {
    Audit.record(
      db,
      {
        userId,
        event: "control.jobs_cancelled",
        target: `${scope}:${targetId}`,
        meta: { scope, targetId, jobIds, cancelled },
      },
      now,
    );
  }
  return { cancelled, jobIds };
}

export function clearPauseFlags(db: Database, userId: string, now: Date = new Date()): number {
  return withTransaction(db, () => {
    const res = db.query("UPDATE user_flags SET paused = 0, paused_at = NULL, updated_at = ? WHERE user_id = ? AND paused = 1").run(
      now.toISOString(),
      userId,
    );
    return res.changes;
  });
}
