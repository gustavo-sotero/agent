import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { createLogger, type Logger } from "../shared/log";
import type { ChangeNotifier } from "../shared/http";
import type { Metrics } from "../observability/metrics";
import { Audit } from "../observability/audit";
import { withTransaction } from "../db/Db";
import {
  cancelJob as cancelJobRow,
  claimJobById,
  claimNextJob,
  completeJob,
  completeRunningJob,
  failJobOrRetry,
  getJob,
  heartbeatJob,
  reclaimStaleJobs,
  type JobRecord,
} from "./queue";
import { writeCommandResult, writeHandoffResult } from "./handoffResult";
import { runModelRoutine, type ModelRoutineRequest, type ModelRunResult } from "../routines/modelRunner";
import type { GateDeps } from "../policy/gate";
import type { WebhookOutboundDeps } from "../webhooks/outbound";
import { InternalClient } from "./internalClient";

export type ModelRunnerFn = (
  req: ModelRoutineRequest,
  deps?: { fetchImpl?: typeof fetch; logger?: Logger; metrics?: Metrics },
) => Promise<ModelRunResult>;

export interface DispatcherOptions {
  db: Database;
  config: Config;
  logger?: Logger;
  metrics?: Metrics;
  notifier?: ChangeNotifier;
  hostClient?: Pick<InternalClient, "runJob" | "cancelJob">;
  hostUrl?: string;
  hostTimeoutMs?: number;
  now?: () => Date;
  retryBackoffBaseMs?: number;
  heartbeatIntervalMs?: number;
  staleMs?: number;
  modelRunner?: ModelRunnerFn;
  browserSessionRunner?: (input: {
    jobId: string;
    userId: string;
    sessionId: string;
    actions: any[];
    payload: Record<string, any>;
  }) => Promise<{ ok?: boolean; state: "done" | "failed" | "cancelled"; result?: unknown; error?: string }>;
  browserEngineFactory?: any;
  browserLookup?: any;
  browserAllowLoopback?: boolean;
  /** Auto-review / gate dependency overrides (tests inject fake classifier fetch). */
  gateDeps?: GateDeps;
  /** Outbound webhook delivery overrides (tests inject fetchImpl/sleep/ssrf options). */
  webhookOutbound?: WebhookOutboundDeps;
}

interface ExecutedOutcome {
  state: "done" | "failed" | "cancelled";
  result?: unknown;
  error?: string;
  /** Deterministic refusals (missing key, daily cap, empty prompt) are not retried. */
  retryable?: boolean;
}

function elapsedMs(startedAt: string | null, now: Date): number {
  if (!startedAt) return 0;
  const t = Date.parse(startedAt);
  if (!Number.isFinite(t)) return 0;
  return Math.max(0, now.getTime() - t);
}

export class Dispatcher {
  private readonly db: Database;
  private readonly config: Config;
  private readonly logger: Logger;
  private readonly metrics?: Metrics;
  private readonly notifier?: ChangeNotifier;
  readonly hostClient?: Pick<InternalClient, "runJob" | "cancelJob">;
  private readonly now: () => Date;
  private readonly retryBackoffBaseMs: number;
  private readonly heartbeatIntervalMs: number;
  private readonly staleMs: number;
  private readonly modelRunner: ModelRunnerFn;
  private readonly browserSessionRunner?: DispatcherOptions["browserSessionRunner"];
  private readonly browserEngineFactory?: any;
  private readonly browserLookup?: any;
  private readonly browserAllowLoopback?: boolean;
  private readonly gateDeps?: GateDeps;
  private readonly webhookOutbound?: WebhookOutboundDeps;

