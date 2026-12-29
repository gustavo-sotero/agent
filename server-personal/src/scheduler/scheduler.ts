import type { Database } from "bun:sqlite";
import { withTransaction } from "../db/Db";
import type { Logger } from "../shared/log";
import type { Metrics } from "../observability/metrics";
import { Audit } from "../observability/audit";
import { enqueueJobTx, type JobRecord } from "../jobs/queue";
import {
  formatSlot,
  isMissedSlot,
  latestDueSlot,
  nextSlotAfter,
  parseStoredSchedule,
  type NormalizedSchedule,
} from "./slots";
import type { RoutineExecutor, RoutineLocation } from "./routines";
import { isPaused } from "../policy/killswitch";

export const AUTO_ONLINE_WINDOW_MS = 60_000;

export interface SchedulerOptions {
  db: Database;
  logger?: Logger;
  metrics?: Metrics;
  now?: () => Date;
  dispatch?: (jobId: string) => Promise<unknown> | unknown;
  /** Bounded background dispatch concurrency; claiming never waits on dispatch. */
  maxConcurrentDispatch?: number;
}

export interface TickItemResult {
  scheduleId: string;
  routineId: string | null;
  slot: string;
  action: "queued" | "phone" | "duplicate" | "overlap_skipped" | "no_due";
  location?: "phone" | "server";
  jobId?: string;
  lateMs?: number;
  missed?: boolean;
  detail?: string;
}

export interface TickResult {
  now: string;
  skippedOverlap: boolean;
  due: number;
  claimed: number;
  queued: number;
  phone: number;
  duplicatePrevented: number;
  overlapSkipped: number;
  missed: number;
  jobs: string[];
  results: TickItemResult[];
}

const activeTicks = new WeakSet<Database>();

interface ScheduleJoinRow {
  id: string;
  user_id: string;
  routine_id: string | null;
  kind: string;
  spec: string;
  enabled: number;
  created_at: string;
  updated_at: string;
  routine_enabled: number | null;
  routine_deleted: number | null;
  routine_name: string | null;
  routine_prompt: string | null;
  routine_location: string | null;
  routine_executor: string | null;
  routine_executor_json: string | null;
  routine_created_at: string | null;
}

export interface LocationDecision {
  location: "phone" | "server";
  reason: string;
}

/**
 * Resolves where a routine slot runs.
 * - phone: stays on the phone (never dispatched by the server)
 * - server: always dispatched by the server
 * - auto: phone when its last_seen is within 60s, otherwise server
 */
export function resolveRoutineLocation(
  db: Database,
  userId: string,
  location: RoutineLocation,
  nowMs: number,
): LocationDecision {
  if (location === "phone") return { location: "phone", reason: "location=phone" };
  if (location === "server") return { location: "server", reason: "location=server" };
  const row = db
    .query(
      `SELECT last_seen FROM devices
       WHERE user_id = ? AND revoked_at IS NULL AND last_seen IS NOT NULL
       ORDER BY last_seen DESC LIMIT 1`,
    )
    .get(userId) as { last_seen: string } | null;
  if (row?.last_seen) {
    const lastSeenMs = Date.parse(row.last_seen);
    if (Number.isFinite(lastSeenMs) && lastSeenMs >= nowMs - AUTO_ONLINE_WINDOW_MS) {
      return { location: "phone", reason: "auto=phone_online" };
    }
  }
  return { location: "server", reason: "auto=phone_offline" };
}

function parseNow(nowArg: Date | string | number | undefined, fallback?: () => Date): Date {
  if (nowArg instanceof Date) return nowArg;
  if (typeof nowArg === "number") return new Date(nowArg);
  if (typeof nowArg === "string") return new Date(nowArg);
  return fallback ? fallback() : new Date();
}

export class Scheduler {
  private readonly db: Database;
  private readonly metrics?: Metrics;
  private readonly now: () => Date;
  private readonly dispatch?: (jobId: string) => Promise<unknown> | unknown;
  private readonly maxConcurrentDispatch: number;
  private pendingDispatch: string[] = [];
  private inFlightDispatch = 0;
  private idleWaiters: (() => void)[] = [];

