import { copyFileSync, existsSync, lstatSync, mkdirSync, realpathSync, rmSync, statSync } from "node:fs";
import { dirname, isAbsolute, join, relative, resolve } from "node:path";
import { validateSafeId } from "../security/paths";

/**
 * Host sandbox boundary (Task 3 / B-F2.2).
 *
 * Every host job that executes user-controlled code is launched through bubblewrap with
 * a private mount/network namespace. There is deliberately no unsandboxed fallback: if
 * `bwrap` is not installed or cannot be located, jobs fail closed with
 * `host_sandbox_unavailable`. Only the job workspace is writable and only explicitly
 * declared files under the shared files volume are visible read-only under
 * `/data/files/<jobId>`; the server database and other tenants' files are never mounted.
 */

export type SandboxErrorCode = "host_sandbox_unavailable" | "host_sandbox_violation";

export class SandboxError extends Error {
  code: SandboxErrorCode;
  constructor(code: SandboxErrorCode, message?: string) {
    super(message ?? code);
    this.name = "SandboxError";
    this.code = code;
  }
}

export interface HostNetworkPolicy {
  mode: "none" | "proxy";
  allowHosts?: string[];
}

export interface HostJobRequest {
  kind: string;
  workspaceId?: string;
  userId?: string;
  jobId: string;
  files?: string[];
  network?: HostNetworkPolicy;
  /** Worker payload for kinds that carry structured inputs (never mounted as files). */
  payload?: Record<string, unknown>;
}

export interface HostJobResult {
  state: "done" | "failed" | "cancelled";
  result?: unknown;
  error?: string;
  durationMs?: number;
}

export interface SandboxedProcessLike {
  pid?: number;
  stdout?: any;
  stderr?: any;
  exited: Promise<number> | number;
  kill?: (signal?: string) => void;
}

export type SandboxSpawnImpl = (argv: string[], opts: any) => SandboxedProcessLike | Promise<SandboxedProcessLike>;
export type SandboxWhichImpl = (bin: string) => string | null | undefined | boolean;

export interface SandboxRuntimeOptions {
  spawnImpl?: SandboxSpawnImpl;
  whichImpl?: SandboxWhichImpl;
  bwrapBin?: string;
  proxySocket?: string;
  appDir?: string;
  bunBinaryDir?: string;
  /** Test transports start a loopback TCP proxy and inject AGENT_SANDBOX_PROXY_URL. */
  proxyListen?: "unix" | "tcp";
  proxyUrl?: string;
}

export interface SandboxOptions extends SandboxRuntimeOptions {
  dataDir: string;
  filesDir: string;
  workspaceDir?: string;
  command?: string[];
  env?: Record<string, string>;
  timeoutMs?: number;
  outputMaxBytes?: number;
  signal?: AbortSignal;
  killTree?: (pid: number, child?: any) => void;
  nowMs?: () => number;
  stdinInput?: string | Uint8Array;
  /** Keep stdin open for a long-lived JSON-line worker (e.g. stream browser RPC). */
  stdinPipe?: boolean;
}

export interface SandboxInvocation {
  argv: string[];
  env: Record<string, string>;
  workspace: string;
  stagedDir?: string;
  bwrapBin: string;
}

const ALLOWED_NETWORK_MODES = new Set(["none", "proxy"]);

function isWithinDir(parent: string, candidate: string): boolean {
  const rel = relative(parent, candidate);
  return rel === "" || (!rel.startsWith("..") && !isAbsolute(rel));
}

/**
 * Validates that every requested job file resolves inside the shared files directory,
 * has no traversal/NUL bytes, is not the server database, and is not a symlink escaping
 * the files root. Returns absolute host paths.
 */
