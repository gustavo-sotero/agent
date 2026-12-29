import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { deleteFile } from "../files/store";
import { getLibraryItemRow, libraryItemView, recordLibrarySync, type LibraryItemRow, type LibraryItemView } from "./items";
import { deleteChunksForItem } from "./chunks";
import { insertChange } from "../sync/changes";

export interface DeleteLibraryOptions {
  now?: Date;
  metrics?: Metrics;
  /** Test hook to simulate blob/derivative deletion failure and pendingDelete retries. */
  failBlobDelete?: boolean;
  /** Mail rows currently being deleted in the same operation (excluded from reference checks). */
  fileReferenceExclusions?: { mailThreadId?: string; mailMessageIds?: Set<string> };
}

export interface DeleteLibraryResult {
  ok: boolean;
  id: string;
  deleted: boolean;
  pendingDelete: boolean;
  removed?: { chunks: number; derivatives: number; shares: number; blobRemoved: boolean };
  retryable?: boolean;
}

export function deleteLibraryItem(
  db: Database,
  config: Config,
  userId: string,
  itemId: string,
  opts: DeleteLibraryOptions = {},
): DeleteLibraryResult {
  const now = opts.now ?? new Date();
  const item = db.query("SELECT * FROM library_items WHERE id = ? AND user_id = ?").get(itemId, userId) as LibraryItemRow | null;
  if (!item || item.deleted_at) {
    return { ok: false, id: itemId, deleted: false, pendingDelete: false };
  }
  // Phase 1: metadata tombstone so retries always know derivatives need cleanup.
  db.query("UPDATE library_items SET pending_delete = 1, updated_at = ? WHERE id = ? AND user_id = ?").run(
    now.toISOString(),
    itemId,
    userId,
  );
  try {
    const chunks = deleteChunksForItem(db, userId, itemId);
    const derivatives = db.query("DELETE FROM library_derivatives WHERE user_id = ? AND item_id = ?").run(userId, itemId).changes;
    const shares = db.query("DELETE FROM library_shares WHERE user_id = ? AND item_id = ?").run(userId, itemId).changes;
    // Purge any page share links pointing at the underlying file.
    if (item.file_id) {
      db.query("DELETE FROM share_links WHERE user_id = ? AND file_id = ?").run(userId, item.file_id);
    }
    let blobRemoved = true;
    if (opts.failBlobDelete) throw new Error("blob_delete_failed");
    if (item.file_id) {
      const { isFileReferencedElsewhere } = require("../files/refs");
      const referencedElsewhere = isFileReferencedElsewhere(db, userId, item.file_id, {
        excludeLibraryItemIds: new Set([itemId]),
        excludeMailThreadId: opts.fileReferenceExclusions?.mailThreadId,
        excludeMailMessageIds: opts.fileReferenceExclusions?.mailMessageIds,
      });
      if (referencedElsewhere) {
        // Another owner (mail attachment/meeting/room) still shares this file row; keep it.
        blobRemoved = false;
      } else {
        const res = deleteFile(db, userId, item.file_id, config.dataDir, { now, metrics: opts.metrics });
        blobRemoved = Boolean(res);
      }
    }
    // Phase 2: all derivatives and blobs removed -> remove item row and emit deletion sync.
    db.query("DELETE FROM library_items WHERE id = ? AND user_id = ?").run(itemId, userId);
    try {
      insertChange(
        db,
        userId,
        { entity: "library_item", id: itemId, deleted: true, stamp: now.toISOString(), payload: { id: itemId, deleted: true, updatedAt: now.toISOString() } },
        now,
      );
    } catch {
      // sync summary best-effort
    }
    try {
      const { purgeDerivativesForTargets } = require("../sync/derivatives");
      purgeDerivativesForTargets(db, userId, [{ entity: "library_item", id: itemId }]);
    } catch {
      // derivative cleanup best-effort
    }
    try {
      const { forgetGuardianBySource } = require("../guardian/confirm");
      forgetGuardianBySource(db, userId, "library", itemId, now);
    } catch {
      // guardian tables may be absent in isolated tests
    }
    Audit.record(
      db,
      { userId, event: "library.item_deleted", target: itemId, meta: { chunks, derivatives, shares, blobRemoved } },
      now,
    );
    opts.metrics?.inc("library_items_deleted_total");
    return { ok: true, id: itemId, deleted: true, pendingDelete: false, removed: { chunks, derivatives, shares, blobRemoved } };
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    db.query("UPDATE library_items SET status = 'pending_delete', pending_delete = 1, error = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(
      message.slice(0, 200),
      now.toISOString(),
      itemId,
      userId,
    );
    Audit.record(
      db,
      { userId, event: "library.item_pending_delete", target: itemId, meta: { error: message.slice(0, 120) } },
      now,
    );
    opts.metrics?.inc("library_delete_pending_total");
    return { ok: false, id: itemId, deleted: false, pendingDelete: true, retryable: true };
  }
}

