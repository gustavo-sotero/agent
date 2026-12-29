import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { randomBytes } from "node:crypto";
import { assertSafeHttpUrl, SsrfError, type SsrfOptions } from "../security/ssrf";
import { validateStreamInputAction } from "../browser/stream";
import {
  createChromiumEngine,
  type BrowserEngine,
  type BrowserEngineFactory,
  type BrowserStreamFrame,
} from "./workers/browser";

export const MAX_HOST_STREAM_FRAME_BYTES = 256 * 1024;
export const MAX_HOST_STREAM_WIDTH = 1920;
export const MAX_HOST_STREAM_HEIGHT = 1080;
export const MAX_HOST_STREAM_COUNT = 8;
export const HOST_STREAM_IDLE_TIMEOUT_MS = 60_000;
export const HOST_STREAM_CAPTURE_INTERVAL_MS = 400;

export interface HostBrowserStreamManagerOptions {
  engineFactory?: BrowserEngineFactory;
  chromiumBin?: string;
  allowLoopback?: boolean;
  allowPorts?: number[];
  lookup?: SsrfOptions["lookup"];
  maxStreams?: number;
  idleTimeoutMs?: number;
  captureIntervalMs?: number;
  inputTimeoutMs?: number;
}

export interface HostStreamFrame extends BrowserStreamFrame {
  seq: number;
  capturedAt: number;
}

interface StreamEntry {
  streamId: string;
  sessionId: string | null;
  engine: BrowserEngine;
  workspace: string;
  closed: boolean;
  seq: number;
  latestFrame: HostStreamFrame | null;
  capturing: boolean;
  inputChain: Promise<void>;
  lastAccessAt: number;
  captureTimer: ReturnType<typeof setInterval> | null;
}

function errorCode(err: unknown, fallback: string): string {
  const message = err instanceof Error ? err.message : String(err ?? fallback);
  const prefix = message.split(":")[0]?.trim() ?? "";
  if (/^[a-z0-9_]{1,64}$/i.test(prefix)) return prefix;
  return fallback;
}

/**
 * Keeps one persistent headless browser per active remote-browser stream inside
 * agent-host, captures compressed frames (<=256 KiB, <=1920x1080) and applies
 * human-takeover input actions validated by the same allowlist as the server.
 */
export class HostBrowserStreamManager {
  private readonly streams = new Map<string, StreamEntry>();
  private readonly engineFactory: BrowserEngineFactory;
  private readonly allowLoopback?: boolean;
  private readonly allowPorts?: number[];
  private readonly lookup?: SsrfOptions["lookup"];
  private readonly maxStreams: number;
  private readonly idleTimeoutMs: number;
  private readonly captureIntervalMs: number;
  private readonly inputTimeoutMs: number;
  private readonly sweeper: ReturnType<typeof setInterval>;

  constructor(opts: HostBrowserStreamManagerOptions = {}) {
    this.allowLoopback = opts.allowLoopback;
    this.allowPorts = opts.allowPorts;
    this.lookup = opts.lookup;
    this.maxStreams = Math.max(1, Math.trunc(opts.maxStreams ?? MAX_HOST_STREAM_COUNT));
    this.idleTimeoutMs = Math.max(1000, Math.trunc(opts.idleTimeoutMs ?? HOST_STREAM_IDLE_TIMEOUT_MS));
    this.captureIntervalMs = Math.max(50, Math.trunc(opts.captureIntervalMs ?? HOST_STREAM_CAPTURE_INTERVAL_MS));
    this.inputTimeoutMs = Math.max(1000, Math.trunc(opts.inputTimeoutMs ?? 15_000));
    this.engineFactory =
      opts.engineFactory ??
      (async (ctx) =>
        createChromiumEngine({
          workspace: ctx.workspace,
          timeoutMs: ctx.timeoutMs,
          memoryMb: ctx.limits.memoryMb,
          chromiumBin: opts.chromiumBin,
          lookup: opts.lookup,
          allowLoopback: opts.allowLoopback,
          allowPorts: opts.allowPorts,
        }));
    this.sweeper = setInterval(() => {
      this.sweepIdle();
    }, Math.max(1000, Math.min(5000, this.idleTimeoutMs)));
    (this.sweeper as any).unref?.();
  }

  activeCount(): number {
    return this.streams.size;
  }

