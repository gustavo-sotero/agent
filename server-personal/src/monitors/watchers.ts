import { getJobLimits } from "../host/limits";
import { runScriptWorker, type ScriptSandboxOptions } from "../host/workers/script";
import { killProcessTree } from "../host/runner";

export interface WatcherResult {
  ok: boolean;
  fire: boolean;
  message: string;
  state: Record<string, unknown>;
  error?: string;
  outcomeState?: string;
  durationMs?: number;
  stdout?: string;
}

/**
 * ESM script contract: the last non-empty stdout line must be JSON
 * `{fire: boolean, message: string, state: object}`. Invalid output is rejected without
 * altering the previously persisted state.
 */
export function parseWatcherOutput(stdout: string, previousState: Record<string, unknown> = {}): WatcherResult {
  const lines = String(stdout ?? "")
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter((l) => l.length > 0);
  if (lines.length === 0) {
    return { ok: false, fire: false, message: "", state: previousState, error: "invalid_output: empty stdout" };
  }
  let parsed: any;
  try {
    parsed = JSON.parse(lines[lines.length - 1]);
  } catch {
    return { ok: false, fire: false, message: "", state: previousState, error: "invalid_output: last line is not JSON" };
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    return { ok: false, fire: false, message: "", state: previousState, error: "invalid_output: expected JSON object" };
  }
  if (typeof parsed.fire !== "boolean") {
    return { ok: false, fire: false, message: "", state: previousState, error: "invalid_output: fire must be boolean" };
  }
  if (typeof parsed.message !== "string") {
    return { ok: false, fire: false, message: "", state: previousState, error: "invalid_output: message must be string" };
  }
  if (!parsed.state || typeof parsed.state !== "object" || Array.isArray(parsed.state)) {
    return { ok: false, fire: false, message: "", state: previousState, error: "invalid_output: state must be object" };
  }
  return {
    ok: true,
    fire: parsed.fire,
    message: parsed.message.slice(0, 4000),
    state: parsed.state as Record<string, unknown>,
  };
}

export interface RunWatcherScriptInput {
  script: string;
  state?: Record<string, unknown>;
  workspace: string;
  timeoutMs?: number;
  signal?: AbortSignal;
  nowMs?: () => number;
  sandbox?: ScriptSandboxOptions;
}

export async function runWatcherScript(input: RunWatcherScriptInput): Promise<WatcherResult> {
  const limits = getJobLimits("script")!;
  const timeoutMs = Math.max(1, Math.min(limits.timeoutMs, input.timeoutMs ?? limits.timeoutMs));
  const nowMs = input.nowMs ?? (() => Date.now());
  const previousState = input.state ?? {};
  const controller = new AbortController();
  let timedOut = false;
  const timer = setTimeout(() => {
    timedOut = true;
    controller.abort(new Error("timeout"));
  }, timeoutMs);
  const onExternalAbort = () => controller.abort(new Error("cancelled"));
  if (input.signal) {
    if (input.signal.aborted) controller.abort(new Error("cancelled"));
    else input.signal.addEventListener("abort", onExternalAbort, { once: true });
  }
  const started = nowMs();
  try {
    const outcome = await runScriptWorker({
      jobId: "monitor",
      payload: {
        script: input.script,
        timeoutMs,
        env: { WATCH_STATE: JSON.stringify(previousState) },
      },
      workspace: input.workspace,
      limits,
      timeoutMs,
      signal: controller.signal,
      killTree: killProcessTree,
      nowMs,
      sandbox: input.sandbox,
    });
    const durationMs = nowMs() - started;
    if (outcome.state !== "done") {
      const err = outcome.error ?? "script_failed";
      return {
        ok: false,
        fire: false,
        message: "",
        state: previousState,
        error: timedOut || err === "timeout" ? "timeout" : err,
        outcomeState: outcome.state,
        durationMs,
      };
    }
    const stdout = String((outcome.result as any)?.stdout ?? "");
    const parsed = parseWatcherOutput(stdout, previousState);
    return { ...parsed, stdout, durationMs };
  } finally {
    clearTimeout(timer);
    input.signal?.removeEventListener("abort", onExternalAbort);
  }
}
