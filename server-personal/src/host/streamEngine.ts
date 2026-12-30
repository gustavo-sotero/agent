import { mkdirSync, rmSync } from "node:fs";
import { join } from "node:path";
import type { BrowserEngine, CapturedStreamFrame, StreamInputAction } from "./workers/browser";
import type { BrowserProfileData } from "../browser/profiles";
import { prepareSandboxInvocation, spawnSandboxed, cleanupStagedFiles, type SandboxInvocation, type SandboxRuntimeOptions } from "./sandbox";
import { startHostProxy, type HostProxyServer } from "./proxy";
import type { HostRuntimeConfig } from "../shared/config";
import type { JobLimits } from "./limits";

export interface SandboxedStreamEngineOptions {
  streamId: string;
  workspace: string;
  dataDir: string;
  filesDir: string;
  runtimeConfig: HostRuntimeConfig;
  sandbox?: SandboxRuntimeOptions;
  allowLoopback?: boolean;
  allowPorts?: number[];
  chromiumBin?: string;
  timeoutMs?: number;
}

interface Pending {
  resolve: (value: any) => void;
  reject: (err: Error) => void;
  timer: ReturnType<typeof setTimeout>;
}

/**
 * Persistent stream browser engine: the Chromium child lives inside bubblewrap
 * and this adapter only relays typed JSON-line commands over stdin/stdout.
 * Network egress uses a per-stream allowlisted host proxy (loopback socket bound
 * into the sandbox; TCP only in tests).
 */
