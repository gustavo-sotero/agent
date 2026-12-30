import { createHash } from "node:crypto";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { validateStreamInputAction, MAX_STREAM_FRAME_BYTES, MAX_STREAM_WIDTH, MAX_STREAM_HEIGHT } from "../browser/stream";
import { JOB_LIMITS } from "./limits";
import { assertBrowserRequestAllowed } from "./workers/browser";
import type { BrowserEngine, BrowserEngineFactory } from "./workers/browser";
import type { SsrfOptions } from "../security/ssrf";
import { validateSafeId } from "../security/paths";
import { decryptString, encryptString } from "../security/crypto";

export const DEFAULT_STREAM_WIDTH = 1280;
export const DEFAULT_STREAM_HEIGHT = 800;
export const MAX_STREAM_FRAMES_STORED = 1;

export interface StreamAction {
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

export interface StreamFrame {
  seq: number;
  width: number;
  height: number;
  data: string;
  imageType: "jpeg";
  bytes: number;
}

export class StreamError extends Error {
  code: string;
  status: number;
  constructor(code: string, message?: string, status = 422) {
    super(message ?? code);
    this.name = "StreamError";
    this.code = code;
    this.status = status;
  }
}

export interface HostStreamOpenInput {
  streamId: string;
  userId: string;
  sessionId: string;
  site: string;
  storageState?: unknown;
}

export interface HostStreamCloseResult {
  ok: true;
  profile?: unknown;
}

interface StreamEntry {
  streamId: string;
  userId: string;
  sessionId: string;
  site: string;
  workspace: string;
  engine: BrowserEngine;
  seq: number;
  width: number;
  height: number;
  lastActivityAt: number;
  lastFrame: StreamFrame | null;
  lastCaptureAt: number;
  closed: boolean;
  idleTimer?: ReturnType<typeof setTimeout>;
  closePromise?: Promise<HostStreamCloseResult>;
}

export interface HostStreamManagerOptions {
  maxStreams?: number;
  idleTimeoutMs?: number;
  frameIntervalMs?: number;
  workspaceRoot?: string;
  browserEngineFactory?: BrowserEngineFactory;
  chromiumBin?: string;
  lookup?: SsrfOptions["lookup"];
  allowLoopback?: boolean;
  allowPorts?: number[];
  now?: () => number;
  engineFactory?: BrowserEngineFactory;
  /** Host-local profile spill so idle closes keep cookies/storage even without a server callback. */
  profileDir?: string;
  /** Dedicated profile-at-rest key; required whenever profileDir is configured. */
  profileKey?: string;
  sandboxEngineFactory?: (ctx: BrowserEngineFactoryContext & { streamId: string }) => Promise<BrowserEngine>;
}

export interface HostStreamCapture {
  data: string;
  width?: number;
  height?: number;
}

function isStreamCapable(engine: BrowserEngine): engine is BrowserEngine & {
  captureJpeg: () => Promise<HostStreamCapture>;
  streamInput: (action: StreamAction) => Promise<void>;
} {
  return typeof (engine as any).captureJpeg === "function" && typeof (engine as any).streamInput === "function";
}

/**
 * Owns ephemeral Chromium stream sessions inside agent-host. All network endpoints
 * are HMAC-guarded by host/main; frames are produced on demand and never persisted.
 */
export class HostStreamManager {
  private readonly sessions = new Map<string, StreamEntry>();
  private readonly openingIds = new Set<string>();
  private readonly opts: HostStreamManagerOptions;
  private readonly maxStreams: number;
  private readonly idleTimeoutMs: number;
  private readonly frameIntervalMs: number;
  private readonly now: () => number;

  constructor(opts: HostStreamManagerOptions = {}) {
    this.opts = opts;
    this.maxStreams = Math.max(1, Math.trunc(opts.maxStreams ?? 1));
    this.idleTimeoutMs = Math.max(1, Math.trunc(opts.idleTimeoutMs ?? 30_000));
    this.frameIntervalMs = Math.max(0, Math.trunc(opts.frameIntervalMs ?? 500));
    this.now = opts.now ?? (() => Date.now());
  }

  activeCount(): number {
    return this.sessions.size;
  }

  private profilePath(userId: string, sessionId: string): string | null {
    if (!this.opts.profileDir) return null;
    const key = createHash("sha256").update(`${userId}\n${sessionId}`).digest("hex");
    return join(this.opts.profileDir, `${key}.json`);
  }

