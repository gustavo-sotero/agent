import { existsSync, mkdirSync, readFileSync, rmSync } from "node:fs";
import { dirname, join } from "node:path";
import type { HostRuntimeConfig } from "../shared/config";
import type { JobLimits } from "./limits";
import { startHostProxy, type HostProxyServer } from "./proxy";
import {
  cleanupStagedFiles,
  prepareSandboxInvocation,
  spawnSandboxed,
  stagedFileNames,
  validateSandboxFiles,
  type HostNetworkPolicy,
  type SandboxInvocation,
  type SandboxRuntimeOptions,
} from "./sandbox";
import type { RunJobInput, WorkerResult } from "./runner";

export interface SandboxJobOptions {
  job: RunJobInput;
  workspace: string;
  limits: JobLimits;
  timeoutMs: number;
  signal: AbortSignal;
  killTree: (pid: number, child?: any) => void;
  nowMs: () => number;
  dataDir: string;
  filesDir: string;
  allowLoopback?: boolean;
  lookup?: (hostname: string) => Promise<{ address: string; family?: number }[]>;
  runtimeConfig?: HostRuntimeConfig;
  sandbox?: SandboxRuntimeOptions;
}

function defaultProxyHosts(kind: string, runtimeConfig?: HostRuntimeConfig): string[] {
  if (kind === "browser" || kind === "pageMonitor.run" || kind === "browser.session") {
    const configured = runtimeConfig?.browserSiteAllowlist ?? [];
    return configured.length > 0 ? configured : ["*"];
  }
  return ["*"];
}

export function resolveJobNetwork(job: RunJobInput, runtimeConfig?: HostRuntimeConfig): HostNetworkPolicy {
  const payload = (job.payload && typeof job.payload === "object" ? job.payload : {}) as Record<string, any>;
  let network: HostNetworkPolicy = job.network ? { ...job.network } : { mode: "none" };
  const addHost = (host: string | undefined | null) => {
    const value = String(host ?? "").trim().toLowerCase();
    if (!value) return;
    network = { mode: "proxy", allowHosts: [...(network.allowHosts ?? []), value] };
  };
  if (job.kind === "script") {
    const list = Array.isArray(payload.networkAllowlist) ? payload.networkAllowlist.map((v: any) => String(v)) : [];
    if (list.length > 0 || network.mode === "proxy") {
      network = { mode: "proxy", allowHosts: list.length > 0 ? list : network.allowHosts };
    }
  }
  const transcribeKind =
    job.kind === "transcribe" || job.kind === "library.transcribe" || job.kind === "meeting.transcribe";
  if (transcribeKind && runtimeConfig?.transcribeEngine === "api" && runtimeConfig.transcribeBaseUrl) {
    try {
      addHost(new URL(runtimeConfig.transcribeBaseUrl).hostname);
    } catch {
      // config validation already rejects invalid URLs
    }
  }
  if (job.kind === "vault.fill" && typeof payload.origin === "string") {
    try {
      const origin = new URL(payload.origin);
      if (origin.protocol === "https:" || origin.protocol === "http:") addHost(origin.hostname);
    } catch {
      // invalid origin is rejected by the worker
    }
  }
  if (job.kind === "browser" || job.kind === "pageMonitor.run" || job.kind === "http" || job.kind === "browser.session") {
    if (!job.network) {
      network = { mode: "proxy", allowHosts: defaultProxyHosts(job.kind, runtimeConfig) };
    }
  }
  if (network.mode === "proxy") {
    const hosts = (network.allowHosts ?? []).map((h) => String(h).trim()).filter(Boolean);
    network = {
      mode: "proxy",
      allowHosts: hosts.length > 0 ? hosts.slice(0, 64) : defaultProxyHosts(job.kind, runtimeConfig),
    };
  }
  return network;
}