export async function createSandboxedStreamEngine(opts: SandboxedStreamEngineOptions): Promise<BrowserEngine> {
  const proxyDir = join(opts.dataDir, "proxies");
  mkdirSync(proxyDir, { recursive: true });
  const useTcp = process.platform === "win32" || opts.sandbox?.proxyListen === "tcp" || Boolean(opts.sandbox?.proxyUrl) || Boolean(opts.sandbox?.spawnImpl);
  let proxy: HostProxyServer | null = null;
  let invocation: SandboxInvocation | null = null;
  let child: any = null;
  const pending = new Map<number, Pending>();
  let seq = 1;
  let closed = false;
  let stdoutBuffer = "";
  let stderrTail = "";
  const timeoutMs = opts.timeoutMs ?? 120_000;
  const allowHosts = opts.runtimeConfig.browserSiteAllowlist.length > 0 ? opts.runtimeConfig.browserSiteAllowlist : ["*"];

  const cleanup = async () => {
    for (const [, p] of pending) {
      clearTimeout(p.timer);
      p.reject(new Error("stream_engine_closed"));
    }
    pending.clear();
    if (child) {
      try { child.kill?.("SIGKILL"); } catch { /* ignore */ }
      child = null;
    }
    try { await proxy?.close(); } catch { /* ignore */ }
    proxy = null;
    cleanupStagedFiles(invocation, opts.dataDir);
    invocation = null;
  };

  try {
    const socketPath = useTcp ? undefined : join(proxyDir, `${opts.streamId}.sock`);
    proxy = await startHostProxy({
      socketPath,
      allowHosts,
      allowLoopback: opts.allowLoopback,
      allowPorts: opts.allowPorts,
      lookup: undefined,
    });
    mkdirSync(opts.workspace, { recursive: true });
    invocation = await prepareSandboxInvocation({
      job: {
        jobId: opts.streamId,
        workspaceId: `stream-${opts.streamId}`,
        kind: "browser",
        files: [],
        network: { mode: "proxy", allowHosts },
      },
      dataDir: opts.dataDir,
      filesDir: opts.filesDir,
      workspaceDir: opts.workspace,
      command: [process.execPath, "/app/src/host/browserEngineWorker.ts"],
      env: { PATH: process.env.PATH, LANG: process.env.LANG },
      proxySocket: socketPath,
      proxyUrl: useTcp ? proxy.url : undefined,
      allowLoopback: opts.allowLoopback,
      allowPorts: opts.allowPorts,
      lookup: undefined,
      spawnImpl: opts.sandbox?.spawnImpl,
      whichImpl: opts.sandbox?.whichImpl,
      bwrapBin: opts.sandbox?.bwrapBin,
      appDir: opts.sandbox?.appDir,
      bunBinaryDir: opts.sandbox?.bunBinaryDir,
      proxyListen: opts.sandbox?.proxyListen,
    } as any);
    child = await spawnSandboxed(invocation, {
      dataDir: opts.dataDir,
      filesDir: opts.filesDir,
      workspaceDir: opts.workspace,
      env: invocation.env,
      spawnImpl: opts.sandbox?.spawnImpl,
      stdinPipe: true,
    });
  } catch (err) {
    await cleanup();
    throw err;
  }

  const failAll = (err: Error) => {
    for (const [, p] of pending) {
      clearTimeout(p.timer);
      p.reject(err);
    }
    pending.clear();
  };

  (async () => {
    try {
      const reader = (child.stdout as ReadableStream<Uint8Array>).getReader();
      const decoder = new TextDecoder();
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        stdoutBuffer += decoder.decode(value, { stream: true });
        let nl = stdoutBuffer.indexOf("\n");
        while (nl >= 0) {
          const line = stdoutBuffer.slice(0, nl).trim();
          stdoutBuffer = stdoutBuffer.slice(nl + 1);
          nl = stdoutBuffer.indexOf("\n");
          if (!line) continue;
          let msg: any;
          try { msg = JSON.parse(line); } catch { continue; }
          const p = pending.get(msg.id);
          if (!p) continue;
          pending.delete(msg.id);
          clearTimeout(p.timer);
          if (typeof msg.error === "string") p.reject(new Error(msg.error));
          else p.resolve(msg.result);
        }
      }
    } catch {
      // child closed
    }
    failAll(new Error(`stream_engine_exited${stderrTail ? `: ${stderrTail.slice(0, 200)}` : ""}`));
  })();
  (async () => {
    try {
      const reader = (child.stderr as ReadableStream<Uint8Array>).getReader();
      const decoder = new TextDecoder();
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        stderrTail = (stderrTail + decoder.decode(value, { stream: true })).slice(-1000);
      }
    } catch { /* ignore */ }
  })();

  const request = (method: string, params?: any, timeout = timeoutMs + 5000): Promise<any> => {
    if (closed && method !== "close") return Promise.reject(new Error("stream_engine_closed"));
    const id = seq++;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        pending.delete(id);
        reject(new Error(`stream_engine_timeout: ${method}`));
      }, timeout);
      pending.set(id, { resolve, reject, timer });
      try {
        const stdin: any = child.stdin;
        stdin.write(`${JSON.stringify({ id, method, params })}\n`);
        if (typeof stdin.flush === "function") void stdin.flush();
      } catch (err) {
        clearTimeout(timer);
        pending.delete(id);
        reject(err instanceof Error ? err : new Error(String(err)));
      }
    });
  };

  await request("init", {
    workspace: opts.workspace,
    chromiumBin: opts.chromiumBin,
    memoryMb: 1024,
    timeoutMs,
    allowLoopback: opts.allowLoopback,
  });

  const engine: BrowserEngine = {
    async goto(url: string) { await request("goto", { url }); },
    async click(selector: string) { await request("click", { selector }); },
    async type(selector: string, text: string) { await request("type", { selector, text }); },
    async waitFor(waitOpts) { await request("waitFor", waitOpts); },
    async text(selector?: string) { return String((await request("text", { selector })) ?? ""); },
    async screenshot(name?: string) { return (await request("screenshot", { name })) ?? ""; },
    async evaluate(script: string) { return request("evaluate", { script }); },
    async applyProfile(profile: BrowserProfileData) { await request("applyProfile", { profile }); },
    async exportProfile() { return (await request("exportProfile")) as BrowserProfileData; },
    async captureJpeg() { return (await request("captureJpeg")) as CapturedStreamFrame; },
    async streamInput(action: StreamInputAction) { await request("streamInput", { action }); },
    pendingDialog() { return null; },
    async close() {
      if (closed) return;
      closed = true;
      try { await request("close", {}, 5000); } catch { /* ignore */ }
      await cleanup();
    },
  };
  return engine;
}