  private requireProfileKey(): string {
    const key = this.opts.profileKey;
    if (!key || key.trim().length < 8) {
      throw new StreamError("profile_key_unavailable", "Browser profile encryption key is not configured", 503);
    }
    return key;
  }

  private readStoredProfile(userId: string, sessionId: string): unknown | undefined {
    const path = this.profilePath(userId, sessionId);
    if (!path || !existsSync(path)) return undefined;
    try {
      const key = this.opts.profileKey;
      if (!key || key.trim().length < 8) return undefined;
      return JSON.parse(decryptString(readFileSync(path, "utf8"), key, "browser-profile"));
    } catch {
      return undefined;
    }
  }

  private writeStoredProfile(userId: string, sessionId: string, profile: unknown): void {
    const path = this.profilePath(userId, sessionId);
    if (!path || !profile || typeof profile !== "object") return;
    const key = this.requireProfileKey();
    try {
      mkdirSync(this.opts.profileDir!, { recursive: true, mode: 0o700 });
      const temp = `${path}.tmp`;
      writeFileSync(temp, encryptString(JSON.stringify(profile), key, "browser-profile"), { mode: 0o600 });
      chmodSync(temp, 0o600);
      renameSync(temp, path);
    } catch (err) {
      if (err instanceof StreamError) throw err;
      // Profile spill is best effort; the server's explicit close path remains authoritative.
    }
  }

  private touch(entry: StreamEntry): void {
    entry.lastActivityAt = this.now();
    if (entry.idleTimer) clearTimeout(entry.idleTimer);
    entry.idleTimer = setTimeout(() => {
      void this.close(entry.streamId, { exportProfile: true }).catch(() => undefined);
    }, this.idleTimeoutMs);
    entry.idleTimer.unref?.();
  }

  private factory(): BrowserEngineFactory {
    const injected = this.opts.engineFactory ?? this.opts.browserEngineFactory;
    if (injected) return injected;
    return async (ctx) => {
      const { createChromiumEngine } = await import("./workers/browser");
      return createChromiumEngine({
        workspace: ctx.workspace,
        outputDir: ctx.outputDir,
        timeoutMs: ctx.timeoutMs,
        memoryMb: (ctx.limits as any)?.memoryMb as number | undefined,
        lookup: this.opts.lookup,
        allowLoopback: this.opts.allowLoopback,
        allowPorts: this.opts.allowPorts,
        chromiumBin: this.opts.chromiumBin,
      } as any);
    };
  }

  async open(input: HostStreamOpenInput): Promise<{ ok: true; width: number; height: number }> {
    try {
      validateSafeId(input.streamId, "streamId");
    } catch {
      throw new StreamError("invalid_stream_id", "streamId is invalid", 422);
    }
    if (typeof input.userId !== "string" || input.userId.length === 0 || input.userId.length > 256) {
      throw new StreamError("invalid_user_id", "userId is invalid", 422);
    }
    if (typeof input.sessionId !== "string" || input.sessionId.length === 0 || input.sessionId.length > 256) {
      throw new StreamError("invalid_session_id", "sessionId is invalid", 422);
    }
    if (typeof input.site !== "string" || input.site.length === 0 || input.site.length > 4096) {
      throw new StreamError("invalid_site", "site is invalid", 422);
    }
    let safeUrl: URL;
    try {
      safeUrl = await assertBrowserRequestAllowed(input.site, {
        lookup: this.opts.lookup,
        allowLoopback: this.opts.allowLoopback,
        allowPorts: this.opts.allowPorts,
      });
    } catch (err: any) {
      throw new StreamError(err?.code === "invalid_url" || err?.code === "invalid_scheme" ? "invalid_site" : "site_blocked", "site is not allowed", 422);
    }
    if (this.sessions.has(input.streamId) || this.openingIds.has(input.streamId)) {
      throw new StreamError("stream_exists", "Stream already exists", 409);
    }
    if (this.sessions.size + this.openingIds.size >= this.maxStreams) {
      throw new StreamError("stream_limit", "Maximum active streams reached", 409);
    }
    this.openingIds.add(input.streamId);
    try {
      const workspaceRoot = this.opts.workspaceRoot ?? tmpdir();
      const workspace = mkdtempSync(join(workspaceRoot, "agent-browser-stream-"));
      let engine: BrowserEngine | null = null;
      try {
        const injected = Boolean(this.opts.engineFactory ?? this.opts.browserEngineFactory);
        const engineCtx = {
          workspace,
          outputDir: workspace,
          limits: { ...JOB_LIMITS.browser },
          timeoutMs: 15_000,
        };
        engine = await (injected || !this.opts.sandboxEngineFactory
          ? this.factory()(engineCtx)
          : this.opts.sandboxEngineFactory({ ...engineCtx, streamId: input.streamId }));
        if (typeof input.storageState !== "undefined" && input.storageState !== null && engine.applyProfile) {
          await engine.applyProfile(input.storageState);
        }
        const storedProfile = this.readStoredProfile(input.userId, input.sessionId);
        if (storedProfile !== undefined && engine.applyProfile) await engine.applyProfile(storedProfile);
        await engine.goto(safeUrl.toString());
        const entry: StreamEntry = {
          streamId: input.streamId,
          userId: input.userId,
          sessionId: input.sessionId,
          site: safeUrl.toString(),
          workspace,
          engine,
          seq: 0,
          width: DEFAULT_STREAM_WIDTH,
          height: DEFAULT_STREAM_HEIGHT,
          lastActivityAt: this.now(),
          lastFrame: null,
          lastCaptureAt: 0,
          closed: false,
        };
        this.sessions.set(input.streamId, entry);
        this.touch(entry);
        return { ok: true, width: entry.width, height: entry.height };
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
        if (err instanceof StreamError) throw err;
        if ((err as any)?.code === "site_blocked" || (err as any)?.name === "SsrfError") {
          throw new StreamError("site_blocked", "site is not allowed", 422);
        }
        throw new StreamError("stream_open_failed", "Could not open browser stream", 502);
      }
    } finally {
      this.openingIds.delete(input.streamId);
    }
  }

