import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { FILE_LIMITS } from "../host/limits";

export const MAX_FILE_BYTES = FILE_LIMITS.maxFileBytes;
export const MAX_USER_BYTES = FILE_LIMITS.maxUserBytes;

export interface FileQuota {
  maxFileBytes: number;
  maxUserBytes: number;
  usedBytes: number;
  remainingBytes: number;
}

export function userUsedBytes(db: Database, userId: string): number {
  const row = db
    .query("SELECT COALESCE(SUM(size_bytes), 0) AS total FROM files WHERE user_id = ? AND deleted_at IS NULL")
    .get(userId) as { total: number };
  return Number(row?.total ?? 0);
}

export function checkFileQuota(
  db: Database,
  userId: string,
  incomingBytes: number,
  opts: { maxFileBytes?: number; maxUserBytes?: number } = {},
): FileQuota {
  const maxFileBytes = opts.maxFileBytes ?? MAX_FILE_BYTES;
  const maxUserBytes = opts.maxUserBytes ?? MAX_USER_BYTES;
  const usedBytes = userUsedBytes(db, userId);
  if (incomingBytes > maxFileBytes) {
    throw new HttpError(413, "file_too_large", `File exceeds the ${maxFileBytes} byte limit`);
  }
  if (usedBytes + incomingBytes > maxUserBytes) {
    throw new HttpError(413, "quota_exceeded", `User storage quota (${maxUserBytes} bytes) exceeded`);
  }
  return {
    maxFileBytes,
    maxUserBytes,
    usedBytes,
    remainingBytes: Math.max(0, maxUserBytes - usedBytes - incomingBytes),
  };
}
