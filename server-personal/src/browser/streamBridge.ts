import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { Logger } from "../shared/log";
import type { Metrics } from "../observability/metrics";
import { newId } from "../shared/ids";
import { getBrowserProfile, saveBrowserProfile, wipeBrowserProfile, type BrowserProfileData } from "./profiles";
import { getBrowserSession } from "./sessions";
import { MAX_STREAM_FRAME_BYTES, MAX_STREAM_HEIGHT, MAX_STREAM_WIDTH, type StreamHub } from "./stream";
import type { HostStreamFrame } from "../jobs/internalClient";
import { validateStreamInputAction } from "./stream";

export interface StreamHostClient {
  streamOpen(input: {
    streamId: string;
    userId: string;
    sessionId: string;
    site: string;
    storageState?: unknown;
  }): Promise<{ ok: true; width: number; height: number }>;
  streamFrame(streamId: string, waitMs?: number): Promise<{ frame: HostStreamFrame | null }>;
  streamInput(streamId: string, action: unknown): Promise<{ ok: true }>;
  streamClose(streamId: string, exportProfile?: boolean, wipeProfile?: boolean): Promise<{ ok: true; profile?: unknown }>;
  streamWipeProfile?(userId: string, sessionId: string): Promise<{ ok: true }>;
}

export interface HostStreamBridgeOptions {
  db: Database;
  config: Config;
  client: StreamHostClient;
  hub: StreamHub;
  logger?: Logger;
  metrics?: Metrics;
  now?: () => Date;
  pumpIntervalMs?: number;
}

interface BridgeEntry {
  sessionId: string;
  hostStreamId: string;
  userId: string;
  site: string;
  pumping: boolean;
  stopped: boolean;
  lastSeq: number;
  ready: boolean;
  profileLoaded: boolean;
  width?: number;
  height?: number;
  openPromise?: Promise<{ ok: true; width: number; height: number }>;
}

function errorCode(err: unknown, fallback: string): string {
  const rec = err as any;
  if (typeof rec?.code === "string" && /^[a-z0-9_]{1,64}$/.test(rec.code)) return rec.code;
  if (typeof rec?.name === "string" && /^[a-z0-9_]{1,64}$/.test(rec.name)) return rec.name;
  return fallback;
}

/**
 * Server-side bridge between the public WSS stream hub and the internal agent-host
 * persistent browser stream API. Profiles are decrypted only when opening a host
 * stream and saved encrypted on normal close; revoke/forget wipes them instead.
 */
export class HostStreamBridge {
  private readonly db: Database;
  private readonly config: Config;
  private readonly client: StreamHostClient;
  private readonly hub: StreamHub;
  private readonly logger?: Logger;
  private readonly metrics?: Metrics;
  private readonly now: () => Date;
  private readonly pumpIntervalMs: number;
  private readonly entries = new Map<string, BridgeEntry>();
  private readonly closing = new Map<string, Promise<{ ok: true }>>();

  constructor(opts: HostStreamBridgeOptions) {
    this.db = opts.db;
    this.config = opts.config;
    this.client = opts.client;
    this.hub = opts.hub;
    this.logger = opts.logger;
    this.metrics = opts.metrics;
    this.now = opts.now ?? (() => new Date());
    const rawFps = Number.isFinite(opts.config.browserStreamFps) && opts.config.browserStreamFps > 0 ? opts.config.browserStreamFps : 2;
    const fps = Math.max(1, Math.min(4, Math.trunc(rawFps)));
    this.pumpIntervalMs = opts.pumpIntervalMs ?? Math.max(50, Math.round(1000 / fps));
  }

  hasStream(sessionId: string): boolean {
    return this.entries.has(sessionId);
  }

  isReady(sessionId: string): boolean {
    const entry = this.entries.get(sessionId);
    return Boolean(entry && entry.ready && !entry.stopped);
  }

  async open(session: { id: string; userId: string; site: string }): Promise<{ ok: true; width: number; height: number }> {
    if (typeof session?.id !== "string" || !session.id) throw new Error("invalid_session");
    if (typeof session?.userId !== "string" || !session.userId) throw new Error("invalid_user");
    const existing = this.entries.get(session.id);
    if (existing && !existing.stopped) {
      if (existing.openPromise) return existing.openPromise;
      return { ok: true, width: existing.width ?? 1280, height: existing.height ?? 800 };
    }
    if (existing) this.entries.delete(session.id);
    const activeStreams = [...this.entries.values()].filter((e) => !e.stopped).length;
    const maxStreams = Math.max(1, Math.trunc(Number(this.config.browserMaxStreams) || 1));
    if (activeStreams >= maxStreams) {
      const err: any = new Error("Maximum active browser streams reached");
      err.code = "stream_limit";
      err.name = "StreamLimitError";
      throw err;
    }

    const profile = getBrowserProfile(this.db, this.config, session.userId, session.id);
    const hostStreamId = newId("stream");
    const entry: BridgeEntry = {
      sessionId: session.id,
      hostStreamId,
      userId: session.userId,
      site: session.site,
      pumping: false,
      stopped: false,
      lastSeq: 0,
      ready: false,
      profileLoaded: Boolean(profile),
    };
    this.entries.set(session.id, entry);
    const openPromise = (async () => {
      try {
        const res = await this.client.streamOpen({
          streamId: hostStreamId,
          userId: session.userId,
          sessionId: session.id,
          site: session.site,
          ...(profile ? { storageState: profile } : {}),
        });
        if (this.entries.get(session.id) !== entry || entry.stopped) {
          // Session closed while host was opening; release the host stream.
          await this.client.streamClose(hostStreamId, false).catch(() => undefined);
        } else {
          entry.width = res.width;
          entry.height = res.height;
          entry.ready = true;
        }
        return { ok: true as const, width: res.width, height: res.height };
      } catch (err) {
        if (this.entries.get(session.id) === entry) this.entries.delete(session.id);
        const code = errorCode(err, "stream_open_failed");
        this.logger?.warn("browser stream open failed", { code });
        this.metrics?.inc("browser_stream_open_failures_total", { reason: code });
        throw err;
      } finally {
        entry.openPromise = undefined;
      }
    })();
    entry.openPromise = openPromise;
    return openPromise;
  }

