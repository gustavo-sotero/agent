import type { Database } from "bun:sqlite";

export interface PushDevice {
  id: string;
  userId: string;
  pushToken: string;
  platform: string | null;
}

export function listPushDevices(db: Database, userId: string): PushDevice[] {
  const rows = db
    .query(
      "SELECT id, user_id, push_token, platform FROM devices WHERE user_id = ? AND revoked_at IS NULL AND push_token IS NOT NULL AND push_token != '' ORDER BY created_at ASC",
    )
    .all(userId) as { id: string; user_id: string; push_token: string; platform: string | null }[];
  return rows.map((r) => ({ id: r.id, userId: r.user_id, pushToken: r.push_token, platform: r.platform ?? null }));
}

export function clearPushToken(db: Database, userId: string, deviceId: string): boolean {
  const res = db
    .query("UPDATE devices SET push_token = NULL WHERE id = ? AND user_id = ?")
    .run(deviceId, userId);
  return res.changes === 1;
}