export function validateSandboxFiles(files: unknown, filesDir: string, dataDir?: string): string[] {
  if (files === undefined || files === null) return [];
  if (!Array.isArray(files)) throw new SandboxError("host_sandbox_violation", "files must be an array");
  if (files.length > 64) throw new SandboxError("host_sandbox_violation", "too many job files");
  const root = resolve(filesDir);
  let realRoot: string | null = null;
  try {
    realRoot = realpathSync(root);
  } catch {
    realRoot = null;
  }
  const dbPath = dataDir ? resolve(dataDir, "data.db") : null;
  const out: string[] = [];
  for (const raw of files) {
    if (typeof raw !== "string" || raw.trim() === "" || raw.length > 1024 || raw.includes("\0")) {
      throw new SandboxError("host_sandbox_violation", "invalid job file path");
    }
    const normalized = raw.replace(/\\/g, "/");
    if (isAbsolute(raw) || /^[A-Za-z]:/.test(raw)) {
      throw new SandboxError("host_sandbox_violation", "job file paths must be relative to the files volume");
    }
    const segments = normalized.split("/");
    if (segments.some((s) => s === "" || s === "." || s === "..")) {
      throw new SandboxError("host_sandbox_violation", "job file path traversal is not allowed");
    }
    if (normalized.toLowerCase().endsWith("data.db") || normalized.includes("data.db-")) {
      throw new SandboxError("host_sandbox_violation", "server database is not a job file");
    }
    const abs = resolve(root, normalized);
    if (!isWithinDir(root, abs)) {
      throw new SandboxError("host_sandbox_violation", "job file escapes the files volume");
    }
    if (dataDir && isWithinDir(resolve(dataDir), abs) && !isWithinDir(root, abs)) {
      throw new SandboxError("host_sandbox_violation", "job file escapes the files volume");
    }
    if (dbPath && resolve(abs) === dbPath) {
      throw new SandboxError("host_sandbox_violation", "server database is not a job file");
    }
    if (existsSync(abs)) {
      let real: string;
      try {
        real = realpathSync(abs);
      } catch {
        throw new SandboxError("host_sandbox_violation", "job file cannot be resolved");
      }
      if ((realRoot && !isWithinDir(realRoot, real)) || !isWithinDir(realRoot ?? root, real)) {
        throw new SandboxError("host_sandbox_violation", "job file symlink escapes the files volume");
      }
      if (lstatSync(abs).isSymbolicLink()) {
        const target = realpathSync(abs);
        if (!isWithinDir(realRoot ?? root, target)) {
          throw new SandboxError("host_sandbox_violation", "job file symlink escapes the files volume");
        }
      }
    }
    // Also reject a symlinked parent directory component escaping the root.
    if (!existsSync(abs)) {
      let probe = dirname(abs);
      while (isWithinDir(root, probe) && probe !== root) {
        if (existsSync(probe)) {
          const realProbe = realpathSync(probe);
          if (!isWithinDir(realRoot ?? root, realProbe)) {
            throw new SandboxError("host_sandbox_violation", "job file parent symlink escapes the files volume");
          }
          break;
        }
        probe = dirname(probe);
      }
    }
    if (!out.includes(abs)) out.push(abs);
  }
  return out;
}

/** Maps resolved host file paths to the unique basenames used inside the job mount. */
export function stagedFileNames(files: string[]): Map<string, string> {
  const used = new Set<string>();
  const out = new Map<string, string>();
  for (const file of files) {
    if (out.has(file)) continue;
    const base = file.split(/[\\/]/).pop() || "file";
    let name = base;
    let n = 1;
    while (used.has(name)) name = `${n++}-${base}`;
    used.add(name);
    out.set(file, name);
  }
  return out;
}

/** Stages only the declared job files into a per-job directory so nothing else is bind-mounted. */
export function stageSandboxFiles(jobId: string, files: string[], stagingRoot: string): string | undefined {
  if (files.length === 0) return undefined;
  const dir = join(stagingRoot, "files", jobId);
  rmSync(dir, { recursive: true, force: true });
  mkdirSync(dir, { recursive: true });
  const names = stagedFileNames(files);
  for (const file of names.keys()) {
    if (!existsSync(file)) throw new SandboxError("host_sandbox_violation", "declared job file does not exist");
    copyFileSync(file, join(dir, names.get(file)!));
  }
  return dir;
}