  async pump(sessionId: string): Promise<void> {
    const entry = this.entries.get(sessionId);
    if (!entry || entry.stopped || entry.pumping) return;
    entry.pumping = true;
    try {
      if (entry.openPromise) await entry.openPromise.catch(() => undefined);
      let consecutiveErrors = 0;
      let firstTick = true;
      while (!entry.stopped && this.entries.get(sessionId) === entry) {
        if (!firstTick) {
          const sessionView = getBrowserSession(this.db, this.config, entry.userId, sessionId, {
            now: this.now(),
            metrics: this.metrics,
          });
          if (!sessionView || sessionView.status !== "active") {
            entry.stopped = true;
            this.hub.closeSession(sessionId, 4401, "session_revoked");
            await this.close(sessionId, { exportProfile: false, wipeProfile: true }).catch(() => undefined);
            break;
          }
        }
        firstTick = false;
        let frame: HostStreamFrame | null = null;
        try {
          const res = await this.client.streamFrame(entry.hostStreamId, 250);
          frame = res && (res as any).frame && typeof (res as any).frame.seq === "number" ? (res as any).frame : res && typeof (res as any).seq === "number" ? (res as any) : null;
          consecutiveErrors = 0;
        } catch (err) {
          if (entry.stopped) break;
          const code = errorCode(err, "stream_frame_failed");
          const status = typeof (err as any)?.status === "number" ? (err as any).status : undefined;
          this.metrics?.inc("browser_stream_frame_failures_total", { reason: code });
          consecutiveErrors += 1;
          const fatal =
            ["stream_not_found", "stream_unavailable", "stream_forbidden", "stream_unauthorized", "stream_closed"].includes(code) ||
            status === 401 ||
            status === 403 ||
            status === 404 ||
            status === 410 ||
            consecutiveErrors >= 5;
          if (fatal) {
            const fatalCode = status === 404 || code === "stream_not_found" ? "stream_unavailable" : code;
            this.logger?.warn("browser stream host error", { code: fatalCode });
            this.metrics?.inc("browser_stream_host_errors_total", { code: fatalCode });
            entry.stopped = true;
            this.hub.closeSession(sessionId, 1011, fatalCode);
            await this.close(sessionId, { exportProfile: true }).catch(() => undefined);
            break;
          }
          this.logger?.warn("browser stream frame failed", { code });
          await this.sleep(this.pumpIntervalMs);
          continue;
        }
        if (entry.stopped) break;
        if (frame && typeof frame.seq === "number" && frame.seq !== entry.lastSeq) {
          if (this.validFrame(frame)) {
            entry.lastSeq = frame.seq;
            this.hub.broadcast(sessionId, {
              type: "frame",
              seq: frame.seq,
              width: Math.round(frame.width),
              height: Math.round(frame.height),
              data: frame.data,
              imageType: "jpeg",
            });
            this.metrics?.inc("browser_stream_frames_total");
          } else {
            this.metrics?.inc("browser_stream_frames_dropped_total", { reason: "invalid_frame" });
          }
        }
        await this.sleep(this.pumpIntervalMs);
      }
    } finally {
      entry.pumping = false;
    }
  }

  private validFrame(frame: HostStreamFrame): boolean {
    if (!frame || typeof frame !== "object") return false;
    if (typeof frame.seq !== "number" || !Number.isFinite(frame.seq) || frame.seq <= 0) return false;
    if (typeof frame.width !== "number" || !Number.isFinite(frame.width) || frame.width <= 0 || Math.round(frame.width) > MAX_STREAM_WIDTH) return false;
    if (typeof frame.height !== "number" || !Number.isFinite(frame.height) || frame.height <= 0 || Math.round(frame.height) > MAX_STREAM_HEIGHT) return false;
    if (typeof frame.data !== "string" || frame.data.length === 0) return false;
    if (frame.imageType !== "jpeg") return false;
    if (frame.data.length % 4 !== 0 || !/^[A-Za-z0-9+/]+={0,2}$/.test(frame.data)) return false;
    let bytes = 0;
    try {
      const decoded = Buffer.from(frame.data, "base64");
      if (decoded.toString("base64") !== frame.data) return false;
      bytes = decoded.byteLength;
    } catch {
      return false;
    }
    return bytes > 0 && bytes <= MAX_STREAM_FRAME_BYTES;
  }

