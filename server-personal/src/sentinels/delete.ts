import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { insertChange } from "../sync/changes";
import { getWatchTopicRow } from "./topics";
import { removeWatchFiles } from "./collect";

export function deleteWatchTopic(
  db: Database,
  config: Config,
  userId: string,
  topicId: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): { ok: true; id: string; removed: { topic: number; evidence: number; files: number; snapshotsDirRemoved: boolean }; evidenceIds: string[] } | null {
  const now = opts.now ?? new Date();
  const topic = getWatchTopicRow(db, userId, topicId);
  if (!topic) return null;
  const evidenceRows = db.query("SELECT id FROM watch_evidence WHERE topic_id = ? AND user_id = ?").all(topicId, userId) as { id: string }[];
  const files = removeWatchFiles(config, topicId);
  db.query("DELETE FROM watch_evidence WHERE topic_id = ? AND user_id = ?").run(topicId, userId);
  db.query("DELETE FROM watch_topics WHERE id = ? AND user_id = ?").run(topicId, userId);
  try {
    const { purgeDerivativesForTargets } = require("../sync/derivatives");
    purgeDerivativesForTargets(db, userId, [
      { entity: "watch_evidence", id: topicId },
      ...evidenceRows.map((r) => ({ entity: "watch_evidence", id: r.id })),
    ]);
  } catch {
    // derivative cleanup best-effort
  }
  for (const row of evidenceRows) {
    try {
      insertChange(
        db,
        userId,
        { entity: "watch_evidence", id: row.id, deleted: true, stamp: now.toISOString(), payload: { id: row.id, topicId, deleted: true, updatedAt: now.toISOString() } },
        now,
      );
    } catch {
      // ignore sync summary failure
    }
  }
  Audit.record(
    db,
    { userId, event: "watch_topic.deleted", target: topicId, meta: { evidence: evidenceRows.length, files: files.files, dirRemoved: files.removed } },
    now,
  );
  opts.metrics?.inc("watch_topics_deleted_total");
  opts.metrics?.inc("watch_evidence_deleted_total", {}, evidenceRows.length);
  return {
    ok: true,
    id: topicId,
    removed: { topic: 1, evidence: evidenceRows.length, files: files.files, snapshotsDirRemoved: files.removed },
    evidenceIds: evidenceRows.map((r) => r.id),
  };
}
