import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { resolveConfined } from "../../security/paths";
import { assertSafeHttpUrl, SsrfError, type SsrfOptions } from "../../security/ssrf";
import { pinnedFetch } from "../../net/pinnedFetch";
import type { JobLimits } from "../limits";
import type { WorkerResult } from "../runner";
import { ensureSandboxProxyBridge, sandboxProxyMode, sandboxSkipDns } from "../sandboxRuntime";
import {
  BrowserSnapshotProvider,
  SNAPSHOT_JS,
  SNAPSHOT_MODES,
  type BrowserSnapshotRender,
} from "../../browser/snapshot";

export interface BrowserAction {
  type: "goto" | "click" | "type" | "waitFor" | "text" | "screenshot" | "wait" | "script" | "steps" | "snapshot" | "dialog";
  url?: string;
  selector?: string;
  ref?: string;
  text?: string;
  name?: string;
  ms?: number;
  timeoutMs?: number;
  script?: string;
  mode?: string;
  action?: string;
  promptText?: string;
  steps?: BrowserAction[];
}

export interface StreamInputAction {
  type: string;
  selector?: string;
  text?: string;
  key?: string;
  x?: number;
  y?: number;
  deltaX?: number;
  deltaY?: number;
  [key: string]: unknown;
}

export interface CapturedStreamFrame {
  data: string;
  width: number;
  height: number;
}

export interface BrowserEngine {
  goto(url: string): Promise<void>;
  click(selector: string): Promise<void>;
  type(selector: string, text: string): Promise<void>;
  waitFor(opts: { selector?: string; text?: string; timeoutMs: number }): Promise<void>;
  text(selector?: string): Promise<string>;
  screenshot(name?: string): Promise<string | Uint8Array>;
  evaluate?(script: string): Promise<unknown>;
  applyProfile?(profile: unknown): Promise<void> | void;
  exportProfile?(): Promise<unknown> | unknown;
  /** Persistent browser stream (Task 2): capture a JPEG frame within server limits. */
  captureJpeg?(): Promise<CapturedStreamFrame>;
  /** Persistent browser stream (Task 2): map a validated input action onto CDP. */
  streamInput?(action: StreamInputAction): Promise<void>;
  /** Real browser dialog currently blocking the page, surfaced to the snapshot provider. */
  pendingDialog?(): { kind: string; message: string; defaultValue?: string } | null;
  /** Resolve the browser's blocking JS dialog so the page can continue. */
  answerDialog?(action: string, promptText: string | null): Promise<void> | void;
  close(): Promise<void>;
}

export interface BrowserEngineFactoryContext {
  workspace: string;
  outputDir: string;
  limits: JobLimits;
  timeoutMs: number;
}

export type BrowserEngineFactory = (ctx: BrowserEngineFactoryContext) => Promise<BrowserEngine>;

export class BrowserTimeoutError extends Error {
  constructor(label: string) {
    super(`timeout: browser action ${label} exceeded deadline`);
    this.name = "BrowserTimeoutError";
  }
}

export const MAX_BROWSER_ACTIONS = 64;
export const MAX_BROWSER_STEPS_DEPTH = 4;
export const MAX_BROWSER_OUTPUT_BYTES = 10 * 1024 * 1024;

const SELECTOR_MAX = 512;
const TEXT_MAX = 16_000;
const SCRIPT_MAX = 64 * 1024;

function deadlineError(): Error {
  const err: any = new Error("timeout");
  err.code = "timeout";
  return err;
}

async function withDeadline<T>(
  promise: Promise<T>,
  deadline: number,
  label: string,
  signal?: AbortSignal,
): Promise<T> {
  if (signal?.aborted) throw new Error("cancelled");
  const remaining = deadline - Date.now();
  if (remaining <= 0) throw new BrowserTimeoutError(label);
  let timer: ReturnType<typeof setTimeout> | null = null;
  let onAbort: (() => void) | null = null;
  try {
    return await Promise.race([
      promise,
      new Promise<T>((_, reject) => {
        timer = setTimeout(() => reject(new BrowserTimeoutError(label)), remaining);
        if (signal) {
          onAbort = () => reject(new Error("cancelled"));
          signal.addEventListener("abort", onAbort, { once: true });
        }
      }),
    ]);
  } finally {
    if (timer) clearTimeout(timer);
    if (signal && onAbort) signal.removeEventListener("abort", onAbort);
  }
}

/**
 * Request-level URL guard for the real browser (CDP Fetch interception). Blocks
 * file:/data:/blob:/downloads, private/metadata targets and DNS answers to private space.
 */
export async function assertBrowserRequestAllowed(
  rawUrl: string,
  opts: { lookup?: SsrfOptions["lookup"]; allowLoopback?: boolean; allowPorts?: number[] } = {},
): Promise<URL> {
  let url: URL;
  try {
    url = new URL(rawUrl);
  } catch {
    throw new SsrfError("invalid_url", "URL is invalid");
  }
  if (!["http:", "https:"].includes(url.protocol)) {
    throw new SsrfError("invalid_scheme", `Blocked URL scheme ${url.protocol.replace(":", "")}`);
  }
  if (/^\/(downloads|download)\b/i.test(url.pathname) && url.protocol === "file:") {
    throw new SsrfError("download_blocked", "Downloads are blocked in browser jobs");
  }
  return assertSafeHttpUrl(url, {
    lookup: opts.lookup,
    allowLoopback: opts.allowLoopback,
    allowPorts: opts.allowPorts,
    skipDns: sandboxSkipDns(),
  });
}