  constructor(opts: SchedulerOptions) {
    this.db = opts.db;
    this.metrics = opts.metrics;
    this.now = opts.now ?? (() => new Date());
    this.dispatch = opts.dispatch;
    this.maxConcurrentDispatch = Math.max(1, Math.min(Math.trunc(opts.maxConcurrentDispatch ?? 4), 32));
  }

  private enqueueDispatch(jobId: string): void {
    if (!this.dispatch) return;
    this.pendingDispatch.push(jobId);
    this.pumpDispatch();
  }

  private pumpDispatch(): void {
    if (!this.dispatch) {
      if (this.inFlightDispatch === 0) this.resolveIdle();
      return;
    }
    while (this.inFlightDispatch < this.maxConcurrentDispatch && this.pendingDispatch.length > 0) {
      const jobId = this.pendingDispatch.shift()!;
      this.inFlightDispatch += 1;
      Promise.resolve()
        .then(() => this.dispatch!(jobId))
        .catch(() => {
          // dispatcher records job failure/retry; scheduler still owns the claim
        })
        .finally(() => {
          this.inFlightDispatch -= 1;
          this.pumpDispatch();
        });
    }
    if (this.inFlightDispatch === 0 && this.pendingDispatch.length === 0) this.resolveIdle();
  }

  private resolveIdle(): void {
    if (this.inFlightDispatch > 0 || this.pendingDispatch.length > 0) return;
    const waiters = this.idleWaiters.splice(0);
    for (const resolve of waiters) resolve();
  }

  /** Resolves when all queued background dispatch callbacks have settled (tests/graceful shutdown). */
  waitForIdle(): Promise<void> {
    if (this.inFlightDispatch === 0 && this.pendingDispatch.length === 0) return Promise.resolve();
    return new Promise((resolve) => this.idleWaiters.push(resolve));
  }