  private async captureFrame(entry: StreamEntry, streamId: string): Promise<StreamFrame | null> {
    if (!isStreamCapable(entry.engine)) {
      // Engines without JPEG stream support cannot produce frames; report unavailable rather than fake frames.
      throw new StreamError("stream_unavailable", "Browser stream frame capture is unavailable", 503);
    }
    let captured: HostStreamCapture;
    try {
      captured = await entry.engine.captureJpeg();
    } catch {
      const current = this.sessions.get(streamId);
      if (!current || current.closed || entry.closed) throw new StreamError("stream_not_found", "Stream not found", 404);
      throw new StreamError("frame_capture_failed", "Could not capture browser frame", 502);
    }
    if (!captured || typeof captured.data !== "string" || captured.data.length === 0) {
      throw new StreamError("frame_capture_failed", "Empty browser frame", 502);
    }
    const bytes = Buffer.from(captured.data, "base64").byteLength;
    if (bytes > MAX_STREAM_FRAME_BYTES) throw new StreamError("frame_too_large", "Frame exceeds byte limit", 413);
    const width = Math.round(Number(captured.width ?? entry.width));
    const height = Math.round(Number(captured.height ?? entry.height));
    if (!Number.isFinite(width) || !Number.isFinite(height) || width <= 0 || height <= 0) {
      throw new StreamError("invalid_resolution", "Frame resolution is invalid", 422);
    }
    if (width > MAX_STREAM_WIDTH || height > MAX_STREAM_HEIGHT) {
      throw new StreamError("resolution_limit", "Frame resolution exceeds limits", 413);
    }
    const previous = entry.lastFrame;
    if (previous && previous.data === captured.data && previous.width === width && previous.height === height) {
      return null;
    }
    entry.width = width;
    entry.height = height;
    entry.seq += 1;
    const frame: StreamFrame = {
      seq: entry.seq,
      width,
      height,
      data: captured.data,
      imageType: "jpeg",
      bytes,
    };
    entry.lastFrame = frame;
    return frame;
  }

