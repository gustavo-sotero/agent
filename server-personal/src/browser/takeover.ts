import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { cancelJobsForPause, pauseFlag, resumeFlag } from "../policy/killswitch";
import { gateEffect, requireGrant, type GateDeps } from "../policy/gate";
import type { Dispatcher } from "../jobs/dispatcher";
import { getBrowserSession, getBrowserSessionRow } from "./sessions";

export const DEFAULT_INPUT_GRANT_TTL_SECONDS = 60;
export const MAX_INPUT_GRANT_TTL_SECONDS = 300;

export interface InputGrantView {
  id: string;
  userId: string;
  deviceId: string;
  sessionId: string;
  state: string;
  expiresAt: string;
  createdAt: string;
  releasedAt: string | null;
}

function grantView(row: any): InputGrantView {
  return {
    id: row.id,
    userId: row.user_id,
    deviceId: row.device_id,
    sessionId: row.session_id,
    state: row.state,
    expiresAt: row.expires_at,
    createdAt: row.created_at,
    releasedAt: row.released_at ?? null,
  };
}

export function createInputGrant(
  db: Database,
  input: { userId: string; deviceId: string; sessionId: string; approvalId?: string | null; ttlSeconds?: number; now?: Date },
  opts: { metrics?: Metrics } = {},
): InputGrantView {
  const now = input.now ?? new Date();
  const ttl = Math.max(1, Math.min(MAX_INPUT_GRANT_TTL_SECONDS, Math.trunc(input.ttlSeconds ?? DEFAULT_INPUT_GRANT_TTL_SECONDS)));
  const id = newId("big");
  const ts = now.toISOString();
  const expiresAt = new Date(now.getTime() + ttl * 1000).toISOString();
  db.query(
    `INSERT INTO browser_input_grants (id, user_id, device_id, session_id, approval_id, state, expires_at, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, 'active', ?, ?, ?)`,
  ).run(id, input.userId, input.deviceId, input.sessionId, input.approvalId ?? null, expiresAt, ts, ts);
  Audit.record(
    db,
    { userId: input.userId, event: "browser.input_grant_created", target: id, meta: { sessionId: input.sessionId, deviceId: input.deviceId, expiresAt } },
    now,
  );
  opts.metrics?.inc("browser_input_grants_created_total");
  return grantView(db.query("SELECT * FROM browser_input_grants WHERE id = ?").get(id));
}

export interface GrantValidation {
  ok: boolean;
  code?: "grant_required" | "grant_not_found" | "grant_expired" | "grant_released" | "grant_revoked" | "binding_mismatch" | "grant_inactive";
  grant?: InputGrantView;
}

export function validateInputGrant(
  db: Database,
  grantId: string | null | undefined,
  binding: { userId?: string; deviceId?: string; sessionId: string },
  now: Date = new Date(),
): GrantValidation {
  if (typeof grantId !== "string" || !grantId.trim()) return { ok: false, code: "grant_required" };
  const row = db.query("SELECT * FROM browser_input_grants WHERE id = ?").get(grantId.trim()) as any;
  if (!row) return { ok: false, code: "grant_not_found" };
  if (row.state === "released") return { ok: false, code: "grant_released", grant: grantView(row) };
  if (row.state === "revoked") return { ok: false, code: "grant_revoked", grant: grantView(row) };
  if (row.state !== "active") return { ok: false, code: "grant_inactive", grant: grantView(row) };
  if (now.getTime() >= Date.parse(row.expires_at)) {
    db.query("UPDATE browser_input_grants SET state = 'expired', updated_at = ? WHERE id = ? AND state = 'active'").run(now.toISOString(), row.id);
    return { ok: false, code: "grant_expired", grant: grantView({ ...row, state: "expired" }) };
  }
  if (binding.sessionId && row.session_id !== binding.sessionId) return { ok: false, code: "binding_mismatch", grant: grantView(row) };
  if (binding.userId && row.user_id !== binding.userId) return { ok: false, code: "binding_mismatch", grant: grantView(row) };
  if (binding.deviceId && row.device_id !== binding.deviceId) return { ok: false, code: "binding_mismatch", grant: grantView(row) };
  return { ok: true, grant: grantView(row) };
}

export function getActiveGrant(db: Database, userId: string, sessionId: string): InputGrantView | null {
  const row = db.query(
    "SELECT * FROM browser_input_grants WHERE user_id = ? AND session_id = ? AND state = 'active' ORDER BY created_at DESC LIMIT 1",
  ).get(userId, sessionId) as any;
  return row ? grantView(row) : null;
}

export function releaseInputGrant(db: Database, userId: string, sessionId: string, now: Date = new Date(), metrics?: Metrics): { released: boolean; grant?: InputGrantView; durationMs: number } {
  const row = db.query(
    "SELECT * FROM browser_input_grants WHERE user_id = ? AND session_id = ? AND state = 'active' ORDER BY created_at DESC LIMIT 1",
  ).get(userId, sessionId) as any;
  if (!row) return { released: false, durationMs: 0 };
  db.query("UPDATE browser_input_grants SET state = 'released', released_at = ?, updated_at = ? WHERE id = ? AND state = 'active'").run(
    now.toISOString(),
    now.toISOString(),
    row.id,
  );
  const durationMs = Math.max(0, now.getTime() - Date.parse(row.created_at));
  metrics?.setGauge("browser_takeover_duration_ms", durationMs);
  metrics?.inc("browser_takeover_releases_total");
  return { released: true, grant: grantView({ ...row, state: "released", released_at: now.toISOString() }), durationMs };
}