  async tick(nowArg?: Date | string | number): Promise<TickResult> {
    const db = this.db;
    const now = parseNow(nowArg, this.now);
    const nowMs = now.getTime();
    const ts = now.toISOString();
    const base: TickResult = {
      now: ts,
      skippedOverlap: false,
      due: 0,
      claimed: 0,
      queued: 0,
      phone: 0,
      duplicatePrevented: 0,
      overlapSkipped: 0,
      missed: 0,
      jobs: [],
      results: [],
    };
    if (activeTicks.has(db)) {
      base.skippedOverlap = true;
      this.metrics?.inc("scheduler_ticks_skipped_overlap_total");
      return base;
    }
    activeTicks.add(db);
    this.metrics?.inc("scheduler_ticks_total");
    try {
      const schedules = db
        .query(
          `SELECT s.id, s.user_id, s.routine_id, s.kind, s.spec, s.enabled, s.created_at, s.updated_at,
                  r.enabled AS routine_enabled, r.deleted AS routine_deleted, r.name AS routine_name,
                  r.prompt AS routine_prompt, r.location AS routine_location, r.executor AS routine_executor,
                  r.executor_json AS routine_executor_json, r.created_at AS routine_created_at
           FROM schedules s
           LEFT JOIN routines r ON r.user_id = s.user_id AND r.routine_id = s.routine_id
           WHERE s.enabled = 1
           ORDER BY s.created_at ASC, s.id ASC`,
        )
        .all() as ScheduleJoinRow[];

      for (const s of schedules) {
        if (!s.routine_id) continue;
        if (s.routine_enabled === null || s.routine_enabled === undefined) continue;
        if (!s.routine_enabled || s.routine_deleted) continue;
        if (isPaused(db, s.user_id, { routineId: s.routine_id }).paused) {
          base.results.push({
            scheduleId: s.id,
            routineId: s.routine_id,
            slot: "",
            action: "no_due",
            detail: "paused",
          });
          continue;
        }

        let schedule: NormalizedSchedule;
        try {
          schedule = parseStoredSchedule(s.spec);
        } catch {
          continue;
        }
        const createdAtIso = s.routine_created_at ?? s.created_at;
        const createdAtMs = Date.parse(createdAtIso);
        const anchorMs = Number.isFinite(createdAtMs) ? createdAtMs : Date.parse(s.created_at);
        const dueMs = latestDueSlot(schedule, nowMs, anchorMs);
        if (dueMs === null || dueMs < anchorMs) {
          base.results.push({
            scheduleId: s.id,
            routineId: s.routine_id,
            slot: dueMs === null ? "" : formatSlot(dueMs),
            action: "no_due",
          });
          continue;
        }
        base.due += 1;
        const slot = formatSlot(dueMs);
        const lateMs = Math.max(0, nowMs - dueMs);
        const missed = isMissedSlot(dueMs, nowMs);
        const locationRaw = (s.routine_location ?? "phone") as RoutineLocation;
        const executor = (s.routine_executor ?? "model") as RoutineExecutor;

        const decision = resolveRoutineLocation(db, s.user_id, locationRaw, nowMs);

        const txResult = withTransaction(db, () => {
          const existing = db
            .query("SELECT state FROM schedule_runs WHERE schedule_id = ? AND slot = ?")
            .get(s.id, slot) as { state: string } | null;
          if (existing) {
            return { action: "duplicate" as const };
          }
          const active = db
            .query(
              "SELECT id, slot, state FROM schedule_runs WHERE schedule_id = ? AND state IN ('claimed','queued','running') LIMIT 1",
            )
            .get(s.id) as { id: number; slot: string; state: string } | null;
          if (active) {
            return { action: "overlap_skipped" as const };
          }
          const inserted = db
            .query(
              `INSERT OR IGNORE INTO schedule_runs (schedule_id, slot, state, detail, created_at, updated_at, job_id, location)
               VALUES (?, ?, 'claimed', NULL, ?, ?, NULL, ?)`,
            )
            .run(s.id, slot, ts, ts, decision.location);
          if (inserted.changes === 0) return { action: "duplicate" as const };

          const delayNote = missed
            ? `delay_note: missed slot by ${Math.max(1, Math.round(lateMs / 60_000))}m; ran once (late)`
            : null;
          const detailParts: string[] = [];
          if (delayNote) detailParts.push(delayNote);
          detailParts.push(decision.reason);

          let nextRunIso: string | null = null;
          try {
            const next = nextSlotAfter(schedule, nowMs, anchorMs);
            nextRunIso = next === null ? null : formatSlot(next);
          } catch {
            nextRunIso = null;
          }

          if (decision.location === "phone") {
            const detail = [...detailParts, "left to phone"].join("; ");
            db.query("UPDATE schedule_runs SET state = 'phone', detail = ?, updated_at = ? WHERE schedule_id = ? AND slot = ?").run(
              detail,
              ts,
              s.id,
              slot,
            );
            db.query("UPDATE schedules SET last_run_at = ?, next_run_at = ?, updated_at = ? WHERE id = ?").run(
              ts,
              nextRunIso,
              ts,
              s.id,
            );
            Audit.record(
              db,
              {
                userId: s.user_id,
                event: "scheduler.run_claimed",
                target: `${s.id}:${slot}`,
                meta: {
                  scheduleId: s.id,
                  routineId: s.routine_id,
                  slot,
                  location: "phone",
                  reason: decision.reason,
                  lateMs,
                  missed,
                },
              },
              now,
            );
            return {
              action: "phone" as const,
              location: "phone" as const,
              detail,
              lateMs,
              missed,
            };
          }

          const executorRaw = s.routine_executor_json;
          let executorPayload: Record<string, any> = {};
          if (executorRaw) {
            try {
              const parsed = JSON.parse(executorRaw);
              if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) executorPayload = parsed;
            } catch {
              executorPayload = {};
            }
          }
          const jobKind = executor === "model" ? "agent" : executor;
          const job = enqueueJobTx(db, {
            userId: s.user_id,
            kind: jobKind,
            idempotencyKey: `sched:${s.id}:${slot}`,
            payload: {
              ...executorPayload,
              routineId: s.routine_id,
              routineName: s.routine_name ?? "Routine",
              title: s.routine_name ?? "Routine",
              prompt: s.routine_prompt ?? "",
              scheduleId: s.id,
              slot,
              dueAt: slot,
              location: locationRaw,
              effectiveLocation: "server",
              lateMs,
              delayed: missed,
              detail: delayNote,
            },
            now,
            metrics: this.metrics,
          });
          const detail = [...detailParts, `job=${job.job.id}`].join("; ");
          db.query(
            "UPDATE schedule_runs SET state = 'queued', job_id = ?, location = ?, detail = ?, updated_at = ? WHERE schedule_id = ? AND slot = ?",
          ).run(job.job.id, "server", detail, ts, s.id, slot);
          db.query("UPDATE schedules SET last_run_at = ?, next_run_at = ?, updated_at = ? WHERE id = ?").run(
            ts,
            nextRunIso,
            ts,
            s.id,
          );
          Audit.record(
            db,
            {
              userId: s.user_id,
              event: "scheduler.run_claimed",
              target: `${s.id}:${slot}`,
              meta: {
                scheduleId: s.id,
                routineId: s.routine_id,
                slot,
                location: "server",
                reason: decision.reason,
                jobId: job.job.id,
                lateMs,
                missed,
              },
            },
            now,
          );
          return {
            action: "queued" as const,
            location: "server" as const,
            jobId: job.job.id,
            job: job.job,
            detail,
            lateMs,
            missed,
          };
        });

        if (txResult.action === "duplicate") {
          base.duplicatePrevented += 1;
          this.metrics?.inc("scheduler_duplicate_prevented_total");
          base.results.push({ scheduleId: s.id, routineId: s.routine_id, slot, action: "duplicate" });
          continue;
        }
        if (txResult.action === "overlap_skipped") {
          base.overlapSkipped += 1;
          this.metrics?.inc("scheduler_overlap_skipped_total");
          base.results.push({ scheduleId: s.id, routineId: s.routine_id, slot, action: "overlap_skipped" });
          continue;
        }
        base.claimed += 1;
        this.metrics?.inc("scheduler_runs_claimed_total");
        if (txResult.missed) {
          base.missed += 1;
          this.metrics?.inc("scheduler_missed_runs_total");
        }
        if (txResult.action === "phone") {
          base.phone += 1;
          this.metrics?.inc("scheduler_runs_phone_total");
          base.results.push({
            scheduleId: s.id,
            routineId: s.routine_id,
            slot,
            action: "phone",
            location: "phone",
            lateMs: txResult.lateMs,
            missed: txResult.missed,
            detail: txResult.detail,
          });
        } else {
          base.queued += 1;
          this.metrics?.inc("scheduler_runs_server_total");
          base.jobs.push(txResult.jobId!);
          base.results.push({
            scheduleId: s.id,
            routineId: s.routine_id,
            slot,
            action: "queued",
            location: "server",
            jobId: txResult.jobId,
            lateMs: txResult.lateMs,
            missed: txResult.missed,
            detail: txResult.detail,
          });
        }
      }
      // Claiming is complete and committed for every schedule/user; dispatching runs
      // outside the tick loop with bounded concurrency so a slow job cannot stall claims.
      for (const jobId of base.jobs) this.enqueueDispatch(jobId);
      return base;
    } finally {
      activeTicks.delete(db);
    }
  }
}

export function createScheduler(opts: SchedulerOptions): Scheduler {
  return new Scheduler(opts);
}

export async function tick(
  db: Database,
  opts: Omit<SchedulerOptions, "db"> = {},
  now?: Date | string | number,
): Promise<TickResult> {
  return new Scheduler({ ...opts, db }).tick(now);
}