  private sleep(ms: number): Promise<void> {
    return new Promise((resolve) => {
      const timer = setTimeout(resolve, Math.max(0, ms));
      timer.unref?.();
    });
  }

  async input(sessionId: string, action: any): Promise<{ ok: true } | { ok: false; code: string }> {
    const entry = this.entries.get(sessionId);
    if (!entry || entry.stopped || !entry.ready) return { ok: false, code: "input_stream_unavailable" };
    const checked = validateStreamInputAction(action);
    if (!checked.ok) return { ok: false, code: checked.code ?? "invalid_input" };
    try {
      const res = await this.client.streamInput(entry.hostStreamId, checked.action);
      if (!res || (res as any).ok === false) return { ok: false, code: (res as any)?.code ?? "input_rejected" };
      return { ok: true };
    } catch (err) {
      return { ok: false, code: errorCode(err, "input_rejected") };
    }
  }

  async close(
    sessionId: string,
    opts: { exportProfile?: boolean; wipeProfile?: boolean } = {},
  ): Promise<{ ok: true }> {
    const pendingClose = this.closing.get(sessionId);
    if (pendingClose) {
      await pendingClose.catch(() => undefined);
      if (opts.wipeProfile) this.wipeForSession(sessionId);
      return { ok: true };
    }
    const entry = this.entries.get(sessionId);
    if (!entry) {
      if (opts.wipeProfile) this.wipeForSession(sessionId);
      return { ok: true };
    }
    entry.stopped = true;
    const exportProfile = opts.exportProfile !== false;
    const promise = (async (): Promise<{ ok: true }> => {
      let profile: unknown;
      try {
        const res = await this.client.streamClose(entry.hostStreamId, exportProfile, opts.wipeProfile === true);
        profile = res?.profile;
      } catch (err) {
        const code = errorCode(err, "stream_close_failed");
        this.logger?.warn("browser stream close failed", { code });
        this.metrics?.inc("browser_stream_close_failures_total", { reason: code });
        if (exportProfile) this.metrics?.inc("browser_stream_profile_export_failures_total");
      }
      const sessionRow = this.db.query("SELECT status FROM browser_sessions WHERE id = ? AND user_id = ?").get(sessionId, entry.userId) as { status: string } | null;
      const stillActive = sessionRow?.status === "active";
      if (opts.wipeProfile) {
        this.wipeForSession(sessionId, entry.userId);
      } else if (exportProfile && stillActive && profile && typeof profile === "object") {
        try {
          const data = profile as BrowserProfileData;
          saveBrowserProfile(
            this.db,
            this.config,
            entry.userId,
            sessionId,
            {
              cookies: Array.isArray(data.cookies) ? data.cookies.slice(0, 500) : [],
              storage: data.storage && typeof data.storage === "object" && !Array.isArray(data.storage) ? data.storage : {},
            },
            this.now(),
          );
        } catch {
          this.metrics?.inc("browser_stream_profile_save_failures_total");
        }
      }
      return { ok: true as const };
    })().finally(() => {
      if (this.entries.get(sessionId) === entry) this.entries.delete(sessionId);
      this.closing.delete(sessionId);
    });
    this.closing.set(sessionId, promise);
    return promise;
  }

  private wipeForSession(sessionId: string, knownUserId?: string): void {
    let userId = knownUserId;
    if (!userId) {
      try {
        const row = this.db.query("SELECT user_id FROM browser_sessions WHERE id = ?").get(sessionId) as { user_id: string } | null;
        userId = row?.user_id;
      } catch {
        userId = undefined;
      }
    }
    if (!userId) return;
    try {
      wipeBrowserProfile(this.db, this.config, userId, sessionId);
    } catch {
      // wipe is idempotent and must not block stream cleanup
    }
    try {
      void this.client.streamWipeProfile?.(userId, sessionId).catch(() => {
        this.metrics?.inc("browser_stream_profile_wipe_failures_total");
      });
    } catch {
      // host wipe is best effort; server-side profile is already gone
    }
  }

  async closeAll(): Promise<void> {
    for (const sessionId of [...this.entries.keys()]) {
      try {
        // Never discard active session state on shutdown: export and save the encrypted profile first.
        await this.close(sessionId, { exportProfile: true });
      } catch (err) {
        const code = errorCode(err, "stream_close_failed");
        this.logger?.error("browser stream closeAll failed", { code });
        this.metrics?.inc("browser_stream_profile_export_failures_total");
      }
    }
  }
}

export function hasStreamHostClient(client: unknown): client is StreamHostClient {
  const c = client as any;
  return (
    Boolean(c) &&
    typeof c.streamOpen === "function" &&
    typeof c.streamFrame === "function" &&
    typeof c.streamInput === "function" &&
    typeof c.streamClose === "function"
  );
}