function validateSelector(value: unknown, label: string): string {
  if (typeof value !== "string" || value.trim() === "" || value.length > SELECTOR_MAX) {
    throw new Error(`invalid_action: ${label} selector must be a non-empty string up to ${SELECTOR_MAX} chars`);
  }
  return value;
}

function validateScreenshotName(name: unknown, index: number): string {
  if (name === undefined || name === null || name === "") return `screenshot-${index}.png`;
  if (typeof name !== "string" || !/^[A-Za-z0-9_.-]{1,64}$/.test(name) || name.includes("..") || name.startsWith(".")) {
    throw new Error("invalid_screenshot_name: name must match [A-Za-z0-9_.-]{1,64}");
  }
  return name;
}

export interface RunBrowserActionsOptions {
  actions: BrowserAction[];
  engine: BrowserEngine;
  workspace: string;
  outputDir: string;
  timeoutMs: number;
  lookup?: SsrfOptions["lookup"];
  allowLoopback?: boolean;
  allowPorts?: number[];
  nowMs?: () => number;
  signal?: AbortSignal;
  snapshotProvider?: BrowserSnapshotProvider;
  /** Capture the engine's current URL before closing (used by remote checkout capture provenance). */
  captureNativeUrl?: boolean;
}

export interface BrowserRunOutputs {
  texts: string[];
  lastText: string | null;
  screenshots: { name: string; bytes: number; path: string }[];
  steps: number;
  nativeUrl?: string;
}