export async function discoverBwrap(opts: SandboxRuntimeOptions = {}): Promise<string | null> {
  if (typeof opts.bwrapBin === "string" && opts.bwrapBin.trim()) {
    const bin = opts.bwrapBin.trim();
    if (opts.whichImpl) {
      try {
        const found = await opts.whichImpl(bin);
        if (found) return typeof found === "string" ? found : bin;
      } catch {
        return null;
      }
    }
    return bin;
  }
  if (opts.whichImpl) {
    try {
      const found = await opts.whichImpl("bwrap");
      if (found) return typeof found === "string" ? found : "bwrap";
    } catch {
      return null;
    }
    return null;
  }
  try {
    const found = typeof Bun !== "undefined" ? Bun.which("bwrap") : null;
    return found || null;
  } catch {
    return null;
  }
}

export interface BwrapArgInputs {
  bwrapBin: string;
  workspace: string;
  stagedDir?: string;
  jobId: string;
  network: HostNetworkPolicy;
  command: string[];
  env: Record<string, string>;
  proxySocket?: string;
  proxyUrl?: string;
  socketInside?: string;
  appDir?: string;
  bunBinaryDir?: string;
  existsImpl?: (path: string) => boolean;
}

/**
 * Builds the bubblewrap argv. The sandbox sees read-only runtime dirs, a tmpfs /tmp, its
 * own workspace bind at /workspace, and (only when declared) the staged job files at
 * /data/files/<jobId>. There is no mount for the server DATA_DIR root or data.db.
 */
export function buildBwrapArgs(input: BwrapArgInputs): string[] {
  const exists = input.existsImpl ?? ((p: string) => existsSync(p));
  const appDir = input.appDir ?? "/app";
  const bunDir = input.bunBinaryDir ?? dirname(process.execPath);
  const env = input.env;
  if (input.network.mode !== "none" && input.network.mode !== "proxy") {
    throw new SandboxError("host_sandbox_violation", "invalid network mode");
  }
  if (input.network.mode === "proxy" && !input.proxySocket && !input.socketInside && !input.proxyUrl) {
    throw new SandboxError("host_sandbox_violation", "proxy_socket_required");
  }
  const args: string[] = [
    input.bwrapBin,
    "--unshare-all",
    "--die-with-parent",
    "--new-session",
    "--ro-bind",
    "/usr",
    "/usr",
    "--ro-bind",
    "/bin",
    "/bin",
    "--ro-bind",
    "/lib",
    "/lib",
  ];
  for (const extra of ["/lib64", "/etc/ssl", "/etc/fonts"]) {
    if (exists(extra)) args.push("--ro-bind", extra, extra);
  }
  if (exists("/etc/resolv.conf")) args.push("--ro-bind", "/etc/resolv.conf", "/etc/resolv.conf");
  if (exists("/etc/hosts")) args.push("--ro-bind", "/etc/hosts", "/etc/hosts");
  args.push("--dev", "/dev", "--proc", "/proc");
  args.push("--ro-bind", appDir, "/app");
  if (bunDir) args.push("--ro-bind", bunDir, bunDir);
  args.push("--tmpfs", "/tmp", "--bind", input.workspace, "/workspace");
  if (input.stagedDir) {
    args.push("--ro-bind", input.stagedDir, `/data/files/${input.jobId}`);
  }
  const socketInside = input.socketInside ?? "/run/sandbox-proxy.sock";
  if (input.network.mode === "proxy" && input.proxySocket) {
    args.push("--bind", input.proxySocket, socketInside);
  }
  // Chromium needs to bring up loopback inside its private network namespace.
  args.push("--cap-add", "CAP_NET_ADMIN");
  args.push("--chdir", "/workspace");
  args.push("--clearenv");
  for (const [key, value] of Object.entries(env)) {
    if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(key)) continue;
    args.push("--setenv", key, String(value));
  }
  args.push("--", ...input.command);
  return args;
}

const DEFAULT_SANDBOX_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";

/** Host environment forwarded to the sandboxed process: only PATH, LANG and SANDBOX_HTTP_PROXY. */
export function sandboxProcessEnv(opts: {
  env?: Record<string, string>;
  network?: HostNetworkPolicy;
  proxySocket?: string;
  proxyUrl?: string;
}): Record<string, string> {
  const out: Record<string, string> = {
    PATH: opts.env?.PATH ?? process.env.PATH ?? DEFAULT_SANDBOX_PATH,
    LANG: opts.env?.LANG ?? "C.UTF-8",
  };
  if (opts.network?.mode === "proxy") {
    out.AGENT_SANDBOX_PROXY_MODE = "proxy";
    out.AGENT_SANDBOX_PROXY_SOCKET = "/run/sandbox-proxy.sock";
    out.AGENT_SANDBOX_SKIP_DNS = "1";
    if (opts.proxyUrl) out.AGENT_SANDBOX_PROXY_URL = opts.proxyUrl;
  }
  return out;
}