  constructor(opts: DispatcherOptions) {
    this.db = opts.db;
    this.config = opts.config;
    this.logger =
      opts.logger ?? createLogger({ canaries: opts.config.redactValues, service: "agent-server", level: "warn" });
    this.metrics = opts.metrics;
    this.notifier = opts.notifier;
    this.now = opts.now ?? (() => new Date());
    this.retryBackoffBaseMs = opts.retryBackoffBaseMs ?? 5000;
    this.heartbeatIntervalMs = opts.heartbeatIntervalMs ?? 15_000;
    this.staleMs = opts.staleMs ?? 60_000;
    this.browserSessionRunner = opts.browserSessionRunner;
    this.browserEngineFactory = opts.browserEngineFactory;
    this.browserLookup = opts.browserLookup;
    this.browserAllowLoopback = opts.browserAllowLoopback;
    this.gateDeps = opts.gateDeps;
    this.webhookOutbound = opts.webhookOutbound;
    this.modelRunner = opts.modelRunner ?? ((req, deps) => runModelRoutine(this.db, this.config, req, deps));
    if (opts.hostClient) {
      this.hostClient = opts.hostClient;
    } else if (opts.hostUrl) {
      this.hostClient = new InternalClient({
        baseUrl: opts.hostUrl,
        secret: opts.config.hostInternalSecret,
        timeoutMs: opts.hostTimeoutMs,
      });
    }
  }

  async dispatchJob(jobId: string): Promise<JobRecord | null> {
    const claimed = claimJobById(this.db, jobId, this.now());
    if (!claimed) return getJob(this.db, jobId);
    return this.executeClaimed(claimed);
  }

  async runDueJobs(opts: { limit?: number; reclaim?: boolean } = {}): Promise<{ processed: number; jobs: JobRecord[] }> {
    const limit = Math.max(1, Math.min(opts.limit ?? 10, 100));
    if (opts.reclaim !== false) {
      const now = this.now();
      const res = reclaimStaleJobs(this.db, { now, staleMs: this.staleMs, metrics: this.metrics });
      for (const job of res.reclaimed) {
        Audit.record(this.db, {
          userId: job.userId,
          event: "job.reclaimed",
          target: job.id,
          meta: { kind: job.kind, attempts: job.attempts },
        }, now);
      }
      for (const job of res.deadLettered) {
        Audit.record(this.db, {
          userId: job.userId,
          event: "job.dead_letter",
          target: job.id,
          meta: { kind: job.kind, attempts: job.attempts, reason: "stale_reclaim" },
        }, now);
        this.finishRoutineFailure(job, "reclaimed stale job at max attempts", now);
      }
    }
    const processed: JobRecord[] = [];
    for (let i = 0; i < limit; i++) {
      const now = this.now();
      const claimed = claimNextJob(this.db, now);
      if (!claimed) break;
      const done = await this.executeClaimed(claimed, now);
      processed.push(done);
    }
    this.metrics?.inc("dispatcher_runs_total");
    return { processed: processed.length, jobs: processed };
  }