export async function runBrowserActions(opts: RunBrowserActionsOptions): Promise<BrowserRunOutputs> {
  const nowMs = opts.nowMs ?? (() => Date.now());
  const started = nowMs();
  const deadline = started + Math.max(1, opts.timeoutMs);
  if (!Array.isArray(opts.actions)) throw new Error("invalid_action: actions must be an array");
  if (opts.actions.length > MAX_BROWSER_ACTIONS) {
    throw new Error(`invalid_action: at most ${MAX_BROWSER_ACTIONS} actions are allowed`);
  }
  mkdirSync(opts.outputDir, { recursive: true });
  const texts: string[] = [];
  const screenshots: BrowserRunOutputs["screenshots"] = [];
  const snapshotProvider = opts.snapshotProvider ?? new BrowserSnapshotProvider();
  let steps = 0;
  let screenshotIndex = 0;
  let nativeUrl: string | undefined;

  const runOne = async (action: BrowserAction, depth: number): Promise<void> => {
    if (opts.signal?.aborted) throw new Error("cancelled");
    if (!action || typeof action !== "object" || Array.isArray(action)) {
      throw new Error("invalid_action: action must be an object");
    }
    // A native dialog blocks page JS; mirror it into the provider before any action
    // (including the explicit dialog action) so the agent sees and can resolve it.
    const nativeDialog = opts.engine.pendingDialog?.();
    if (nativeDialog && !snapshotProvider.currentDialog) {
      snapshotProvider.queueDialog(nativeDialog.kind, nativeDialog.message, nativeDialog.defaultValue ?? "");
    }
    if (depth > MAX_BROWSER_STEPS_DEPTH) throw new Error("invalid_action: steps nesting is too deep");
    steps += 1;
    if (steps > MAX_BROWSER_ACTIONS * 4) throw new Error("invalid_action: too many steps");
    switch (action.type) {
      case "goto": {
        if (typeof action.url !== "string" || action.url.length === 0) {
          throw new Error("invalid_action: goto requires url");
        }
        const safeUrl = await assertSafeHttpUrl(action.url, {
          lookup: opts.lookup,
          allowLoopback: opts.allowLoopback,
          allowPorts: opts.allowPorts,
          skipDns: sandboxSkipDns(),
        });
        await withDeadline(opts.engine.goto(safeUrl.toString()), deadline, "goto", opts.signal);
        return;
      }
      case "click": {
        const selector = validateSelector(action.selector, "click");
        await withDeadline(opts.engine.click(selector), deadline, "click", opts.signal);
        return;
      }
      case "type": {
        const selector = validateSelector(action.selector, "type");
        if (typeof action.text !== "string" || action.text.length > TEXT_MAX) {
          throw new Error(`invalid_action: type text must be a string up to ${TEXT_MAX} chars`);
        }
        await withDeadline(opts.engine.type(selector, action.text), deadline, "type", opts.signal);
        return;
      }
      case "waitFor": {
        if (!action.selector && !action.text) throw new Error("invalid_action: waitFor requires selector or text");
        if (action.selector !== undefined) validateSelector(action.selector, "waitFor");
        const perTimeout =
          typeof action.timeoutMs === "number" && action.timeoutMs > 0
            ? Math.min(action.timeoutMs, Math.max(1, opts.timeoutMs))
            : Math.max(1, opts.timeoutMs);
        await withDeadline(
          opts.engine.waitFor({
            selector: action.selector,
            text: action.text,
            timeoutMs: perTimeout,
          }),
          deadline,
          "waitFor",
          opts.signal,
        );
        return;
      }
      case "text": {
        if (action.selector !== undefined) validateSelector(action.selector, "text");
        const value = await withDeadline(opts.engine.text(action.selector), deadline, "text", opts.signal);
        const text = String(value ?? "").slice(0, 512 * 1024);
        texts.push(text);
        return;
      }
      case "screenshot": {
        const name = validateScreenshotName(action.name, screenshotIndex++);
        const data = await withDeadline(opts.engine.screenshot(name), deadline, "screenshot", opts.signal);
        const target = resolveConfined(opts.outputDir, name);
        const buffer = typeof data === "string" ? Buffer.from(data, "base64") : Buffer.from(data);
        if (buffer.byteLength > MAX_BROWSER_OUTPUT_BYTES) throw new Error("output_too_large: screenshot exceeds 10 MB");
        writeFileSync(target, buffer);
        screenshots.push({ name, bytes: buffer.byteLength, path: `output/${name}` });
        return;
      }
      case "wait": {
        const ms = typeof action.ms === "number" && Number.isFinite(action.ms) ? Math.max(0, Math.min(30_000, Math.trunc(action.ms))) : 0;
        if (ms > 0) await withDeadline(Bun.sleep(ms), deadline, "wait", opts.signal);
        return;
      }
      case "script": {
        if (typeof action.script !== "string" || action.script.length === 0 || action.script.length > SCRIPT_MAX) {
          throw new Error("invalid_action: script must be a non-empty string up to 64KiB");
        }
        if (!opts.engine.evaluate) throw new Error("unsupported_action: script evaluation is not supported by this engine");
        const value = await withDeadline(opts.engine.evaluate(action.script), deadline, "script", opts.signal);
        const text = typeof value === "string" ? value : JSON.stringify(value ?? null);
        if (text !== null) texts.push(text.slice(0, 512 * 1024));
        return;
      }
      case "snapshot": {
        const mode = typeof action.mode === "string" && action.mode ? action.mode.slice(0, 16) : "auto";
        if (!SNAPSHOT_MODES.has(mode)) throw new Error("invalid_action: mode must be auto, diff or full");
        if (!opts.engine.evaluate) throw new Error("unsupported_action: snapshot is not supported by this engine");
        const raw = await withDeadline(opts.engine.evaluate(SNAPSHOT_JS), deadline, "snapshot", opts.signal);
        const text = snapshotProvider.render(raw as any, mode);
        texts.push(text.slice(0, 512 * 1024));
        return;
      }
      case "dialog": {
        const dialogAction = typeof action.action === "string" ? action.action : "";
        const promptText = typeof action.promptText === "string" ? action.promptText : null;
        const result = snapshotProvider.answerDialog(dialogAction, promptText);
        if (result.ok && opts.engine.answerDialog && opts.engine.pendingDialog?.()) {
          await withDeadline(
            Promise.resolve(opts.engine.answerDialog(dialogAction, promptText)),
            deadline,
            "dialog",
            opts.signal,
          );
        }
        texts.push(JSON.stringify(result));
        return;
      }
      case "steps": {
        if (!Array.isArray(action.steps)) throw new Error("invalid_action: steps must be an array");
        for (const step of action.steps) await runOne(step, depth + 1);
        return;
      }
      default:
        throw new Error(`invalid_action: unsupported action type ${String((action as any).type).slice(0, 32)}`);
    }
  };

  try {
    for (const action of opts.actions) await runOne(action, 0);
    if (opts.captureNativeUrl && opts.engine.evaluate) {
      try {
        const value = await withDeadline(opts.engine.evaluate("location.href"), deadline, "nativeUrl", opts.signal);
        if (typeof value === "string" && value.trim()) nativeUrl = value.trim().slice(0, 4_000);
      } catch {
        // provenance URL is optional when the engine does not expose it
      }
    }
  } finally {
    try {
      await opts.engine.close();
    } catch {
      // closing context is best effort
    }
  }
  const lastText = texts.length > 0 ? texts[texts.length - 1] : null;
  return { texts, lastText, screenshots, steps, ...(nativeUrl ? { nativeUrl } : {}) };
}

export interface BrowserWorkerContext {
  jobId: string;
  payload: { actions?: unknown; steps?: unknown; timeoutMs?: number; captureNativeUrl?: boolean };
  workspace: string;
  limits: JobLimits;
  timeoutMs: number;
  signal?: AbortSignal;
  nowMs: () => number;
  lookup?: SsrfOptions["lookup"];
  allowLoopback?: boolean;
  engineFactory?: BrowserEngineFactory;
}