export interface PrepareSandboxInput extends SandboxOptions {
  job: HostJobRequest;
}

export async function prepareSandboxInvocation(opts: PrepareSandboxInput): Promise<SandboxInvocation> {
  const job = opts.job;
  const jobId = validateSafeId(String(job.jobId ?? ""), "jobId");
  const network: HostNetworkPolicy = job.network ?? { mode: "none" };
  if (!ALLOWED_NETWORK_MODES.has(network.mode)) {
    throw new SandboxError("host_sandbox_violation", "invalid network mode");
  }
  if (network.mode === "proxy" && !opts.proxySocket && !opts.proxyUrl) {
    throw new SandboxError("host_sandbox_violation", "proxy_socket_required");
  }
  const bwrapBin = await discoverBwrap({
    bwrapBin: opts.bwrapBin,
    whichImpl: opts.whichImpl,
  });
  if (!bwrapBin) throw new SandboxError("host_sandbox_unavailable", "bwrap is not installed");
  const validFiles = validateSandboxFiles(job.files ?? [], opts.filesDir, opts.dataDir);
  const workspaceId = validateSafeId(String(job.workspaceId ?? jobId), "workspaceId");
  const workspace = opts.workspaceDir ? resolve(opts.workspaceDir) : join(resolve(opts.dataDir), "workspaces", workspaceId);
  mkdirSync(workspace, { recursive: true });
  const stagingRoot = join(resolve(opts.dataDir), "sandbox");
  let stagedDir: string | undefined;
  if (validFiles.length > 0) {
    stagedDir = stageSandboxFiles(jobId, validFiles, stagingRoot);
  }
  const env = sandboxProcessEnv({
    env: opts.env,
    network,
    proxySocket: opts.proxySocket,
    proxyUrl: opts.proxyUrl,
  });
  const command = opts.command ?? [process.execPath];
  if (command.length === 0) throw new SandboxError("host_sandbox_violation", "sandbox command is required");
  const argv = buildBwrapArgs({
    bwrapBin,
    workspace,
    stagedDir,
    jobId,
    network,
    command,
    env,
    proxySocket: opts.proxySocket,
    proxyUrl: opts.proxyUrl,
    appDir: opts.appDir ?? resolve(import.meta.dir, "../.."),
    bunBinaryDir: opts.bunBinaryDir,
  });
  return { argv, env, workspace, stagedDir, bwrapBin };
}

export function cleanupStagedFiles(invocation: SandboxInvocation | null | undefined, dataDir?: string): void {
  if (!invocation?.stagedDir) return;
  try {
    // Only this job's staged directory is owned here; never remove the shared sandbox parent
    // directory because other concurrent jobs may still have files there.
    rmSync(invocation.stagedDir, { recursive: true, force: true });
  } catch {
    // best effort cleanup
  }
}

export async function spawnSandboxed(invocation: SandboxInvocation, opts: SandboxOptions): Promise<SandboxedProcessLike> {
  const hasInput = opts.stdinInput !== undefined || opts.stdinPipe === true;
  const spawnOpts: any = {
    cwd: invocation.workspace,
    env: invocation.env,
    stdin: hasInput ? "pipe" : "ignore",
    stdout: "pipe",
    stderr: "pipe",
  };
  if (process.platform !== "win32") spawnOpts.detached = true;
  const child = opts.spawnImpl
    ? await opts.spawnImpl(invocation.argv, spawnOpts)
    : (Bun.spawn(invocation.argv, spawnOpts) as unknown as SandboxedProcessLike);
  if (opts.stdinInput !== undefined) {
    try {
      const stdin: any = (child as any).stdin;
      if (stdin && typeof stdin.write === "function") {
        const payload = typeof opts.stdinInput === "string" ? opts.stdinInput : Buffer.from(opts.stdinInput as Uint8Array);
        stdin.write(payload);
        if (typeof stdin.end === "function") stdin.end();
        else if (typeof stdin.flush === "function") await stdin.flush();
      }
    } catch {
      // The child observes EOF/closed stdin and fails closed.
    }
  }
  return child;
}

