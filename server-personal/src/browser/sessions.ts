import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { insertChange } from "../sync/changes";
import { cancelJob as cancelJobRow } from "../jobs/queue";
import { assertAllowedSiteSync, type SiteAllowOptions } from "./allowlist";
import { saveBrowserProfile, wipeBrowserProfile, type BrowserProfileData } from "./profiles";

export type SessionClosedListener = (userId: string, sessionId: string, reason: "revoked" | "expired" | "evicted") => void;
const sessionClosedListeners = new Set<SessionClosedListener>();

/** Hook for stream/bridge cleanup without importing stream.ts here (avoids a module cycle). */
export function onSessionClosed(listener: SessionClosedListener): () => void {
  sessionClosedListeners.add(listener);
  return () => sessionClosedListeners.delete(listener);
}

function notifySessionClosed(userId: string, sessionId: string, reason: "revoked" | "expired" | "evicted"): void {
  for (const listener of [...sessionClosedListeners]) {
    try {
      listener(userId, sessionId, reason);
    } catch {
      // best-effort cleanup hook
    }
  }
}

/** Cancels queued/running jobs bound to this browser session so a closed session cannot execute work. */
function cancelSessionJobs(db: Database, userId: string, sessionId: string, now: Date): string[] {
  const rows = db
    .query("SELECT id, payload FROM jobs WHERE user_id = ? AND state IN ('queued','running')")
    .all(userId) as { id: string; payload: string | null }[];
  const cancelled: string[] = [];
  for (const row of rows) {
    let payload: any = {};
    try {
      payload = row.payload ? JSON.parse(row.payload) : {};
    } catch {
      payload = {};
    }
    if (payload?.sessionId !== sessionId) continue;
    const res = cancelJobRow(db, row.id, { userId, now });
    if (res.cancelled) cancelled.push(row.id);
  }
  return cancelled;
}

