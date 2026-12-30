import { mkdirSync, rmSync, unlinkSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import type { JobLimits } from "../limits";
import type { WorkerResult } from "../runner";
import { startHostProxy, type HostProxyServer } from "../proxy";
import {
  SandboxError,
  cleanupStagedFiles,
  prepareSandboxInvocation,
  spawnSandboxed,
  type SandboxInvocation,
  type SandboxRuntimeOptions,
} from "../sandbox";

export interface ScriptPayload {
  script?: string;
  code?: string;
  args?: string[];
  env?: Record<string, unknown>;
  timeoutMs?: number;
  networkAllowlist?: string[];
}

// Only these host environment variables are forwarded to scripts; secrets never pass through.
const SAFE_ENV_KEYS = new Set([
  "PATH",
  "PATHEXT",
  "SYSTEMROOT",
  "COMSPEC",
  "HOME",
  "HOMEDRIVE",
  "HOMEPATH",
  "USERPROFILE",
  "APPDATA",
  "LOCALAPPDATA",
  "TEMP",
  "TMP",
  "TMPDIR",
  "LANG",
  "LC_ALL",
  "TZ",
  "NUMBER_OF_PROCESSORS",
  "PROCESSOR_ARCHITECTURE",
  "OS",
]);

const SECRET_KEY_RE = /(secret|token|password|passwd|api[_-]?key|model[_-]?key|encryption[_-]?key|credential|private[_-]?key|hmac)/i;
const RESERVED_ENV_KEY_RE = /^(AGENT_|BUN_|NODE_|HOST_|SERVER_|DATA_DIR$|HOME$|TMPDIR$|TEMP$|TMP$|PATH$|PATHEXT$|LD_|DYLD_|BUN_INSPECT|NODE_OPTIONS$|CHROMIUM_BIN$|WHISPER_BIN$|OCR_BIN$)/i;

export interface ScriptPayloadWithAllowlist extends ScriptPayload {
  networkAllowlist?: string[];
}

// Runs via `bun --preload` before the job script. It loads the sanitized per-job env
// file, denies fetch to hosts outside the allowlist, and routes allowed requests through
// pinnedFetch so private/loopback/metadata IPs stay blocked even when allowlisted.
const PINNED_FETCH_MODULE_URL = new URL("../../net/pinnedFetch.ts", import.meta.url).href;
const NETWORK_GUARD_SOURCE = `
import { existsSync, readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { pinnedFetch } from ${JSON.stringify(PINNED_FETCH_MODULE_URL)};
try {
  const scriptPath = typeof process.argv[1] === "string" ? process.argv[1] : "";
  const candidates = [
    scriptPath ? dirname(scriptPath) : "",
    process.cwd(),
    "/workspace",
  ].filter(Boolean);
  for (const dir of candidates) {
    const file = join(dir, ".agent-job-env.json");
    if (!existsSync(file)) continue;
    const parsed = JSON.parse(readFileSync(file, "utf8"));
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      for (const [key, value] of Object.entries(parsed)) {
        if (typeof value === "string") process.env[key] = value;
      }
    }
    break;
  }
} catch {}
let allow: string[] = [];
try {
  const parsed = JSON.parse(process.env.AGENT_NETWORK_ALLOWLIST || "[]");
  if (Array.isArray(parsed)) allow = parsed.map((v) => String(v).toLowerCase()).filter(Boolean);
} catch {}
function hostAllowed(host: string): boolean {
  return allow.some((pattern) => pattern === "*" || pattern === host ||
    (pattern.startsWith("*.") && host.endsWith(pattern.slice(1))));
}
const originalFetch = (globalThis as any).fetch;
if (typeof originalFetch === "function") {
  (globalThis as any).fetch = async (input: any, init?: any) => {
    const raw = typeof input === "string" ? input : input instanceof URL ? input.href : input?.url;
    let parsed: URL | null = null;
    try { parsed = new URL(String(raw)); } catch {}
    const host = parsed?.hostname.toLowerCase().replace(/^\\[|\\]$/g, "") ?? "";
    if (!host || !hostAllowed(host)) throw new Error("network_not_allowed: " + (host || "invalid"));
    return pinnedFetch(parsed!.toString(), init, { allowHosts: allow, timeoutMs: 15000 });
  };
}
`;

export function buildScriptEnv(
  hostEnv: Record<string, string | undefined>,
  payloadEnv: Record<string, unknown> | undefined,
  extra: Record<string, string>,
): Record<string, string> {
  const out: Record<string, string> = {};
  for (const [key, value] of Object.entries(hostEnv)) {
    if (value === undefined) continue;
    if (SAFE_ENV_KEYS.has(key.toUpperCase())) out[key] = value;
  }
  if (payloadEnv && typeof payloadEnv === "object" && !Array.isArray(payloadEnv)) {
    for (const [key, value] of Object.entries(payloadEnv)) {
      if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(key)) continue;
      if (SECRET_KEY_RE.test(key)) continue;
      if (RESERVED_ENV_KEY_RE.test(key)) continue;
      if (value === undefined || value === null) continue;
      if (typeof value === "object") throw new Error(`env value for ${key} must be a string`);
      out[key] = String(value);
    }
  }
  for (const [key, value] of Object.entries(extra)) out[key] = value;
  return out;
}

