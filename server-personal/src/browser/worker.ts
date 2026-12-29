import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import type { Metrics } from "../observability/metrics";
import { Audit } from "../observability/audit";
import { resolveConfined } from "../security/paths";
import { assertSafeHttpUrl, SsrfError, type SsrfOptions } from "../security/ssrf";
import { runBrowserActions, type BrowserAction, type BrowserEngine, type BrowserEngineFactory } from "../host/workers/browser";
import { getBrowserSession, getBrowserSessionRow, recordBrowserSessionSync } from "./sessions";
import { getBrowserProfile, saveBrowserProfile, type BrowserProfileData } from "./profiles";
import { assertAllowedSiteSync } from "./allowlist";

export interface BrowserJobOptions {
  workspace: string;
  outputDir?: string;
  timeoutMs?: number;
  engineFactory?: BrowserEngineFactory;
  lookup?: SsrfOptions["lookup"];
  allowLoopback?: boolean;
  nowMs?: () => number;
  now?: Date;
  metrics?: Metrics;
  applyProfile?: (engine: BrowserEngine, profile: BrowserProfileData) => Promise<void> | void;
  captureProfile?: (engine: BrowserEngine) => Promise<BrowserProfileData | null | undefined> | BrowserProfileData | null | undefined;
  signal?: AbortSignal;
  remoteRunner?: (input: {
    origin: string;
    actions: BrowserAction[];
    profile: BrowserProfileData;
    workspace: string;
    outputDir: string;
    timeoutMs: number;
    lookup?: SsrfOptions["lookup"];
    allowLoopback?: boolean;
  }) => Promise<{
    ok: boolean;
    state: "done" | "failed" | "cancelled";
    result?: { texts: string[]; lastText: string | null; screenshots: any[]; steps: number; durationMs?: number };
    profile?: BrowserProfileData | null;
    error?: string;
  }>;
}

/**
 * Validates session browser actions: navigation must stay on the session origin and
 * within the configured site allowlist; action/text/selector sizes are bounded for all
 * input types. Throws HttpError(422/403) without touching the engine.
 */
export function validateSessionActions(
  actions: unknown,
  sessionOrigin: string,
  config: Pick<Config, "browserSiteAllowlist">,
  opts: { allowLoopback?: boolean; allowPorts?: number[]; lookup?: SsrfOptions["lookup"] } = {},
): BrowserAction[] {
  if (!Array.isArray(actions) || actions.length === 0) throw new HttpError(422, "validation_error", "actions must be a non-empty array");
  if (actions.length > 64) throw new HttpError(422, "validation_error", "too many actions");
  let origin: URL;
  try {
    origin = new URL(sessionOrigin);
  } catch {
    throw new HttpError(422, "validation_error", "session origin is invalid");
  }
  const maxDepth = 4;
  const check = (action: any, depth: number): void => {
    if (!action || typeof action !== "object" || Array.isArray(action)) throw new HttpError(422, "validation_error", "action must be an object");
    if (depth > maxDepth) throw new HttpError(422, "validation_error", "steps nesting is too deep");
    if (typeof action.type !== "string" || !action.type) throw new HttpError(422, "validation_error", "action type is required");
    const type = action.type;
    if (["download", "fileChooser", "uploadFile"].includes(type)) {
      throw new HttpError(422, "downloads_vault_only", "Downloads and file choosers are only allowed through vault requests");
    }
    if (!["goto", "click", "type", "waitFor", "text", "screenshot", "wait", "script", "dialog", "steps"].includes(type)) {
      throw new HttpError(422, "validation_error", `unsupported action type ${type.slice(0, 32)}`);
    }
    if (type === "dialog") {
      const choice = action.action ?? action.dialogAction;
      if (choice !== "accept" && choice !== "dismiss") {
        throw new HttpError(422, "validation_error", "dialog action must be accept or dismiss");
      }
      if (
        action.promptText !== undefined &&
        (typeof action.promptText !== "string" || action.promptText.length > 4000)
      ) {
        throw new HttpError(422, "validation_error", "dialog promptText is invalid");
      }
    }
    if (action.selector !== undefined) {
      if (typeof action.selector !== "string" || action.selector.length === 0 || action.selector.length > 512) {
        throw new HttpError(422, "validation_error", "selector is invalid");
      }
    }
    if (action.text !== undefined) {
      if (typeof action.text !== "string" || action.text.length > 16_000) {
        throw new HttpError(422, "validation_error", "text is too long (max 16000 chars)");
      }
    }
    if (action.script !== undefined) {
      if (typeof action.script !== "string" || action.script.length > 64 * 1024) {
        throw new HttpError(422, "validation_error", "script is too long (max 64 KiB)");
      }
    }
    if (action.name !== undefined && (typeof action.name !== "string" || action.name.length > 64 || !/^[A-Za-z0-9_.-]+$/.test(action.name) || action.name.includes(".."))) {
      throw new HttpError(422, "validation_error", "screenshot name is invalid");
    }
    if (action.url !== undefined) {
      if (typeof action.url !== "string" || action.url.length > 2048) throw new HttpError(422, "validation_error", "url is invalid");
      if (type === "goto") {
        let target: URL;
        try {
          target = new URL(action.url);
        } catch {
          throw new HttpError(422, "validation_error", "goto url is invalid");
        }
        if (target.protocol !== "http:" && target.protocol !== "https:") {
          throw new HttpError(422, "validation_error", "goto url must use http or https");
        }
        if (target.origin !== origin.origin) {
          throw new HttpError(403, "origin_mismatch", "Browser session jobs may only navigate within the session origin");
        }
        try {
          assertAllowedSiteSync(target.toString(), config, opts);
        } catch (err) {
          if (err instanceof HttpError) throw err;
          throw new HttpError(422, "validation_error", err instanceof Error ? err.message : "site is not allowed");
        }
      }
    }
    if (type === "steps") {
      if (!Array.isArray(action.steps) || action.steps.length === 0 || action.steps.length > 64) {
        throw new HttpError(422, "validation_error", "steps must be a non-empty array");
      }
      for (const step of action.steps) check(step, depth + 1);
    }
    if (type === "wait" && action.ms !== undefined && (typeof action.ms !== "number" || !Number.isFinite(action.ms) || action.ms < 0 || action.ms > 30_000)) {
      throw new HttpError(422, "validation_error", "wait ms is invalid");
    }
    if (type === "waitFor" && action.timeoutMs !== undefined && (typeof action.timeoutMs !== "number" || !Number.isFinite(action.timeoutMs) || action.timeoutMs <= 0 || action.timeoutMs > 120_000)) {
      throw new HttpError(422, "validation_error", "timeoutMs is invalid");
    }
  };
  for (const action of actions) check(action, 0);
  return actions as BrowserAction[];
}

