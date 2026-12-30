import { mkdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import type { Logger } from "../shared/log";
import type { Metrics } from "../observability/metrics";
import { resolveConfined, validateSafeId, isWithinDir } from "../security/paths";
import { getJobLimits, HOST_INTERNAL_JOB_KINDS, type JobLimits } from "./limits";
import { runScriptWorker, type ScriptPayload } from "./workers/script";
import { runHttpWorker, type HttpPayload } from "./workers/http";
import { runBrowserWorker, type BrowserEngineFactory, type BrowserAction } from "./workers/browser";
import { runOcrWorker } from "./workers/ocr";
import { runTranscribeWorker, type TranscribeAdapter } from "./workers/transcribe";
import { localEmbed } from "./workers/index";
import { SandboxError, validateSandboxFiles, type HostNetworkPolicy, type SandboxRuntimeOptions } from "./sandbox";
import { runSandboxedJob } from "./sandboxJob";
import type { HostRuntimeConfig } from "../shared/config";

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
  filesDir?: string;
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
  sandbox?: SandboxRuntimeOptions;
  runtimeConfig?: HostRuntimeConfig;
  allowPorts?: number[];
}

export interface RunJobInput {
  id: string;
  jobId?: string;
  kind: string;
  payload?: any;
  workspaceId?: string;
  userId?: string;
  files?: string[];
  network?: HostNetworkPolicy;
}

export class JobRunner {
  private active = new Map<string, { controller: AbortController; cancelled: boolean }>();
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
  private readonly sandbox: SandboxRuntimeOptions;
  private readonly filesDir: string;
  private readonly runtimeConfig: HostRuntimeConfig;
  private readonly allowPorts?: number[];

  constructor(opts: JobRunnerOptions) {
    if (!opts.dataDir) throw new Error("dataDir is required");
    this.dataDir = opts.dataDir;
    this.filesDir = opts.filesDir ?? join(opts.dataDir, "files");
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
    this.sandbox = opts.sandbox ?? {};
    this.runtimeConfig = opts.runtimeConfig ?? {
      transcribeEngine: "local",
      ocrLang: "eng",
      ocrBin: "tesseract",
      pdftotextBin: "pdftotext",
      pdftoppmBin: "pdftoppm",
      ffmpegBin: "ffmpeg",
      whisperBin: "whisper",
      browserSiteAllowlist: [],
    };
    this.allowPorts = opts.allowPorts;
  }

  /**
   * Tests inject fake engines/adapters or fetch hooks. Production createHost never sets
   * these fields, so every real job goes through the bubblewrap launcher below.
   */
  private hasInjectedWorker(job: RunJobInput, payload: Record<string, any>): boolean {
    if (job.kind === "browser" || job.kind === "pageMonitor.run" || job.kind === "vault.fill") {
      return Boolean(this.browserEngineFactory);
    }
    if (job.kind === "ocr" || job.kind === "library.ocr") return Boolean(this.ocrEngine || payload.engine);
    if (job.kind === "transcribe" || job.kind === "library.transcribe" || job.kind === "meeting.transcribe") {
      return Boolean(this.transcribeAdapter || payload.adapter || this.fetchImpl);
    }
    if (job.kind === "http") return Boolean(this.fetchImpl || this.lookup);
    return false;
  }

  workspaceFor(jobId: string): string {
    validateSafeId(jobId, "jobId");
    const root = join(this.dataDir, "workspaces");
    mkdirSync(root, { recursive: true });
    const workspace = resolveConfined(root, jobId);
    if (!isWithinDir(this.dataDir, workspace)) throw new Error("workspace path escapes DATA_DIR");
    return workspace;
  }