function readCapped(stream: any, cap: number): Promise<{ text: string; bytes: number; truncated: boolean }> {
  if (!stream) return Promise.resolve({ text: "", bytes: 0, truncated: false });
  if (typeof stream === "string") {
    const buf = Buffer.from(stream, "utf8");
    return Promise.resolve({ text: buf.subarray(0, cap).toString("utf8"), bytes: buf.byteLength, truncated: buf.byteLength > cap });
  }
  if (stream instanceof Uint8Array) {
    return Promise.resolve({ text: Buffer.from(stream.subarray(0, cap)).toString("utf8"), bytes: stream.byteLength, truncated: stream.byteLength > cap });
  }
  const reader = stream.getReader?.();
  if (!reader) {
    return stream.text().then((text: string) => {
      const buf = Buffer.from(String(text), "utf8");
      return { text: buf.subarray(0, cap).toString("utf8"), bytes: buf.byteLength, truncated: buf.byteLength > cap };
    });
  }
  const chunks: Buffer[] = [];
  let bytes = 0;
  let kept = 0;
  let truncated = false;
  return (async () => {
    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        if (!value) continue;
        bytes += value.byteLength;
        if (kept < cap) {
          const remaining = cap - kept;
          const slice = value.byteLength > remaining ? value.subarray(0, remaining) : value;
          chunks.push(Buffer.from(slice));
          kept += slice.byteLength;
        }
        if (bytes > cap) truncated = true;
      }
    } catch {
      // stream may be aborted after process kill
    } finally {
      try {
        reader.releaseLock?.();
      } catch {
        // ignore
      }
    }
    return { text: Buffer.concat(chunks).toString("utf8"), bytes, truncated };
  })();
}

function killSandboxProcess(pid: number, child: SandboxedProcessLike, killTree?: (pid: number, child?: any) => void): void {
  try {
    killTree?.(pid, child);
  } catch {
    // ignore
  }
  try {
    child.kill?.("SIGKILL");
  } catch {
    // ignore
  }
}

/**
 * Generic sandboxed job executor. Fails closed when bwrap is unavailable and validates
 * all declared files before spawning. Used by tests and by host job handlers that run an
 * explicit command.
 */
export async function runSandboxedJob(job: HostJobRequest, opts: SandboxOptions): Promise<HostJobResult> {
  const started = opts.nowMs?.() ?? Date.now();
  let invocation: SandboxInvocation | null = null;
  try {
    invocation = await prepareSandboxInvocation({ ...opts, job });
    const child = await spawnSandboxed(invocation, opts);
    const pid = Number(child.pid ?? 0);
    let timedOut = false;
    const timer =
      opts.timeoutMs && opts.timeoutMs > 0
        ? setTimeout(() => {
            timedOut = true;
            if (pid > 0) killSandboxProcess(pid, child, opts.killTree);
          }, opts.timeoutMs)
        : null;
    const onAbort = () => {
      if (pid > 0) killSandboxProcess(pid, child, opts.killTree);
    };
    if (opts.signal) {
      if (opts.signal.aborted) onAbort();
      else opts.signal.addEventListener("abort", onAbort, { once: true });
    }
    const cap = Math.max(1024, opts.outputMaxBytes ?? 256 * 1024);
    const [exitCode, stdout, stderr] = await Promise.all([
      Promise.resolve(child.exited),
      readCapped(child.stdout, cap),
      readCapped(child.stderr, cap),
    ]);
    if (timer) clearTimeout(timer);
    opts.signal?.removeEventListener("abort", onAbort);
    const durationMs = (opts.nowMs?.() ?? Date.now()) - started;
    if (opts.signal?.aborted) {
      return { state: timedOut ? "failed" : "cancelled", error: timedOut ? "timeout" : "cancelled", durationMs };
    }
    if (timedOut) return { state: "failed", error: "timeout", durationMs };
    if (Number(exitCode) !== 0) return { state: "failed", error: `exit_code_${exitCode}`, durationMs, result: { exitCode: Number(exitCode), stdout: stdout.text, stderr: stderr.text, truncated: stdout.truncated || stderr.truncated, durationMs } };
    return {
      state: "done",
      durationMs,
      result: {
        exitCode: 0,
        stdout: stdout.text,
        stderr: stderr.text,
        stdoutBytes: stdout.bytes,
        stderrBytes: stderr.bytes,
        truncated: stdout.truncated || stderr.truncated,
        durationMs,
      },
    };
  } catch (err) {
    if (err instanceof SandboxError) throw err;
    return { state: "failed", error: err instanceof Error ? err.message : String(err), durationMs: (opts.nowMs?.() ?? Date.now()) - started };
  } finally {
    cleanupStagedFiles(invocation, opts.dataDir);
  }
}