export interface BrowserSessionView {
  id: string;
  site: string;
  origin: string;
  profile: string | null;
  status: string;
  ttlSeconds: number;
  lastUsedAt: string | null;
  expiresAt: string | null;
  hasProfile: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface BrowserSessionRow {
  id: string;
  user_id: string;
  site: string;
  origin: string;
  profile_name: string | null;
  status: string;
  ttl_seconds: number;
  last_used_at: string | null;
  expires_at: string | null;
  created_at: string;
  updated_at: string;
}

function mapSession(row: BrowserSessionRow, hasProfile = false): BrowserSessionView {
  return {
    id: row.id,
    site: row.site,
    origin: row.origin,
    profile: row.profile_name ?? null,
    status: row.status,
    ttlSeconds: Number(row.ttl_seconds ?? 3600),
    lastUsedAt: row.last_used_at ?? null,
    expiresAt: row.expires_at ?? null,
    hasProfile,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

function hasProfileRow(db: Database, sessionId: string): boolean {
  return Boolean(db.query("SELECT 1 AS ok FROM browser_profiles WHERE session_id = ?").get(sessionId));
}

export function browserSessionSummary(row: BrowserSessionRow) {
  return { id: row.id, site: row.site, status: row.status, updatedAt: row.updated_at };
}

export function recordBrowserSessionSync(db: Database, userId: string, row: BrowserSessionRow, now: Date, deleted = false): void {
  try {
    insertChange(
      db,
      userId,
      {
        entity: "browser_session_summary",
        id: row.id,
        deleted,
        stamp: now.toISOString(),
        payload: deleted
          ? { id: row.id, deleted: true, updatedAt: now.toISOString() }
          : browserSessionSummary(row),
      },
      now,
    );
  } catch {
    // sync summary best-effort
  }
}

export function getBrowserSessionRow(db: Database, userId: string, id: string): BrowserSessionRow | null {
  return (db.query("SELECT * FROM browser_sessions WHERE id = ? AND user_id = ?").get(id, userId) as BrowserSessionRow | null) ?? null;
}

function expireIfNeeded(
  db: Database,
  config: Config,
  row: BrowserSessionRow,
  now: Date,
  metrics?: Metrics,
): BrowserSessionRow {
  if (row.status === "active" && row.expires_at && now.getTime() >= Date.parse(row.expires_at)) {
    wipeBrowserProfile(db, config, row.user_id, row.id);
    db.query("UPDATE browser_sessions SET status = 'expired', updated_at = ? WHERE id = ? AND user_id = ? AND status = 'active'").run(
      now.toISOString(),
      row.id,
      row.user_id,
    );
    revokeSessionGrants(db, row.user_id, row.id, now.toISOString());
    cancelSessionJobs(db, row.user_id, row.id, now);
    notifySessionClosed(row.user_id, row.id, "expired");
    const fresh = getBrowserSessionRow(db, row.user_id, row.id)!;
    recordBrowserSessionSync(db, row.user_id, fresh, now, false);
    Audit.record(db, { userId: row.user_id, event: "browser.session_expired", target: row.id, meta: { ttlSeconds: row.ttl_seconds } }, now);
    metrics?.inc("browser_sessions_expired_total");
    return fresh;
  }
  return row;
}

export function listBrowserSessions(db: Database, config: Config, userId: string, now: Date = new Date(), metrics?: Metrics): BrowserSessionView[] {
  const rows = db.query("SELECT * FROM browser_sessions WHERE user_id = ? ORDER BY created_at DESC, id DESC").all(userId) as BrowserSessionRow[];
  return rows.map((row) => mapSession(expireIfNeeded(db, config, row, now, metrics), hasProfileRow(db, row.id)));
}

export function getBrowserSession(
  db: Database,
  config: Config,
  userId: string,
  id: string,
  opts: { now?: Date; metrics?: Metrics; touch?: boolean } = {},
): BrowserSessionView | null {
  const now = opts.now ?? new Date();
  let row = getBrowserSessionRow(db, userId, id);
  if (!row) return null;
  row = expireIfNeeded(db, config, row, now, opts.metrics);
  if (row.status !== "active") return mapSession(row, false);
  if (opts.touch) {
    const ts = now.toISOString();
    const expires = new Date(now.getTime() + Number(row.ttl_seconds ?? 3600) * 1000).toISOString();
    db.query("UPDATE browser_sessions SET last_used_at = ?, expires_at = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(ts, expires, ts, id, userId);
    row = getBrowserSessionRow(db, userId, id)!;
  }
  return mapSession(row, hasProfileRow(db, row.id));
}

export function evictOldestSessions(db: Database, config: Config, userId: string, now: Date, metrics?: Metrics): string[] {
  const active = db
    .query("SELECT * FROM browser_sessions WHERE user_id = ? AND status = 'active' ORDER BY COALESCE(last_used_at, created_at) ASC, created_at ASC, id ASC")
    .all(userId) as BrowserSessionRow[];
  const max = Math.max(1, config.browserMaxSessions ?? 4);
  const evicted: string[] = [];
  while (active.length >= max) {
    const victim = active.shift()!;
    wipeBrowserProfile(db, config, userId, victim.id);
    db.query("UPDATE browser_sessions SET status = 'revoked', updated_at = ? WHERE id = ? AND user_id = ?").run(now.toISOString(), victim.id, userId);
    revokeSessionGrants(db, userId, victim.id, now.toISOString());
    cancelSessionJobs(db, userId, victim.id, now);
    notifySessionClosed(userId, victim.id, "evicted");
    const fresh = getBrowserSessionRow(db, userId, victim.id)!;
    recordBrowserSessionSync(db, userId, fresh, now, false);
    Audit.record(db, { userId, event: "browser.session_evicted", target: victim.id, meta: { reason: "max_sessions", max } }, now);
    metrics?.inc("browser_sessions_evicted_total");
    evicted.push(victim.id);
  }
  return evicted;
}

export interface CreateBrowserSessionOptions {
  now?: Date;
  metrics?: Metrics;
  allowLoopback?: boolean;
  allowPorts?: number[];
  lookup?: SiteAllowOptions["lookup"];
  allowlist?: string[];
  id?: string;
}

export function createBrowserSession(
  db: Database,
  config: Config,
  userId: string,
  input: { site?: unknown; profile?: unknown; ttlSeconds?: unknown; id?: unknown },
  opts: CreateBrowserSessionOptions = {},
): { session: BrowserSessionView; evicted: string[] } {
  const now = opts.now ?? new Date();
  if (!input || typeof input !== "object") throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  if (typeof input.site !== "string" || input.site.trim() === "") throw new HttpError(422, "validation_error", "site is required");
  const url = assertAllowedSiteSync(input.site, config, {
    allowLoopback: opts.allowLoopback,
    allowPorts: opts.allowPorts,
    lookup: opts.lookup,
    allowlist: opts.allowlist,
  });
  let ttlSeconds = 3600;
  if (input.ttlSeconds !== undefined) {
    if (typeof input.ttlSeconds !== "number" || !Number.isInteger(input.ttlSeconds) || input.ttlSeconds < 1 || input.ttlSeconds > 30 * 24 * 3600) {
      throw new HttpError(422, "validation_error", "ttlSeconds must be a positive integer");
    }
    ttlSeconds = input.ttlSeconds;
  }
  const profile = typeof input.profile === "string" ? input.profile.trim().slice(0, 128) : "default";
  let id: string;
  if (typeof input.id === "string" && input.id.trim() !== "") {
    if (!/^[A-Za-z0-9_-]{1,128}$/.test(input.id.trim())) throw new HttpError(422, "validation_error", "id is invalid");
    id = input.id.trim();
    if (db.query("SELECT 1 AS ok FROM browser_sessions WHERE id = ?").get(id)) throw new HttpError(409, "browser_session_exists", "Session id already exists");
  } else {
    id = newId("bs");
  }
  const evicted = evictOldestSessions(db, config, userId, now, opts.metrics);
  const ts = now.toISOString();
  const expiresAt = new Date(now.getTime() + ttlSeconds * 1000).toISOString();
  db.query(
    `INSERT INTO browser_sessions (id, user_id, site, origin, profile_name, status, ttl_seconds, last_used_at, expires_at, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, 'active', ?, ?, ?, ?, ?)`,
  ).run(id, userId, url.origin, url.origin, profile, ttlSeconds, ts, expiresAt, ts, ts);
  // Create an empty encrypted profile so session creation owns a confined profile directory.
  saveBrowserProfile(db, config, userId, id, { cookies: [], storage: {} }, now);
  const row = getBrowserSessionRow(db, userId, id)!;
  recordBrowserSessionSync(db, userId, row, now, false);
  Audit.record(db, { userId, event: "browser.session_created", target: id, meta: { site: url.origin, ttlSeconds, evicted: evicted.length } }, now);
  opts.metrics?.inc("browser_sessions_created_total");
  return { session: mapSession(row, true), evicted };
}

export function updateBrowserSessionProfile(
  db: Database,
  config: Config,
  userId: string,
  id: string,
  data: BrowserProfileData,
  now: Date = new Date(),
): BrowserSessionView {
  const row = getBrowserSessionRow(db, userId, id);
  if (!row) throw new HttpError(404, "browser_session_not_found", "Browser session not found");
  if (row.status !== "active") throw new HttpError(410, "browser_session_inactive", `Browser session is ${row.status}`);
  saveBrowserProfile(db, config, userId, id, data, now);
  db.query("UPDATE browser_sessions SET last_used_at = ?, expires_at = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(
    now.toISOString(),
    new Date(now.getTime() + Number(row.ttl_seconds ?? 3600) * 1000).toISOString(),
    now.toISOString(),
    id,
    userId,
  );
  const fresh = getBrowserSessionRow(db, userId, id)!;
  recordBrowserSessionSync(db, userId, fresh, now, false);
  return mapSession(fresh, true);
}

function revokeSessionGrants(db: Database, userId: string, sessionId: string, nowIso: string): void {
  db.query(
    "UPDATE browser_input_grants SET state = 'revoked', revoked_at = ?, updated_at = ? WHERE session_id = ? AND user_id = ? AND state = 'active'",
  ).run(nowIso, nowIso, sessionId, userId);
  db.query(
    "UPDATE vault_fill_grants SET state = 'revoked', revoked_at = COALESCE(revoked_at, ?), updated_at = ? WHERE user_id = ? AND browser_session_id = ? AND state NOT IN ('revoked','expired','consumed')",
  ).run(nowIso, nowIso, userId, sessionId);
}

export function revokeBrowserSession(
  db: Database,
  config: Config,
  userId: string,
  id: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): { ok: true; id: string; status: "revoked"; profileWiped: boolean } | null {
  const now = opts.now ?? new Date();
  const row = getBrowserSessionRow(db, userId, id);
  if (!row) return null;
  const wiped = wipeBrowserProfile(db, config, userId, id);
  db.query("UPDATE browser_sessions SET status = 'revoked', updated_at = ? WHERE id = ? AND user_id = ?").run(now.toISOString(), id, userId);
  revokeSessionGrants(db, userId, id, now.toISOString());
  cancelSessionJobs(db, userId, id, now);
  notifySessionClosed(userId, id, "revoked");
  const fresh = getBrowserSessionRow(db, userId, id)!;
  recordBrowserSessionSync(db, userId, fresh, now, false);
  Audit.record(db, { userId, event: "browser.session_revoked", target: id, meta: { dbProfileRows: wiped.dbRemoved, fileDirRemoved: wiped.fileRemoved } }, now);
  opts.metrics?.inc("browser_sessions_revoked_total");
  return { ok: true, id, status: "revoked", profileWiped: true };
}