  private validFrame(frame: BrowserStreamFrame | null | undefined): frame is BrowserStreamFrame {
    if (!frame || typeof frame.data !== "string" || frame.data === "") return false;
    if (typeof frame.width !== "number" || typeof frame.height !== "number") return false;
    if (!Number.isFinite(frame.width) || !Number.isFinite(frame.height)) return false;
    if (frame.width <= 0 || frame.height <= 0) return false;
    if (Math.round(frame.width) > MAX_HOST_STREAM_WIDTH || Math.round(frame.height) > MAX_HOST_STREAM_HEIGHT) return false;
    if (frame.viewportWidth !== undefined && (!Number.isFinite(frame.viewportWidth) || frame.viewportWidth < 1 || frame.viewportWidth > 4096)) return false;
    if (frame.viewportHeight !== undefined && (!Number.isFinite(frame.viewportHeight) || frame.viewportHeight < 1 || frame.viewportHeight > 4096)) return false;
    return Buffer.byteLength(frame.data, "utf8") <= MAX_HOST_STREAM_FRAME_BYTES;
  }

  private async capture(entry: StreamEntry): Promise<void> {
    if (entry.closed || entry.capturing) return;
    entry.capturing = true;
    try {
      let frame: BrowserStreamFrame | null = null;
      if (entry.engine.screenshotFrame) {
        frame = await entry.engine.screenshotFrame({
          maxWidth: 1280,
          maxHeight: 720,
          maxBytes: MAX_HOST_STREAM_FRAME_BYTES,
        });
      } else {
        const raw = await entry.engine.screenshot();
        if (typeof raw === "string" && raw) {
          frame = {
            data: raw.startsWith("data:") ? raw : `data:image/png;base64,${raw}`,
            width: 1280,
            height: 800,
            compressed: false,
          };
        } else if (raw instanceof Uint8Array) {
          frame = {
            data: `data:image/png;base64,${Buffer.from(raw).toString("base64")}`,
            width: 1280,
            height: 800,
            compressed: false,
          };
        }
      }
      if (entry.closed || !this.validFrame(frame)) return;
      entry.seq += 1;
      entry.latestFrame = {
        data: frame.data,
        width: Math.round(frame.width),
        height: Math.round(frame.height),
        compressed: Boolean(frame.compressed),
        viewportWidth: frame.viewportWidth !== undefined ? Math.round(frame.viewportWidth) : undefined,
        viewportHeight: frame.viewportHeight !== undefined ? Math.round(frame.viewportHeight) : undefined,
        seq: entry.seq,
        capturedAt: Date.now(),
      };
    } catch {
      // Transient navigation/CDP errors are retried on the next capture tick.
    } finally {
      entry.capturing = false;
    }
  }

  async open(input: {
    sessionId?: string;
    userId?: string;
    origin?: string;
    profile?: { cookies?: unknown[]; storage?: Record<string, unknown> } | null;
  }): Promise<
    | { ok: true; streamId: string; frame: HostStreamFrame | null; seq: number }
    | { ok: false; error: string }
  > {
    if (this.streams.size >= this.maxStreams) return { ok: false, error: "too_many_streams" };
    const originRaw = typeof input?.origin === "string" ? input.origin.trim() : "";
    if (!originRaw) return { ok: false, error: "origin_required" };
    let originUrl: URL;
    try {
      originUrl = await assertSafeHttpUrl(originRaw, {
        lookup: this.lookup,
        allowLoopback: this.allowLoopback,
        allowPorts: this.allowPorts,
      });
    } catch (err) {
      if (err instanceof SsrfError) return { ok: false, error: `ssrf_blocked_${err.code}` };
      return { ok: false, error: "invalid_origin" };
    }
    const workspace = mkdtempSync(join(tmpdir(), "agent-browser-stream-"));
    let engine: BrowserEngine | null = null;
    try {
      engine = await this.engineFactory({
        workspace,
        outputDir: workspace,
        limits: { timeoutMs: 120_000, memoryMb: 1024, contexts: 1 },
        timeoutMs: 60_000,
      });
      await engine.goto(originUrl.toString());
      const profile = input?.profile;
      if (profile && engine.applyProfile) {
        const cookies = Array.isArray(profile.cookies) ? profile.cookies.slice(0, 500) : [];
        const storage =
          profile.storage && typeof profile.storage === "object" && !Array.isArray(profile.storage) ? profile.storage : {};
        await engine.applyProfile({ cookies, storage });
        // Storage (localStorage) can only be written after navigating to the session origin.
        await engine.goto(originUrl.toString());
      }
      const streamId = `bstream_${randomBytes(12).toString("hex")}`;
      const entry: StreamEntry = {
        streamId,
        sessionId: typeof input.sessionId === "string" ? input.sessionId : null,
        engine,
        workspace,
        closed: false,
        seq: 0,
        latestFrame: null,
        capturing: false,
        inputChain: Promise.resolve(),
        lastAccessAt: Date.now(),
        captureTimer: null,
      };
      this.streams.set(streamId, entry);
      await this.capture(entry);
      entry.captureTimer = setInterval(() => {
        void this.capture(entry);
      }, this.captureIntervalMs);
      (entry.captureTimer as any).unref?.();
      return { ok: true, streamId, frame: entry.latestFrame, seq: entry.seq };
    } catch (err) {
      if (engine) {
        try {
          await engine.close();
        } catch {
          // best effort
        }
      }
      try {
        rmSync(workspace, { recursive: true, force: true });
      } catch {
        // best effort
      }
      return { ok: false, error: errorCode(err, "stream_open_failed") };
    }
  }