  cancel(jobId: string): boolean {
    const active = this.active.get(jobId);
    if (!active) return false;
    active.cancelled = true;
    active.controller.abort(new Error("cancelled"));
    return true;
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
    const allowedKinds = new Set<string>([
      "script",
      "http",
      "browser",
      "ocr",
      "transcribe",
      "index",
      ...HOST_INTERNAL_JOB_KINDS,
    ]);
    if (!allowedKinds.has(job.kind)) {
      return { state: "failed", error: `unsupported_kind: ${String(job.kind).slice(0, 64)}`, durationMs: 0 };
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
    const active = { controller, cancelled: false };
    this.active.set(jobId, active);
    let timedOut = false;
    const timer = setTimeout(() => {
      if (active.cancelled) return;
      timedOut = true;
      controller.abort(new Error("timeout"));
    }, Math.max(1, timeoutMs));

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
          sandbox: {
            ...this.sandbox,
            dataDir: this.dataDir,
            filesDir: this.filesDir,
            allowLoopback: this.allowLoopback,
            lookup: this.lookup,
            allowPorts: this.allowPorts,
          },
        });
      } else if (job.kind === "monitor.run") {
        outcome = await this.runHostMonitor(job, payload, workspace, limits, timeoutMs, controller.signal);
      } else if (job.kind === "index") {
        const texts = Array.isArray(payload.texts) ? payload.texts.map((t: any) => String(t)) : [];
        if (texts.length === 0) outcome = { state: "failed", error: "index_requires_texts" };
        else {
          outcome = await runSandboxedJob({
            job,
            workspace,
            limits,
            timeoutMs,
            signal: controller.signal,
            killTree: killProcessTree,
            nowMs: this.nowMs,
            dataDir: this.dataDir,
            filesDir: this.filesDir,
            allowLoopback: this.allowLoopback,
            lookup: this.lookup,
            runtimeConfig: this.runtimeConfig,
            sandbox: this.sandbox,
          });
        }
      } else if (this.hasInjectedWorker(job, payload)) {
        // Test seam only: production createHost never injects fake engines/adapters.
        if (job.kind === "browser") {
          outcome = await runBrowserWorker({
            jobId,
            payload: {
              actions: payload.actions ?? payload.steps,
              timeoutMs: payload.timeoutMs,
              captureNativeUrl: payload.captureNativeUrl,
            },
            workspace,
            limits,
            timeoutMs,
            signal: controller.signal,
            nowMs: this.nowMs,
            lookup: this.lookup,
            allowLoopback: this.allowLoopback,
            engineFactory: this.browserEngineFactory,
          });
        } else if (job.kind === "ocr" || job.kind === "library.ocr") {
          const resolved = this.resolveJobFilePayload(job, payload);
          const res = await runOcrWorker({
            payload: resolved ?? payload,
            engine: this.ocrEngine ?? payload.engine,
            signal: controller.signal,
            timeoutMs,
            killTree: killProcessTree,
            workspace,
          });
          if (!res.ok && res.error === "cancelled") outcome = { state: "cancelled", error: "cancelled" };
          else if (!res.ok && res.error === "timeout") outcome = { state: "failed", error: "timeout" };
          else outcome = res.ok ? { state: "done", result: { text: res.text, engine: res.engine } } : { state: "failed", error: res.error };
        } else if (job.kind === "transcribe" || job.kind === "library.transcribe" || job.kind === "meeting.transcribe") {
          const resolved = this.resolveJobFilePayload(job, payload);
          const res = await runTranscribeWorker(
            {
              payload: resolved ?? payload,
              adapter: this.transcribeAdapter ?? payload.adapter,
              signal: controller.signal,
              timeoutMs,
              workspace,
              killTree: killProcessTree,
            },
            this.runtimeConfig as any,
            { fetchImpl: this.fetchImpl },
          );
          if (!res.ok && res.error === "cancelled") outcome = { state: "cancelled", error: "cancelled" };
          else if (!res.ok && res.error === "timeout") outcome = { state: "failed", error: "timeout" };
          else outcome = res.ok ? { state: "done", result: { text: res.text, engine: res.engine } } : { state: "failed", error: res.error };
        } else if (job.kind === "pageMonitor.run") {
          outcome = await this.runHostPageMonitor(payload, workspace, timeoutMs, controller.signal);
        } else if (job.kind === "vault.fill") {
          const { runVaultRelayWorker } = await import("./workers/vaultRelay");
          const res = await runVaultRelayWorker({
            payload: {
              grantId: String(payload.grantId ?? "vault"),
              origin: String(payload.origin ?? ""),
              selector: String(payload.selector ?? ""),
              kind: typeof payload.kind === "string" ? payload.kind : "login",
              valueBase64: String(payload.valueBase64 ?? ""),
            },
            workspace,
            outputDir: workspace,
            timeoutMs,
            engineFactory: this.browserEngineFactory,
          });
          outcome = { state: "done", result: res };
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
      } else {
        outcome = await runSandboxedJob({
          job,
          workspace,
          limits,
          timeoutMs,
          signal: controller.signal,
          killTree: killProcessTree,
          nowMs: this.nowMs,
          dataDir: this.dataDir,
          filesDir: this.filesDir,
          allowLoopback: this.allowLoopback,
          lookup: this.lookup,
          runtimeConfig: this.runtimeConfig,
          sandbox: this.sandbox,
        });
      }
    } catch (err) {
      outcome =
        err instanceof SandboxError
          ? { state: "failed", error: `${err.code}: ${err.message}` }
          : { state: "failed", error: err instanceof Error ? err.message : String(err) };
    } finally {
      clearTimeout(timer);
      this.active.delete(jobId);
    }
    if (timedOut) {
      outcome = {
        state: "failed",
        error: outcome.state === "failed" && outcome.error?.startsWith("timeout") ? outcome.error : "timeout",
      };
    }
    const durationMs = this.nowMs() - started;
    const finalState = outcome.state === "failed" && outcome.error?.startsWith("timeout") ? "failed" : outcome.state;
    if (typeof outcome.error === "string" && outcome.error.startsWith("host_sandbox_")) {
      this.metrics?.inc("host_sandbox_failures_total");
    }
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

  private resolveJobFilePayload(job: RunJobInput, payload: Record<string, any>): { dataBase64: string; mime?: string; fileName?: string; language?: string } | null {
    const raw = payload.filePath ?? payload.path;
    if (typeof raw !== "string" || raw.trim() === "") return null;
    const declared = Array.isArray(job.files) && job.files.length > 0 ? job.files.map((f) => String(f)) : [raw];
    const allowedFiles = validateSandboxFiles(declared, this.filesDir, this.dataDir);
    const resolved = validateSandboxFiles([raw], this.filesDir, this.dataDir)[0];
    if (!allowedFiles.includes(resolved)) throw new SandboxError("host_sandbox_violation", "job file was not declared");
    const data = readFileSync(resolved);
    return {
      dataBase64: data.toString("base64"),
      mime: typeof payload.mime === "string" ? payload.mime : undefined,
      fileName: typeof payload.fileName === "string" ? payload.fileName : raw.split(/[\\/]/).pop(),
      language: typeof payload.language === "string" ? payload.language : undefined,
    };
  }

  private async runHostMonitor(
    job: RunJobInput,
    payload: Record<string, any>,
    workspace: string,
    limits: JobLimits,
    timeoutMs: number,
    signal: AbortSignal,
  ): Promise<WorkerResult> {
    const script = typeof payload.script === "string" ? payload.script : "";
    const previousState = payload.state && typeof payload.state === "object" && !Array.isArray(payload.state) ? payload.state : {};
    if (!script.trim()) return { state: "failed", error: "invalid_output: script is required" };
    const outcome = await runScriptWorker({
      jobId: job.id,
      payload: { script, timeoutMs, env: { WATCH_STATE: JSON.stringify(previousState) } },
      workspace,
      limits,
      timeoutMs,
      signal,
      killTree: killProcessTree,
      nowMs: this.nowMs,
      sandbox: { ...this.sandbox, dataDir: this.dataDir, filesDir: this.filesDir },
    });
    if (outcome.state !== "done") {
      return { state: outcome.state, error: outcome.error ?? "script_failed", result: { ok: false, fire: false, message: "", state: previousState, error: outcome.error ?? "script_failed" } };
    }
    const stdout = String((outcome.result as any)?.stdout ?? "");
    const lines = stdout.split(/\r?\n/).filter((l) => l.trim().length > 0);
    if (lines.length === 0) {
      return { state: "done", result: { ok: false, fire: false, message: "", state: previousState, error: "invalid_output: empty stdout", stdout } };
    }
    let parsed: any;
    try {
      parsed = JSON.parse(lines[lines.length - 1]);
    } catch {
      return { state: "done", result: { ok: false, fire: false, message: "", state: previousState, error: "invalid_output: last line is not JSON", stdout } };
    }
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed) || typeof parsed.fire !== "boolean" || typeof parsed.message !== "string" || !parsed.state || typeof parsed.state !== "object" || Array.isArray(parsed.state)) {
      return { state: "done", result: { ok: false, fire: false, message: "", state: previousState, error: "invalid_output: expected JSON object", stdout } };
    }
    return {
      state: "done",
      result: { ok: true, fire: parsed.fire, message: parsed.message.slice(0, 4000), state: parsed.state, stdout },
    };
  }

  private async runHostPageMonitor(
    payload: Record<string, any>,
    workspace: string,
    timeoutMs: number,
    signal: AbortSignal,
  ): Promise<WorkerResult> {
    const actions = Array.isArray(payload.actions) ? (payload.actions as BrowserAction[]) : [];
    if (actions.length === 0) return { state: "failed", error: "invalid_actions" };
    let engine: any = null;
    try {
      if (this.browserEngineFactory) {
        engine = await this.browserEngineFactory({
          workspace,
          outputDir: join(workspace, "output"),
          limits: { timeoutMs: 120_000, memoryMb: 1024, contexts: 1 },
          timeoutMs,
        });
      } else {
        const { createChromiumEngine } = await import("./workers/browser");
        engine = await createChromiumEngine({
          workspace,
          timeoutMs,
          chromiumBin: this.chromiumBin,
          lookup: this.lookup,
          allowLoopback: this.allowLoopback,
        });
      }
      const { runPageMonitor } = await import("../monitors/pageMonitor");
      const res = await runPageMonitor({
        actions,
        engine,
        timeoutMs,
        lookup: this.lookup,
        allowLoopback: this.allowLoopback,
        nowMs: this.nowMs,
      });
      return res.ok ? { state: "done", result: res } : { state: "failed", error: res.error ?? "page_error", result: res };
    } catch (err) {
      try {
        await engine?.close?.();
      } catch {
        // ignore
      }
      return { state: "failed", error: err instanceof Error ? err.message : String(err) };
    }
  }
}

export function resolveTimeoutMs(limits: JobLimits, requested?: unknown): number {
  const base = limits.timeoutMs > 0 ? limits.timeoutMs : 60_000;
  if (typeof requested === "number" && Number.isFinite(requested) && requested > 0) {
    return Math.max(1, Math.min(base, Math.trunc(requested)));
  }
  return base;
}