export function revokeGrantsForSession(db: Database, userId: string, sessionId: string, now: Date = new Date()): number {
  return db
    .query("UPDATE browser_input_grants SET state = 'revoked', revoked_at = ?, updated_at = ? WHERE user_id = ? AND session_id = ? AND state = 'active'")
    .run(now.toISOString(), now.toISOString(), userId, sessionId).changes;
}

export interface TakeoverResult {
  ok: boolean;
  approvalRequired?: boolean;
  status: string;
  reason?: string;
  approvalId?: string;
  url?: string;
  actionHash?: string;
  grant?: InputGrantView;
  paused?: boolean;
  cancelledJobs?: string[];
}

export async function startBrowserTakeover(
  db: Database,
  config: Config,
  userId: string,
  deviceId: string,
  sessionId: string,
  input: { grantId?: string; approvedActionHash?: string; ttlSeconds?: number } = {},
  opts: { now?: Date; metrics?: Metrics; gateDeps?: GateDeps; gate?: any; dispatcher?: Pick<Dispatcher, "cancelJob"> } = {},
): Promise<TakeoverResult> {
  const now = opts.now ?? new Date();
  const session = getBrowserSession(db, config, userId, sessionId, { now, metrics: opts.metrics });
  if (!session) throw new HttpError(404, "browser_session_not_found", "Browser session not found");
  if (session.status !== "active") throw new HttpError(410, "browser_session_inactive", `Browser session is ${session.status}`);
  const actionData = { sessionId, site: session.site, origin: session.origin, deviceId };
  const gateInput = {
    userId,
    tool: "browser",
    action: "takeover",
    actionData,
    scope: "browser_session",
    target: sessionId,
    context: { externalOutput: false, grantId: input.grantId, approvedActionHash: input.approvedActionHash },
    forceApproval: true,
    now,
    metrics: opts.metrics,
  };
  const gate = opts.gate ? await opts.gate(gateInput) : await gateEffect(db, config, gateInput, opts.gateDeps ?? {});
  if (gate.decision !== "allow") {
    Audit.record(db, { userId, event: "browser.takeover_blocked", target: sessionId, meta: { decision: gate.decision, reason: gate.reason, approvalId: gate.approvalId ?? null } }, now);
    return {
      ok: false,
      approvalRequired: gate.decision === "ask",
      status: gate.status,
      reason: gate.reason,
      approvalId: gate.approvalId,
      url: gate.url,
      actionHash: gate.actionHash,
    };
  }
  if (input.grantId) {
    const consumed = requireGrant(db, { grantId: input.grantId, actionHash: gate.actionHash ?? "", userId, now, metrics: opts.metrics });
    if (!consumed.ok) {
      return { ok: false, status: "denied", reason: `grant_${consumed.reason ?? "invalid"}` };
    }
  }
  // Pause agent via kill switch user_flags keyed to this session, and cancel/abort any
  // queued or running browser session job so human takeover is not raced by agent actions.
  pauseFlag(db, { userId, scope: "agent", id: sessionId, reason: "browser_takeover", now, metrics: opts.metrics });
  const cancellation = await cancelJobsForPause(db, userId, "agent", sessionId, {
    now,
    dispatcher: opts.dispatcher,
  });
  const grant = createInputGrant(db, {
    userId,
    deviceId,
    sessionId,
    approvalId: input.grantId ?? null,
    ttlSeconds: input.ttlSeconds,
    now,
  }, opts);
  Audit.record(db, {
    userId,
    event: "browser.takeover_started",
    target: sessionId,
    meta: { grantId: grant.id, deviceId, expiresAt: grant.expiresAt, cancelledJobs: cancellation.cancelled.length },
  }, now);
  opts.metrics?.inc("browser_takeover_starts_total");
  opts.metrics?.setGauge("browser_takeover_active", 1);
  return { ok: true, status: "allowed", grant, paused: true, cancelledJobs: cancellation.cancelled };
}

export function releaseBrowserTakeover(
  db: Database,
  userId: string,
  sessionId: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): { ok: true; released: boolean; resumed: boolean; durationMs: number; grant?: InputGrantView } {
  const now = opts.now ?? new Date();
  const res = releaseInputGrant(db, userId, sessionId, now, opts.metrics);
  resumeFlag(db, { userId, scope: "agent", id: sessionId, now, metrics: opts.metrics });
  Audit.record(
    db,
    { userId, event: "browser.takeover_released", target: sessionId, meta: { released: res.released, durationMs: res.durationMs } },
    now,
  );
  opts.metrics?.setGauge("browser_takeover_active", 0);
  return { ok: true, released: res.released, resumed: true, durationMs: res.durationMs, grant: res.grant };
}