  async poll(streamId: string, afterSeq = 0): Promise<
    | { ok: true; closed: false; seq: number; frame: HostStreamFrame | null }
    | { ok: false; closed: true; error: string }
  > {
    const entry = this.streams.get(streamId);
    if (!entry) return { ok: false, closed: true, error: "stream_not_found" };
    entry.lastAccessAt = Date.now();
    const frame = entry.latestFrame && entry.latestFrame.seq > afterSeq ? entry.latestFrame : null;
    return { ok: true, closed: false, seq: entry.seq, frame };
  }

  async input(streamId: string, action: unknown): Promise<{ ok: boolean; error?: string }> {
    const entry = this.streams.get(streamId);
    if (!entry) return { ok: false, error: "stream_not_found" };
    entry.lastAccessAt = Date.now();
    const checked = validateStreamInputAction(action);
    if (!checked.ok) return { ok: false, error: checked.code ?? "invalid_input" };
    const type = String(checked.action?.type ?? "");
    const run = async (): Promise<void> => {
      if (entry.closed || this.streams.get(streamId) !== entry) throw new Error("stream_not_found");
      if (entry.engine.input) {
        await entry.engine.input(checked.action);
        return;
      }
      if (type === "click" && typeof checked.action.selector === "string") {
        await entry.engine.click(checked.action.selector);
        return;
      }
      if ((type === "type" || type === "input") && typeof checked.action.selector === "string" && typeof checked.action.text === "string") {
        await entry.engine.type(checked.action.selector, checked.action.text);
        return;
      }
      throw new Error("input_unsupported");
    };
    const operation = entry.inputChain.then(run);
    entry.inputChain = operation.catch(() => undefined);
    let timer: ReturnType<typeof setTimeout> | null = null;
    try {
      await Promise.race([
        operation,
        new Promise<void>((_, reject) => {
          timer = setTimeout(() => reject(new Error("input_timeout")), this.inputTimeoutMs);
        }),
      ]);
      return { ok: true };
    } catch (err) {
      return { ok: false, error: errorCode(err, "input_failed") };
    } finally {
      if (timer) clearTimeout(timer);
    }
  }

  async close(streamId: string): Promise<boolean> {
    const entry = this.streams.get(streamId);
    if (!entry) return false;
    this.streams.delete(streamId);
    await this.dispose(entry);
    return true;
  }

  private async dispose(entry: StreamEntry): Promise<void> {
    if (entry.closed) return;
    entry.closed = true;
    if (entry.captureTimer) clearInterval(entry.captureTimer);
    entry.captureTimer = null;
    try {
      await entry.engine.close();
    } catch {
      // best effort
    }
    try {
      rmSync(entry.workspace, { recursive: true, force: true });
    } catch {
      // best effort
    }
  }

  private sweepIdle(): void {
    const now = Date.now();
    for (const [streamId, entry] of this.streams) {
      if (now - entry.lastAccessAt > this.idleTimeoutMs) {
        this.streams.delete(streamId);
        void this.dispose(entry);
      }
    }
  }

  async closeAll(): Promise<void> {
    clearInterval(this.sweeper);
    const entries = [...this.streams.values()];
    this.streams.clear();
    await Promise.all(entries.map((entry) => this.dispose(entry)));
  }
}