  private async executeClaimed(job: JobRecord, claimNow: Date = this.now()): Promise<JobRecord> {
    const pausedPayload = (job.payload && typeof job.payload === "object" ? job.payload : {}) as Record<string, any>;
    const { isPaused } = await import("../policy/killswitch");
    if (
      isPaused(this.db, job.userId, {
        jobId: job.id,
        routineId: typeof pausedPayload.routineId === "string" ? pausedPayload.routineId : null,
        agentId:
          typeof pausedPayload.agentId === "string"
            ? pausedPayload.agentId
            : typeof pausedPayload.agent === "string"
              ? pausedPayload.agent
              : typeof pausedPayload.sessionId === "string"
                ? pausedPayload.sessionId
                : null,
      }).paused
    ) {
      const nowPaused = this.now();
      const { job: finished, transitioned } = completeRunningJob(this.db, job.id, {
        state: "cancelled",
        result: "paused",
        error: "paused",
        now: nowPaused,
      });
      if (transitioned) {
        Audit.record(
          this.db,
          { userId: job.userId, event: "job.cancelled", target: job.id, meta: { kind: job.kind, reason: "paused" } },
          nowPaused,
        );
        this.metrics?.inc("jobs_cancelled_total", { kind: job.kind });
        this.updateScheduleRun(job.id, "cancelled", "paused", nowPaused);
      }
      return finished ?? getJob(this.db, job.id)!;
    }
    const startedAt = this.now().getTime();
    const heartbeat = setInterval(() => {
      try {
        heartbeatJob(this.db, job.id, this.now());
      } catch {
        // heartbeat best-effort; stale reclaim handles crashes
      }
    }, this.heartbeatIntervalMs);
    (heartbeat as any).unref?.();

    let outcome: ExecutedOutcome;
    try {
      outcome = await this.execute(job);
    } catch (err) {
      outcome = { state: "failed", error: err instanceof Error ? err.message : String(err) };
    } finally {
      clearInterval(heartbeat);
    }

    const now = this.now();
    const durationMs = Math.max(0, now.getTime() - startedAt);
    const payload = (job.payload && typeof job.payload === "object" ? job.payload : {}) as Record<string, any>;

    if (outcome.state === "done") {
      const { job: finished, transitioned } = completeRunningJob(this.db, job.id, {
        state: "done",
        result: outcome.result,
        error: null,
        now,
      });
      if (transitioned) {
        this.metrics?.inc("jobs_completed_total", { kind: job.kind });
        this.metrics?.setGauge("job_last_duration_ms", durationMs, { kind: job.kind });
        Audit.record(this.db, {
          userId: job.userId,
          event: "job.completed",
          target: job.id,
          meta: { kind: job.kind, durationMs, attempts: job.attempts },
        }, now);
        this.updateScheduleRun(job.id, "done", null, now);
        this.emitResults(job, payload, "done", outcome.result, now);
      }
      return finished ?? getJob(this.db, job.id)!;
    }

    if (outcome.state === "cancelled") {
      const { job: finished, transitioned } = completeRunningJob(this.db, job.id, {
        state: "cancelled",
        result: outcome.result,
        error: outcome.error ?? "cancelled",
        now,
      });
      if (transitioned) {
        this.metrics?.inc("jobs_cancelled_total", { kind: job.kind });
        Audit.record(this.db, {
          userId: job.userId,
          event: "job.cancelled",
          target: job.id,
          meta: { kind: job.kind, durationMs },
        }, now);
        this.updateScheduleRun(job.id, "cancelled", outcome.error ?? "cancelled", now);
        this.emitResults(job, payload, "cancelled", outcome.result ?? outcome.error ?? "cancelled", now);
      }
      return finished ?? getJob(this.db, job.id)!;
    }

    const errorText = outcome.error ?? "job_failed";
    if (outcome.retryable === false) {
      const { job: finished, transitioned } = completeRunningJob(this.db, job.id, {
        state: "failed",
        result: outcome.result ?? errorText,
        error: errorText,
        now,
      });
      if (transitioned) {
        this.metrics?.inc("jobs_failed_total", { kind: job.kind });
        Audit.record(this.db, {
          userId: job.userId,
          event: "job.failed",
          target: job.id,
          meta: { kind: job.kind, attempts: job.attempts, error: errorText, retryable: false },
        }, now);
        this.updateScheduleRun(job.id, "failed", errorText, now);
        this.emitResults(job, payload, "failed", outcome.result ?? errorText, now);
      }
      return finished ?? getJob(this.db, job.id)!;
    }
    const failure = failJobOrRetry(this.db, job.id, {
      error: errorText,
      now,
      backoffBaseMs: this.retryBackoffBaseMs,
    });
    const current = failure?.job ?? getJob(this.db, job.id)!;
    if (failure?.retried) {
      this.metrics?.inc("jobs_retried_total", { kind: job.kind });
      Audit.record(this.db, {
        userId: job.userId,
        event: "job.retry",
        target: job.id,
        meta: { kind: job.kind, attempts: current.attempts, notBefore: current.notBefore, error: errorText },
      }, now);
      return current;
    }
    if (current.state !== "failed" || !failure?.deadLettered) {
      // Another transition (e.g. cancellation) won while the worker was failing; do not emit a
      // failed result that would overwrite the terminal state.
      return current;
    }
    this.metrics?.inc("jobs_failed_total", { kind: job.kind });
    if (failure?.deadLettered) this.metrics?.inc("jobs_dead_letter_total", { kind: job.kind });
    Audit.record(this.db, {
      userId: job.userId,
      event: failure?.deadLettered ? "job.dead_letter" : "job.failed",
      target: job.id,
      meta: {
        kind: job.kind,
        attempts: current.attempts,
        maxAttempts: current.maxAttempts,
        error: errorText,
      },
    }, now);
    this.updateScheduleRun(job.id, "failed", errorText, now);
    this.emitResults(job, payload, "failed", outcome.result ?? errorText, now);
    return current;
  }

