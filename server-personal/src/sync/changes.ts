import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { nowIso, sha256Hex } from "../shared/ids";

export const SYNC_BATCH_LIMIT = 200;
export const SYNC_MAX_WAIT_SECONDS = 25;
const MAX_ENTRIES_PER_PUSH = 1000;
const ENTITY_RE = /^[A-Za-z0-9_.:-]+$/;
const MAX_PAYLOAD_BYTES = 512 * 1024;

export interface NormalizedChange {
  entity: string;
  id: string;
  deleted: boolean;
  stamp: string;
  payload: unknown;
  /** Caller-supplied per-change idempotency key (migration 015); fallback is computed at push time. */
  dedupeKey?: string | null;
}

export interface SyncChangeRow {
  seq: number;
  id: string;
  entity: string;
  deleted: boolean;
  stamp: string;
  payload: unknown;
}

export function serializePayload(payload: unknown): string {
  const text = JSON.stringify(payload);
  return text === undefined ? "null" : text;
}

/** Key-order independent JSON used for idempotency/dedupe comparisons. */
export function canonicalJson(value: unknown): string {
  if (value === null || typeof value !== "object") return JSON.stringify(value);
  if (Array.isArray(value)) return `[${value.map((v) => canonicalJson(v)).join(",")}]`;
  const obj = value as Record<string, unknown>;
  return `{${Object.keys(obj)
    .sort()
    .map((key) => `${JSON.stringify(key)}:${canonicalJson(obj[key])}`)
    .join(",")}}`;
}

export function parsePayload(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}

function validation(message: string): HttpError {
  return new HttpError(422, "validation_error", message);
}

function normalizeEntity(value: unknown, fallback?: unknown): string {
  const raw = value !== undefined ? value : fallback;
  if (typeof raw !== "string" || raw.trim() === "") throw validation("entity is required");
  const entity = raw.trim();
  if (entity.length > 64 || !ENTITY_RE.test(entity)) throw validation("entity is invalid");
  return entity;
}

function normalizeId(value: unknown): string {
  if (typeof value !== "string" || value.trim() === "") throw validation("id is required");
  const id = value.trim();
  if (id.length > 256) throw validation("id is too long");
  return id;
}

function normalizeStamp(value: unknown, now: Date): string {
  if (value === undefined || value === null) return nowIso(now);
  if (typeof value !== "string" || value.trim() === "" || value.length > 64) throw validation("stamp is invalid");
  return value.trim();
}

function normalizeDeleted(value: unknown): boolean {
  if (value === undefined) return false;
  if (typeof value !== "boolean") throw validation("deleted must be a boolean");
  return value;
}

function normalizePayload(value: unknown): unknown {
  const payload = value === undefined ? {} : value;
  const serialized = serializePayload(payload);
  if (Buffer.byteLength(serialized, "utf8") > MAX_PAYLOAD_BYTES) {
    throw new HttpError(413, "payload_too_large", "Change payload is too large");
  }
  return payload;
}

function normalizeEntry(item: any, defaultEntity: unknown, now: Date): NormalizedChange {
  if (!item || typeof item !== "object" || Array.isArray(item)) throw validation("change must be an object");
  const entity = normalizeEntity(item.entity, defaultEntity);
  const payload = normalizePayload(item.payload);
  let rawId = item.id;
  // sync_push_command_result shape omits id and identifies command results via payload.commandId.
  if (
    (rawId === undefined || rawId === null || rawId === "") &&
    entity === "command_result" &&
    payload &&
    typeof payload === "object" &&
    typeof (payload as any).commandId === "string"
  ) {
    rawId = `command_result_${(payload as any).commandId}`;
  }
  let dedupeKey: string | null = null;
  if (item.dedupeKey !== undefined && item.dedupeKey !== null && item.dedupeKey !== "") {
    if (typeof item.dedupeKey !== "string" || item.dedupeKey.trim().length === 0 || item.dedupeKey.length > 256) {
      throw validation("dedupeKey must be a non-empty string up to 256 chars");
    }
    dedupeKey = item.dedupeKey.trim();
  }
  return {
    entity,
    id: normalizeId(rawId),
    deleted: normalizeDeleted(item.deleted),
    stamp: normalizeStamp(item.stamp, now),
    payload,
    dedupeKey,
  };
}

