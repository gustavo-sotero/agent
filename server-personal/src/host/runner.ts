import { mkdirSync } from "node:fs";
import { join } from "node:path";
import type { Logger } from "../shared/log";
import type { Metrics } from "../observability/metrics";
import { resolveConfined, validateSafeId, isWithinDir } from "../security/paths";
import { getJobLimits, type JobLimits } from "./limits";
import { runScriptWorker, type ScriptPayload } from "./workers/script";
import { runHttpWorker, type HttpPayload } from "./workers/http";
import { runBrowserWorker, type BrowserEngineFactory, type BrowserAction } from "./workers/browser";
import { runOcrWorker } from "./workers/ocr";
import { runTranscribeWorker, type TranscribeAdapter } from "./workers/transcribe";
import { localEmbed } from "./workers/index";

export interface WorkerResult {
  state: "done" | "failed" | "cancelled";
  result?: unknown;
  error?: string;
}

export interface RunOutcome extends WorkerResult {
  durationMs: number;
}

export function killProcessTree(pid: number, child?: { kill: (signal?: any) => unknown }): void {
  if (!Number.isInteger(pid) || pid <= 0) return;
  if (process.platform === "win32") {
    // taskkill /T walks the parent-child tree, including detached Bun grandchildren.
    try {
      Bun.spawnSync(["taskkill", "/PID", String(pid), "/T", "/F"], {
        stdout: "ignore",
        stderr: "ignore",
        stdin: "ignore",
      });
    } catch {
      // fall through to child.kill
    }
    try {
      child?.kill();
    } catch {
      // ignore
    }
    return;
  }
  try {
    process.kill(-pid, "SIGKILL");
  } catch {
    // ignore
  }
  try {
    process.kill(pid, "SIGKILL");
  } catch {
    // ignore
  }
  try {
    child?.kill("SIGKILL");
  } catch {
    // ignore
  }
}

export interface JobRunnerOptions {
  dataDir: string;
  allowLoopback?: boolean;
  logger?: Logger;
  metrics?: Metrics;
  nowMs?: () => number;
  fetchImpl?: typeof fetch;
  lookup?: (hostname: string) => Promise<{ address: string; family?: number }[]>;
  isPaused?: (job: RunJobInput) => boolean;
  browserEngineFactory?: BrowserEngineFactory;
  chromiumBin?: string;
  ocrEngine?: any;
  transcribeAdapter?: TranscribeAdapter;
}

export interface RunJobInput {
  id: string;
  kind: string;
  payload?: any;
  userId?: string;
}

export class JobRunner {
  private active = new Map<string, { controller: AbortController; cancelled: boolean; job: RunJobInput }>();
  private readonly dataDir: string;
  private readonly allowLoopback: boolean;
  private readonly logger?: Logger;
  private readonly metrics?: Metrics;
  private readonly nowMs: () => number;
  private readonly fetchImpl?: typeof fetch;
  private readonly lookup?: (hostname: string) => Promise<{ address: string; family?: number }[]>;
  private readonly isPaused?: (job: RunJobInput) => boolean;
  private readonly browserEngineFactory?: BrowserEngineFactory;
  private readonly chromiumBin?: string;
  private readonly ocrEngine?: any;
  private readonly transcribeAdapter?: TranscribeAdapter;

  constructor(opts: JobRunnerOptions) {
    if (!opts.dataDir) throw new Error("dataDir is required");
    this.dataDir = opts.dataDir;
    this.allowLoopback = Boolean(opts.allowLoopback);
    this.logger = opts.logger;
    this.metrics = opts.metrics;
    this.nowMs = opts.nowMs ?? (() => Date.now());
    this.fetchImpl = opts.fetchImpl;
    this.lookup = opts.lookup;
    this.isPaused = opts.isPaused;
    this.browserEngineFactory = opts.browserEngineFactory;
    this.chromiumBin = opts.chromiumBin;
    this.ocrEngine = opts.ocrEngine;
    this.transcribeAdapter = opts.transcribeAdapter;
  }

  workspaceFor(jobId: string): string {
    validateSafeId(jobId, "jobId");
    const root = join(this.dataDir, "workspaces");
    mkdirSync(root, { recursive: true });
    const workspace = resolveConfined(root, jobId);
    if (!isWithinDir(this.dataDir, workspace)) throw new Error("workspace path escapes DATA_DIR");
    return workspace;
  }

  cancel(jobId: string, reason = "cancelled"): boolean {
    const active = this.active.get(jobId);
    if (!active) return false;
    active.cancelled = true;
    try {
      active.controller.abort(new Error(reason));
    } catch {
      // already aborted
    }
    return true;
  }

  /** Aborts every active job whose context matches the predicate (used by pause push). */
  cancelWhere(predicate: (job: RunJobInput) => boolean, reason = "paused"): string[] {
    const cancelled: string[] = [];
    for (const [jobId, active] of [...this.active.entries()]) {
      let matches = false;
      try {
        matches = predicate(active.job);
      } catch {
        matches = false;
      }
      if (matches && this.cancel(jobId, reason)) cancelled.push(jobId);
    }
    return cancelled;
  }

  activeJobs(): RunJobInput[] {
    return [...this.active.values()].map((entry) => entry.job);
  }