  private finishRoutineFailure(job: JobRecord, errorText: string, now: Date): void {
    const payload = (job.payload && typeof job.payload === "object" ? job.payload : {}) as Record<string, any>;
    this.updateScheduleRun(job.id, "failed", errorText, now);
    this.emitResults(job, payload, "failed", errorText, now);
  }

  private updateScheduleRun(jobId: string, state: string, detail: string | null, now: Date): void {
    try {
      if (detail === null) {
        this.db
          .query("UPDATE schedule_runs SET state = ?, updated_at = ? WHERE job_id = ?")
          .run(state, now.toISOString(), jobId);
      } else {
        this.db
          .query(
            "UPDATE schedule_runs SET state = ?, detail = CASE WHEN detail IS NULL OR detail = '' THEN ? ELSE detail || '; ' || ? END, updated_at = ? WHERE job_id = ?",
          )
          .run(state, detail, detail, now.toISOString(), jobId);
      }
    } catch {
      // schedule_runs is optional for one-off /v1/jobs jobs
    }
  }

  private emitResults(
    job: JobRecord,
    payload: Record<string, any>,
    state: "done" | "failed" | "cancelled",
    result: unknown,
    now: Date,
    emit = true,
  ): void {
    if (!emit) return;
    if (typeof payload.routineId === "string" && payload.routineId) {
      writeHandoffResult(
        this.db,
        job.userId,
        {
          jobId: job.id,
          ref: payload.routineId,
          title: typeof payload.routineName === "string" && payload.routineName ? payload.routineName : "Routine",
          state,
          result,
          host: "server",
          endedAt: now,
        },
        { notifier: this.notifier, metrics: this.metrics, now },
      );
    }
    if (typeof payload.commandId === "string" && payload.commandId) {
      writeCommandResult(
        this.db,
        job.userId,
        {
          commandId: payload.commandId,
          state,
          result,
          endedAt: now,
          routineId: payload.routineId ?? null,
        },
        { notifier: this.notifier, metrics: this.metrics, now },
      );
    }
  }