async function readCapped(stream: ReadableStream<Uint8Array> | undefined | null, cap: number): Promise<{
  text: string;
  bytes: number;
  truncated: boolean;
}> {
  if (!stream) return { text: "", bytes: 0, truncated: false };
  const reader = stream.getReader();
  const chunks: Uint8Array[] = [];
  let bytes = 0;
  let kept = 0;
  let truncated = false;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value) continue;
      bytes += value.byteLength;
      if (kept < cap) {
        const remaining = cap - kept;
        const slice = value.byteLength > remaining ? value.subarray(0, remaining) : value;
        // Copy the slice so a reused stream buffer cannot overwrite it later.
        chunks.push(Buffer.from(slice));
        kept += slice.byteLength;
      }
      if (bytes > cap) truncated = true;
    }
  } catch {
    // Stream aborted/closed after a process kill; return what was captured.
  } finally {
    try {
      reader.releaseLock();
    } catch {
      // ignore
    }
  }
  return { text: Buffer.concat(chunks).toString("utf8"), bytes, truncated };
}

export interface ScriptSandboxOptions extends SandboxRuntimeOptions {
  dataDir?: string;
  filesDir?: string;
  allowLoopback?: boolean;
  allowPorts?: number[];
  lookup?: (hostname: string) => Promise<{ address: string; family?: number }[]>;
}

export interface ScriptWorkerContext {
  jobId: string;
  payload: ScriptPayload;
  workspace: string;
  limits: JobLimits;
  timeoutMs: number;
  signal: AbortSignal;
  killTree: (pid: number, child: any) => void;
  nowMs: () => number;
  sandbox?: ScriptSandboxOptions;
}