export async function runBrowserWorker(ctx: BrowserWorkerContext): Promise<WorkerResult> {
  const rawActions = ctx.payload?.actions ?? ctx.payload?.steps;
  if (!Array.isArray(rawActions)) {
    return { state: "failed", error: "invalid_action: payload.actions must be an array" };
  }
  const outputDir = join(ctx.workspace, "output");
  mkdirSync(outputDir, { recursive: true });
  const timeoutMs = Math.max(1, ctx.timeoutMs);
  const started = ctx.nowMs();
  let engine: BrowserEngine | null = null;
  let closedOnce = false;
  const closeEngine = async (): Promise<void> => {
    if (closedOnce || !engine) return;
    closedOnce = true;
    try {
      await engine.close();
    } catch {
      // closing context is best effort
    }
  };
  try {
    const factory: BrowserEngineFactory =
      ctx.engineFactory ??
      (async (engineCtx) =>
        createChromiumEngine({
          workspace: engineCtx.workspace,
          timeoutMs: engineCtx.timeoutMs,
          memoryMb: engineCtx.limits.memoryMb,
          lookup: ctx.lookup,
          allowLoopback: ctx.allowLoopback,
        }));
    const rawEngine = await factory({ workspace: ctx.workspace, outputDir, limits: ctx.limits, timeoutMs });
    engine = rawEngine;
    const actionEngine: BrowserEngine = {
      goto: (url) => rawEngine.goto(url),
      click: (selector) => rawEngine.click(selector),
      type: (selector, text) => rawEngine.type(selector, text),
      waitFor: (opts) => rawEngine.waitFor(opts),
      text: (selector) => rawEngine.text(selector),
      screenshot: (name) => rawEngine.screenshot(name),
      evaluate: rawEngine.evaluate ? (script) => rawEngine.evaluate!(script) : undefined,
      applyProfile: rawEngine.applyProfile ? (profile) => rawEngine.applyProfile!(profile) : undefined,
      exportProfile: rawEngine.exportProfile ? () => rawEngine.exportProfile!() : undefined,
      close: closeEngine,
    };
    if (ctx.signal?.aborted) {
      await closeEngine();
      return { state: "cancelled", error: "cancelled" };
    }
    const onAbort = () => {
      void closeEngine();
    };
    ctx.signal?.addEventListener("abort", onAbort, { once: true });
    let outputs: BrowserRunOutputs;
    try {
      outputs = await runBrowserActions({
        actions: rawActions as BrowserAction[],
        engine: actionEngine,
        workspace: ctx.workspace,
        outputDir,
        timeoutMs,
        lookup: ctx.lookup,
        allowLoopback: ctx.allowLoopback,
        nowMs: ctx.nowMs,
        signal: ctx.signal,
        captureNativeUrl: ctx.payload.captureNativeUrl === true,
      });
    } finally {
      ctx.signal?.removeEventListener("abort", onAbort);
    }
    const durationMs = ctx.nowMs() - started;
    return {
      state: "done",
      result: {
        texts: outputs.texts,
        lastText: outputs.lastText,
        screenshots: outputs.screenshots,
        steps: outputs.steps,
        durationMs,
        contextClosed: true,
        ...(outputs.nativeUrl
          ? { nativeUrl: outputs.nativeUrl, nativeCapturedAt: new Date(ctx.nowMs()).toISOString() }
          : {}),
      },
    };
  } catch (err) {
    await closeEngine();
    const durationMs = ctx.nowMs() - started;
    if (ctx.signal?.aborted) return { state: "cancelled", error: "cancelled", result: { durationMs } };
    if (err instanceof BrowserTimeoutError || (err as any)?.message === "timeout") {
      return { state: "failed", error: "timeout", result: { durationMs, timedOut: true } };
    }
    if (err instanceof SsrfError) {
      return { state: "failed", error: `${err.code}: ${err.message}`, result: { durationMs } };
    }
    return {
      state: "failed",
      error: err instanceof Error ? err.message : String(err),
      result: { durationMs },
    };
  }
}

// ---------------------------------------------------------------------------
// Native CDP engine: spawns system Chromium (CHROMIUM_BIN) and drives it over
// Bun WebSocket/HTTP JSON. No Playwright or npm dependency is used.
// ---------------------------------------------------------------------------

class CdpConnection {
  private ws: WebSocket;
  private nextId = 1;
  private pending = new Map<number, { resolve: (v: any) => void; reject: (e: Error) => void }>();
  private listeners = new Map<string, ((params: any) => void)[]>();
  private closed = false;

  constructor(ws: WebSocket) {
    this.ws = ws;
    ws.addEventListener("message", (event: any) => {
      let msg: any;
      try {
        msg = JSON.parse(String(event.data));
      } catch {
        return;
      }
      if (msg.id !== undefined) {
        const entry = this.pending.get(msg.id);
        if (entry) {
          this.pending.delete(msg.id);
          if (msg.error) entry.reject(new Error(`cdp_error: ${msg.error.message ?? JSON.stringify(msg.error)}`));
          else entry.resolve(msg.result ?? {});
        }
        return;
      }
      if (typeof msg.method === "string") {
        for (const listener of this.listeners.get(msg.method) ?? []) listener(msg.params ?? {});
      }
    });
    ws.addEventListener("close", () => {
      this.closed = true;
      for (const [, entry] of this.pending) entry.reject(new Error("cdp_closed"));
      this.pending.clear();
    });
    ws.addEventListener("error", () => {
      if (!this.closed) {
        for (const [, entry] of this.pending) entry.reject(new Error("cdp_error"));
        this.pending.clear();
      }
    });
  }

  on(method: string, listener: (params: any) => void): void {
    const list = this.listeners.get(method) ?? [];
    list.push(listener);
    this.listeners.set(method, list);
  }

  send(method: string, params: Record<string, unknown> = {}): Promise<any> {
    if (this.closed) return Promise.reject(new Error("cdp_closed"));
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      try {
        this.ws.send(JSON.stringify({ id, method, params }));
      } catch (err) {
        this.pending.delete(id);
        reject(err instanceof Error ? err : new Error(String(err)));
      }
    });
  }

  close(): void {
    this.closed = true;
    try {
      this.ws.close();
    } catch {
      // ignore
    }
  }
}