/**
 * Runs browser job actions for a persistent session using the existing action DSL and
 * engine contract. Session profile data is loaded internally and never returned to callers.
 */
export async function runBrowserSessionJob(
  db: Database,
  config: Config,
  userId: string,
  sessionId: string,
  actions: BrowserAction[],
  opts: BrowserJobOptions,
): Promise<{
  ok: boolean;
  state: "done" | "failed" | "cancelled";
  sessionId: string;
  result?: { texts: string[]; lastText: string | null; screenshots: any[]; steps: number; durationMs: number };
  error?: string;
}> {
  const now = opts.now ?? new Date();
  const nowMs = opts.nowMs ?? (() => now.getTime());
  const session = getBrowserSession(db, config, userId, sessionId, { now, touch: true, metrics: opts.metrics });
  if (!session || session.status !== "active") {
    return { ok: false, state: "failed", sessionId, error: session ? `session_${session.status}` : "session_not_found" };
  }
  const profile = getBrowserProfile(db, config, userId, sessionId) ?? { cookies: [], storage: {} };
  const workspace = opts.workspace;
  mkdirSync(workspace, { recursive: true });
  const outputDir = opts.outputDir ?? join(workspace, "output");
  mkdirSync(outputDir, { recursive: true });
  const timeoutMs = opts.timeoutMs ?? 60_000;
  const started = nowMs();
  let engine: BrowserEngine | null = null;
  try {
    const validatedActions = validateSessionActions(actions, session.origin, config, {
      allowLoopback: opts.allowLoopback,
      lookup: opts.lookup,
    });
    let outputs: { texts: string[]; lastText: string | null; screenshots: any[]; steps: number; durationMs?: number };
    let nextProfile: BrowserProfileData | null | undefined = null;
    if (opts.remoteRunner) {
      const remote = await opts.remoteRunner({
        origin: session.origin,
        actions: validatedActions,
        profile,
        workspace,
        outputDir,
        timeoutMs,
        lookup: opts.lookup,
        allowLoopback: opts.allowLoopback,
      });
      if (!remote.ok || remote.state !== "done") throw new Error(remote.error ?? "host_browser_job_failed");
      outputs = remote.result ?? { texts: [], lastText: null, screenshots: [], steps: 0, durationMs: 0 };
      nextProfile = remote.profile ?? null;
    } else {
      const factory: BrowserEngineFactory =
        opts.engineFactory ??
        (async (engineCtx) => {
          const { createChromiumEngine } = await import("../host/workers/browser");
          return createChromiumEngine({
            workspace: engineCtx.workspace,
            timeoutMs: engineCtx.timeoutMs,
            memoryMb: engineCtx.limits.memoryMb,
            lookup: opts.lookup,
            allowLoopback: opts.allowLoopback,
          });
        });
      engine = await factory({ workspace, outputDir, limits: { timeoutMs: 120_000, memoryMb: 1024, contexts: 1 }, timeoutMs });
      if (opts.applyProfile) await opts.applyProfile(engine, profile);
      else if (engine.applyProfile) await engine.applyProfile(profile);
      outputs = await runBrowserActions({
        actions: validatedActions,
        engine,
        workspace,
        outputDir,
        timeoutMs,
        lookup: opts.lookup,
        allowLoopback: opts.allowLoopback,
        nowMs,
        signal: opts.signal,
      });
      try {
        if (opts.captureProfile) nextProfile = await opts.captureProfile(engine);
        else if (engine.exportProfile) nextProfile = (await engine.exportProfile()) as BrowserProfileData;
      } catch {
        nextProfile = null;
      }
    }
    // Persist the updated session profile (cookies/storage) encrypted at rest; never in job payload/API.
    try {
      if (nextProfile && typeof nextProfile === "object" && Array.isArray((nextProfile as any).cookies)) {
        const cookies = (nextProfile as any).cookies.slice(0, 500);
        const storage =
          (nextProfile as any).storage && typeof (nextProfile as any).storage === "object" && !Array.isArray((nextProfile as any).storage)
            ? (nextProfile as any).storage
            : {};
        const current = getBrowserSessionRow(db, userId, sessionId);
        if (current && current.status === "active") {
          saveBrowserProfile(db, config, userId, sessionId, { cookies, storage }, new Date(nowMs()));
        }
      }
    } catch {
      // profile save failure must not leak secret/profile contents; keep job result honest
    }
    const row = getBrowserSessionRow(db, userId, sessionId);
    if (row) {
      db.query("UPDATE browser_sessions SET last_used_at = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(
        new Date(nowMs()).toISOString(),
        new Date(nowMs()).toISOString(),
        sessionId,
        userId,
      );
      const fresh = getBrowserSessionRow(db, userId, sessionId)!;
      recordBrowserSessionSync(db, userId, fresh, new Date(nowMs()), false);
    }
    Audit.record(db, { userId, event: "browser.session_job_done", target: sessionId, meta: { steps: outputs.steps } }, new Date(nowMs()));
    opts.metrics?.inc("browser_session_jobs_total", { outcome: "done" });
    return {
      ok: true,
      state: "done",
      sessionId,
      result: { texts: outputs.texts, lastText: outputs.lastText, screenshots: outputs.screenshots, steps: outputs.steps, durationMs: nowMs() - started },
    };
  } catch (err) {
    if (engine) {
      try {
        await engine.close();
      } catch {
        // ignore
      }
      engine = null;
    }
    const message = err instanceof HttpError ? `${err.code}: ${err.message}` : err instanceof SsrfError ? `${err.code}: ${err.message}` : err instanceof Error ? err.message : String(err);
    Audit.record(db, { userId, event: "browser.session_job_failed", target: sessionId, meta: { error: message.slice(0, 120) } }, new Date(nowMs()));
    opts.metrics?.inc("browser_session_jobs_total", { outcome: "failed" });
    return { ok: false, state: "failed", sessionId, error: message };
  } finally {
    if (engine) {
      try {
        await engine.close();
      } catch {
        // ignore
      }
    }
  }
}

