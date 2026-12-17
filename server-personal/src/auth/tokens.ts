import type { Database } from "bun:sqlite";
import type { AuthInfo, RequestContext } from "../shared/http";
import { HttpError } from "../shared/http";
import { constantTimeEqual, hashToken, newId, nowIso, randomToken } from "../shared/ids";

export interface IssuedToken {
  deviceId: string;
  token: string;
  name: string;
  platform: string | null;
}

export function issueDeviceToken(
  db: Database,
  userId: string,
  opts: { name?: string; platform?: string | null; pushToken?: string | null } = {},
  now: Date = new Date(),
): IssuedToken {
  const deviceId = newId("dev");
  const token = randomToken(32);
  const name = (opts.name ?? "").trim() || "device";
  const platform = opts.platform ? String(opts.platform).trim().slice(0, 64) : null;
  const pushToken = opts.pushToken ? String(opts.pushToken).trim() : null;
  const ts = nowIso(now);
  db.query(
    "INSERT INTO devices (id, user_id, name, platform, token_hash, last_seen, revoked_at, push_token, created_at) VALUES (?, ?, ?, ?, ?, ?, NULL, ?, ?)",
  ).run(deviceId, userId, name, platform, hashToken(token), ts, pushToken, ts);
  return { deviceId, token, name, platform };
}

export function extractBearer(req: Request): string | null {
  const header = req.headers.get("authorization");
  if (!header) return null;
  const match = /^Bearer\s+(.+)$/i.exec(header.trim());
  if (!match) return null;
  const token = match[1].trim();
  return token.length > 0 ? token : null;
}

/**
 * Verifies the bearer token against the devices table on every request (no cache) and
 * touches last_seen. Revocation takes effect on the very next request.
 */
export function authenticate(ctx: RequestContext): AuthInfo {
  if (ctx.auth) return ctx.auth;
  const token = extractBearer(ctx.req);
  if (!token) throw new HttpError(401, "unauthorized", "Authentication required");

  const computed = hashToken(token);
  const row = ctx.db
    .query(
      `SELECT d.id AS device_id, d.user_id AS user_id, d.token_hash AS token_hash, d.revoked_at AS revoked_at,
              u.email AS email
       FROM devices d JOIN users u ON u.id = d.user_id
       WHERE d.token_hash = ?`,
    )
    .get(computed) as
    | { device_id: string; user_id: string; token_hash: string; revoked_at: string | null; email: string }
    | null;
  if (!row) throw new HttpError(401, "unauthorized", "Invalid or revoked token");
  if (row.revoked_at !== null) throw new HttpError(401, "unauthorized", "Invalid or revoked token");
  if (!constantTimeEqual(computed, row.token_hash)) throw new HttpError(401, "unauthorized", "Invalid or revoked token");

  const now = nowIso();
  ctx.db.query("UPDATE devices SET last_seen = ? WHERE id = ?").run(now, row.device_id);
  const info: AuthInfo = {
    userId: row.user_id,
    deviceId: row.device_id,
    tokenHash: row.token_hash,
    email: row.email,
  };
  ctx.auth = info;
  return info;
}
