import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";

export const MAX_FILL_TTL_SECONDS = 120;
export const DEFAULT_FILL_TTL_SECONDS = 60;

export interface FillGrantView {
  id: string;
  grantId: string;
  userId: string;
  deviceId: string;
  browserSessionId: string;
  origin: string;
  selector: string;
  ttlSeconds: number;
  kind: string;
  state: string;
  expiresAt: string;
  consentAt: string;
  biometricAt: string;
  consumedAt: string | null;
  revokedAt: string | null;
  createdAt: string;
  updatedAt: string;
}

function mapGrant(row: any): FillGrantView {
  return {
    id: row.id,
    grantId: row.id,
    userId: row.user_id,
    deviceId: row.device_id,
    browserSessionId: row.browser_session_id,
    origin: row.origin,
    selector: row.selector,
    ttlSeconds: Number(row.ttl_seconds),
    kind: row.kind,
    state: row.state,
    expiresAt: row.expires_at,
    consentAt: row.consent_at,
    biometricAt: row.biometric_at,
    consumedAt: row.consumed_at ?? null,
    revokedAt: row.revoked_at ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

function normalizeOrigin(origin: unknown): string {
  if (typeof origin !== "string" || !origin.trim()) throw new HttpError(422, "validation_error", "origin is required");
  let url: URL;
  try {
    url = new URL(origin.trim());
  } catch {
    throw new HttpError(422, "validation_error", "origin must be a valid URL");
  }
  if (url.protocol !== "https:" && url.hostname !== "127.0.0.1" && url.hostname !== "localhost") {
    throw new HttpError(422, "validation_error", "origin must use HTTPS");
  }
  return url.origin;
}

export function createFillGrant(
  db: Database,
  config: Config,
  userId: string,
  deviceId: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics } = {},
): FillGrantView {
  void config;
  if (!input || typeof input !== "object" || Array.isArray(input)) throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  const now = opts.now ?? new Date();
  if (input.userId !== undefined && input.userId !== userId) {
    throw new HttpError(403, "binding_mismatch", "Fill grant userId does not match authenticated user");
  }
  const inputDevice = input.deviceId ?? input.device_id;
  if (inputDevice !== undefined && inputDevice !== deviceId) {
    throw new HttpError(403, "binding_mismatch", "Fill grant deviceId does not match authenticated device");
  }
  const biometricOk =
    input.biometric === true || input.biometrics === true || input.biometricConfirmed === true || input.biometric_confirmed === true;
  if (!biometricOk) throw new HttpError(422, "biometric_required", "Phone biometric confirmation is required");
  const consentOk = input.consent === true || input.firstUseConsent === true || input.first_use_consent === true;
  if (!consentOk) throw new HttpError(422, "consent_required", "Explicit first-use origin consent is required");
  const consentAtRaw = input.consentAt ?? input.consent_at;
  let consentAt: string;
  if (typeof consentAtRaw === "string" && consentAtRaw.trim()) {
    const parsed = new Date(consentAtRaw);
    if (Number.isNaN(parsed.getTime())) throw new HttpError(422, "validation_error", "consentAt must be a valid timestamp");
    consentAt = parsed.toISOString();
  } else {
    consentAt = now.toISOString();
  }
  const sessionIdRaw = input.browserSessionId ?? input.browser_session_id;
  if (typeof sessionIdRaw !== "string" || !sessionIdRaw.trim()) throw new HttpError(422, "validation_error", "browserSessionId is required");
  const browserSessionId = sessionIdRaw.trim();
  const session = db.query("SELECT * FROM browser_sessions WHERE id = ? AND user_id = ?").get(browserSessionId, userId) as any;
  if (!session) throw new HttpError(404, "browser_session_not_found", "Browser session not found");
  if (session.status !== "active") throw new HttpError(410, "browser_session_inactive", `Browser session is ${session.status}`);
  const origin = normalizeOrigin(input.origin);
  if (normalizeOrigin(session.origin) !== origin) {
    throw new HttpError(403, "binding_mismatch", "Fill grant origin does not match the browser session origin");
  }
  const selector = typeof input.selector === "string" ? input.selector.trim() : "";
  if (!selector || selector.length > 512) throw new HttpError(422, "validation_error", "selector is required (max 512 chars)");
  if (/[\r\n\0]/.test(selector)) throw new HttpError(422, "validation_error", "selector is invalid");
  let ttlSeconds = DEFAULT_FILL_TTL_SECONDS;
  if (input.ttlSeconds !== undefined) {
    const ttl = Number(input.ttlSeconds);
    if (!Number.isInteger(ttl) || ttl < 1 || ttl > MAX_FILL_TTL_SECONDS) {
      throw new HttpError(422, "ttl_invalid", `ttlSeconds must be an integer between 1 and ${MAX_FILL_TTL_SECONDS}`);
    }
    ttlSeconds = ttl;
  }
  const kindRaw = typeof input.kind === "string" ? input.kind.trim().toLowerCase() : "login";
  const kind = ["login", "password", "totp", "code", "passkey"].includes(kindRaw) ? kindRaw : "login";
  let id: string;
  if (typeof input.grantId === "string" && input.grantId.trim()) {
    if (!/^[A-Za-z0-9_-]{1,128}$/.test(input.grantId.trim())) throw new HttpError(422, "validation_error", "grantId is invalid");
    id = input.grantId.trim();
    if (db.query("SELECT 1 AS ok FROM vault_fill_grants WHERE id = ?").get(id)) throw new HttpError(409, "fill_grant_exists", "Fill grant already exists");
  } else {
    id = newId("vg");
  }
  const ts = now.toISOString();
  const expiresAt = new Date(now.getTime() + ttlSeconds * 1000).toISOString();
  db.query(
    `INSERT INTO vault_fill_grants (id, user_id, device_id, browser_session_id, origin, selector, ttl_seconds, kind, approval_id,
       biometric_at, consent_at, state, expires_at, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'approved', ?, ?, ?)`,
  ).run(
    id,
    userId,
    deviceId,
    browserSessionId,
    origin,
    selector,
    ttlSeconds,
    kind,
    typeof input.approvalId === "string" ? input.approvalId : null,
    ts,
    consentAt,
    expiresAt,
    ts,
    ts,
  );
  db.query(
    `INSERT INTO vault_origin_consents (user_id, origin, consented_at) VALUES (?, ?, ?)
     ON CONFLICT(user_id, origin) DO UPDATE SET consented_at = excluded.consented_at`,
  ).run(userId, origin, consentAt);
  Audit.record(
    db,
    {
      userId,
      event: "vault.fill_grant_created",
      target: id,
      meta: { browserSessionId, origin, selectorLength: selector.length, ttlSeconds, kind },
    },
    now,
  );
  opts.metrics?.inc("vault_fill_grants_created_total", { kind });
  return mapGrant(db.query("SELECT * FROM vault_fill_grants WHERE id = ?").get(id));
}

export function getFillGrant(db: Database, userId: string, grantId: string): FillGrantView | null {
  const row = db.query("SELECT * FROM vault_fill_grants WHERE id = ? AND user_id = ?").get(grantId, userId) as any;
  return row ? mapGrant(row) : null;
}

export function revokeFillGrant(
  db: Database,
  userId: string,
  grantId: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): FillGrantView | null {
  const now = opts.now ?? new Date();
  const row = db.query("SELECT * FROM vault_fill_grants WHERE id = ? AND user_id = ?").get(grantId, userId) as any;
  if (!row) return null;
  if (row.state !== "consumed") {
    db.query("UPDATE vault_fill_grants SET state = 'revoked', revoked_at = COALESCE(revoked_at, ?), updated_at = ? WHERE id = ? AND user_id = ?").run(
      now.toISOString(),
      now.toISOString(),
      grantId,
      userId,
    );
  }
  Audit.record(db, { userId, event: "vault.fill_grant_revoked", target: grantId, meta: {} }, now);
  opts.metrics?.inc("vault_fill_grants_revoked_total");
  return getFillGrant(db, userId, grantId);
}

export interface ConsumeGrantResult {
  ok: boolean;
  code?: "not_found" | "revoked" | "expired" | "already_used" | "binding_mismatch" | "not_approved";
  grant?: FillGrantView;
}

/** Single-use consume: replay/expired/revoked are rejected with no side effects. */
export function consumeFillGrant(
  db: Database,
  userId: string,
  grantId: string,
  binding: { deviceId?: string; browserSessionId?: string; origin?: string; selector?: string },
  now: Date = new Date(),
): ConsumeGrantResult {
  const row = db.query("SELECT * FROM vault_fill_grants WHERE id = ? AND user_id = ?").get(grantId, userId) as any;
  if (!row) return { ok: false, code: "not_found" };
  if (row.state === "revoked") return { ok: false, code: "revoked", grant: mapGrant(row) };
  if (row.state === "consumed") return { ok: false, code: "already_used", grant: mapGrant(row) };
  if (now.getTime() >= Date.parse(row.expires_at)) {
    db.query("UPDATE vault_fill_grants SET state = 'expired', updated_at = ? WHERE id = ? AND user_id = ? AND state = 'approved'").run(
      now.toISOString(),
      grantId,
      userId,
    );
    return { ok: false, code: "expired", grant: getFillGrant(db, userId, grantId) ?? undefined };
  }
  if (binding.deviceId && row.device_id !== binding.deviceId) return { ok: false, code: "binding_mismatch", grant: mapGrant(row) };
  if (binding.browserSessionId && row.browser_session_id !== binding.browserSessionId) return { ok: false, code: "binding_mismatch", grant: mapGrant(row) };
  if (binding.origin && row.origin !== binding.origin) return { ok: false, code: "binding_mismatch", grant: mapGrant(row) };
  if (binding.selector && row.selector !== binding.selector) return { ok: false, code: "binding_mismatch", grant: mapGrant(row) };
  if (row.state !== "approved") return { ok: false, code: "not_approved", grant: mapGrant(row) };
  const res = db
    .query("UPDATE vault_fill_grants SET state = 'consumed', consumed_at = ?, updated_at = ? WHERE id = ? AND user_id = ? AND state = 'approved'")
    .run(now.toISOString(), now.toISOString(), grantId, userId);
  if (res.changes !== 1) return { ok: false, code: "already_used", grant: getFillGrant(db, userId, grantId) ?? undefined };
  return { ok: true, grant: getFillGrant(db, userId, grantId)! };
}

export function markFillResult(
  db: Database,
  userId: string,
  grantId: string,
  filled: boolean,
  errorCode: string | null,
  now: Date = new Date(),
): void {
  db.query("UPDATE vault_fill_grants SET filled = ?, error_code = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(
    filled ? 1 : 0,
    errorCode ? errorCode.slice(0, 64) : null,
    now.toISOString(),
    grantId,
    userId,
  );
}