function stagedWorkerPayload(
  job: RunJobInput,
  payload: Record<string, any>,
  filesDir: string,
  dataDir: string,
  jobId: string,
): { payload: Record<string, any>; files: string[] } {
  const raw = payload.filePath ?? payload.path;
  const declared = Array.isArray(job.files) && job.files.length > 0 ? job.files.map((f) => String(f)) : typeof raw === "string" && raw.trim() ? [raw] : [];
  const validFiles = declared.length > 0 ? validateSandboxFiles(declared, filesDir, dataDir) : [];
  if (typeof raw !== "string" || raw.trim() === "") return { payload: { ...payload }, files: declared };
  const resolved = validateSandboxFiles([raw], filesDir, dataDir)[0];
  if (!resolved || !validFiles.includes(resolved)) {
    throw new Error("job file was not declared");
  }
  const names = stagedFileNames(validFiles);
  const name = names.get(resolved);
  if (!name) throw new Error("job file was not staged");
  const next: Record<string, any> = { ...payload, filePath: `/data/files/${jobId}/${name}` };
  delete next.path;
  delete next.dataBase64;
  return { payload: next, files: validFiles };
}

function runtimeForWorker(kind: string, runtimeConfig?: HostRuntimeConfig): Record<string, unknown> | undefined {
  if (!runtimeConfig) return undefined;
  const transcribeKind =
    kind === "transcribe" || kind === "library.transcribe" || kind === "meeting.transcribe";
  if (!transcribeKind) {
    return {
      ocrLang: runtimeConfig.ocrLang,
      ocrBin: runtimeConfig.ocrBin,
      pdftotextBin: runtimeConfig.pdftotextBin,
      pdftoppmBin: runtimeConfig.pdftoppmBin,
      ffmpegBin: runtimeConfig.ffmpegBin,
      whisperBin: runtimeConfig.whisperBin,
    };
  }
  const out: Record<string, unknown> = {
    transcribeEngine: runtimeConfig.transcribeEngine,
    transcribeBaseUrl: runtimeConfig.transcribeBaseUrl,
    transcribeModel: runtimeConfig.transcribeModel,
    ffmpegBin: runtimeConfig.ffmpegBin,
    whisperBin: runtimeConfig.whisperBin,
  };
  if (runtimeConfig.transcribeEngine === "api" && runtimeConfig.transcribeKey) {
    out.transcribeKey = runtimeConfig.transcribeKey;
  }
  return out;
}

/**
 * Runs a host job inside bubblewrap through a per-job allowlisted proxy. This is the
 * production path for every host worker kind: the agent-host process never spawns
 * OCR/transcription/Chromium tooling or reads job files on its own behalf.
 */