async function openWebSocket(url: string, timeoutMs: number): Promise<WebSocket> {
  const ws = new WebSocket(url);
  await new Promise<void>((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error("timeout: CDP websocket connect")), Math.max(1, timeoutMs));
    ws.addEventListener("open", () => {
      clearTimeout(timer);
      resolve();
    });
    ws.addEventListener("error", () => {
      clearTimeout(timer);
      reject(new Error("cdp_connect_failed"));
    });
  });
  return ws;
}

async function waitForDevToolsUrl(
  stderr: ReadableStream<Uint8Array> | undefined,
  child: { exited: Promise<number> },
  timeoutMs: number,
): Promise<string> {
  if (!stderr) throw new Error("chromium_no_stderr");
  const reader = stderr.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  const deadline = Date.now() + timeoutMs;
  try {
    while (true) {
      const remaining = deadline - Date.now();
      if (remaining <= 0) throw new Error("timeout: chromium devtools startup");
      const read = reader.read();
      const chunk = await Promise.race([
        read,
        new Promise<{ done: true; value?: undefined }>((resolve) =>
          setTimeout(() => resolve({ done: true, value: undefined }), remaining),
        ),
      ]);
      if (chunk.done) {
        // Stream might not end while process runs; if timeout triggered, try parsing current buffer.
        const match = /DevTools listening on (ws:\/\/[^\s]+)/.exec(buffer);
        if (match) return match[1];
        break;
      }
      if (chunk.value) buffer += decoder.decode(chunk.value, { stream: true });
      const match = /DevTools listening on (ws:\/\/[^\s]+)/.exec(buffer);
      if (match) return match[1];
      if (buffer.length > 256 * 1024) buffer = buffer.slice(-64 * 1024);
    }
  } finally {
    try {
      reader.releaseLock();
    } catch {
      // ignore
    }
  }
  throw new Error("chromium_no_devtools_endpoint");
}

export interface ChromiumEngineOptions {
  workspace: string;
  timeoutMs: number;
  chromiumBin?: string;
  memoryMb?: number;
  incognito?: boolean;
  lookup?: SsrfOptions["lookup"];
  allowLoopback?: boolean;
  allowPorts?: number[];
  proxyUrl?: string;
  onDialog?: (dialog: { kind: string; message: string; defaultValue: string }) => void;
}

/**
 * Spawns system Chromium headless with a loopback-only DevTools endpoint (no public
 * port) and drives one page context via CDP. Memory/timeout limits derive from JOB_LIMITS.
 */