  private async execute(job: JobRecord): Promise<ExecutedOutcome> {
    const payload = (job.payload && typeof job.payload === "object" ? job.payload : {}) as Record<string, any>;
    const { gateEffect, requireGrant } = await import("../policy/gate");
    const grantId =
      typeof payload._grantId === "string" && payload._grantId
        ? payload._grantId
        : typeof payload.grantId === "string" && payload.grantId
          ? payload.grantId
          : undefined;
    const trustedGatePassed = payload._gatePassed === true;
    const gateData: Record<string, any> = {};
    for (const [key, value] of Object.entries(payload)) {
      if (key === "grantId" || key.startsWith("_")) continue;
      gateData[key] = value;
    }
    // Every job kind is an external effect unless a trusted server-side producer already ran
    // the gate and consumed its grant. External payloads can never carry `_`-prefixed flags.
    // A trusted producer accepting a webhook only gates the inbound dispatch; agent/model
    // jobs still produce external text output, so they always re-run the gate (and its
    // fail-closed auto-review) at execution time — later policy changes are respected too.
    const isSessionBrowserJob = job.kind === "browser" && typeof payload.sessionId === "string" && payload.sessionId;
    const isExternalOutputJob = job.kind === "agent" || job.kind === "model";
    const mustRunGate = !trustedGatePassed || isExternalOutputJob;
    let gateDecision: { decision: "allow" | "ask" | "deny"; status: string; reason: string; actionHash?: string } = {
      decision: "allow",
      status: "allowed",
      reason: "gate_passed",
    };
    if (mustRunGate) {
      const gate = await gateEffect(
        this.db,
        this.config,
        {
          userId: job.userId,
          tool: isSessionBrowserJob ? "browser" : "jobs",
          action: isSessionBrowserJob ? "session_job" : job.kind,
          actionData: isSessionBrowserJob
            ? { sessionId: payload.sessionId, actions: payload.actions, site: payload.site }
            : gateData,
          scope: "tool",
          target: isSessionBrowserJob ? payload.sessionId : job.id,
          context: {
            externalOutput: isExternalOutputJob,
            // A trusted producer already consumed its approval grant; do not re-present it.
            grantId: trustedGatePassed ? undefined : grantId,
            ...(isExternalOutputJob
              ? {
                  text:
                    typeof payload.prompt === "string"
                      ? payload.prompt
                      : typeof payload.text === "string"
                        ? payload.text
                        : undefined,
                  context: gateData,
                }
              : {}),
          },
          now: this.now(),
          metrics: this.metrics,
        },
        this.gateDeps ?? {},
      );
      gateDecision = gate;
      if (gate.decision !== "allow") {
        return {
          state: "failed",
          result: gate.status,
          error: `policy_${gate.decision}:${gate.reason}`,
          retryable: false,
        };
      }
    }
    if (grantId && !trustedGatePassed) {
      const consumed = requireGrant(this.db, {
        grantId,
        actionHash: gateDecision.actionHash ?? "",
        userId: job.userId,
        now: this.now(),
        metrics: this.metrics,
      });
      if (!consumed.ok) {
        return {
          state: "failed",
          result: "denied",
          error: `grant_${consumed.reason ?? "invalid"}`,
          retryable: false,
        };
      }
    }
    // Internal routing flags (grant id, gate-passed) must never leak to runners/host payloads.
    const cleanPayload: Record<string, any> = {};
    for (const [key, value] of Object.entries(payload)) {
      if (key === "grantId" || key.startsWith("_")) continue;
      cleanPayload[key] = value;
    }
    if (job.kind === "webhook_outbound") {
      const { runWebhookOutboundJob } = await import("../webhooks/outbound");
      return await runWebhookOutboundJob(this.db, this.config, job, {
        ...(this.webhookOutbound ?? {}),
        metrics: this.metrics,
        logger: this.logger,
        now: this.now,
      });
    }
    if (job.kind === "room_turn") {
      // Room turns execute inline in the API request (durable row tracks cancel/pause).
      // A stale reclaimed row is not re-run out of band; mark it non-retryable.
      return { state: "failed", error: "room_turn_not_resumable", retryable: false };
    }
    if (job.kind === "browser" && typeof payload.sessionId === "string" && payload.sessionId) {
      const actions = Array.isArray(payload.actions) ? payload.actions : Array.isArray(payload.steps) ? payload.steps : null;
      if (!actions) return { state: "failed", error: "invalid_action: payload.actions must be an array", retryable: false };
      try {
        let res: { ok?: boolean; state: "done" | "failed" | "cancelled"; result?: unknown; error?: string };
        if (this.browserSessionRunner) {
          res = await this.browserSessionRunner({
            jobId: job.id,
            userId: job.userId,
            sessionId: payload.sessionId,
            actions,
            payload: cleanPayload,
          });
        } else {
          const { runBrowserSessionJob } = await import("../browser/worker");
          const { join } = await import("node:path");
          const workspace = join(this.config.dataDir, "workspaces", job.id);
          const host = this.hostClient as any;
          const remoteRunner =
            !this.browserEngineFactory && host && typeof host.browserSessionJob === "function"
              ? (input: any) =>
                host.browserSessionJob({
                  jobId: job.id,
                  userId: job.userId,
                  sessionId: payload.sessionId,
                  routineId: typeof payload.routineId === "string" ? payload.routineId : null,
                  origin: input.origin,
                  actions: input.actions,
                  profile: input.profile,
                  timeoutMs: input.timeoutMs,
                })
              : undefined;
          const out = await runBrowserSessionJob(this.db, this.config, job.userId, payload.sessionId, actions, {
            workspace,
            outputDir: join(workspace, "output"),
            timeoutMs: typeof payload.timeoutMs === "number" ? payload.timeoutMs : 60_000,
            remoteRunner,
            engineFactory: this.browserEngineFactory,
            lookup: this.browserLookup,
            allowLoopback: this.browserAllowLoopback,
            now: this.now(),
            metrics: this.metrics,
          });
          res = { ok: out.ok, state: out.state, result: out.result, error: out.error };
        }
        if (res.state === "done") return { state: "done", result: res.result };
        if (res.state === "cancelled") return { state: "cancelled", result: res.result, error: res.error ?? "cancelled" };
        return { state: "failed", result: res.result, error: res.error ?? "browser_job_failed", retryable: false };
      } catch (err) {
        return {
          state: "failed",
          error: `browser_job_failed: ${err instanceof Error ? err.message : String(err)}`,
          retryable: false,
        };
      }
    }
    if (job.kind === "index" && typeof payload.libraryItemId === "string" && payload.libraryItemId) {
      try {
        const { runLibraryIndexJob } = await import("../library/jobs");
        const item = await runLibraryIndexJob(this.db, this.config, job.userId, cleanPayload, {
          now: this.now(),
          metrics: this.metrics,
          hostClient: this.hostClient,
          useHostIndex: true,
        });
        if (item.status === "ready") return { state: "done", result: { itemId: item.id, status: item.status, chunks: item.chunks } };
        return { state: "failed", result: { itemId: item.id, status: item.status }, error: item.error ?? "library_index_failed", retryable: false };
      } catch (err) {
        return {
          state: "failed",
          error: `library_index_failed: ${err instanceof Error ? err.message : String(err)}`,
          retryable: false,
        };
      }
    }
    if (job.kind === "agent" || job.kind === "model") {
      const res = await this.modelRunner(
        {
          userId: job.userId,
          routineId: typeof payload.routineId === "string" ? payload.routineId : null,
          jobId: job.id,
          prompt: typeof payload.prompt === "string" ? payload.prompt : "",
          title: payload.routineName ?? payload.title,
          now: this.now(),
        },
        { logger: this.logger, metrics: this.metrics },
      );
      if (res.state === "done") return { state: "done", result: res.result };
      const nonRetryable = res.errorCode === "model_key_missing" || res.errorCode === "model_daily_limit" || res.errorCode === "empty_prompt";
      return { state: "failed", result: res.result, error: res.result, retryable: !nonRetryable };
    }
    if (!this.hostClient) {
      return { state: "failed", error: "host_not_configured: agent-host internal client is not configured" };
    }
    try {
      const res = await this.hostClient.runJob({ id: job.id, kind: job.kind, payload: cleanPayload });
      if (res.state === "done") return { state: "done", result: res.result };
      if (res.state === "cancelled") return { state: "cancelled", result: res.result, error: res.error ?? "cancelled" };
      return { state: "failed", result: res.result, error: res.error ?? "host_job_failed" };
    } catch (err) {
      const message = err instanceof Error ? err.message : String(err);
      return { state: "failed", error: `host_dispatch_failed: ${message}` };
    }
  }

