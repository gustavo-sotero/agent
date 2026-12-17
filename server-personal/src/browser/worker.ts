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
import { getBrowserProfile, type BrowserProfileData } from "./profiles";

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
    const factory: BrowserEngineFactory =
      opts.engineFactory ??
      (async (engineCtx) => {
        const { createChromiumEngine } = await import("../host/workers/browser");
        return createChromiumEngine({ workspace: engineCtx.workspace, timeoutMs: engineCtx.timeoutMs });
      });
    engine = await factory({ workspace, outputDir, limits: { timeoutMs: 120_000, memoryMb: 1024, contexts: 1 }, timeoutMs });
    if (opts.applyProfile) await opts.applyProfile(engine, profile);
    const outputs = await runBrowserActions({
      actions,
      engine,
      workspace,
      outputDir,
      timeoutMs,
      lookup: opts.lookup,
      allowLoopback: opts.allowLoopback,
      nowMs,
    });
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
    const message = err instanceof SsrfError ? `${err.code}: ${err.message}` : err instanceof Error ? err.message : String(err);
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
  for (const action of actions) {
    if (!action || typeof action !== "object") throw new HttpError(422, "validation_error", "action must be an object");
    if (typeof action.type !== "string") throw new HttpError(422, "validation_error", "action type is required");
    if (["download", "fileChooser", "uploadFile"].includes(action.type)) {
      throw new HttpError(422, "downloads_vault_only", "Downloads and file choosers are only allowed through vault requests");
    }
  }
  return { sessionId, actions };
}

export { assertSafeHttpUrl };