// ---------------------------------------------------------------------------
// Allowlisted host-side HTTP proxy
// ---------------------------------------------------------------------------

const HOST_RE = /^[A-Za-z0-9.-]+$/;

export function normalizeAllowHosts(allowHosts: unknown): string[] {
  if (!Array.isArray(allowHosts)) return [];
  return allowHosts
    .map((h) => String(h).trim().toLowerCase())
    .filter((h) => h === "*" || (h.length > 0 && h.length <= 253 && HOST_RE.test(h.replace(/^\*\./, ""))))
    .slice(0, 64);
}

export function isProxyHostAllowed(host: string, allowHosts: unknown): boolean {
  const target = String(host ?? "").trim().toLowerCase().replace(/\.$/, "");
  if (!target || !HOST_RE.test(target)) return false;
  for (const pattern of normalizeAllowHosts(allowHosts)) {
    if (pattern === "*") return true;
    if (pattern.startsWith("*.")) {
      const suffix = pattern.slice(1);
      if (target.endsWith(suffix) && target.length > suffix.length) return true;
    } else if (pattern === target) return true;
  }
  return false;
}

/**
 * Minimal policy surface for the host-local proxy. Runtime wiring binds the proxy on a
 * Unix socket inside the sandbox (see compose/host docs); the allowlist check is shared
 * with CONNECT and plain HTTP requests and fails closed for unlisted hosts.
 */
export class HostProxyPolicy {
  private readonly allowHosts: string[];
  constructor(allowHosts: unknown) {
    this.allowHosts = normalizeAllowHosts(allowHosts);
  }
  allow(host: string): boolean {
    return isProxyHostAllowed(host, this.allowHosts);
  }
  /** Returns true only for allowlisted destinations; rejects other hosts and malformed targets. */
  checkTarget(target: string): { allowed: boolean; host?: string; reason?: string } {
    let host = "";
    try {
      if (/^[a-z]+:\/\//i.test(target)) host = new URL(target).hostname.toLowerCase();
      else if (target.includes(":")) host = target.split(":")[0].toLowerCase();
      else host = target.toLowerCase();
    } catch {
      return { allowed: false, reason: "invalid_host" };
    }
    if (!host) return { allowed: false, reason: "invalid_host" };
    if (!this.allow(host)) return { allowed: false, host, reason: "host_not_allowlisted" };
    return { allowed: true, host };
  }
}

/** Extracts host:port target for HTTP proxy request lines / CONNECT and enforces the allowlist. */
export function proxyRequestAllowed(requestLine: string, policy: HostProxyPolicy): { allowed: boolean; target?: string; reason?: string } {
  const parts = String(requestLine ?? "").split(/\s+/);
  if (parts.length < 2) return { allowed: false, reason: "invalid_request" };
  const method = parts[0].toUpperCase();
  const url = parts[1];
  let host = "";
  if (method === "CONNECT") {
    host = url.includes(":") ? url.split(":")[0] : url;
  } else {
    try {
      host = new URL(url).hostname;
    } catch {
      return { allowed: false, reason: "invalid_url" };
    }
  }
  const check = policy.checkTarget(host);
  if (!check.allowed) return { allowed: false, reason: check.reason };
  return { allowed: true, target: `${host}` };
}