/**
 * Accepts the Phase A shapes:
 *   {changes:[{entity,id,deleted,stamp,payload}], device?}
 *   {entity, entries:[{id,deleted?,stamp?,payload}]}
 *   {entity, id, payload, deleted?, stamp?}
 */
export function normalizePushBody(body: any, now: Date = new Date()): NormalizedChange[] {
  if (!body || typeof body !== "object" || Array.isArray(body)) throw validation("Request body must be a JSON object");
  let rawEntries: any[];
  let defaultEntity: unknown = body.entity;
  if (Array.isArray(body.changes)) {
    rawEntries = body.changes;
  } else if (Array.isArray(body.entries)) {
    rawEntries = body.entries;
  } else if (body.entity !== undefined && (body.id !== undefined || body.payload !== undefined)) {
    rawEntries = [body];
  } else {
    throw validation("Expected changes, entries or a single entity/id/payload change");
  }
  if (rawEntries.length > MAX_ENTRIES_PER_PUSH) {
    throw new HttpError(413, "payload_too_large", `At most ${MAX_ENTRIES_PER_PUSH} changes per push`);
  }
  return rawEntries.map((item) => normalizeEntry(item, defaultEntity, now));
}

export function maxSeqForUser(db: Database, userId: string): number {
  const row = db.query("SELECT COALESCE(MAX(seq), 0) AS v FROM sync_changes WHERE user_id = ?").get(userId) as { v: number };
  return row?.v ?? 0;
}

export function listChanges(
  db: Database,
  userId: string,
  opts: { since: number; entity?: string; limit?: number },
): { changes: SyncChangeRow[]; cursor: number } {
  const limit = Math.max(1, Math.min(opts.limit ?? SYNC_BATCH_LIMIT, SYNC_BATCH_LIMIT));
  const params: (string | number)[] = [userId, opts.since];
  let sql =
    "SELECT seq, id, entity, deleted, stamp, payload FROM sync_changes WHERE user_id = ? AND seq > ?";
  if (opts.entity) {
    sql += " AND entity = ?";
    params.push(opts.entity);
  }
  sql += " ORDER BY seq ASC LIMIT ?";
  params.push(limit);
  const rows = db.query(sql).all(...params) as any[];
  const changes: SyncChangeRow[] = rows.map((r) => ({
    seq: Number(r.seq),
    id: r.id,
    entity: r.entity,
    deleted: Boolean(r.deleted),
    stamp: r.stamp,
    payload: parsePayload(r.payload),
  }));
  const cursor = changes.length > 0 ? changes[changes.length - 1].seq : opts.since;
  return { changes, cursor };
}

export function insertChange(db: Database, userId: string, change: NormalizedChange, now: Date = new Date()): number {
  const res = db
    .query(
      "INSERT INTO sync_changes (user_id, entity, id, deleted, stamp, payload, dedupe_key, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
    )
    .run(
      userId,
      change.entity,
      change.id,
      change.deleted ? 1 : 0,
      change.stamp,
      serializePayload(change.payload),
      change.dedupeKey ??
        `${change.entity}:${change.id}:${change.stamp}:${sha256Hex(canonicalJson(change.payload))}`,
      nowIso(now),
    );
  return Number(res.lastInsertRowid);
}

export function deleteOldChanges(db: Database, olderThan: Date): number {
  const res = db.query("DELETE FROM sync_changes WHERE created_at < ?").run(olderThan.toISOString());
  return res.changes;
}
