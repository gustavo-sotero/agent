import { createLogger } from "../shared/log";
import type { Logger, LoggerOptions } from "../shared/log";
import type { Metrics } from "../observability/metrics";
import { verifyInternalRequest } from "../security/hmac";
import { JobRunner, type JobRunnerOptions } from "./runner";
import { resolveConfined, validateSafeId } from "../security/paths";
import { runVaultRelayWorker } from "./workers/vaultRelay";
import { HostBrowserStreamManager } from "./browserStream";
import { runWatcherScript } from "../monitors/watchers";
import { runPageMonitor } from "../monitors/pageMonitor";
import { createChromiumEngine, runBrowserActions, type BrowserEngineFactory } from "./workers/browser";
import { createTranscribeAdapterFromEnv } from "./workers/transcribe";
import { assertSafeHttpUrl, SsrfError } from "../security/ssrf";
import { existsSync, lstatSync, mkdirSync, mkdtempSync, readdirSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const MAX_INTERNAL_BODY = 1024 * 1024;

export type HostPauseScope = "global" | "agent" | "routine" | "job";
const HOST_PAUSE_SCOPES: HostPauseScope[] = ["global", "agent", "routine", "job"];

export interface HostPauseEntry {
  userId?: string;
  scope: HostPauseScope;
  targetId: string;
  reason: string | null;
  pausedAt: string;
  expiresAt: number | null;
}

export interface HostPauseContext {
  jobId?: string;
  userId?: string;
  routineId?: string;
  agentId?: string;
  monitorId?: string;
  sessionId?: string;
}

function normalizeHostPauseTarget(scope: HostPauseScope, rawId: unknown): string {
  if (scope === "global") return "*";
  if (typeof rawId !== "string" || rawId.trim() === "") throw new Error(`id is required for ${scope} pause scope`);
  const target = rawId.trim();
  if (target.length > 128 || !/^[A-Za-z0-9_.:*-]+$/.test(target)) throw new Error("pause target id is invalid");
  return target;
}

function pauseEntryMatches(entry: HostPauseEntry, ctx: HostPauseContext, nowMs: number): boolean {
  if (entry.expiresAt !== null && entry.expiresAt <= nowMs) return false;
  // Entries pushed for one account never pause another account's job; an unknown job
  // user falls back to fail-safe pause so a push can never be raced past.
  if (entry.userId && ctx.userId && entry.userId !== ctx.userId) return false;
  if (entry.scope === "global") return true;
  if (entry.scope === "job") return Boolean(ctx.jobId && ctx.jobId === entry.targetId);
  if (entry.scope === "routine") {
    if (entry.targetId === "*") return true;
    return Boolean(
      (ctx.routineId && ctx.routineId === entry.targetId) ||
        (ctx.monitorId && ctx.monitorId === entry.targetId),
    );
  }
  if (entry.scope === "agent") {
    if (entry.targetId === "*") return true;
    return Boolean(ctx.agentId && ctx.agentId === entry.targetId);
  }
  return false;
}

function pauseContextForJob(job: { id: string; userId?: string; payload?: any }): HostPauseContext {
  const payload = job.payload && typeof job.payload === "object" ? (job.payload as Record<string, any>) : {};
  const routineId =
    typeof payload.routineId === "string" && payload.routineId
      ? payload.routineId
      : typeof payload.monitorId === "string" && payload.monitorId
        ? payload.monitorId
        : undefined;
  const agentId =
    typeof payload.agentId === "string"
      ? payload.agentId
      : typeof payload.agent === "string"
        ? payload.agent
        : undefined;
  return {
    jobId: job.id,
    userId: job.userId ?? (typeof payload.__userId === "string" ? payload.__userId : undefined),
    routineId,
    agentId,
    monitorId: typeof payload.monitorId === "string" ? payload.monitorId : undefined,
  };
}

export interface HostOptions {
  port?: number;
  hostname?: string;
  dataDir?: string;
  secret?: string;
  allowLoopback?: boolean;
  logger?: Logger;
  metrics?: Metrics;
  nowMs?: () => number;
  fetchImpl?: typeof fetch;
  lookup?: JobRunnerOptions["lookup"];
  browserEngineFactory?: JobRunnerOptions["browserEngineFactory"];
  chromiumBin?: string;
  allowPorts?: number[];
  ocrEngine?: any;
  transcribeAdapter?: JobRunnerOptions["transcribeAdapter"];
  isPaused?: JobRunnerOptions["isPaused"];
  streamIdleTimeoutMs?: number;
  streamCaptureIntervalMs?: number;
  streamMaxCount?: number;
}

export interface HostApp {
  server: ReturnType<typeof Bun.serve>;
  port: number;
  url: string;
  runner: JobRunner;
  logger: Logger;
  fetch: (req: Request) => Promise<Response>;
  stop: () => Promise<void>;
}

function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

function errorJson(status: number, code: string, message: string): Response {
  return json({ error: { code, message } }, status);
}

export function createHost(opts: HostOptions = {}): HostApp {
  const secret = opts.secret ?? process.env.HOST_INTERNAL_SECRET;
  if (!secret || secret.trim().length < 32) {
    throw new Error("HOST_INTERNAL_SECRET is required and must be at least 32 characters");
  }
  const dataDir = opts.dataDir ?? process.env.DATA_DIR ?? "/data";
  const nowMs = opts.nowMs ?? (() => Date.now());
  const logger =
    opts.logger ?? createLogger({ canaries: [secret], service: "agent-host", level: "warn" } as LoggerOptions);

  // Dynamic pause state pushed by agent-server via signed /internal/pause + /internal/resume.
  const pauseEntries = new Map<string, HostPauseEntry>();
  const pauseKey = (entry: { userId?: string; scope: HostPauseScope; targetId: string }) =>
    `${entry.userId ?? "*"}|${entry.scope}|${entry.targetId}`;
  const pruneExpiredPauses = (): void => {
    const now = nowMs();
    for (const [key, entry] of pauseEntries) {
      if (entry.expiresAt !== null && entry.expiresAt <= now) pauseEntries.delete(key);
    }
  };
  const isHostPaused = (ctx: HostPauseContext): boolean => {
    pruneExpiredPauses();
    if (pauseEntries.size === 0) return false;
    const now = nowMs();
    for (const entry of pauseEntries.values()) {
      if (pauseEntryMatches(entry, ctx, now)) return true;
    }
    return false;
  };

  const runner = new JobRunner({
    dataDir,
    allowLoopback: opts.allowLoopback,
    logger,
    metrics: opts.metrics,
    nowMs: opts.nowMs,
    fetchImpl: opts.fetchImpl,
    lookup: opts.lookup,
    browserEngineFactory: opts.browserEngineFactory,
    chromiumBin: opts.chromiumBin,
    ocrEngine: opts.ocrEngine,
    transcribeAdapter: opts.transcribeAdapter ?? createTranscribeAdapterFromEnv(),
    isPaused: (job) => opsIsPaused(job) || opts.isPaused?.(job) === true,
  });
  function opsIsPaused(job: { id: string; userId?: string; payload?: any }): boolean {
    return isHostPaused(pauseContextForJob(job));
  }

  // In-flight monitor and browser-session jobs run outside JobRunner; register them so
  // /internal/cancel and pause pushes abort them (and close their engines) too.
  interface HostActivity {
    id: string;
    keys: Set<string>;
    context: HostPauseContext;
    kind: string;
    controller: AbortController;
    close?: () => void | Promise<void>;
  }
  const activities = new Map<string, HostActivity>();
  let activitySeq = 0;
  const registerActivity = (input: {
    keys?: (string | null | undefined)[];
    context: HostPauseContext;
    kind: string;
    close?: () => void | Promise<void>;
  }): HostActivity => {
    const id = `act_${++activitySeq}`;
    const keys = new Set<string>([id]);
    for (const key of input.keys ?? []) {
      if (typeof key === "string" && key) keys.add(key);
    }
    const entry: HostActivity = {
      id,
      keys,
      context: input.context,
      kind: input.kind,
      controller: new AbortController(),
      close: input.close,
    };
    activities.set(id, entry);
    return entry;
  };
  const unregisterActivity = (entry: HostActivity | null | undefined): void => {
    if (entry) activities.delete(entry.id);
  };
  const cancelActivity = (entry: HostActivity, reason: string): boolean => {
    if (entry.controller.signal.aborted) return false;
    try {
      entry.controller.abort(new Error(reason));
    } catch {
      // already aborted
    }
    try {
      const closed = entry.close?.();
      if (closed && typeof (closed as any).catch === "function") (closed as Promise<unknown>).catch(() => {});
    } catch {
      // close is best effort
    }
    return true;
  };
  const cancelActivitiesWhere = (predicate: (entry: HostActivity) => boolean, reason: string): string[] => {
    const cancelled: string[] = [];
    for (const entry of [...activities.values()]) {
      let matches = false;
      try {
        matches = predicate(entry);
      } catch {
        matches = false;
      }
      if (matches && cancelActivity(entry, reason)) cancelled.push(entry.id);
    }
    return cancelled;
  };
  const cancelActivitiesMatchingPause = (entry: HostPauseEntry, now: number): string[] => {
    const ids: string[] = [];
    for (const activity of [...activities.values()]) {
      if (pauseEntryMatches(entry, activity.context, now)) {
        if (cancelActivity(activity, "paused")) ids.push(activity.id);
      }
    }
    return ids;
  };
  const activityAbortError = (signal: AbortSignal): Error => {
    const reason = signal.reason;
    const message = reason && typeof reason === "object" && typeof (reason as any).message === "string" ? (reason as any).message : "";
    return new Error(message === "paused" ? "paused" : "cancelled");
  };
  const raceAbort = <T>(promise: Promise<T>, signal: AbortSignal): Promise<T> =>
    new Promise<T>((resolve, reject) => {
      if (signal.aborted) {
        reject(activityAbortError(signal));
        return;
      }
      let settled = false;
      const onAbort = () => {
        if (settled) return;
        settled = true;
        reject(activityAbortError(signal));
      };
      signal.addEventListener("abort", onAbort, { once: true });
      Promise.resolve(promise).then(
        (value) => {
          if (settled) return;
          settled = true;
          signal.removeEventListener("abort", onAbort);
          resolve(value);
        },
        (error) => {
          if (settled) return;
          settled = true;
          signal.removeEventListener("abort", onAbort);
          reject(error);
        },
      );
    });
  const wrapEngineForActivity = (
    engine: any,
    entry: HostActivity,
    isPaused: () => boolean,
    closeFn?: () => Promise<void>,
  ): any => {
    const assertRunnable = () => {
      if (entry.controller.signal.aborted) throw activityAbortError(entry.controller.signal);
      if (isPaused()) throw new Error("paused");
    };
    return {
      goto: (url: string) => {
        assertRunnable();
        return raceAbort(Promise.resolve().then(() => engine.goto(url)), entry.controller.signal);
      },
      click: (selector: string) => {
        assertRunnable();
        return raceAbort(Promise.resolve().then(() => engine.click(selector)), entry.controller.signal);
      },
      type: (selector: string, text: string) => {
        assertRunnable();
        return raceAbort(Promise.resolve().then(() => engine.type(selector, text)), entry.controller.signal);
      },
      waitFor: (waitOpts: any) => {
        assertRunnable();
        return raceAbort(Promise.resolve().then(() => engine.waitFor(waitOpts)), entry.controller.signal);
      },
      text: (selector?: string) => {
        assertRunnable();
        return raceAbort(Promise.resolve().then(() => engine.text(selector)), entry.controller.signal);
      },
      screenshot: (name?: string) => {
        assertRunnable();
        return raceAbort(Promise.resolve().then(() => engine.screenshot(name)), entry.controller.signal);
      },
      evaluate: engine.evaluate
        ? (script: string) => {
            assertRunnable();
            return raceAbort(Promise.resolve().then(() => engine.evaluate(script)), entry.controller.signal);
          }
        : undefined,
      handleDialog: engine.handleDialog
        ? (dialog: any) => {
            assertRunnable();
            return raceAbort(Promise.resolve().then(() => engine.handleDialog(dialog)), entry.controller.signal);
          }
        : undefined,
      close: () => (closeFn ? closeFn() : engine.close()),
    };
  };
  const browserStreams = new HostBrowserStreamManager({
    engineFactory: opts.browserEngineFactory,
    chromiumBin: opts.chromiumBin,
    allowLoopback: opts.allowLoopback,
    allowPorts: opts.allowPorts,
    lookup: opts.lookup,
    idleTimeoutMs: opts.streamIdleTimeoutMs,
    captureIntervalMs: opts.streamCaptureIntervalMs,
    maxStreams: opts.streamMaxCount,
  });

  async function readBody(req: Request): Promise<string> {
    const declared = req.headers.get("content-length");
    if (declared && Number(declared) > MAX_INTERNAL_BODY) throw new Error("payload_too_large");
    if (!req.body) return "";
    const reader = req.body.getReader();
    const chunks: Uint8Array[] = [];
    let total = 0;
    try {
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        if (!value || value.byteLength === 0) continue;
        total += value.byteLength;
        if (total > MAX_INTERNAL_BODY) {
          try {
            await reader.cancel();
          } catch {
            // stream may already be closed
          }
          throw new Error("payload_too_large");
        }
        chunks.push(value);
      }
    } finally {
      try {
        reader.releaseLock();
      } catch {
        // releaseLock is best effort after cancel/close
      }
    }
    const out = new Uint8Array(total);
    let offset = 0;
    for (const chunk of chunks) {
      out.set(chunk, offset);
      offset += chunk.byteLength;
    }
    return new TextDecoder("utf-8", { fatal: true }).decode(out);
  }

  function verify(req: Request, url: URL, body: string): Response | null {
    const result = verifyInternalRequest({
      secret,
      method: req.method,
      path: `${url.pathname}${url.search}`,
      body,
      timestamp: req.headers.get("x-agent-timestamp"),
      signature: req.headers.get("x-agent-signature"),
      nowMs: opts.nowMs ? opts.nowMs() : Date.now(),
    });
    if (result.ok) return null;
    logger.warn("internal request rejected", { reason: result.reason, path: url.pathname });
    return errorJson(401, "invalid_signature", "Internal request signature is missing or invalid");
  }

  async function handle(req: Request): Promise<Response> {
    const url = new URL(req.url);
    if (req.method === "GET" && url.pathname === "/health") {
      return json({ status: "ok", service: "agent-host" });
    }
    const internalPaths = new Set([
      "/internal/run",
      "/internal/cancel",
      "/internal/vault/fill",
      "/internal/browser/stream/open",
      "/internal/browser/stream/poll",
      "/internal/browser/stream/input",
      "/internal/browser/stream/close",
      "/internal/monitor/run",
      "/internal/browser/session-job",
      "/internal/pause",
      "/internal/resume",
      "/internal/retention",
    ]);
    if (req.method === "POST" && internalPaths.has(url.pathname)) {
      let body: string;
      try {
        body = await readBody(req);
      } catch (err) {
        return errorJson(413, "payload_too_large", err instanceof Error ? err.message : "body too large");
      }
      const rejected = verify(req, url, body);
      if (rejected) return rejected;
      let parsed: any;
      try {
        parsed = body.trim() === "" ? {} : JSON.parse(body);
      } catch {
        return errorJson(400, "invalid_json", "Request body must be valid JSON");
      }
      if (url.pathname === "/internal/pause") {
        const scope = parsed?.scope;
        if (typeof scope !== "string" || !HOST_PAUSE_SCOPES.includes(scope as HostPauseScope)) {
          return errorJson(422, "validation_error", "scope must be global, agent, routine or job");
        }
        let targetId: string;
        try {
          targetId = normalizeHostPauseTarget(scope as HostPauseScope, parsed?.id ?? parsed?.target ?? parsed?.targetId);
        } catch (err) {
          return errorJson(422, "validation_error", err instanceof Error ? err.message : "invalid target");
        }
        const userId = typeof parsed?.userId === "string" && parsed.userId.trim() ? parsed.userId.trim() : undefined;
        const reason = typeof parsed?.reason === "string" ? parsed.reason.trim().slice(0, 256) : null;
        const now = nowMs();
        let expiresAt: number | null = null;
        if (typeof parsed?.ttlSeconds === "number" && Number.isFinite(parsed.ttlSeconds) && parsed.ttlSeconds > 0) {
          expiresAt = now + Math.trunc(parsed.ttlSeconds) * 1000;
        } else if (typeof parsed?.expiresAt === "number" && Number.isFinite(parsed.expiresAt)) {
          expiresAt = Math.trunc(parsed.expiresAt);
        } else if (typeof parsed?.expiresAt === "string") {
          const parsedExpiry = Date.parse(parsed.expiresAt);
          if (Number.isFinite(parsedExpiry)) expiresAt = parsedExpiry;
        }
        const entry: HostPauseEntry = {
          userId,
          scope: scope as HostPauseScope,
          targetId,
          reason,
          pausedAt: new Date(now).toISOString(),
          expiresAt,
        };
        pauseEntries.set(pauseKey(entry), entry);
        pruneExpiredPauses();
        const cancelledJobs = runner.cancelWhere((job) => pauseEntryMatches(entry, pauseContextForJob(job), now), "paused");
        const cancelledActivities = cancelActivitiesMatchingPause(entry, now);
        logger.info("host pause applied", {
          scope: entry.scope,
          targetId: entry.targetId,
          userId: entry.userId ?? null,
          cancelledJobs: cancelledJobs.length,
          cancelledActivities: cancelledActivities.length,
        });
        return json({ ok: true, paused: entry, cancelledJobs, cancelledActivities });
      }
      if (url.pathname === "/internal/resume") {
        const scope = parsed?.scope;
        if (typeof scope !== "string" || !HOST_PAUSE_SCOPES.includes(scope as HostPauseScope)) {
          return errorJson(422, "validation_error", "scope must be global, agent, routine or job");
        }
        let targetId: string;
        try {
          targetId = normalizeHostPauseTarget(scope as HostPauseScope, parsed?.id ?? parsed?.target ?? parsed?.targetId);
        } catch (err) {
          return errorJson(422, "validation_error", err instanceof Error ? err.message : "invalid target");
        }
        const userId = typeof parsed?.userId === "string" && parsed.userId.trim() ? parsed.userId.trim() : undefined;
        let removed = 0;
        if (userId) {
          if (pauseEntries.delete(pauseKey({ userId, scope: scope as HostPauseScope, targetId }))) removed = 1;
        } else {
          for (const [key, entry] of [...pauseEntries.entries()]) {
            if (entry.scope === scope && entry.targetId === targetId) {
              pauseEntries.delete(key);
              removed += 1;
            }
          }
        }
        logger.info("host resume applied", { scope, targetId, userId: userId ?? null, removed });
        return json({ ok: true, removed });
      }
      if (url.pathname === "/internal/retention") {
        const now = nowMs();
        let cutoff = now - 90 * 24 * 60 * 60 * 1000;
        if (typeof parsed?.maxAgeDays === "number" && Number.isFinite(parsed.maxAgeDays) && parsed.maxAgeDays >= 0) {
          cutoff = now - Math.trunc(parsed.maxAgeDays * 24 * 60 * 60 * 1000);
        } else if (typeof parsed?.olderThanMs === "number" && Number.isFinite(parsed.olderThanMs) && parsed.olderThanMs >= 0) {
          cutoff = now - Math.trunc(parsed.olderThanMs);
        } else if (typeof parsed?.cutoffIso === "string") {
          const parsedCutoff = Date.parse(parsed.cutoffIso);
          if (Number.isFinite(parsedCutoff)) cutoff = parsedCutoff;
        }
        const dryRun = parsed?.dryRun === true;
        const keepActive = new Set(runner.activeJobs().map((job) => job.id));
        const root = join(dataDir, "workspaces");
        const removed: string[] = [];
        const explicitList = Array.isArray(parsed?.jobIds)
          ? parsed.jobIds
          : Array.isArray(parsed?.ids)
            ? parsed.ids
            : Array.isArray(parsed?.workspaces)
              ? parsed.workspaces
              : null;
        if (explicitList && existsSync(root)) {
          for (const raw of explicitList) {
            if (typeof raw !== "string" || !/^[A-Za-z0-9_.-]{1,128}$/.test(raw) || raw.startsWith(".")) continue;
            if (keepActive.has(raw) || removed.includes(raw)) continue;
            const target = join(root, raw);
            try {
              const st = lstatSync(target);
              if (st.isSymbolicLink() || !st.isDirectory()) continue;
              if (!dryRun) rmSync(target, { recursive: true, force: true });
              removed.push(raw);
            } catch {
              // absent workspace is already clean
            }
          }
          return json({ ok: true, cutoff: new Date(cutoff).toISOString(), removed, count: removed.length, dryRun });
        }
        if (existsSync(root)) {
          let names: string[] = [];
          try {
            names = readdirSync(root);
          } catch {
            names = [];
          }
          for (const name of names) {
            if (keepActive.has(name)) continue;
            const target = join(root, name);
            try {
              const st = lstatSync(target);
              if (st.isSymbolicLink() || !st.isDirectory()) continue;
              if (st.mtimeMs >= cutoff) continue;
              if (!dryRun) rmSync(target, { recursive: true, force: true });
              removed.push(name);
            } catch {
              // entry vanished or is not readable; skip
            }
          }
        }
        return json({ ok: true, cutoff: new Date(cutoff).toISOString(), removed, count: removed.length, dryRun });
      }
      if (url.pathname === "/internal/browser/stream/open") {
        const profile =
          parsed?.profile && typeof parsed.profile === "object" && !Array.isArray(parsed.profile)
            ? {
                cookies: Array.isArray(parsed.profile.cookies) ? parsed.profile.cookies.slice(0, 500) : [],
                storage:
                  parsed.profile.storage && typeof parsed.profile.storage === "object" && !Array.isArray(parsed.profile.storage)
                    ? parsed.profile.storage
                    : {},
              }
            : null;
        const result = await browserStreams.open({
          sessionId: typeof parsed?.sessionId === "string" ? parsed.sessionId : undefined,
          userId: typeof parsed?.userId === "string" ? parsed.userId : undefined,
          origin: typeof parsed?.origin === "string" ? parsed.origin : "",
          profile,
        });
        return json(result);
      }
      if (url.pathname === "/internal/browser/stream/poll") {
        const streamId = typeof parsed?.streamId === "string" ? parsed.streamId : "";
        if (!streamId) return errorJson(422, "validation_error", "streamId is required");
        const afterSeq = typeof parsed?.afterSeq === "number" && Number.isFinite(parsed.afterSeq) ? Math.max(0, Math.trunc(parsed.afterSeq)) : 0;
        return json(await browserStreams.poll(streamId, afterSeq));
      }
      if (url.pathname === "/internal/browser/stream/input") {
        const streamId = typeof parsed?.streamId === "string" ? parsed.streamId : "";
        if (!streamId) return errorJson(422, "validation_error", "streamId is required");
        const result = await browserStreams.input(streamId, parsed?.action);
        return json(result);
      }
      if (url.pathname === "/internal/browser/stream/close") {
        const streamId = typeof parsed?.streamId === "string" ? parsed.streamId : "";
        if (!streamId) return errorJson(422, "validation_error", "streamId is required");
        const closed = await browserStreams.close(streamId);
        return json({ ok: true, closed });
      }
      if (url.pathname === "/internal/monitor/run") {
        const kind = parsed?.kind === "script" || parsed?.kind === "page" ? parsed.kind : null;
        if (!kind) return errorJson(422, "validation_error", "kind must be script or page");
        const monitorId =
          typeof parsed?.monitorId === "string" && parsed.monitorId
            ? parsed.monitorId
            : typeof parsed?.jobId === "string" && parsed.jobId
              ? parsed.jobId
              : typeof parsed?.id === "string" && parsed.id
                ? parsed.id
                : undefined;
        const jobId =
          typeof parsed?.jobId === "string" && parsed.jobId
            ? parsed.jobId
            : typeof parsed?.id === "string" && parsed.id
              ? parsed.id
              : monitorId;
        const sessionId = typeof parsed?.sessionId === "string" ? parsed.sessionId : undefined;
        const monitorContext: HostPauseContext = {
          jobId,
          monitorId,
          sessionId,
          userId: typeof parsed?.userId === "string" ? parsed.userId : undefined,
          routineId:
            typeof parsed?.routineId === "string" && parsed.routineId
              ? parsed.routineId
              : monitorId ?? undefined,
          agentId: typeof parsed?.agentId === "string" ? parsed.agentId : undefined,
        };
        if (kind === "script") {
          const workspace = mkdtempSync(join(tmpdir(), "agent-monitor-"));
          const state =
            parsed?.state && typeof parsed.state === "object" && !Array.isArray(parsed.state)
              ? (parsed.state as Record<string, unknown>)
              : {};
          const timeoutMs =
            typeof parsed?.timeoutMs === "number" && Number.isFinite(parsed.timeoutMs) ? parsed.timeoutMs : undefined;
          const activity = registerActivity({
            keys: [jobId, monitorId, sessionId],
            context: monitorContext,
            kind: "monitor:script",
          });
          try {
            if (isHostPaused(monitorContext)) {
              return json({ ok: false, fire: false, message: "", state, error: "paused" });
            }
            const res = await runWatcherScript({
              script: typeof parsed?.script === "string" ? parsed.script : "",
              state,
              workspace,
              timeoutMs,
              signal: activity.controller.signal,
              nowMs,
            });
            const { stdout: _stdout, ...safe } = res as any;
            if (
              !safe.ok &&
              activity.controller.signal.aborted &&
              activityAbortError(activity.controller.signal).message === "paused"
            ) {
              safe.error = "paused";
            }
            return json(safe);
          } catch (err) {
            return json({
              ok: false,
              fire: false,
              message: "",
              state,
              error: err instanceof Error ? err.message.split(":")[0] : "script_failed",
            });
          } finally {
            unregisterActivity(activity);
            rmSync(workspace, { recursive: true, force: true });
          }
        }
        const workspace = mkdtempSync(join(tmpdir(), "agent-monitor-"));
        const outputDir = join(workspace, "output");
        mkdirSync(outputDir, { recursive: true });
        const actions = Array.isArray(parsed?.actions) ? parsed.actions : [];
        const timeoutMs =
          typeof parsed?.timeoutMs === "number" && Number.isFinite(parsed.timeoutMs) ? parsed.timeoutMs : 60_000;
        const factory: BrowserEngineFactory =
          opts.browserEngineFactory ??
          (async (ctx) =>
            createChromiumEngine({
              workspace: ctx.workspace,
              timeoutMs: ctx.timeoutMs,
              memoryMb: ctx.limits?.memoryMb,
              chromiumBin: opts.chromiumBin,
              lookup: opts.lookup,
              allowLoopback: opts.allowLoopback,
              allowPorts: opts.allowPorts,
            }));
        let engine: any = null;
        let engineClosed = false;
        const closeEngineOnce = async (): Promise<void> => {
          if (engineClosed || !engine) return;
          engineClosed = true;
          try {
            await engine.close();
          } catch {
            // best effort
          }
        };
        const activity = registerActivity({
          keys: [jobId, monitorId, sessionId],
          context: monitorContext,
          kind: "monitor:page",
          close: closeEngineOnce,
        });
        try {
          if (isHostPaused(monitorContext)) {
            return json({ ok: false, texts: [], lastText: "", steps: 0, error: "paused" });
          }
          engine = await factory({
            workspace,
            outputDir,
            limits: { timeoutMs: 120_000, memoryMb: 1024, contexts: 1 },
            timeoutMs,
          });
          if (activity.controller.signal.aborted || isHostPaused(monitorContext)) {
            await closeEngineOnce();
            return json({
              ok: false,
              texts: [],
              lastText: "",
              steps: 0,
              error: isHostPaused(monitorContext) ? "paused" : activityAbortError(activity.controller.signal).message,
            });
          }
          const guardedEngine = wrapEngineForActivity(engine, activity, () => isHostPaused(monitorContext), closeEngineOnce);
          const res = await runPageMonitor({
            actions: actions as any,
            engine: guardedEngine,
            timeoutMs,
            lookup: opts.lookup,
            allowLoopback: opts.allowLoopback,
            allowPorts: opts.allowPorts,
            nowMs,
          });
          return json(res);
        } catch (err) {
          const message = activity.controller.signal.aborted
            ? activityAbortError(activity.controller.signal).message
            : err instanceof Error
              ? err.message.split(":")[0]
              : "page_monitor_failed";
          return json({
            ok: false,
            texts: [],
            lastText: "",
            steps: 0,
            error: message,
          });
        } finally {
          unregisterActivity(activity);
          await closeEngineOnce();
          rmSync(workspace, { recursive: true, force: true });
        }
      }
      if (url.pathname === "/internal/browser/session-job") {
        const origin = typeof parsed?.origin === "string" ? parsed.origin.trim() : "";
        if (!origin || !Array.isArray(parsed?.actions)) {
          return errorJson(422, "validation_error", "origin and actions are required");
        }
        try {
          await assertSafeHttpUrl(origin, {
            lookup: opts.lookup,
            allowLoopback: opts.allowLoopback,
            allowPorts: opts.allowPorts,
          });
        } catch (err) {
          return json({
            ok: false,
            state: "failed",
            error: err instanceof SsrfError ? `ssrf_blocked_${err.code}` : "invalid_origin",
          });
        }
        const profile =
          parsed?.profile && typeof parsed.profile === "object" && !Array.isArray(parsed.profile)
            ? {
                cookies: Array.isArray(parsed.profile.cookies) ? parsed.profile.cookies.slice(0, 500) : [],
                storage:
                  parsed.profile.storage && typeof parsed.profile.storage === "object" && !Array.isArray(parsed.profile.storage)
                    ? parsed.profile.storage
                    : {},
              }
            : { cookies: [], storage: {} };
        const timeoutMs =
          typeof parsed?.timeoutMs === "number" && Number.isFinite(parsed.timeoutMs) ? parsed.timeoutMs : 60_000;
        const started = nowMs();
        const jobId =
          typeof parsed?.jobId === "string" && parsed.jobId
            ? parsed.jobId
            : typeof parsed?.id === "string" && parsed.id
              ? parsed.id
              : undefined;
        const sessionId = typeof parsed?.sessionId === "string" && parsed.sessionId ? parsed.sessionId : undefined;
        const sessionContext: HostPauseContext = {
          jobId,
          sessionId,
          userId: typeof parsed?.userId === "string" ? parsed.userId : undefined,
          routineId: typeof parsed?.routineId === "string" ? parsed.routineId : undefined,
          // Agent-scoped pauses keyed by the browser session id (takeover) also abort this job.
          agentId:
            typeof parsed?.agentId === "string" && parsed.agentId
              ? parsed.agentId
              : sessionId,
        };
        const workspace = mkdtempSync(join(tmpdir(), "agent-browser-session-"));
        const outputDir = join(workspace, "output");
        mkdirSync(outputDir, { recursive: true });
        const factory: BrowserEngineFactory =
          opts.browserEngineFactory ??
          (async (ctx) =>
            createChromiumEngine({
              workspace: ctx.workspace,
              timeoutMs: ctx.timeoutMs,
              memoryMb: ctx.limits?.memoryMb,
              chromiumBin: opts.chromiumBin,
              lookup: opts.lookup,
              allowLoopback: opts.allowLoopback,
              allowPorts: opts.allowPorts,
            }));
        let engine: any = null;
        let engineClosed = false;
        const closeEngineOnce = async (): Promise<void> => {
          if (engineClosed || !engine) return;
          engineClosed = true;
          try {
            await engine.close();
          } catch {
            // best effort
          }
        };
        const activity = registerActivity({
          keys: [jobId, sessionId, typeof parsed?.origin === "string" ? `origin:${parsed.origin}` : undefined],
          context: sessionContext,
          kind: "browser:session-job",
          close: closeEngineOnce,
        });
        const abortedState = (): "paused" | "cancelled" =>
          isHostPaused(sessionContext) || activityAbortError(activity.controller.signal).message === "paused"
            ? "paused"
            : "cancelled";
        try {
          if (isHostPaused(sessionContext)) {
            return json({ ok: false, state: "cancelled", error: "paused" });
          }
          engine = await factory({
            workspace,
            outputDir,
            limits: { timeoutMs: 120_000, memoryMb: 1024, contexts: 1 },
            timeoutMs,
          });
          if (activity.controller.signal.aborted || isHostPaused(sessionContext)) {
            return json({
              ok: false,
              state: "cancelled",
              error: activity.controller.signal.aborted ? abortedState() : "paused",
            });
          }
          if (engine.applyProfile) {
            await raceAbort(Promise.resolve(engine.applyProfile(profile)), activity.controller.signal);
          }
          const actionEngine = new Proxy(engine, {
            get(target, prop) {
              if (prop === "close") return closeEngineOnce;
              const value = (target as any)[prop];
              return typeof value === "function" ? value.bind(target) : value;
            },
          });
          const outputs = await runBrowserActions({
            actions: parsed.actions as any,
            engine: actionEngine,
            workspace,
            outputDir,
            timeoutMs,
            lookup: opts.lookup,
            allowLoopback: opts.allowLoopback,
            nowMs,
            signal: activity.controller.signal,
            isPaused: () => isHostPaused(sessionContext),
          });
          if (activity.controller.signal.aborted || isHostPaused(sessionContext)) {
            return json({
              ok: false,
              state: "cancelled",
              error: activity.controller.signal.aborted ? abortedState() : "paused",
            });
          }
          let exported: any = null;
          try {
            exported = engine.exportProfile ? await engine.exportProfile() : null;
          } catch {
            exported = null;
          }
          const profileOut =
            exported && typeof exported === "object"
              ? {
                  cookies: Array.isArray(exported.cookies) ? exported.cookies.slice(0, 500) : [],
                  storage:
                    exported.storage && typeof exported.storage === "object" && !Array.isArray(exported.storage)
                      ? exported.storage
                      : {},
                }
              : null;
          return json({
            ok: true,
            state: "done",
            result: {
              texts: outputs.texts,
              lastText: outputs.lastText,
              screenshots: outputs.screenshots,
              steps: outputs.steps,
              durationMs: nowMs() - started,
            },
            profile: profileOut,
          });
        } catch (err) {
          const cancelled = activity.controller.signal.aborted || (err instanceof Error && (err.message === "paused" || err.message === "cancelled"));
          if (cancelled) {
            return json({
              ok: false,
              state: "cancelled",
              error: activity.controller.signal.aborted ? abortedState() : err instanceof Error && err.message === "paused" ? "paused" : "cancelled",
            });
          }
          return json({
            ok: false,
            state: "failed",
            error: err instanceof Error ? err.message.split(":")[0].slice(0, 120) : "browser_session_failed",
          });
        } finally {
          unregisterActivity(activity);
          await closeEngineOnce();
          rmSync(workspace, { recursive: true, force: true });
        }
      }
      if (url.pathname === "/internal/run") {
        const jobId = typeof parsed.jobId === "string" ? parsed.jobId : "";
        const kind = typeof parsed.kind === "string" ? parsed.kind : "";
        if (!jobId || !kind) return errorJson(422, "validation_error", "jobId and kind are required");
        const rawPayload =
          parsed.payload && typeof parsed.payload === "object" && !Array.isArray(parsed.payload)
            ? { ...(parsed.payload as Record<string, unknown>) }
            : {};
        const injectedUserId = typeof rawPayload.__userId === "string" ? rawPayload.__userId : undefined;
        delete rawPayload.__userId;
        const userId =
          typeof parsed?.userId === "string" && parsed.userId
            ? parsed.userId
            : injectedUserId;
        const outcome = await runner.run({ id: jobId, kind, payload: rawPayload, userId });
        return json({ ok: true, jobId, kind, ...outcome });
      }
      if (url.pathname === "/internal/vault/fill") {
        const grantIdRaw = typeof parsed.grantId === "string" ? parsed.grantId : "vault";
        const userId = typeof parsed.userId === "string" ? parsed.userId.trim() : "";
        const browserSessionId =
          typeof parsed.browserSessionId === "string"
            ? parsed.browserSessionId.trim()
            : typeof parsed.browser_session_id === "string"
              ? parsed.browser_session_id.trim()
              : "";
        if (!userId || !browserSessionId) {
          return errorJson(422, "validation_error", "userId and browserSessionId are required");
        }
        let safeId = "vault";
        try {
          safeId = validateSafeId(grantIdRaw, "grantId");
        } catch {
          safeId = "vault";
        }
        void safeId;
        const profile =
          parsed.profile && typeof parsed.profile === "object" && !Array.isArray(parsed.profile)
            ? {
                cookies: Array.isArray(parsed.profile.cookies) ? parsed.profile.cookies.slice(0, 500) : [],
                storage:
                  parsed.profile.storage && typeof parsed.profile.storage === "object" && !Array.isArray(parsed.profile.storage)
                    ? parsed.profile.storage
                    : {},
              }
            : null;
        // Ephemeral temp workspace (never under persistent DATA_DIR); always removed in finally.
        const workspace = mkdtempSync(join(tmpdir(), "agent-vault-relay-"));
        const factory: BrowserEngineFactory =
          opts.browserEngineFactory ??
          (async (ctx) =>
            createChromiumEngine({
              workspace: ctx.workspace,
              timeoutMs: ctx.timeoutMs,
              memoryMb: ctx.limits?.memoryMb,
              chromiumBin: opts.chromiumBin,
              lookup: opts.lookup,
              allowLoopback: opts.allowLoopback,
              allowPorts: opts.allowPorts,
            }));
        try {
          const result = await runVaultRelayWorker({
            payload: {
              grantId: grantIdRaw,
              browserSessionId,
              userId,
              deviceId: typeof parsed.deviceId === "string" ? parsed.deviceId : "",
              origin: typeof parsed.origin === "string" ? parsed.origin : "",
              selector: typeof parsed.selector === "string" ? parsed.selector : "",
              kind: typeof parsed.kind === "string" ? parsed.kind : "login",
              valueBase64: typeof parsed.valueBase64 === "string" ? parsed.valueBase64 : "",
              profile,
            },
            workspace,
            outputDir: workspace,
            timeoutMs: 30_000,
            engineFactory: async (ctx) => factory({ ...ctx, workspace }),
          });
          return json({ ok: true, grantId: grantIdRaw, ...result });
        } finally {
          try {
            rmSync(workspace, { recursive: true, force: true });
          } catch {
            // best effort cleanup; workspace is ephemeral
          }
        }
      }
      const jobId = typeof parsed.jobId === "string" ? parsed.jobId : "";
      if (!jobId) return errorJson(422, "validation_error", "jobId is required");
      const cancelledRunner = runner.cancel(jobId);
      const cancelledActivities = cancelActivitiesWhere((entry) => entry.keys.has(jobId), "cancelled");
      return json({ ok: true, jobId, cancelled: cancelledRunner || cancelledActivities.length > 0 });
    }
    return errorJson(404, "not_found", "Not found");
  }

  const server = Bun.serve({
    port: opts.port ?? Number(process.env.HOST_PORT ?? "8081"),
    hostname: opts.hostname ?? process.env.HOST_BIND ?? "0.0.0.0",
    fetch: handle,
  });

  return {
    server,
    port: server.port ?? opts.port ?? 8081,
    url: `http://127.0.0.1:${server.port}`,
    runner,
    logger,
    fetch: handle,
    stop: async () => {
      await browserStreams.closeAll();
      await server.stop(true);
    },
  };
}

if (import.meta.main) {
  try {
    const host = createHost();
    host.logger.info("agent-host listening", { port: host.port });
  } catch (err) {
    console.error(
      JSON.stringify({ level: "error", msg: "host startup failed", error: err instanceof Error ? err.message : String(err) }),
    );
    process.exit(1);
  }
}
