import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { issueDeviceToken } from "../auth/tokens";

export const MAX_PUSH_TOKEN_LENGTH = 4096;
const PUSH_TOKEN_RE = /^[A-Za-z0-9._:@+\-/=]+$/;
const SECRET_LIKE_TOKEN_RE =
  /(secret|password|passwd|api[_-]?key|private[_-]?key|bearer|authorization|BEGIN [A-Z ]*PRIVATE KEY)/i;
const SECRET_PREFIX_RE = /^(sk[-_]|pk[-_]|rk[-_]|ghp_|gho_|ghs_|AKIA|AIza|xox[baprs]-|eyJ)/;

/**
 * Validates a data-only FCM registration token. Rejects empty/wrong types, overlong values,
 * whitespace/control characters (including CR/LF injection) and secret-shaped credentials.
 * Validation errors never include the submitted value.
 */
export function validatePushToken(raw: unknown): string {
  if (typeof raw !== "string") throw new HttpError(422, "validation_error", "push token must be a string");
  const token = raw.trim();
  if (!token) throw new HttpError(422, "validation_error", "push token is required");
  if (token.length > MAX_PUSH_TOKEN_LENGTH) throw new HttpError(422, "validation_error", "push token is too long");
  if (/[\s\x00-\x1f\x7f]/.test(token)) throw new HttpError(422, "validation_error", "push token contains invalid characters");
  if (!PUSH_TOKEN_RE.test(token)) throw new HttpError(422, "validation_error", "push token contains invalid characters");
  if (SECRET_LIKE_TOKEN_RE.test(token) || SECRET_PREFIX_RE.test(token)) {
    throw new HttpError(422, "validation_error", "push token looks like a secret, not an FCM registration token");
  }
  return token;
}

export function validateDevicePlatform(raw: unknown): string | undefined {
  if (raw === undefined) return undefined;
  if (typeof raw !== "string") throw new HttpError(422, "validation_error", "platform must be a string");
  const platform = raw.trim();
  if (!platform || platform.length > 64 || /[\x00-\x1f\x7f]/.test(platform)) {
    throw new HttpError(422, "validation_error", "platform is invalid");
  }
  return platform;
}

export interface PublicDevice {
  id: string;
  name: string;
  platform: string | null;
  lastSeen: string | null;
  revoked: boolean;
  revokedAt: string | null;
}

export function publicDevice(row: any): PublicDevice {
  return {
    id: row.id,
    name: row.name,
    platform: row.platform ?? null,
    lastSeen: row.last_seen ?? null,
    revoked: row.revoked_at !== null && row.revoked_at !== undefined,
    revokedAt: row.revoked_at ?? null,
  };
}

export function listDevices(db: Database, userId: string): PublicDevice[] {
  const rows = db
    .query(
      "SELECT id, name, platform, last_seen, revoked_at FROM devices WHERE user_id = ? ORDER BY created_at ASC, id ASC",
    )
    .all(userId) as any[];
  return rows.map(publicDevice);
}

export function getDevice(db: Database, userId: string, deviceId: string): any | null {
  return (db.query("SELECT * FROM devices WHERE id = ? AND user_id = ?").get(deviceId, userId) as any) ?? null;
}

export function createDevice(
  db: Database,
  userId: string,
  opts: { name?: string; platform?: string | null; pushToken?: string | null } = {},
): { device: PublicDevice; token: string } {
  const issued = issueDeviceToken(db, userId, opts);
  const row = getDevice(db, userId, issued.deviceId)!;
  return { device: publicDevice(row), token: issued.token };
}

export function updateDevicePushToken(
  db: Database,
  userId: string,
  deviceId: string,
  input: { token?: unknown; platform?: unknown },
  now: Date = new Date(),
): { ok: true; deviceId: string; platform: string | null; tokenLength: number } {
  const existing = getDevice(db, userId, deviceId);
  if (!existing) throw new HttpError(404, "device_not_found", "Device not found");
  if (existing.revoked_at) throw new HttpError(403, "device_revoked", "Device is revoked");
  const token = validatePushToken(input?.token);
  const platform = validateDevicePlatform(input?.platform);
  const res = db
    .query("UPDATE devices SET push_token = ?, platform = COALESCE(?, platform) WHERE id = ? AND user_id = ? AND revoked_at IS NULL")
    .run(token, platform ?? null, deviceId, userId);
  if (res.changes !== 1) {
    const current = getDevice(db, userId, deviceId);
    if (!current) throw new HttpError(404, "device_not_found", "Device not found");
    throw new HttpError(403, "device_revoked", "Device is revoked");
  }
  void now;
  return {
    ok: true,
    deviceId,
    platform: platform ?? existing.platform ?? null,
    tokenLength: token.length,
  };
}

export function updateSelfPushToken(
  db: Database,
  userId: string,
  deviceId: string,
  pushToken: string | null,
  now: Date = new Date(),
): { ok: true; updated: true; hasToken: boolean } {
  const existing = getDevice(db, userId, deviceId);
  if (!existing) throw new HttpError(401, "unauthorized", "Invalid or expired credentials");
  if (existing.revoked_at) throw new HttpError(401, "unauthorized", "Invalid or expired credentials");
  const res = db
    .query("UPDATE devices SET push_token = ? WHERE id = ? AND user_id = ? AND revoked_at IS NULL")
    .run(pushToken, deviceId, userId);
  if (res.changes !== 1) throw new HttpError(401, "unauthorized", "Invalid or expired credentials");
  void now;
  return { ok: true, updated: true, hasToken: pushToken !== null };
}

export function revokeDevice(
  db: Database,
  userId: string,
  deviceId: string,
  now: Date = new Date(),
): { found: boolean; revokedAt?: string } {
  const existing = getDevice(db, userId, deviceId);
  if (!existing) return { found: false };
  if (existing.revoked_at) return { found: true, revokedAt: existing.revoked_at };
  const ts = now.toISOString();
  db.query("UPDATE devices SET revoked_at = ?, push_token = NULL WHERE id = ? AND user_id = ? AND revoked_at IS NULL").run(ts, deviceId, userId);
  return { found: true, revokedAt: ts };
}
