import type { Database } from "bun:sqlite";
import type { Metrics } from "../observability/metrics";

export const ROOM_MESSAGE_RETENTION_DAYS = 90;

/** Prunes room messages older than 90 days; closed rooms are pruned too. */
export function pruneRoomMessages(
  db: Database,
  opts: { now?: Date; roomId?: string; closedOnly?: boolean } = {},
): { removed: number } {
  const now = opts.now ?? new Date();
  const cutoff = new Date(now.getTime() - ROOM_MESSAGE_RETENTION_DAYS * 24 * 3600 * 1000).toISOString();
  let removed = 0;
  if (opts.roomId) {
    removed = db.query("DELETE FROM room_messages WHERE room_id = ? AND created_at < ?").run(opts.roomId, cutoff).changes;
  } else if (opts.closedOnly) {
    removed = db
      .query("DELETE FROM room_messages WHERE created_at < ? AND room_id IN (SELECT id FROM rooms WHERE status IN ('closed','cancelled'))")
      .run(cutoff).changes;
  } else {
    removed = db.query("DELETE FROM room_messages WHERE created_at < ?").run(cutoff).changes;
  }
  return { removed };
}