  async run(job: RunJobInput): Promise<RunOutcome> {
    const started = this.nowMs();
    let jobId: string;
    try {
      jobId = validateSafeId(job.id, "jobId");
    } catch (err) {
      return { state: "failed", error: err instanceof Error ? err.message : String(err), durationMs: 0 };
    }
    const limits = getJobLimits(job.kind);
    if (!limits) {
      return { state: "failed", error: `unsupported_kind: ${String(job.kind).slice(0, 64)}`, durationMs: 0 };
    }
    if (!["script", "http", "browser", "ocr", "transcribe", "index"].includes(job.kind)) {
      return { state: "failed", error: `worker_not_implemented: ${job.kind}`, durationMs: 0 };
    }
    if (this.active.has(jobId)) {
      return { state: "failed", error: "job_already_running", durationMs: 0 };
    }
    if (this.isPaused?.(job)) {
      return { state: "cancelled", error: "paused", durationMs: 0 };
    }
    const payload = (job.payload && typeof job.payload === "object" ? job.payload : {}) as Record<string, any>;
    const timeoutMs = resolveTimeoutMs(limits, payload.timeoutMs);
    let workspace = "";
    try {
      workspace = this.workspaceFor(jobId);
      mkdirSync(workspace, { recursive: true });
    } catch (err) {
      return { state: "failed", error: `invalid_workspace: ${err instanceof Error ? err.message : String(err)}`, durationMs: 0 };
    }

    const controller = new AbortController();
    this.active.set(jobId, { controller, cancelled: false, job });
    // Re-check after registration so a pause pushed between the first check and active.set
    // can never let the worker start (the pause handler cancels everything in active).
    if (this.isPaused?.(job)) {
      this.active.delete(jobId);
      return { state: "cancelled", error: "paused", durationMs: this.nowMs() - started };
    }
    const timer = setTimeout(() => controller.abort(new Error("timeout")), Math.max(1, timeoutMs));

    let outcome: WorkerResult;
    try {
      if (job.kind === "script") {
        outcome = await runScriptWorker({
          jobId,
          payload: payload as ScriptPayload,
          workspace,
          limits,
          timeoutMs,
          signal: controller.signal,
          killTree: killProcessTree,
          nowMs: this.nowMs,
        });
      } else if (job.kind === "browser") {
        outcome = await runBrowserWorker({
          jobId,
          payload: { actions: payload.actions ?? payload.steps, timeoutMs: payload.timeoutMs },
          workspace,
          limits,
          timeoutMs,
          signal: controller.signal,
          isPaused: () => this.isPaused?.(job) === true,
          nowMs: this.nowMs,
          lookup: this.lookup,
          allowLoopback: this.allowLoopback,
          engineFactory: this.browserEngineFactory,
        });
      } else if (job.kind === "ocr") {
        const res = await runOcrWorker({
          payload,
          engine: this.ocrEngine ?? payload.engine,
          signal: controller.signal,
          timeoutMs,
          killTree: killProcessTree,
          workspace,
          dataDir: this.dataDir,
        });
        if (!res.ok && res.error === "cancelled") outcome = { state: "cancelled", error: "cancelled" };
        else if (!res.ok && res.error === "timeout") outcome = { state: "failed", error: "timeout" };
        else outcome = res.ok ? { state: "done", result: { text: res.text, engine: res.engine } } : { state: "failed", error: res.error };
      } else if (job.kind === "transcribe") {
        const res = await runTranscribeWorker(
          {
            payload,
            adapter: this.transcribeAdapter ?? payload.adapter,
            signal: controller.signal,
            timeoutMs,
            workspace,
            dataDir: this.dataDir,
            killTree: killProcessTree,
          },
          undefined,
          this.fetchImpl ? { fetchImpl: this.fetchImpl } : {},
        );
        if (!res.ok && res.error === "cancelled") outcome = { state: "cancelled", error: "cancelled" };
        else if (!res.ok && res.error === "timeout") outcome = { state: "failed", error: "timeout" };
        else outcome = res.ok ? { state: "done", result: { text: res.text, engine: res.engine } } : { state: "failed", error: res.error };
      } else if (job.kind === "index") {
        const texts = Array.isArray(payload.texts) ? payload.texts.map((t: any) => String(t)) : [];
        if (texts.length === 0) outcome = { state: "failed", error: "index_requires_texts" };
        else outcome = { state: "done", result: { vectors: texts.map((t: string) => localEmbed(t)), engine: "local" } };
      } else {
        outcome = await runHttpWorker({
          jobId,
          payload: payload as HttpPayload,
          limits,
          timeoutMs,
          signal: controller.signal,
          allowLoopback: this.allowLoopback,
          nowMs: this.nowMs,
          fetchImpl: this.fetchImpl,
          lookup: this.lookup,
        });
      }
    } catch (err) {
      outcome = { state: "failed", error: err instanceof Error ? err.message : String(err) };
    } finally {
      clearTimeout(timer);
      this.active.delete(jobId);
    }
    if (outcome.state === "cancelled" && controller.signal.aborted) {
      const reason = controller.signal.reason;
      const message = reason && typeof reason === "object" && typeof (reason as any).message === "string" ? (reason as any).message : "";
      if (message === "paused") outcome = { ...outcome, error: "paused" };
    }
    const durationMs = this.nowMs() - started;
    const finalState = outcome.state === "failed" && outcome.error?.startsWith("timeout") ? "failed" : outcome.state;
    this.metrics?.inc("host_jobs_total", { kind: job.kind, state: finalState });
    this.metrics?.setGauge("host_job_last_duration_ms", durationMs, { kind: job.kind });
    this.logger?.debug("host job finished", {
      jobId,
      kind: job.kind,
      state: finalState,
      durationMs,
      error: outcome.error ?? null,
    });
    return { ...outcome, state: finalState, durationMs };
  }
}

export function resolveTimeoutMs(limits: JobLimits, requested?: unknown): number {
  const base = limits.timeoutMs > 0 ? limits.timeoutMs : 60_000;
  if (typeof requested === "number" && Number.isFinite(requested) && requested > 0) {
    return Math.max(1, Math.min(base, Math.trunc(requested)));
  }
  return base;
}