export async function createChromiumEngine(opts: ChromiumEngineOptions): Promise<BrowserEngine> {
  const profileDir = join(opts.workspace, ".chromium-profile");
  mkdirSync(profileDir, { recursive: true });
  const bin = opts.chromiumBin ?? process.env.CHROMIUM_BIN?.trim() ?? "chromium";
  const oldSpaceMb = Math.max(32, Math.trunc(opts.memoryMb ?? 1024) - 64);
  const proxyUrl = opts.proxyUrl ?? (sandboxProxyMode() ? await ensureSandboxProxyBridge() : undefined);
  const args = [
    "--headless=new",
    "--no-sandbox",
    "--disable-gpu",
    "--disable-dev-shm-usage",
    "--disable-extensions",
    "--disable-background-networking",
    "--disable-sync",
    "--disable-default-apps",
    "--disable-component-update",
    "--remote-debugging-address=127.0.0.1",
    "--remote-debugging-port=0",
    `--user-data-dir=${profileDir}`,
    "--window-size=1280,800",
    `--js-flags=--max-old-space-size=${oldSpaceMb}`,
    ...(proxyUrl ? [`--proxy-server=${proxyUrl}`, "--proxy-bypass-list=127.0.0.1;localhost"] : []),
    ...(opts.incognito ? ["--incognito"] : []),
    "about:blank",
  ];
  const spawnOpts: any = {
    cwd: opts.workspace,
    env: {
      PATH: process.env.PATH ?? "",
      HOME: profileDir,
      TMPDIR: opts.workspace,
      LANG: "C.UTF-8",
    },
    stdin: "ignore",
    stdout: "ignore",
    stderr: "pipe",
  };
  if (process.platform !== "win32") spawnOpts.detached = true;
  let child: any;
  try {
    child = Bun.spawn([bin, ...args], spawnOpts);
  } catch (err) {
    throw new Error(
      `chromium_unavailable: could not start Chromium binary ${bin} (${err instanceof Error ? err.message : String(err)}); set CHROMIUM_BIN`,
    );
  }
  const killChild = () => {
    try {
      if (process.platform === "win32") {
        Bun.spawnSync(["taskkill", "/PID", String(child.pid), "/T", "/F"], { stdout: "ignore", stderr: "ignore", stdin: "ignore" });
      } else {
        try {
          process.kill(-child.pid, "SIGKILL");
        } catch {
          // ignore
        }
      }
      child.kill("SIGKILL");
    } catch {
      // ignore
    }
  };
  try {
    const browserWs = await waitForDevToolsUrl(child.stderr as ReadableStream<Uint8Array>, child, Math.min(15_000, opts.timeoutMs));
    const port = new URL(browserWs).port;
    const httpBase = `http://127.0.0.1:${port}`;
    let pageWsUrl: string | null = null;
    const deadline = Date.now() + 5000;
    while (Date.now() < deadline) {
      try {
        const res = await pinnedFetch(`${httpBase}/json/list`, {}, {
          allowLoopback: true,
          allowPorts: [Number(port)],
          timeoutMs: 2000,
          maxBytes: 1024 * 1024,
        });
        if (res.ok) {
          const targets = (await res.json()) as any[];
          const page = targets.find((t) => t.type === "page" && typeof t.webSocketDebuggerUrl === "string");
          if (page) {
            pageWsUrl = page.webSocketDebuggerUrl;
            break;
          }
        }
      } catch {
        // retry until deadline
      }
      await Bun.sleep(50);
    }
    if (!pageWsUrl) throw new Error("chromium_no_page_target");
    const ws = await openWebSocket(pageWsUrl, 5000);
    const cdp = new CdpConnection(ws);
    await cdp.send("Page.enable");
    await cdp.send("Runtime.enable");
    try {
      await cdp.send("Network.enable");
    } catch {
      // Network domain is optional for older targets
    }
    // Block downloads; browser jobs may only read/screenshot pages (vault-only downloads).
    try {
      await cdp.send("Page.setDownloadBehavior", { behavior: "deny" });
    } catch {
      // older/newer CDP targets may expose Browser.setDownloadBehavior instead
    }
    // Request-level SSRF guard: every navigation/subresource/redirect goes through
    // assertBrowserRequestAllowed (blocks file:/data:/private/metadata/rebinding).
    await cdp.send("Fetch.enable", { patterns: [{ urlPattern: "*", requestStage: "Request" }] });
    let pendingDialog: { kind: string; message: string; defaultValue: string } | null = null;
    cdp.on("Page.javascriptDialogOpening", (params: any) => {
      const kind = ["alert", "confirm", "prompt"].includes(String(params?.type)) ? String(params.type) : "alert";
      pendingDialog = {
        kind,
        message: String(params?.message ?? "").slice(0, 2000),
        defaultValue: typeof params?.defaultPrompt === "string" ? params.defaultPrompt.slice(0, 1000) : "",
      };
      if (pendingDialog) opts.onDialog?.({ ...pendingDialog });
    });
    cdp.on("Page.javascriptDialogClosed", () => {
      pendingDialog = null;
    });
    cdp.on("Fetch.requestPaused", (params: any) => {
      void (async () => {
        const requestId = params?.requestId;
        const requestUrl = typeof params?.request?.url === "string" ? params.request.url : "";
        try {
          if (!requestId) return;
          await assertBrowserRequestAllowed(requestUrl, {
            lookup: opts.lookup,
            allowLoopback: opts.allowLoopback,
            allowPorts: opts.allowPorts,
          });
          // Host proxy re-validates DNS and pins the connection when sandboxed.
          await cdp.send("Fetch.continueRequest", { requestId });
        } catch {
          try {
            if (requestId) await cdp.send("Fetch.failRequest", { requestId, errorReason: "BlockedByClient" });
          } catch {
            // request may have been closed already
          }
        }
      })();
    });
    let closed = false;

    const evaluate = async (expression: string): Promise<any> => {
      const res = await cdp.send("Runtime.evaluate", { expression, returnByValue: true, awaitPromise: true });
      if (res.exceptionDetails) {
        throw new Error(`page_script_error: ${res.exceptionDetails.text ?? "evaluation failed"}`);
      }
      return res.result?.value;
    };

    const engine: BrowserEngine = {
      async goto(url: string) {
        await cdp.send("Page.navigate", { url });
        const end = Date.now() + Math.max(1000, opts.timeoutMs);
        while (Date.now() < end) {
          try {
            const state = await evaluate("document.readyState");
            if (state === "complete" || state === "interactive") return;
          } catch {
            // navigation in progress
          }
          await Bun.sleep(50);
        }
        throw new Error("timeout: page navigation");
      },
      async click(selector: string) {
        const ok = await evaluate(
          `(() => { const el = document.querySelector(${JSON.stringify(selector)}); if (!el) return false; el.click(); return true; })()`,
        );
        if (!ok) throw new Error(`element_not_found: ${selector}`);
      },
      async type(selector: string, text: string) {
        const focused = await evaluate(
          `(() => { const el = document.querySelector(${JSON.stringify(selector)}); if (!el) return false; el.focus(); if ('value' in el) { el.value = ''; } return true; })()`,
        );
        if (!focused) throw new Error(`element_not_found: ${selector}`);
        await cdp.send("Input.insertText", { text });
      },
      async waitFor(waitOpts: { selector?: string; text?: string; timeoutMs: number }) {
        const end = Date.now() + Math.max(1, waitOpts.timeoutMs);
        while (Date.now() < end) {
          const found = await evaluate(
            `(() => {
              const selector = ${JSON.stringify(waitOpts.selector ?? null)};
              const text = ${JSON.stringify(waitOpts.text ?? null)};
              if (selector && !document.querySelector(selector)) return false;
              if (text && !(document.body?.innerText ?? "").includes(text)) return false;
              return true;
            })()`,
          );
          if (found) return;
          await Bun.sleep(100);
        }
        throw new Error("timeout: waitFor condition not met");
      },
      async text(selector?: string) {
        const expression = selector
          ? `(document.querySelector(${JSON.stringify(selector)})?.innerText ?? document.querySelector(${JSON.stringify(selector)})?.textContent ?? "")`
          : `(document.body?.innerText ?? "")`;
        return String((await evaluate(expression)) ?? "");
      },
      async screenshot() {
        const res = await cdp.send("Page.captureScreenshot", { format: "png" });
        return String(res.data ?? "");
      },
      evaluate: async (script: string) => evaluate(script),
      pendingDialog: () => (pendingDialog ? { ...pendingDialog } : null),
      async answerDialog(action: string, promptText: string | null) {
        const current = pendingDialog;
        if (!current) throw new Error("no_dialog");
        const accept = action === "accept";
        await cdp.send("Page.handleJavaScriptDialog", {
          accept,
          ...(accept && current.kind === "prompt" && typeof promptText === "string"
            ? { promptText: promptText.slice(0, 1000) }
            : {}),
        });
        pendingDialog = null;
      },
      async applyProfile(profile: any) {
        if (!profile || typeof profile !== "object") return;
        const cookies = Array.isArray(profile.cookies) ? profile.cookies.slice(0, 500) : [];
        for (const c of cookies) {
          if (!c || typeof c !== "object" || typeof c.name !== "string" || typeof c.value !== "string") continue;
          try {
            await cdp.send("Network.setCookie", {
              name: c.name,
              value: c.value,
              domain: typeof c.domain === "string" ? c.domain : undefined,
              url: typeof c.url === "string" ? c.url : undefined,
              path: typeof c.path === "string" ? c.path : "/",
              secure: Boolean(c.secure),
              httpOnly: Boolean(c.httpOnly),
              sameSite: typeof c.sameSite === "string" ? c.sameSite : undefined,
            });
          } catch {
            // skip invalid cookie
          }
        }
        if (profile.storage && typeof profile.storage === "object") {
          const entries = Object.entries(profile.storage).slice(0, 200);
          if (entries.length > 0) {
            try {
              const json = JSON.stringify(Object.fromEntries(entries));
              const script = `(() => { const data = ${json}; for (const [k, v] of Object.entries(data)) { try { localStorage.setItem(k, typeof v === "string" ? v : JSON.stringify(v)); } catch {} } })()`;
              try {
                await cdp.send("Page.addScriptToEvaluateOnNewDocument", { source: script });
              } catch {
                // fall back to best-effort evaluate on the current document
              }
              await evaluate(script);
            } catch {
              // storage application is best effort
            }
          }
        }
      },
      async exportProfile() {
        let cookies: any[] = [];
        try {
          const res = await cdp.send("Network.getAllCookies");
          cookies = Array.isArray(res.cookies) ? res.cookies.slice(0, 500) : [];
        } catch {
          cookies = [];
        }
        let storage: Record<string, unknown> = {};
        try {
          const raw = await evaluate("JSON.stringify(Object.fromEntries(Object.entries(localStorage)))");
          if (typeof raw === "string" && raw) {
            const parsed = JSON.parse(raw);
            if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) storage = parsed;
          }
        } catch {
          storage = {};
        }
        return { cookies, storage };
      },
      async captureJpeg() {
        let metrics: any = null;
        try {
          metrics = await cdp.send("Page.getLayoutMetrics");
        } catch {
          metrics = null;
        }
        const viewport = metrics?.cssVisualViewport ?? metrics?.visualViewport ?? null;
        const width = Math.max(1, Math.round(Number(viewport?.clientWidth ?? 1280)));
        const height = Math.max(1, Math.round(Number(viewport?.clientHeight ?? 800)));
        for (const quality of [80, 60, 45, 35]) {
          const res = await cdp.send("Page.captureScreenshot", { format: "jpeg", quality, fromSurface: true });
          const data = String(res?.data ?? "");
          if (!data) continue;
          const bytes = Buffer.from(data, "base64").byteLength;
          if (bytes <= 256 * 1024) return { data, width, height };
        }
        throw new Error("frame_too_large");
      },
      async streamInput(action: StreamInputAction) {
        const selector = typeof action.selector === "string" && action.selector.length > 0 ? action.selector : null;
        const focus = async (sel: string) => {
          const ok = await evaluate(
            `(() => { const el = document.querySelector(${JSON.stringify(sel)}); if (!el) return false; try { el.scrollIntoView({block:'center',inline:'center'}); } catch {} if (typeof el.focus === 'function') el.focus(); return true; })()`,
          );
          if (!ok) throw new Error("element_not_found");
        };
        const pointFor = async (): Promise<{ x: number; y: number }> => {
          if (typeof action.x === "number" && typeof action.y === "number") {
            return { x: action.x, y: action.y };
          }
          if (!selector) throw new Error("invalid_input");
          const point = await evaluate(
            `(() => { const el = document.querySelector(${JSON.stringify(selector)}); if (!el) return null; try { el.scrollIntoView({block:'center',inline:'center'}); } catch {} const r = el.getBoundingClientRect(); return { x: r.left + r.width / 2, y: r.top + r.height / 2 }; })()`,
          );
          if (!point || typeof point.x !== "number" || typeof point.y !== "number") throw new Error("element_not_found");
          return { x: point.x, y: point.y };
        };
        const clickAt = async (x: number, y: number) => {
          await cdp.send("Input.dispatchMouseEvent", { type: "mousePressed", x, y, button: "left", buttons: 1, clickCount: 1 });
          await cdp.send("Input.dispatchMouseEvent", { type: "mouseReleased", x, y, button: "left", buttons: 0, clickCount: 1 });
        };
        const keyMap: Record<string, { code: string; keyCode: number; text?: string }> = {
          Enter: { code: "Enter", keyCode: 13, text: "\r" },
          Tab: { code: "Tab", keyCode: 9 },
          Escape: { code: "Escape", keyCode: 27 },
          Backspace: { code: "Backspace", keyCode: 8 },
          Delete: { code: "Delete", keyCode: 46 },
          ArrowUp: { code: "ArrowUp", keyCode: 38 },
          ArrowDown: { code: "ArrowDown", keyCode: 40 },
          ArrowLeft: { code: "ArrowLeft", keyCode: 37 },
          ArrowRight: { code: "ArrowRight", keyCode: 39 },
          Home: { code: "Home", keyCode: 36 },
          End: { code: "End", keyCode: 35 },
          PageUp: { code: "PageUp", keyCode: 33 },
          PageDown: { code: "PageDown", keyCode: 34 },
        };
        switch (action.type) {
          case "click": {
            const p = await pointFor();
            await clickAt(p.x, p.y);
            return;
          }
          case "pointer": {
            let p: { x: number; y: number };
            if (typeof action.x === "number" && typeof action.y === "number") {
              p = { x: action.x, y: action.y };
            } else if (selector) {
              p = await pointFor();
            } else {
              throw new Error("invalid_input");
            }
            const buttonMap: Record<string, { button: "left" | "right" | "middle"; buttons: number }> = {
              left: { button: "left", buttons: 1 },
              right: { button: "right", buttons: 2 },
              middle: { button: "middle", buttons: 4 },
            };
            const chosen = buttonMap[String(action.button ?? "left")] ?? buttonMap.left;
            if (action.click !== false) {
              await cdp.send("Input.dispatchMouseEvent", { type: "mousePressed", x: p.x, y: p.y, button: chosen.button, buttons: chosen.buttons, clickCount: 1 });
              await cdp.send("Input.dispatchMouseEvent", { type: "mouseReleased", x: p.x, y: p.y, button: chosen.button, buttons: 0, clickCount: 1 });
            } else {
              await cdp.send("Input.dispatchMouseEvent", { type: "mousePressed", x: p.x, y: p.y, button: chosen.button, buttons: chosen.buttons, clickCount: 1 });
            }
            return;
          }
          case "mouseMove": {
            const p = await pointFor();
            await cdp.send("Input.dispatchMouseEvent", { type: "mouseMoved", x: p.x, y: p.y, button: "none", buttons: 0 });
            return;
          }
          case "mouseDown": {
            const p = await pointFor();
            await cdp.send("Input.dispatchMouseEvent", { type: "mousePressed", x: p.x, y: p.y, button: "left", buttons: 1, clickCount: 1 });
            return;
          }
          case "mouseUp": {
            const p = await pointFor();
            await cdp.send("Input.dispatchMouseEvent", { type: "mouseReleased", x: p.x, y: p.y, button: "left", buttons: 0, clickCount: 1 });
            return;
          }
          case "type": {
            if (selector) await focus(selector);
            if (typeof action.text !== "string") throw new Error("invalid_input");
            await cdp.send("Input.insertText", { text: action.text });
            return;
          }
          case "key": {
            if (typeof action.key !== "string" || action.key.length === 0) throw new Error("invalid_input");
            const key = action.key;
            const mapped = keyMap[key] ?? { code: key.length === 1 && /[a-zA-Z]/.test(key) ? `Key${key.toUpperCase()}` : key, keyCode: key.length === 1 ? key.toUpperCase().charCodeAt(0) : 0, text: key.length === 1 ? key : undefined };
            await cdp.send("Input.dispatchKeyEvent", { type: "keyDown", key, code: mapped.code, windowsVirtualKeyCode: mapped.keyCode, nativeVirtualKeyCode: mapped.keyCode, text: mapped.text });
            await cdp.send("Input.dispatchKeyEvent", { type: "keyUp", key, code: mapped.code, windowsVirtualKeyCode: mapped.keyCode, nativeVirtualKeyCode: mapped.keyCode });
            return;
          }
          case "scroll": {
            const p = await pointFor().catch(() => ({ x: 0, y: 0 }));
            await cdp.send("Input.dispatchMouseEvent", {
              type: "mouseWheel",
              x: p.x,
              y: p.y,
              deltaX: typeof action.deltaX === "number" ? action.deltaX : 0,
              deltaY: typeof action.deltaY === "number" ? action.deltaY : 0,
            });
            return;
          }
          case "focus":
          case "focusSelector": {
            if (!selector) throw new Error("invalid_input");
            await focus(selector);
            return;
          }
          default:
            throw new Error("input_action_forbidden");
        }
      },
      async close() {
        if (closed) return;
        closed = true;
        try {
          await Promise.race([cdp.send("Browser.close"), Bun.sleep(250)]);
        } catch {
          // ignore
        }
        cdp.close();
        killChild();
      },
    };
    return engine;
  } catch (err) {
    killChild();
    throw err;
  }
}
