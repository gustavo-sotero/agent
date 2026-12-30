import type { Database } from "bun:sqlite";
import type { ChangeNotifier } from "../shared/http";
import { HttpError } from "../shared/http";
import { sha256Hex } from "../shared/ids";
import { withTransaction } from "../db/Db";
import { canonicalJson, insertChange, maxSeqForUser, normalizePushBody, parsePayload, serializePayload, type NormalizedChange } from "./changes";
import type { Metrics } from "../observability/metrics";
import { emitOutboundWebhookEvent } from "../webhooks/outbound";
import {
  applyPreparedRoutineChange,
  prepareRoutineChange,
  type PreparedRoutineChange,
} from "../scheduler/routines";

export interface PushChangeResult {
  id: string;
  seq: number;
  entity: string;
  stamp: string;
}

export interface PushResult {
  changes: PushChangeResult[];
  applied: PushChangeResult[];
  cursor: number;
  replayed: boolean;
}

export interface PushOptions {
  idempotencyKey?: string;
  now?: Date;
  metrics?: Metrics;
}

function normalizeIdempotencyKey(value: unknown): string | undefined {
  if (typeof value !== "string") return undefined;
  const trimmed = value.trim();
  if (!trimmed) return undefined;
  if (trimmed.length > 256) throw new HttpError(422, "validation_error", "Idempotency-Key is too long (max 256 chars)");
  return trimmed;
}

function parsePushArgs(
  notifierOrKey?: ChangeNotifier | string | null,
  nowOrOpts?: Date | PushOptions,
  maybeOpts?: PushOptions,
): { notifier?: ChangeNotifier; idempotencyKey?: string; now: Date; metrics?: Metrics } {
  let notifier: ChangeNotifier | undefined;
  let idempotencyKey: string | undefined;
  let now = new Date();
  let metrics: Metrics | undefined;
  if (typeof notifierOrKey === "string") {
    idempotencyKey = normalizeIdempotencyKey(notifierOrKey);
    if (nowOrOpts instanceof Date) now = nowOrOpts;
    else if (nowOrOpts) {
      now = nowOrOpts.now ?? now;
      metrics = nowOrOpts.metrics;
    }
    if (maybeOpts) {
      idempotencyKey = normalizeIdempotencyKey(maybeOpts.idempotencyKey) ?? idempotencyKey;
      metrics = maybeOpts.metrics ?? metrics;
    }
  } else {
    notifier = notifierOrKey ?? undefined;
    if (nowOrOpts instanceof Date) {
      now = nowOrOpts;
    } else if (nowOrOpts) {
      now = nowOrOpts.now ?? now;
      idempotencyKey = normalizeIdempotencyKey(nowOrOpts.idempotencyKey);
      metrics = nowOrOpts.metrics;
    }
    if (maybeOpts) {
      now = maybeOpts.now ?? now;
      idempotencyKey = normalizeIdempotencyKey(maybeOpts.idempotencyKey) ?? idempotencyKey;
      metrics = maybeOpts.metrics ?? metrics;
    }
  }
  return { notifier, idempotencyKey, now, metrics };
}

function collapseDuplicateChanges(entries: NormalizedChange[]): NormalizedChange[] {
  const out: NormalizedChange[] = [];
  const indexByKey = new Map<string, number>();
  for (const entry of entries) {
    const fallback = `${entry.entity}:${entry.id}:${entry.stamp}:${sha256Hex(canonicalJson(entry.payload))}`;
    const normalized: NormalizedChange = { ...entry, dedupeKey: entry.dedupeKey || fallback };
    const key = `${entry.entity}\u0000${entry.id}`;
    const existing = indexByKey.get(key);
    if (existing === undefined) {
      indexByKey.set(key, out.length);
      out.push(normalized);
    } else {
      out[existing] = normalized;
    }
  }
  return out;
}

