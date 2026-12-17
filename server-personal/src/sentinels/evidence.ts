import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { newId, sha256Hex } from "../shared/ids";
import type { Metrics } from "../observability/metrics";
import { insertChange } from "../sync/changes";

export interface WatchCitation {
  source: string;
  url: string;
  time: string;
  sha256: string;
  digest: string;
}

export interface WatchEvidenceView {
  id: string;
  topicId: string;
  sourceUrl: string;
  contentSha256: string;
  changed: boolean;
  relevant: boolean;
  relevance: number;
  threshold: number;
  snapshotPath: string | null;
  snapshotDigest: string | null;
  citations: any[];
  summary: string | null;
  fired: boolean;
  capturedAt: string;
  createdAt: string;
}

function parseJson<T>(text: string | null | undefined, fallback: T): T {
  if (!text) return fallback;
  try {
    return JSON.parse(text) as T;
  } catch {
    return fallback;
  }
}

export function evidenceView(row: any): WatchEvidenceView {
  const citations = parseJson<any[]>(row.citations_json, []);
  return {
    id: row.id,
    topicId: row.topic_id,
    sourceUrl: row.source_url,
    contentSha256: row.content_sha256,
    changed: Boolean(row.changed),
    relevant: Boolean(row.relevant),
    relevance: Number(row.relevance ?? 0),
    threshold: Number(row.threshold ?? 0),
    snapshotPath: row.snapshot_path ?? null,
    snapshotDigest: row.snapshot_digest ?? null,
    citations: Array.isArray(citations)
      ? citations.map((c) => ({
          source: c.source,
          url: c.url ?? (typeof c.source === "string" && /^https?:\/\//i.test(c.source) ? c.source : undefined),
          time: c.time,
          sha256: c.sha256,
          digest: c.digest,
        }))
      : [],
    summary: row.summary ?? null,
    fired: Boolean(row.fired),
    capturedAt: row.captured_at,
    createdAt: row.created_at,
  };
}

export function listEvidence(db: Database, userId: string, topicId: string, opts: { limit?: number } = {}): WatchEvidenceView[] {
  const topic = db.query("SELECT id FROM watch_topics WHERE id = ? AND user_id = ?").get(topicId, userId);
  if (!topic) throw new HttpError(404, "watch_topic_not_found", "Watch topic not found");
  const limit = Math.max(1, Math.min(500, opts.limit ?? 200));
  return (
    db.query("SELECT * FROM watch_evidence WHERE user_id = ? AND topic_id = ? ORDER BY captured_at DESC, id DESC LIMIT ?").all(userId, topicId, limit) as any[]
  ).map(evidenceView);
}

export function getEvidenceRow(db: Database, userId: string, id: string): any | null {
  return (db.query("SELECT * FROM watch_evidence WHERE id = ? AND user_id = ?").get(id, userId) as any) ?? null;
}

export interface InsertEvidenceInput {
  topicId: string;
  sourceUrl: string;
  contentSha256: string;
  changed: boolean;
  relevant?: boolean;
  relevance?: number;
  threshold?: number;
  snapshotPath: string | null;
  snapshotDigest: string | null;
  citations: WatchCitation[];
  summary?: string | null;
  capturedAt: string;
  now: Date;
  metrics?: Metrics;
}

export function insertEvidence(
  db: Database,
  userId: string,
  input: InsertEvidenceInput,
): { evidence: WatchEvidenceView; duplicate: boolean } {
  const dedupeKey = sha256Hex(`${input.sourceUrl}\n${input.contentSha256}`);
  const existing = db
    .query("SELECT * FROM watch_evidence WHERE topic_id = ? AND dedupe_key = ?")
    .get(input.topicId, dedupeKey) as any;
  if (existing) return { evidence: evidenceView(existing), duplicate: true };
  const id = newId("wev");
  const ts = input.now.toISOString();
  db.query(
    `INSERT INTO watch_evidence (id, user_id, topic_id, dedupe_key, source_url, content_sha256, changed, relevant, relevance, threshold,
       snapshot_path, snapshot_digest, citations_json, summary, fired, captured_at, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)`,
  ).run(
    id,
    userId,
    input.topicId,
    dedupeKey,
    input.sourceUrl,
    input.contentSha256,
    input.changed ? 1 : 0,
    input.relevant ? 1 : 0,
    input.relevance ?? 0,
    input.threshold ?? 0,
    input.snapshotPath,
    input.snapshotDigest,
    JSON.stringify(input.citations),
    input.summary ?? null,
    input.capturedAt,
    ts,
  );
  const row = db.query("SELECT * FROM watch_evidence WHERE id = ?").get(id) as any;
  const view = evidenceView(row);
  try {
    insertChange(
      db,
      userId,
      {
        entity: "watch_evidence",
        id,
        deleted: false,
        stamp: input.capturedAt,
        payload: { id, topicId: input.topicId, changed: Boolean(input.changed), citations: view.citations, updatedAt: ts },
      },
      input.now,
    );
  } catch {
    // sync summary best-effort
  }
  input.metrics?.inc("watch_evidence_total", { changed: String(input.changed) });
  return { evidence: view, duplicate: false };
}