export function retryPendingLibraryDeletes(
  db: Database,
  config: Config,
  userId?: string,
  opts: DeleteLibraryOptions = {},
): { retried: number; deleted: number; stillPending: number } {
  const rows = userId
    ? (db.query("SELECT id, user_id FROM library_items WHERE pending_delete = 1 AND user_id = ?").all(userId) as { id: string; user_id: string }[])
    : (db.query("SELECT id, user_id FROM library_items WHERE pending_delete = 1").all() as { id: string; user_id: string }[]);
  let deleted = 0;
  let stillPending = 0;
  for (const row of rows) {
    const res = deleteLibraryItem(db, config, row.user_id, row.id, opts);
    if (res.deleted) deleted += 1;
    else if (res.pendingDelete) stillPending += 1;
  }
  return { retried: rows.length, deleted, stillPending };
}

export function purgeLibraryByOrigin(
  db: Database,
  config: Config,
  userId: string,
  origin: string,
  opts: DeleteLibraryOptions = {},
): { origin: string; purged: number; pending: number; ids: string[] } {
  const rows = db
    .query("SELECT id FROM library_items WHERE user_id = ? AND origin = ? AND deleted_at IS NULL")
    .all(userId, origin) as { id: string }[];
  const ids: string[] = [];
  let purged = 0;
  let pending = 0;
  for (const row of rows) {
    const res = deleteLibraryItem(db, config, userId, row.id, opts);
    if (res.deleted) {
      purged += 1;
      ids.push(row.id);
    } else if (res.pendingDelete) pending += 1;
  }
  return { origin, purged, pending, ids };
}

export function libraryUsage(db: Database, userId: string): {
  items: number;
  bytes: number;
  quotaBytes: number;
  byOrigin: Record<string, { items: number; bytes: number }>;
  retention: { shareLinkTtlSeconds: number; purgeByOrigin: string };
} {
  const rows = db
    .query("SELECT origin, COUNT(*) AS n, COALESCE(SUM(size_bytes),0) AS bytes FROM library_items WHERE user_id = ? AND deleted_at IS NULL GROUP BY origin")
    .all(userId) as { origin: string; n: number; bytes: number }[];
  const byOrigin: Record<string, { items: number; bytes: number }> = {};
  let items = 0;
  let bytes = 0;
  for (const row of rows) {
    byOrigin[row.origin] = { items: Number(row.n), bytes: Number(row.bytes) };
    items += Number(row.n);
    bytes += Number(row.bytes);
  }
  return {
    items,
    bytes,
    quotaBytes: 5 * 1024 * 1024 * 1024,
    byOrigin,
    retention: { shareLinkTtlSeconds: 7 * 24 * 60 * 60, purgeByOrigin: "POST /v1/library/purge" },
  };
}

export function getLibraryItemView(db: Database, userId: string, id: string): LibraryItemView | null {
  const item = getLibraryItemRow(db, userId, id);
  return item ? libraryItemView(item) : null;
}