/** Validates a browser session job request body reusing the browser action contract. */
export function validateSessionJobInput(input: any): { sessionId: string; actions: BrowserAction[] } {
  if (!input || typeof input !== "object" || Array.isArray(input)) throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  const sessionId = typeof input.sessionId === "string" ? input.sessionId.trim() : typeof input.session_id === "string" ? input.session_id.trim() : "";
  if (!sessionId) throw new HttpError(422, "validation_error", "sessionId is required");
  const actions = input.actions ?? input.steps;
  if (!Array.isArray(actions) || actions.length === 0) throw new HttpError(422, "validation_error", "actions must be a non-empty array");
  if (actions.length > 64) throw new HttpError(422, "validation_error", "too many actions");
  for (const action of actions) {
    if (!action || typeof action !== "object") throw new HttpError(422, "validation_error", "action must be an object");
    if (typeof action.type !== "string") throw new HttpError(422, "validation_error", "action type is required");
    if (["download", "fileChooser", "uploadFile"].includes(action.type)) {
      throw new HttpError(422, "downloads_vault_only", "Downloads and file choosers are only allowed through vault requests");
    }
    if (action.type === "dialog") {
      const choice = action.action ?? action.dialogAction;
      if (choice !== "accept" && choice !== "dismiss") {
        throw new HttpError(422, "validation_error", "dialog action must be accept or dismiss");
      }
      if (action.promptText !== undefined && (typeof action.promptText !== "string" || action.promptText.length > 4000)) {
        throw new HttpError(422, "validation_error", "dialog promptText is invalid");
      }
    }
    if (action.selector !== undefined && (typeof action.selector !== "string" || action.selector.length > 512)) {
      throw new HttpError(422, "validation_error", "selector is invalid");
    }
    if (action.text !== undefined && (typeof action.text !== "string" || action.text.length > 16_000)) {
      throw new HttpError(422, "validation_error", "text is too long (max 16000 chars)");
    }
    if (action.script !== undefined && (typeof action.script !== "string" || action.script.length > 64 * 1024)) {
      throw new HttpError(422, "validation_error", "script is too long (max 64 KiB)");
    }
    if (action.url !== undefined && (typeof action.url !== "string" || action.url.length > 2048)) {
      throw new HttpError(422, "validation_error", "url is invalid");
    }
    if (action.steps !== undefined) {
      if (!Array.isArray(action.steps) || action.steps.length > 64) throw new HttpError(422, "validation_error", "steps is invalid");
    }
  }
  return { sessionId, actions };
}

export { assertSafeHttpUrl };
