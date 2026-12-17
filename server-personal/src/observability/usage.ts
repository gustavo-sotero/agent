import type { Database } from "bun:sqlite";

export interface UsageEntry {
  userId?: string | null;
  kind: string;
  quantity?: number;
  meta?: unknown;
  day?: string;
}

export const Usage = {
  record(db: Database, entry: UsageEntry, now: Date = new Date()): void {
    const day = entry.day ?? now.toISOString().slice(0, 10);
    db.query("INSERT INTO usage (user_id, kind, quantity, day, meta, created_at) VALUES (?, ?, ?, ?, ?, ?)").run(
      entry.userId ?? null,
      entry.kind,
      entry.quantity ?? 1,
      day,
      entry.meta === undefined ? null : JSON.stringify(entry.meta),
      now.toISOString(),
    );
  },
  today(db: Database, userId: string | null, kind: string, day: string): number {
    const row = db
      .query("SELECT COALESCE(SUM(quantity), 0) AS total FROM usage WHERE user_id IS ? AND kind = ? AND day = ?")
      .get(userId, kind, day) as { total: number };
    return row?.total ?? 0;
  },
};
