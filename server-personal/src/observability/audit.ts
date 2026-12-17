import type { Database } from "bun:sqlite";

export interface AuditEntry {
  userId?: string | null;
  event: string;
  target?: string | null;
  ip?: string | null;
  meta?: unknown;
}

function isoNow(now?: Date): string {
  return (now ?? new Date()).toISOString();
}

export const Audit = {
  record(db: Database, entry: AuditEntry, now?: Date): void {
    db.query("INSERT INTO audit (user_id, event, target, ip, meta, created_at) VALUES (?, ?, ?, ?, ?, ?)").run(
      entry.userId ?? null,
      entry.event,
      entry.target ?? null,
      entry.ip ?? null,
      entry.meta === undefined ? null : JSON.stringify(entry.meta),
      isoNow(now),
    );
  },
  list(db: Database, userId?: string): any[] {
    if (userId === undefined) {
      return db.query("SELECT id, user_id, event, target, ip, meta, created_at FROM audit ORDER BY id").all() as any[];
    }
    return db
      .query("SELECT id, user_id, event, target, ip, meta, created_at FROM audit WHERE user_id = ? ORDER BY id")
      .all(userId) as any[];
  },
};