export function pushChanges(
  db: Database,
  userId: string,
  body: any,
  notifierOrKey?: ChangeNotifier | string | null,
  nowOrOpts?: Date | PushOptions,
  maybeOpts?: PushOptions,
): PushResult {
  const { notifier, idempotencyKey, now, metrics } = parsePushArgs(notifierOrKey, nowOrOpts, maybeOpts);
  const entries = collapseDuplicateChanges(normalizePushBody(body, now));
  const payloadHash = sha256Hex(canonicalJson(body ?? {}));

  // Validate routine mirrors before writing anything so a bad definition is a clean 422.
  const routinePrepared = new Map<NormalizedChange, PreparedRoutineChange>();
  for (const entry of entries) {
    const prepared = prepareRoutineChange(entry);
    if (prepared) routinePrepared.set(entry, prepared);
  }

  const outcome = withTransaction(db, () => {
    if (idempotencyKey) {
      const prior = db
        .query("SELECT payload_hash, response_json FROM sync_push_idempotency WHERE user_id = ? AND idempotency_key = ?")
        .get(userId, idempotencyKey) as { payload_hash: string; response_json: string } | null;
      if (prior) {
        if (prior.payload_hash !== payloadHash) {
          throw new HttpError(409, "idempotency_conflict", "Idempotency-Key was already used with a different payload");
        }
        let stored: PushResult;
        try {
          stored = JSON.parse(prior.response_json) as PushResult;
        } catch {
          stored = { changes: [], applied: [], cursor: maxSeqForUser(db, userId), replayed: true };
        }
        const replayed: PushResult = {
          changes: stored.changes ?? stored.applied ?? [],
          applied: stored.applied ?? stored.changes ?? [],
          cursor: Number(stored.cursor ?? 0),
          replayed: true,
        };
        return { result: replayed, replayed: true, insertedAny: false };
      }
    }

    const inserted: PushChangeResult[] = [];
    const preparedToApply: PreparedRoutineChange[] = [];
    let replayedAny = false;
    let insertedAny = false;
    for (const entry of entries) {
      let existing = db
        .query(
          "SELECT seq, id, deleted, stamp, payload FROM sync_changes WHERE user_id = ? AND entity = ? AND dedupe_key = ? LIMIT 1",
        )
        .get(userId, entry.entity, entry.dedupeKey ?? null) as
        | { seq: number; id: string; deleted: number; stamp: string; payload: string }
        | null;
      // Migration 015 backfilled legacy rows as row:<seq>; match a retry of such a row by its
      // logical content instead of creating a duplicate.
      if (!existing) {
        const legacy = db
          .query(
            "SELECT seq, id, deleted, stamp, payload, dedupe_key FROM sync_changes WHERE user_id = ? AND entity = ? AND id = ? ORDER BY seq ASC",
          )
          .all(userId, entry.entity, entry.id) as {
          seq: number;
          id: string;
          deleted: number;
          stamp: string;
          payload: string;
          dedupe_key: string | null;
        }[];
        existing =
          legacy.find(
            (row) =>
              Boolean(row.deleted) === entry.deleted &&
              row.stamp === entry.stamp &&
              canonicalJson(parsePayload(row.payload)) === canonicalJson(entry.payload),
          ) ?? null;
        if (existing && (existing as any).dedupe_key?.startsWith("row:")) {
          try {
            db.query("UPDATE sync_changes SET dedupe_key = ? WHERE seq = ? AND user_id = ?").run(
              entry.dedupeKey ?? null,
              existing.seq,
              userId,
            );
          } catch {
            // A newer row already owns this key; treat the existing row as the replay.
          }
        }
      }
      if (existing) {
        const existingObj = existing as any;
        const same =
          existingObj.id === entry.id &&
          Boolean(existingObj.deleted) === entry.deleted &&
          existingObj.stamp === entry.stamp &&
          canonicalJson(parsePayload(existingObj.payload)) === canonicalJson(entry.payload);
        if (!same) {
          throw new HttpError(409, "idempotency_conflict", "dedupeKey was already used for a different change");
        }
        inserted.push({ id: entry.id, seq: Number(existingObj.seq), entity: entry.entity, stamp: entry.stamp });
        replayedAny = true;
        continue;
      }
      const seq = insertChange(db, userId, entry, now);
      inserted.push({ id: entry.id, seq, entity: entry.entity, stamp: entry.stamp });
      insertedAny = true;
      const prepared = routinePrepared.get(entry);
      if (prepared) preparedToApply.push(prepared);
    }
    for (const prepared of preparedToApply) {
      applyPreparedRoutineChange(db, userId, prepared, now);
    }
    const cursor =
      inserted.length > 0 ? Math.max(...inserted.map((c) => c.seq)) : maxSeqForUser(db, userId);
    const result: PushResult = {
      changes: inserted,
      applied: inserted,
      cursor,
      replayed: replayedAny,
    };
    if (idempotencyKey) {
      db.query(
        "INSERT INTO sync_push_idempotency (user_id, idempotency_key, payload_hash, response_json, created_at) VALUES (?, ?, ?, ?, ?)",
      ).run(userId, idempotencyKey, payloadHash, JSON.stringify(result), now.toISOString());
    }
    return { result, replayed: false, insertedAny };
  });

  if (outcome.result.replayed) {
    metrics?.inc("sync_replays_total");
  }
  if (outcome.insertedAny) {
    notifier?.notify(userId);
    try {
      const entities = [...new Set(outcome.result.changes.map((c) => c.entity))];
      emitOutboundWebhookEvent(
        db,
        userId,
        "sync.push",
        { entities, count: outcome.result.changes.length, cursor: outcome.result.cursor },
        {
          now,
          metrics,
          deliveryId: idempotencyKey
            ? `sync:${idempotencyKey}`
            : `sync:${sha256Hex(JSON.stringify(outcome.result.changes))}`,
        },
      );
    } catch {
      // outbound fan-out must never fail sync acceptance
    }
  }
  return outcome.result;
}