  /** Processes a signed host callback that reports a terminal outcome for a running job. */
  async handleResultCallback(input: {
    jobId: string;
    state: "done" | "failed" | "cancelled";
    result?: unknown;
    error?: string;
  }): Promise<JobRecord | null> {
    const now = this.now();
    const job = getJob(this.db, input.jobId);
    if (!job) return null;
    if (job.state !== "running") return job;
    const { job: finished, transitioned } = completeRunningJob(this.db, job.id, {
      state: input.state,
      result: input.result,
      error: input.error ?? (input.state === "done" ? null : input.state),
      now,
    });
    if (!transitioned) return finished ?? getJob(this.db, job.id);
    const payload = (job.payload && typeof job.payload === "object" ? job.payload : {}) as Record<string, any>;
    if (input.state === "done") {
      this.metrics?.inc("jobs_completed_total", { kind: job.kind });
      Audit.record(this.db, { userId: job.userId, event: "job.completed", target: job.id, meta: { kind: job.kind, via: "callback" } }, now);
    } else if (input.state === "cancelled") {
      this.metrics?.inc("jobs_cancelled_total", { kind: job.kind });
    } else {
      this.metrics?.inc("jobs_failed_total", { kind: job.kind });
      Audit.record(this.db, { userId: job.userId, event: "job.failed", target: job.id, meta: { kind: job.kind, via: "callback" } }, now);
    }
    this.updateScheduleRun(job.id, input.state, input.state === "failed" ? input.error ?? "failed" : null, now);
    this.emitResults(job, payload, input.state, input.result ?? input.error, now);
    return finished ?? getJob(this.db, job.id);
  }

