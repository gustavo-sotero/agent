import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { processLibraryItem, type ProcessLibraryOptions } from "./ingest";
import type { LibraryItemView } from "./items";
import { getLibraryItemRow } from "./items";

export interface LibraryJobPayload {
  libraryItemId?: string;
  itemId?: string;
}

export async function runLibraryIndexJob(
  db: Database,
  config: Config,
  userId: string,
  payload: LibraryJobPayload,
  opts: ProcessLibraryOptions = {},
): Promise<LibraryItemView> {
  const itemId = payload.libraryItemId ?? payload.itemId;
  if (!itemId) throw new Error("libraryItemId is required");
  const row = getLibraryItemRow(db, userId, itemId);
  if (!row) throw new Error("library_item_not_found");
  return processLibraryItem(db, config, userId, itemId, opts);
}

/** Retries every item stuck in pending/failed/pending_delete state for the owner. */
export async function retryLibraryItems(
  db: Database,
  config: Config,
  userId: string,
  opts: ProcessLibraryOptions = {},
): Promise<{ processed: number; ready: number; failed: number }> {
  const rows = db
    .query("SELECT id FROM library_items WHERE user_id = ? AND status IN ('pending','failed') AND deleted_at IS NULL")
    .all(userId) as { id: string }[];
  let ready = 0;
  let failed = 0;
  for (const row of rows) {
    const item = await processLibraryItem(db, config, userId, row.id, opts);
    if (item.status === "ready") ready += 1;
    else failed += 1;
  }
  return { processed: rows.length, ready, failed };
}
