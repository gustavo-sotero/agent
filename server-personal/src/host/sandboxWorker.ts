import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import type { HostRuntimeConfig } from "../shared/config";
import type { WorkerResult } from "./runner";
import { getJobLimits } from "./limits";
import { runHttpWorker } from "./workers/http";
import { runBrowserWorker, runBrowserActions, createChromiumEngine } from "./workers/browser";
import { snapshotProviderFor } from "../browser/snapshot";
import { runOcrWorker, SystemOcrEngine } from "./workers/ocr";
import { runTranscribeWorker } from "./workers/transcribe";
import { localEmbed } from "./workers/index";
import { runVaultRelayWorker } from "./workers/vaultRelay";
import { runPageMonitor } from "../monitors/pageMonitor";

interface WorkerInput {
  jobId: string;
  kind: string;
  payload?: Record<string, any>;
  runtime?: Partial<HostRuntimeConfig>;
  allowLoopback?: boolean;
}

async function run(input: WorkerInput): Promise<WorkerResult> {
  const { jobId, kind } = input;
  const payload = input.payload ?? {};
  const limits = getJobLimits(kind) ?? { timeoutMs: 60_000, memoryMb: 512 };
  const timeoutMs = typeof payload.timeoutMs === "number" && Number.isFinite(payload.timeoutMs) && payload.timeoutMs > 0
    ? Math.min(limits.timeoutMs || 60_000, Math.trunc(payload.timeoutMs))
    : limits.timeoutMs || 60_000;
  const workspace = process.cwd();
  const outputDir = join(workspace, "output");
  mkdirSync(outputDir, { recursive: true });
  const runtime = input.runtime ?? {};
  const nowMs = () => Date.now();

  if (kind === "http") {
    return runHttpWorker({
      jobId,
      payload,
      limits,
      timeoutMs,
      signal: new AbortController().signal,
      allowLoopback: input.allowLoopback === true,
      nowMs,
    });
  }
  if (kind === "browser") {
    const origin = typeof payload.origin === "string" ? payload.origin : typeof payload.sessionOrigin === "string" ? payload.sessionOrigin : "";
    if (origin) {
      const actions = Array.isArray(payload.actions) ? payload.actions : Array.isArray(payload.steps) ? payload.steps : [];
      const provider = typeof payload.sessionId === "string" && payload.sessionId ? snapshotProviderFor(payload.sessionId) : undefined;
      const startedAtMs = nowMs();
      const engine = await createChromiumEngine({
        workspace,
        timeoutMs,
        memoryMb: limits.memoryMb,
        allowLoopback: input.allowLoopback === true,
        onDialog: provider
          ? (dialog) => provider.queueDialog(dialog.kind, dialog.message, dialog.defaultValue)
          : undefined,
      });
      try {
        const profile = payload.profile ?? payload.storageState ?? { cookies: [], storage: {} };
        if (engine.applyProfile) await engine.applyProfile(profile);
        await engine.goto(origin);
        const outputs = await runBrowserActions({
          actions,
          engine,
          workspace,
          outputDir,
          timeoutMs,
          allowLoopback: input.allowLoopback === true,
          nowMs,
          signal: new AbortController().signal,
          snapshotProvider: provider,
          captureNativeUrl: true,
        });
        let exportedProfile: unknown;
        if (payload.exportProfile === true && engine.exportProfile) {
          try {
            exportedProfile = await engine.exportProfile();
          } catch {
            // profile capture failure must not fail the completed job
          }
        }
        const finishedAtMs = nowMs();
      const sessionDurationMs = Math.max(0, finishedAtMs - startedAtMs);
        return {
          state: "done",
          result: {
            texts: outputs.texts,
            lastText: outputs.lastText,
            screenshots: outputs.screenshots,
            steps: outputs.steps,
            durationMs: sessionDurationMs,
            ...(outputs.nativeUrl ? { nativeUrl: outputs.nativeUrl } : {}),
            capturedAt: new Date(finishedAtMs).toISOString(),
            nativeCapturedAt: finishedAtMs,
            ...(exportedProfile ? { exportedProfile } : {}),
          },
        };
      } catch (err) {
        return { state: "failed", error: err instanceof Error ? err.message : String(err) };
      }
    }
    return runBrowserWorker({
      jobId,
      payload: {
        actions: payload.actions ?? payload.steps,
        timeoutMs: payload.timeoutMs,
        captureNativeUrl: payload.captureNativeUrl === true,
      },
      workspace,
      limits,
      timeoutMs,
      nowMs,
      allowLoopback: input.allowLoopback === true,
    });
  }
  if (kind === "ocr" || kind === "library.ocr") {
    const engine = new SystemOcrEngine({
      ocrBin: runtime.ocrBin,
      pdftotextBin: runtime.pdftotextBin,
      pdftoppmBin: runtime.pdftoppmBin,
      lang: runtime.ocrLang,
      env: process.env,
    });
    const res = await runOcrWorker({
      payload,
      engine,
      timeoutMs,
      workspace,
    });
    if (!res.ok && res.error === "cancelled") return { state: "cancelled", error: "cancelled" };
    if (!res.ok && res.error === "timeout") return { state: "failed", error: "timeout" };
    return res.ok ? { state: "done", result: { text: res.text, engine: res.engine } } : { state: "failed", error: res.error };
  }
  if (kind === "transcribe" || kind === "library.transcribe" || kind === "meeting.transcribe") {
    const config = {
      transcribeEngine: runtime.transcribeEngine ?? "local",
      transcribeBaseUrl: runtime.transcribeBaseUrl,
      transcribeModel: runtime.transcribeModel,
      transcribeKey: runtime.transcribeKey,
      ffmpegBin: runtime.ffmpegBin,
      whisperBin: runtime.whisperBin,
    } as any;
    const res = await runTranscribeWorker({ payload, timeoutMs, workspace }, config, { env: process.env });
    if (!res.ok && res.error === "cancelled") return { state: "cancelled", error: "cancelled" };
    if (!res.ok && res.error === "timeout") return { state: "failed", error: "timeout" };
    return res.ok ? { state: "done", result: { text: res.text, engine: res.engine } } : { state: "failed", error: res.error };
  }
  if (kind === "index") {
    const texts = Array.isArray(payload.texts) ? payload.texts.map((t: unknown) => String(t)) : [];
    if (texts.length === 0) return { state: "failed", error: "index_requires_texts" };
    return { state: "done", result: { vectors: texts.map((t: string) => localEmbed(t)), engine: "local" } };
  }
  if (kind === "pageMonitor.run") {
    const actions = Array.isArray(payload.actions) ? payload.actions : [];
    if (actions.length === 0) return { state: "failed", error: "invalid_actions" };
    let engine: any = null;
    try {
      engine = await createChromiumEngine({
        workspace,
        timeoutMs,
        memoryMb: limits.memoryMb,
        lookup: undefined,
        allowLoopback: input.allowLoopback === true,
      });
      const res = await runPageMonitor({
        actions,
        engine,
        timeoutMs,
        allowLoopback: input.allowLoopback === true,
        nowMs,
      });
      return res.ok ? { state: "done", result: res } : { state: "failed", error: res.error ?? "page_error", result: res };
    } catch (err) {
      return { state: "failed", error: err instanceof Error ? err.message : String(err) };
    } finally {
      try {
        await engine?.close?.();
      } catch {
        // ignore
      }
    }
  }
  if (kind === "vault.fill") {
    let engine: any = null;
    try {
      engine = await createChromiumEngine({
        workspace,
        timeoutMs,
        memoryMb: limits.memoryMb,
        allowLoopback: input.allowLoopback === true,
      });
      const result = await runVaultRelayWorker({
        payload: {
          grantId: String(payload.grantId ?? "vault"),
          origin: String(payload.origin ?? ""),
          selector: String(payload.selector ?? ""),
          kind: typeof payload.kind === "string" ? payload.kind : "login",
          valueBase64: typeof payload.valueBase64 === "string" ? payload.valueBase64 : "",
        },
        workspace,
        outputDir,
        timeoutMs,
        engine,
      });
      return { state: "done", result };
    } catch (err) {
      return { state: "failed", error: err instanceof Error ? err.message : String(err) };
    } finally {
      try {
        await engine?.close?.();
      } catch {
        // ignore
      }
    }
  }
  return { state: "failed", error: `unsupported_kind: ${String(kind).slice(0, 64)}` };
}

async function readStdin(): Promise<string> {
  const chunks: Uint8Array[] = [];
  const reader = Bun.stdin.stream().getReader();
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value) chunks.push(value);
    }
  } finally {
    try {
      reader.releaseLock();
    } catch {
      // ignore
    }
  }
  return Buffer.concat(chunks.map((c) => Buffer.from(c))).toString("utf8");
}

async function main() {
  const outputDir = join(process.cwd(), "output");
  mkdirSync(outputDir, { recursive: true });
  let outcome: WorkerResult;
  try {
    const input = JSON.parse(await readStdin()) as WorkerInput;
    outcome = await run(input);
  } catch (err) {
    outcome = { state: "failed", error: err instanceof Error ? err.message : String(err) };
  }
  try {
    writeFileSync(join(outputDir, ".agent-result.json"), JSON.stringify(outcome), { encoding: "utf8", mode: 0o600 });
  } catch {
    // The parent observes a missing result file as a job failure.
  }
}

if (import.meta.main) {
  await main();
}
