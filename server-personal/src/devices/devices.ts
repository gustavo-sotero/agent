import type { Database } from "bun:sqlite";
import { issueDeviceToken } from "../auth/tokens";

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

export function updateDevicePush(
  db: Database,
  userId: string,
  deviceId: string,
  opts: { pushToken?: string | null; platform?: string | null },
): { found: boolean; device?: PublicDevice } {
  const existing = getDevice(db, userId, deviceId);
  if (!existing) return { found: false };
  if (existing.revoked_at) return { found: false };
  if (opts.pushToken !== undefined) {
    const token = opts.pushToken === null ? null : String(opts.pushToken).trim().slice(0, 4096) || null;
    db.query("UPDATE devices SET push_token = ? WHERE id = ? AND user_id = ? AND revoked_at IS NULL").run(token, deviceId, userId);
  }
  if (opts.platform !== undefined) {
    const platform = opts.platform === null ? null : String(opts.platform).trim().slice(0, 64) || null;
    db.query("UPDATE devices SET platform = ? WHERE id = ? AND user_id = ? AND revoked_at IS NULL").run(platform, deviceId, userId);
  }
  const row = getDevice(db, userId, deviceId)!;
  return { found: true, device: publicDevice(row) };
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
  db.query("UPDATE devices SET revoked_at = ? WHERE id = ? AND user_id = ? AND revoked_at IS NULL").run(ts, deviceId, userId);
  return { found: true, revokedAt: ts };
}