export async function runSandboxedJob(opts: SandboxJobOptions): Promise<WorkerResult> {
  const job = opts.job;
  const jobId = job.id;
  const payload = (job.payload && typeof job.payload === "object" ? job.payload : {}) as Record<string, any>;
  const network = resolveJobNetwork(job, opts.runtimeConfig);
  const staged = stagedWorkerPayload(job, payload, opts.filesDir, opts.dataDir, jobId);
  const sandbox = opts.sandbox ?? {};
  const useTcpProxy =
    opts.sandbox?.proxyListen === "tcp" ||
    process.platform === "win32" ||
    Boolean(opts.sandbox?.proxyUrl) ||
    Boolean(opts.sandbox?.spawnImpl);

  let proxy: HostProxyServer | null = null;
  let proxySocket: string | undefined;
  let proxyUrl: string | undefined = opts.sandbox?.proxyUrl;
  if (network.mode === "proxy" && !proxyUrl) {
    const proxyDir = join(opts.dataDir, "proxies");
    if (!useTcpProxy) {
      mkdirSync(proxyDir, { recursive: true });
      proxySocket = join(proxyDir, `${jobId}.sock`);
    }
    proxy = await startHostProxy({
      socketPath: useTcpProxy ? undefined : proxySocket,
      allowHosts: network.allowHosts ?? [],
      allowLoopback: opts.allowLoopback,
      allowPorts: opts.allowPorts,
      lookup: opts.lookup,
    });
    if (useTcpProxy) proxyUrl = proxy.url;
  }

  let invocation: SandboxInvocation | null = null;
  const resultPath = join(opts.workspace, "output", ".agent-result.json");
  const started = opts.nowMs();
  let timedOut = false;
  try {
    mkdirSync(dirname(resultPath), { recursive: true });
    try {
      rmSync(resultPath, { force: true });
    } catch {
      // ignore
    }
    const input = {
      jobId,
      kind: job.kind,
      payload: staged.payload,
      runtime: runtimeForWorker(job.kind, opts.runtimeConfig),
      allowLoopback: Boolean(opts.allowLoopback),
    };
    invocation = await prepareSandboxInvocation({
      job: {
        kind: job.kind,
        workspaceId: job.workspaceId ?? jobId,
        userId: job.userId,
        jobId,
        files: staged.files,
        network,
      },
      dataDir: opts.dataDir,
      filesDir: opts.filesDir,
      workspaceDir: opts.workspace,
      command: [process.execPath, "/app/src/host/sandboxWorker.ts"],
      env: {
        PATH: process.env.PATH,
        LANG: process.env.LANG,
      },
      proxySocket,
      proxyUrl,
      spawnImpl: sandbox.spawnImpl,
      whichImpl: sandbox.whichImpl,
      bwrapBin: sandbox.bwrapBin,
      appDir: sandbox.appDir,
      bunBinaryDir: sandbox.bunBinaryDir,
      stdinInput: JSON.stringify(input),
    });
    const child = await spawnSandboxed(invocation, {
      dataDir: opts.dataDir,
      filesDir: opts.filesDir,
      workspaceDir: opts.workspace,
      env: invocation.env,
      spawnImpl: sandbox.spawnImpl,
      stdinInput: JSON.stringify(input),
    });
    const pid = Number(child.pid ?? 0);
    const onAbort = () => {
      const reason = opts.signal.reason;
      if (reason && typeof reason === "object" && (reason as any).message === "timeout") timedOut = true;
      try {
        opts.killTree(pid, child);
      } catch {
        // best effort
      }
    };
    if (opts.signal.aborted) onAbort();
    else opts.signal.addEventListener("abort", onAbort, { once: true });
    // Drain pipes so a chatty worker cannot block on a full pipe buffer.
    const drain = async (stream: any, cap = 8192) => {
      if (!stream) return "";
      try {
        if (typeof stream.getReader === "function") {
          const reader = stream.getReader();
          let text = "";
          let bytes = 0;
          while (true) {
            const { done, value } = await reader.read();
            if (done) break;
            if (!value) continue;
            const total = value.byteLength;
            if (bytes < cap) {
              const slice = value.subarray(0, Math.min(total, cap - bytes));
              text += Buffer.from(slice).toString("utf8");
              bytes += slice.byteLength;
            }
          }
          return text;
        }
        return typeof stream === "string" ? stream.slice(0, cap) : "";
      } catch {
        return "";
      }
    };
    const stdoutPromise = drain(child.stdout);
    const stderrPromise = drain(child.stderr);
    const exitCode = Number(await Promise.resolve(child.exited));
    opts.signal.removeEventListener("abort", onAbort);
    const [stdout, stderr] = await Promise.all([stdoutPromise, stderrPromise]);
    if (opts.signal.aborted) {
      return {
        state: timedOut ? "failed" : "cancelled",
        error: timedOut ? "timeout" : "cancelled",
        result: { exitCode, stderr: stderr.slice(0, 4096), durationMs: opts.nowMs() - started },
      };
    }
    if (!existsSync(resultPath)) {
      return {
        state: "failed",
        error: `worker_exit_${exitCode}`,
        result: {
          exitCode,
          stdout: stdout.slice(0, 2048),
          stderr: stderr.slice(0, 4096),
          durationMs: opts.nowMs() - started,
        },
      };
    }
    let parsed: any;
    try {
      parsed = JSON.parse(readFileSync(resultPath, "utf8"));
    } catch {
      return { state: "failed", error: "worker_result_invalid", result: { exitCode, stderr: stderr.slice(0, 4096) } };
    }
    if (!parsed || typeof parsed !== "object" || !["done", "failed", "cancelled"].includes(parsed.state)) {
      return { state: "failed", error: "worker_result_invalid", result: { exitCode, stderr: stderr.slice(0, 4096) } };
    }
    return {
      state: parsed.state,
      ...(parsed.result !== undefined ? { result: parsed.result } : {}),
      ...(typeof parsed.error === "string" ? { error: parsed.error } : {}),
    };
  } catch (err) {
    return { state: "failed", error: err instanceof Error ? err.message : String(err) };
  } finally {
    cleanupStagedFiles(invocation, opts.dataDir);
    if (proxy) {
      try {
        await proxy.close();
      } catch {
        // ignore
      }
    }
    if (proxySocket) {
      try {
        rmSync(proxySocket, { force: true });
      } catch {
        // ignore
      }
    }
  }
}
