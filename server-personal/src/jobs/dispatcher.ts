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
import { InternalClient } from "./internalClient";
import { deliverOutboundWebhook, WEBHOOK_RETRY_BASE_MS } from "../webhooks/retry";
import { decryptSecret, getWebhookRow } from "../webhooks/store";
import { OUTBOUND_WEBHOOK_JOB_KIND } from "../webhooks/outbound";
import type { SsrfOptions } from "../security/ssrf";
import { validateSessionActions } from "../browser/worker";
import { getBrowserSession, getBrowserSessionRow, recordBrowserSessionSync } from "../browser/sessions";
import { getBrowserProfile, saveBrowserProfile, type BrowserProfileData } from "../browser/profiles";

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
  /** Optional fake HTTP transport for outbound webhook tests. */
  fetchImpl?: typeof fetch;
  webhookFetchImpl?: typeof fetch;
  outboundFetchImpl?: typeof fetch;
  webhookRetryBaseMs?: number;
  webhookSsrf?: SsrfOptions;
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
  private readonly webhookFetchImpl?: typeof fetch;
  private readonly webhookRetryBaseMs: number;
  private readonly webhookSsrf?: SsrfOptions;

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
    this.webhookFetchImpl = opts.webhookFetchImpl ?? opts.outboundFetchImpl ?? opts.fetchImpl;
    this.webhookRetryBaseMs = opts.webhookRetryBaseMs ?? WEBHOOK_RETRY_BASE_MS;
    this.webhookSsrf = opts.webhookSsrf;
    this.modelRunner = opts.modelRunner ?? ((req, deps) => runModelRoutine(this.db, this.config, req, deps));
    if (opts.hostClient) {
      this.hostClient = opts.hostClient;
    } else if (opts.hostUrl) {
      this.hostClient = new InternalClient({
        baseUrl: opts.hostUrl,
        secret: opts.config.hostInternalSecret,
        timeoutMs: opts.hostTimeoutMs,
        allowPrivateNetwork: true,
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
      backoffBaseMs: job.kind === OUTBOUND_WEBHOOK_JOB_KIND ? this.webhookRetryBaseMs : this.retryBackoffBaseMs,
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
    let wrote = false;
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
        { metrics: this.metrics, now },
      );
      wrote = true;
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
        { metrics: this.metrics, now },
      );
      wrote = true;
    }
    // One job result may write both a routine handoff and a command result; wake once.
    if (wrote) this.notifier?.notify(job.userId);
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
    const gateData: Record<string, any> = { ...payload };
    delete gateData._grantId;
    delete gateData.grantId;
    // Every job kind is an external effect: default policy applies (ask) even with no saved
    // policy. Grants are validated by the gate and consumed exactly once before execution.
    const isSessionBrowserJob = job.kind === "browser" && typeof payload.sessionId === "string" && payload.sessionId;
    const isOutboundWebhook = job.kind === OUTBOUND_WEBHOOK_JOB_KIND;
    const gate = await gateEffect(this.db, this.config, {
      userId: job.userId,
      tool: isOutboundWebhook ? "webhook" : isSessionBrowserJob ? "browser" : "jobs",
      action: isOutboundWebhook ? "dispatch" : isSessionBrowserJob ? "session_job" : job.kind,
      actionData: isOutboundWebhook
        ? { webhookId: payload.webhookId, eventType: payload.eventType, deliveryId: payload.deliveryId, payload: payload.payload }
        : isSessionBrowserJob
          ? { sessionId: payload.sessionId, actions: payload.actions, site: payload.site }
          : gateData,
      scope: "job",
      target: isOutboundWebhook && typeof payload.webhookId === "string" ? payload.webhookId : isSessionBrowserJob ? payload.sessionId : job.id,
      context: {
        externalOutput: job.kind === "agent" || job.kind === "model",
        grantId,
      },
      now: this.now(),
      metrics: this.metrics,
    });
    if (gate.decision !== "allow") {
      return {
        state: "failed",
        result: gate.status,
        error: `policy_${gate.decision}:${gate.reason}`,
        retryable: false,
      };
    }
    if (grantId) {
      const consumed = requireGrant(this.db, {
        grantId,
        actionHash: gate.actionHash ?? "",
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
    if (isOutboundWebhook) {
      return this.executeOutboundWebhook(job, payload);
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
            payload,
          });
        } else {
          if (!this.hostClient) {
            return { state: "failed", error: "host_not_configured: agent-host is not configured for browser jobs", retryable: false };
          }
          const now = this.now();
          const session = getBrowserSession(this.db, this.config, job.userId, payload.sessionId, {
            now,
            metrics: this.metrics,
          });
          if (!session || session.status !== "active") {
            return {
              state: "failed",
              error: session ? `session_${session.status}` : "session_not_found",
              retryable: false,
            };
          }
          const validated = validateSessionActions(actions, session.origin, this.config, {
            allowLoopback: this.browserAllowLoopback,
            lookup: this.browserLookup,
          });
          const profile = getBrowserProfile(this.db, this.config, job.userId, payload.sessionId) ?? { cookies: [], storage: {} };
          const timeoutMs = typeof payload.timeoutMs === "number" ? payload.timeoutMs : 60_000;
          const out = await this.hostClient.runJob({
            id: job.id,
            kind: "browser",
            network: { mode: "proxy", allowHosts: this.config.browserSiteAllowlist },
            payload: {
              sessionId: payload.sessionId,
              origin: session.origin,
              sessionOrigin: session.origin,
              actions: validated,
              profile,
              captureNativeUrl: true,
              exportProfile: true,
              timeoutMs,
            },
          });
          if (out.state === "done") {
            const raw = (out.result && typeof out.result === "object" ? out.result : {}) as Record<string, any>;
            const exported = raw.exportedProfile as BrowserProfileData | undefined;
            if (exported && typeof exported === "object" && Array.isArray(exported.cookies)) {
              const current = getBrowserSessionRow(this.db, job.userId, payload.sessionId);
              if (current && current.status === "active") {
                try {
                  saveBrowserProfile(
                    this.db,
                    this.config,
                    job.userId,
                    payload.sessionId,
                    {
                      cookies: exported.cookies.slice(0, 500),
                      storage:
                        exported.storage && typeof exported.storage === "object" && !Array.isArray(exported.storage)
                          ? exported.storage
                          : {},
                    },
                    new Date(now.getTime()),
                  );
                } catch {
                  // profile persistence failure must not expose profile contents
                }
              }
            }
            const finished = new Date(this.now().getTime());
            const row = getBrowserSessionRow(this.db, job.userId, payload.sessionId);
            if (row) {
              this.db
                .query("UPDATE browser_sessions SET last_used_at = ?, updated_at = ? WHERE id = ? AND user_id = ?")
                .run(finished.toISOString(), finished.toISOString(), payload.sessionId, job.userId);
              const fresh = getBrowserSessionRow(this.db, job.userId, payload.sessionId);
              if (fresh) recordBrowserSessionSync(this.db, job.userId, fresh, finished, false);
            }
            Audit.record(
              this.db,
              { userId: job.userId, event: "browser.session_job_done", target: payload.sessionId, meta: { steps: raw.steps ?? 0 } },
              finished,
            );
            this.metrics?.inc("browser_session_jobs_total", { outcome: "done" });
            const { exportedProfile: _omit, ...visible } = raw;
            return { state: "done", result: { ...visible, sessionId: payload.sessionId } };
          }
          if (out.state === "failed" || out.state === "cancelled") {
            Audit.record(
              this.db,
              {
                userId: job.userId,
                event: "browser.session_job_failed",
                target: payload.sessionId,
                meta: { error: String(out.error ?? "browser_job_failed").slice(0, 120) },
              },
              this.now(),
            );
            this.metrics?.inc("browser_session_jobs_total", { outcome: "failed" });
          }
          res = { ok: out.state === "done", state: out.state, result: out.result, error: out.error };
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
        const item = await runLibraryIndexJob(this.db, this.config, job.userId, payload, {
          now: this.now(),
          metrics: this.metrics,
          hostClient: this.hostClient,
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
      const res = await this.hostClient.runJob({ id: job.id, kind: job.kind, payload });
      if (res.state === "done") return { state: "done", result: res.result };
      if (res.state === "cancelled") return { state: "cancelled", result: res.result, error: res.error ?? "cancelled" };
      return { state: "failed", result: res.result, error: res.error ?? "host_job_failed" };
    } catch (err) {
      const message = err instanceof Error ? err.message : String(err);
      return { state: "failed", error: `host_dispatch_failed: ${message}` };
    }
  }

  private async executeOutboundWebhook(job: JobRecord, payload: Record<string, any>): Promise<ExecutedOutcome> {
    const webhookId = typeof payload.webhookId === "string" ? payload.webhookId : "";
    if (!webhookId) return { state: "failed", error: "invalid_webhook_job", retryable: false };
    const webhook = getWebhookRow(this.db, webhookId);
    if (!webhook || webhook.user_id !== job.userId) return { state: "failed", error: "webhook_not_found", retryable: false };
    if (!webhook.enabled) return { state: "failed", error: "webhook_disabled", retryable: false };
    const url = webhook.destination_url;
    if (!url) return { state: "failed", error: "webhook_destination_missing", retryable: false };
    let secret: string;
    try {
      secret = decryptSecret(webhook, this.config);
    } catch {
      return { state: "failed", error: "webhook_secret_unavailable", retryable: false };
    }
    const attempt = Math.max(1, Number(job.attempts ?? 1));
    const maxAttempts = Math.max(1, Number(job.maxAttempts ?? 4));
    const res = await deliverOutboundWebhook({
      url,
      payload: payload.payload ?? {},
      secret,
      deliveryId: typeof payload.deliveryId === "string" ? payload.deliveryId : undefined,
      attempt,
      maxAttempts,
      baseDelayMs: this.webhookRetryBaseMs,
      fetchImpl: this.webhookFetchImpl,
      ssrf: this.webhookSsrf,
    });
    const now = this.now();
    if (res.ok) {
      this.metrics?.inc("webhook_outbound_total", { outcome: "sent" });
      return { state: "done", result: res };
    }
    const error = res.error ?? res.code ?? "webhook_outbound_failed";
    // Persist the last attempt result/state on the job row before the dispatcher schedules the retry.
    try {
      this.db.query("UPDATE jobs SET result = ?, updated_at = ? WHERE id = ?").run(JSON.stringify(res), now.toISOString(), job.id);
    } catch {
      // result persistence is best-effort; attempts/not_before remain the durable retry state
    }
    this.metrics?.inc("webhook_outbound_total", {
      outcome: res.retryable ? "retryable_failure" : "failed",
      status: res.status ? String(res.status) : "none",
    });
    return { state: "failed", result: res, error, retryable: res.retryable };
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