  async cancelJob(jobId: string, opts: { userId?: string } = {}): Promise<{ found: boolean; cancelled: boolean; job?: JobRecord }> {
    const now = this.now();
    const existing = getJob(this.db, jobId, opts.userId);
    if (!existing) return { found: false, cancelled: false };
    const wasRunning = existing.state === "running";
    const res = cancelJobRow(this.db, jobId, { now, userId: opts.userId });
    if (res.cancelled && wasRunning && this.hostClient) {
      try {
        await this.hostClient.cancelJob(jobId);
      } catch (err) {
        this.logger.warn("host cancel failed", { jobId, error: err instanceof Error ? err.message : String(err) });
      }
    }
    if (res.cancelled && res.job) {
      this.metrics?.inc("jobs_cancelled_total", { kind: res.job.kind });
      Audit.record(this.db, {
        userId: res.job.userId,
        event: "job.cancelled",
        target: res.job.id,
        meta: { kind: res.job.kind },
      }, now);
      this.updateScheduleRun(res.job.id, "cancelled", "cancelled", now);
    }
    return res;
  }
}

export function createDispatcher(opts: DispatcherOptions): Dispatcher {
  return new Dispatcher(opts);
}

/** Update a schedule_runs row's state by id (helper used by scheduler tests/callers). */
export function markScheduleRunState(
  db: Database,
  scheduleId: string,
  slot: string,
  state: string,
  detail?: string | null,
  now: Date = new Date(),
): void {
  withTransaction(db, () => {
    if (detail === undefined) {
      db.query("UPDATE schedule_runs SET state = ?, updated_at = ? WHERE schedule_id = ? AND slot = ?").run(
        state,
        now.toISOString(),
        scheduleId,
        slot,
      );
    } else {
      db.query("UPDATE schedule_runs SET state = ?, detail = ?, updated_at = ? WHERE schedule_id = ? AND slot = ?").run(
        state,
        detail,
        now.toISOString(),
        scheduleId,
        slot,
      );
    }
  });
}
