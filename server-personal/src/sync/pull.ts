import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { listChanges, SYNC_BATCH_LIMIT, SYNC_MAX_WAIT_SECONDS, type SyncChangeRow } from "./changes";

export interface PullParams {
  since: number;
  entity?: string;
  wait: number;
}

export interface PullResult {
  changes: SyncChangeRow[];
  cursor: number;
}

export function parsePullParams(url: URL): PullParams {
  const rawSince = url.searchParams.get("since");
  let since = 0;
  if (rawSince !== null && rawSince.trim() !== "") {
    if (!/^\d+$/.test(rawSince.trim())) throw new HttpError(422, "validation_error", "since must be a non-negative integer");
    since = Number(rawSince.trim());
    if (!Number.isSafeInteger(since)) throw new HttpError(422, "validation_error", "since is too large");
  }

  const rawWait = url.searchParams.get("wait");
  let wait = 0;
  if (rawWait !== null && rawWait.trim() !== "") {
    if (!/^\d+$/.test(rawWait.trim())) throw new HttpError(422, "validation_error", "wait must be a non-negative integer");
    wait = Math.min(Number(rawWait.trim()), SYNC_MAX_WAIT_SECONDS);
  }

  let entity: string | undefined;
  const rawEntity = url.searchParams.get("entity");
  if (rawEntity !== null && rawEntity.trim() !== "") {
    entity = rawEntity.trim();
    if (entity.length > 64 || !/^[A-Za-z0-9_.:-]+$/.test(entity)) {
      throw new HttpError(422, "validation_error", "entity is invalid");
    }
  }

  return { since, entity, wait };
}

export function pullOnce(db: Database, userId: string, params: PullParams, now: Date = new Date()): PullResult {
  return listChanges(db, userId, {
    since: params.since,
    entity: params.entity,
    limit: SYNC_BATCH_LIMIT,
    now,
  });
}
