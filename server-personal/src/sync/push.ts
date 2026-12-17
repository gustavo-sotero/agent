import type { Database } from "bun:sqlite";
import type { ChangeNotifier } from "../shared/http";
import { withTransaction } from "../db/Db";
import { insertChange, maxSeqForUser, normalizePushBody, type NormalizedChange } from "./changes";
import {
  applyPreparedRoutineChange,
  prepareRoutineChange,
  type PreparedRoutineChange,
} from "../scheduler/routines";

export interface PushResult {
  changes: { id: string; seq: number; entity: string; stamp: string }[];
  cursor: number;
}

export function pushChanges(
  db: Database,
  userId: string,
  body: any,
  notifier?: ChangeNotifier,
  now: Date = new Date(),
): PushResult {
  const entries: NormalizedChange[] = normalizePushBody(body, now);
  if (entries.length === 0) {
    return { changes: [], cursor: maxSeqForUser(db, userId) };
  }
  // Validate routine mirrors before writing anything so a bad definition is a clean 422.
  const routinePrepared: { entry: NormalizedChange; prepared: PreparedRoutineChange }[] = [];
  for (const entry of entries) {
    const prepared = prepareRoutineChange(entry);
    if (prepared) routinePrepared.push({ entry, prepared });
  }
  const result = withTransaction(db, () => {
    const inserted: PushResult["changes"] = [];
    for (const entry of entries) {
      const seq = insertChange(db, userId, entry, now);
      inserted.push({ id: entry.id, seq, entity: entry.entity, stamp: entry.stamp });
    }
    for (const item of routinePrepared) {
      applyPreparedRoutineChange(db, userId, item.prepared, now);
    }
    return { changes: inserted, cursor: inserted[inserted.length - 1].seq };
  });
  notifier?.notify(userId);
  return result;
}