  async frame(streamId: string, waitMs = 250): Promise<StreamFrame | null> {
    const entry = this.sessions.get(streamId);
    if (!entry || entry.closed) throw new StreamError("stream_not_found", "Stream not found", 404);
    // The server pump only polls while a client stream is open (the app keeps it alive with pings), so an
    // accepted frame request is proof of an active viewer: refresh the host idle timer. When the client leaves
    // or the server crashes, polling stops and the timer closes the abandoned browser after idleTimeoutMs.
    this.touch(entry);
    const wait = Math.max(0, Math.min(5000, Math.trunc(Number.isFinite(waitMs) ? waitMs : 0)));
    const deadline = Date.now() + wait;
    for (;;) {
      // Host-side frame-rate cap (<= 2 fps by default); polls within the interval wait/return no new frame.
      if (entry.lastCaptureAt > 0 && this.now() - entry.lastCaptureAt < this.frameIntervalMs) {
        const remaining = deadline - Date.now();
        if (remaining <= 0) return null;
        await new Promise((resolve) => setTimeout(resolve, Math.min(50, remaining)));
        continue;
      }
      entry.lastCaptureAt = this.now();
      const frame = await this.captureFrame(entry, streamId);
      if (frame) return frame;
      const remaining = deadline - Date.now();
      if (remaining <= 0) return null;
      await new Promise((resolve) => setTimeout(resolve, Math.min(50, remaining)));
      const current = this.sessions.get(streamId);
      if (!current || current.closed || entry.closed) throw new StreamError("stream_not_found", "Stream not found", 404);
      this.touch(entry);
    }
  }

  async input(streamId: string, action: unknown): Promise<{ ok: true }> {
    const entry = this.sessions.get(streamId);
    if (!entry || entry.closed) throw new StreamError("stream_not_found", "Stream not found", 404);
    this.touch(entry);
    const checked = validateStreamInputAction(action);
    if (!checked.ok) throw new StreamError(checked.code ?? "invalid_input", "Input action rejected", 422);
    if (!isStreamCapable(entry.engine)) {
      throw new StreamError("input_stream_unavailable", "Browser stream input is unavailable", 503);
    }
    try {
      await entry.engine.streamInput(checked.action);
    } catch (err: any) {
      const code = typeof err?.code === "string" && /^[a-z0-9_]{1,64}$/.test(err.code) ? err.code : "input_rejected";
      throw new StreamError(code, "Input action failed", 422);
    }
    return { ok: true };
  }

  wipeStoredProfile(userId: string, sessionId: string): void {
    this.removeStoredProfile(userId, sessionId);
  }

  private removeStoredProfile(userId: string, sessionId: string): void {
    const path = this.profilePath(userId, sessionId);
    if (!path) return;
    try {
      rmSync(path, { force: true });
      rmSync(`${path}.tmp`, { force: true });
    } catch {
      // best effort; revoke/forget semantics are enforced server-side too
    }
  }

  async close(streamId: string, opts: { exportProfile?: boolean; wipeProfile?: boolean } = {}): Promise<HostStreamCloseResult> {
    const entry = this.sessions.get(streamId);
    if (!entry) return { ok: true };
    if (entry.closePromise) return entry.closePromise;
    entry.closed = true;
    this.sessions.delete(streamId);
    if (entry.idleTimer) clearTimeout(entry.idleTimer);
    entry.closePromise = (async () => {
      let profile: unknown;
      try {
        if (opts.exportProfile && !opts.wipeProfile && entry.engine.exportProfile) {
          profile = await entry.engine.exportProfile();
        }
      } catch {
        profile = undefined;
      }
      let profileError: unknown;
      try {
        if (opts.wipeProfile) {
          this.removeStoredProfile(entry.userId, entry.sessionId);
        } else if (opts.exportProfile && profile !== undefined) {
          try {
            this.writeStoredProfile(entry.userId, entry.sessionId, profile);
          } catch (err) {
            // Keep the fail-closed error, but never skip engine/workspace cleanup.
            profileError = err;
          }
        }
      } finally {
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
      if (profileError) throw profileError;
      return profile !== undefined ? { ok: true as const, profile } : { ok: true as const };
    })();
    try {
      return await entry.closePromise;
    } finally {
      entry.closePromise = undefined;
    }
  }

  async closeForSession(sessionId: string, opts: { exportProfile?: boolean } = {}): Promise<HostStreamCloseResult> {
    let last: HostStreamCloseResult = { ok: true };
    for (const entry of [...this.sessions.values()]) {
      if (entry.sessionId === sessionId) last = await this.close(entry.streamId, opts);
    }
    return last;
  }

  async closeAll(): Promise<void> {
    for (const streamId of [...this.sessions.keys()]) {
      // Export profile before discarding the ephemeral browser context (stop/shutdown path).
      await this.close(streamId, { exportProfile: true }).catch(() => undefined);
    }
  }
}