export async function runScriptWorker(ctx: ScriptWorkerContext): Promise<WorkerResult> {
  const script = ctx.payload?.script ?? ctx.payload?.code;
  if (typeof script !== "string" || script.trim() === "") {
    return { state: "failed", error: "script_required: payload.script must be a non-empty string" };
  }
  if (Buffer.byteLength(script, "utf8") > 512 * 1024) {
    return { state: "failed", error: "script_too_large: script exceeds 512 KiB" };
  }
  const args = Array.isArray(ctx.payload.args) ? ctx.payload.args.map((a) => String(a)) : [];
  if (args.length > 64 || args.some((a) => a.length > 1024)) {
    return { state: "failed", error: "invalid_args: too many or too long arguments" };
  }
  mkdirSync(ctx.workspace, { recursive: true });
  const outputDir = join(ctx.workspace, "output");
  mkdirSync(outputDir, { recursive: true });
  const scriptPath = join(ctx.workspace, "main.ts");
  writeFileSync(scriptPath, script, "utf8");
  const preloadPath = join(ctx.workspace, "network-guard.ts");
  writeFileSync(preloadPath, NETWORK_GUARD_SOURCE, "utf8");
  const allowlist = Array.isArray((ctx.payload as any).networkAllowlist)
    ? ((ctx.payload as any).networkAllowlist as unknown[]).map((v) => String(v)).filter((v) => v.length > 0).slice(0, 64)
    : [];

  const envFile = join(ctx.workspace, ".agent-job-env.json");
  const env = buildScriptEnv(process.env as Record<string, string | undefined>, ctx.payload.env, {
    AGENT_JOB_ID: ctx.jobId,
    AGENT_WORKSPACE: "/workspace",
    AGENT_OUTPUT_DIR: "/workspace/output",
    AGENT_NETWORK_ALLOWLIST: JSON.stringify(allowlist),
    BUN_JSC_forceRAMSize: String(Math.max(32, ctx.limits.memoryMb) * 1024 * 1024),
  });
  writeFileSync(envFile, JSON.stringify(env), { encoding: "utf8", mode: 0o600 });

  const sandbox = ctx.sandbox ?? {};
  const dataDir = sandbox.dataDir ?? dirname(dirname(ctx.workspace));
  const filesDir = sandbox.filesDir ?? join(dataDir, "files");
  const networkMode = allowlist.length > 0 ? "proxy" : "none";
  let invocation: SandboxInvocation | null = null;
  let proxy: HostProxyServer | null = null;
  let proxySocket: string | undefined = sandbox.proxySocket;
  let proxyUrl: string | undefined = sandbox.proxyUrl;
  let createdSocket: string | undefined;
  const useTcpProxy =
    !proxySocket && !proxyUrl && (process.platform === "win32" || sandbox.proxyListen === "tcp" || Boolean(sandbox.spawnImpl));
  try {
    if (networkMode === "proxy" && !proxyUrl && !proxySocket) {
      let socketPath: string | undefined;
      if (!useTcpProxy) {
        const proxyDir = join(dataDir, "proxies");
        mkdirSync(proxyDir, { recursive: true });
        socketPath = join(proxyDir, `${ctx.jobId}.sock`);
        createdSocket = socketPath;
      }
      proxy = await startHostProxy({
        socketPath,
        allowHosts: allowlist,
        allowLoopback: sandbox.allowLoopback,
        allowPorts: sandbox.allowPorts,
        lookup: sandbox.lookup,
      });
      if (useTcpProxy) proxyUrl = proxy.url;
      else proxySocket = socketPath;
    }
    try {
      invocation = await prepareSandboxInvocation({
        job: {
          kind: "script",
          workspaceId: ctx.jobId,
          jobId: ctx.jobId,
          files: [],
          network: { mode: networkMode, allowHosts: allowlist },
        },
        dataDir,
        filesDir,
        workspaceDir: ctx.workspace,
        command: [process.execPath, "--preload", "/workspace/network-guard.ts", "/workspace/main.ts", ...args],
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
      });
    } catch (err) {
      if (err instanceof SandboxError) {
        return { state: "failed", error: err.code === "host_sandbox_unavailable" ? "host_sandbox_unavailable" : `${err.code}: ${err.message}` };
      }
      throw err;
    }

    const started = ctx.nowMs();
    let timedOut = false;
    const child = await spawnSandboxed(invocation, {
      dataDir,
      filesDir,
      workspaceDir: ctx.workspace,
      env: invocation.env,
      spawnImpl: sandbox.spawnImpl,
    });
    const pid = Number(child.pid ?? 0);

    const onAbort = () => {
      const reason = ctx.signal.reason;
      if (reason && typeof reason === "object" && (reason as any).message === "timeout") timedOut = true;
      try {
        ctx.killTree(pid, child);
      } catch {
        // best effort
      }
    };
    if (ctx.signal.aborted) onAbort();
    else ctx.signal.addEventListener("abort", onAbort, { once: true });

    const outCap = ctx.limits.outputMaxBytes ?? 256 * 1024;
    const stdoutPromise = readCapped(child.stdout as ReadableStream<Uint8Array>, outCap);
    const stderrPromise = readCapped(child.stderr as ReadableStream<Uint8Array>, outCap);

    // If abort fires while waiting, ensure we do not hang on descendants holding pipes.
    let resolveAbort: (() => void) | null = null;
    const abortPromise = new Promise<void>((resolve) => {
      resolveAbort = resolve;
    });
    const onAbortWait = () => resolveAbort?.();
    if (ctx.signal.aborted) resolveAbort?.();
    else ctx.signal.addEventListener("abort", onAbortWait, { once: true });
    const hungPromise = abortPromise.then(
      () => new Promise<{ code: null; hung: true }>((resolve) => setTimeout(() => resolve({ code: null, hung: true }), 500)),
    );
    const exited = await Promise.race([
      Promise.resolve(child.exited).then((code) => ({ code, hung: false as const })),
      hungPromise,
    ]);
    ctx.signal.removeEventListener("abort", onAbortWait);
    if (exited.hung) {
      try {
        ctx.killTree(pid, child);
      } catch {
        // ignore
      }
    }
    if (ctx.signal.aborted) {
      // Give pipes a moment to close after the tree kill, then stop waiting.
      await Promise.race([Promise.all([stdoutPromise, stderrPromise]), new Promise((resolve) => setTimeout(resolve, 1000))]);
    }
    const [stdout, stderr] = await Promise.all([
      Promise.race([stdoutPromise, new Promise<any>((resolve) => setTimeout(() => resolve({ text: "", bytes: 0, truncated: true }), 1200))]),
      Promise.race([stderrPromise, new Promise<any>((resolve) => setTimeout(() => resolve({ text: "", bytes: 0, truncated: true }), 1200))]),
    ]);
    ctx.signal.removeEventListener("abort", onAbort);
    const durationMs = ctx.nowMs() - started;
    const truncated = stdout.truncated || stderr.truncated;
    const result = {
      exitCode: exited.code,
      stdout: stdout.text,
      stderr: stderr.text,
      stdoutBytes: stdout.bytes,
      stderrBytes: stderr.bytes,
      truncated,
      durationMs,
    };
    if (timedOut) {
      return { state: "failed", error: "timeout", result };
    }
    if (ctx.signal.aborted) {
      return { state: "cancelled", error: "cancelled", result };
    }
    if (exited.code !== 0) {
      return { state: "failed", error: `exit_code_${exited.code}`, result };
    }
    return { state: "done", result };
  } finally {
    cleanupStagedFiles(invocation, dataDir);
    if (proxy) {
      try {
        await proxy.close();
      } catch {
        // ignore
      }
    }
    if (createdSocket) {
      try {
        rmSync(createdSocket, { force: true });
      } catch {
        // ignore
      }
    }
    try {
      unlinkSync(envFile);
    } catch {
      // best effort cleanup
    }
  }
}
