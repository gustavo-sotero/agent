import type { Database } from "bun:sqlite";
import {
  closeSync,
  copyFileSync,
  fsyncSync,
  mkdirSync,
  openSync,
  readFileSync,
  renameSync,
  rmSync,
  unlinkSync,
  writeSync,
} from "node:fs";
import { dirname, join } from "node:path";
import { HttpError } from "../shared/http";
import { newId, randomToken } from "../shared/ids";
import { resolveConfined } from "../security/paths";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { sha256Bytes } from "./hash";
import { checkFileQuota } from "./quota";

export interface FileMeta {
  id: string;
  userId: string;
  name: string;
  mime: string | null;
  sizeBytes: number;
  sha256: string;
  createdAt: string;
  deduped?: boolean;
}

export interface FileRow {
  id: string;
  user_id: string;
  name: string;
  mime: string | null;
  size_bytes: number;
  path: string;
  sha256: string | null;
  created_at: string;
  deleted_at: string | null;
  storage_key: string | null;
}

export const SAFE_NAME_RE = /^[^\x00-\x1f/\\]+$/;

export function validateFileName(name: unknown): string {
  if (typeof name !== "string") throw new HttpError(422, "invalid_filename", "File name is required");
  const trimmed = name.trim();
  if (trimmed.length === 0 || trimmed.length > 255) throw new HttpError(422, "invalid_filename", "File name is invalid");
  if (!SAFE_NAME_RE.test(trimmed)) throw new HttpError(422, "invalid_filename", "File name contains path separators or control characters");
  if (trimmed === "." || trimmed === ".." || trimmed.includes("..")) {
    throw new HttpError(422, "invalid_filename", "File name must not contain path traversal sequences");
  }
  if (trimmed.startsWith(".")) throw new HttpError(422, "invalid_filename", "Hidden file names are not allowed");
  return trimmed;
}

function filesRoot(dataDir: string): string {
  return join(dataDir, "files");
}

function mapMeta(row: FileRow, deduped?: boolean): FileMeta {
  return {
    id: row.id,
    userId: row.user_id,
    name: row.name,
    mime: row.mime ?? null,
    sizeBytes: Number(row.size_bytes ?? 0),
    sha256: row.sha256 ?? "",
    createdAt: row.created_at,
    ...(deduped === undefined ? {} : { deduped }),
  };
}

export interface SaveFileInput {
  name: unknown;
  mime?: unknown;
  data: Uint8Array;
}

export interface SaveFileOptions {
  dataDir: string;
  now?: Date;
  maxFileBytes?: number;
  maxUserBytes?: number;
  metrics?: Metrics;
}

export function saveFile(db: Database, userId: string, input: SaveFileInput, opts: SaveFileOptions): FileMeta {
  if (!opts.dataDir) throw new HttpError(500, "storage_unconfigured", "File storage directory is not configured");
  const name = validateFileName(input.name);
  const mime =
    typeof input.mime === "string" && input.mime.trim() !== "" ? input.mime.trim().slice(0, 128) : "application/octet-stream";
  const data = input.data instanceof Uint8Array ? input.data : Buffer.from(input.data);
  const size = data.byteLength;
  const sha256 = sha256Bytes(data);
  const now = opts.now ?? new Date();
  const root = filesRoot(opts.dataDir);
  const safeUser = /^[A-Za-z0-9_-]{1,128}$/.test(userId) ? userId : sha256Bytes(userId).slice(0, 32);

  // Dedupe within the user: reuse the existing blob when sha256 matches. Check dedupe
  // before quota so identical uploads do not consume quota a second time.
  const existing = db
    .query(
      `SELECT * FROM files WHERE user_id = ? AND sha256 = ? AND deleted_at IS NULL ORDER BY created_at ASC, id ASC LIMIT 1`,
    )
    .get(userId, sha256) as FileRow | null;
  checkFileQuota(db, userId, size, {
    maxFileBytes: opts.maxFileBytes,
    maxUserBytes: opts.maxUserBytes,
    chargeBytes: existing ? 0 : size,
  });
  const id = newId("file");
  const ts = now.toISOString();
  let storageKey: string;
  let deduped = false;
  if (existing) {
    storageKey = existing.storage_key ?? existing.path;
    deduped = true;
  } else {
    storageKey = `${safeUser}/${id}/${name}`;
    const absPath = resolveConfined(root, storageKey);
    mkdirSync(dirname(absPath), { recursive: true });
    const tmpPath = `${absPath}.tmp-${randomToken(6)}`;
    let fd: number | null = null;
    try {
      fd = openSync(tmpPath, "w", 0o600);
      writeSync(fd, data);
      try {
        fsyncSync(fd);
      } catch {
        // fsync may be unsupported on some filesystems
      }
      closeSync(fd);
      fd = null;
      renameSync(tmpPath, absPath);
    } catch (err) {
      if (fd !== null) {
        try {
          closeSync(fd);
        } catch {
          // ignore
        }
      }
      try {
        unlinkSync(tmpPath);
      } catch {
        // ignore cleanup failure
      }
      throw err;
    }
  }
  db.query(
    `INSERT INTO files (id, user_id, name, mime, size_bytes, path, sha256, created_at, storage_key)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  ).run(id, userId, name, mime, size, storageKey, sha256, ts, storageKey);
  Audit.record(
    db,
    { userId, event: "file.uploaded", target: id, meta: { size, sha256Prefix: sha256.slice(0, 12), deduped } },
    now,
  );
  opts.metrics?.inc("files_uploaded_total", { deduped: String(deduped) });
  const row = db.query("SELECT * FROM files WHERE id = ?").get(id) as FileRow;
  return mapMeta(row, deduped);
}

export interface SaveFileFromTempInput {
  name: unknown;
  mime?: unknown;
  tempPath: string;
  sizeBytes: number;
  sha256: string;
}

/**
 * Saves an already-streamed temp file without loading its bytes into memory.
 * The temp path is moved into the confined blob store (or removed on dedupe).
 */
export function saveFileFromTemp(db: Database, userId: string, input: SaveFileFromTempInput, opts: SaveFileOptions): FileMeta {
  if (!opts.dataDir) throw new HttpError(500, "storage_unconfigured", "File storage directory is not configured");
  const name = validateFileName(input.name);
  const mime =
    typeof input.mime === "string" && input.mime.trim() !== "" ? input.mime.trim().slice(0, 128) : "application/octet-stream";
  const size = Number(input.sizeBytes);
  if (!Number.isFinite(size) || size < 0) throw new HttpError(422, "validation_error", "File size is invalid");
  const sha256 = typeof input.sha256 === "string" && /^[a-f0-9]{64}$/i.test(input.sha256) ? input.sha256 : "";
  if (!sha256) throw new HttpError(500, "hash_missing", "File hash is required");
  const now = opts.now ?? new Date();
  const root = filesRoot(opts.dataDir);
  const safeUser = /^[A-Za-z0-9_-]{1,128}$/.test(userId) ? userId : sha256Bytes(userId).slice(0, 32);
  const existing = db
    .query(`SELECT * FROM files WHERE user_id = ? AND sha256 = ? AND deleted_at IS NULL ORDER BY created_at ASC, id ASC LIMIT 1`)
    .get(userId, sha256) as FileRow | null;
  checkFileQuota(db, userId, size, {
    maxFileBytes: opts.maxFileBytes,
    maxUserBytes: opts.maxUserBytes,
    chargeBytes: existing ? 0 : size,
  });
  const id = newId("file");
  const ts = now.toISOString();
  let storageKey: string;
  let deduped = false;
  if (existing) {
    storageKey = existing.storage_key ?? existing.path;
    deduped = true;
    try {
      unlinkSync(input.tempPath);
    } catch {
      // temp cleanup is best effort; caller's temp dir is removed too
    }
  } else {
    storageKey = `${safeUser}/${id}/${name}`;
    const absPath = resolveConfined(root, storageKey);
    mkdirSync(dirname(absPath), { recursive: true });
    try {
      renameSync(input.tempPath, absPath);
    } catch {
      copyFileSync(input.tempPath, absPath);
      try {
        unlinkSync(input.tempPath);
      } catch {
        // ignore temp cleanup
      }
    }
    try {
      const fd = openSync(absPath, "r+");
      try {
        fsyncSync(fd);
      } finally {
        closeSync(fd);
      }
    } catch {
      // fsync may be unsupported on some filesystems
    }
  }
  db.query(
    `INSERT INTO files (id, user_id, name, mime, size_bytes, path, sha256, created_at, storage_key)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  ).run(id, userId, name, mime, size, storageKey, sha256, ts, storageKey);
  Audit.record(
    db,
    { userId, event: "file.uploaded", target: id, meta: { size, sha256Prefix: sha256.slice(0, 12), deduped } },
    now,
  );
  opts.metrics?.inc("files_uploaded_total", { deduped: String(deduped) });
  const row = db.query("SELECT * FROM files WHERE id = ?").get(id) as FileRow;
  return mapMeta(row, deduped);
}

export function getFileRow(db: Database, userId: string, id: string): FileRow | null {
  return (
    (db.query("SELECT * FROM files WHERE id = ? AND user_id = ? AND deleted_at IS NULL").get(id, userId) as FileRow | null) ??
    null
  );
}

/**
 * Gives a consumer (e.g. meeting media) its own file metadata row referencing the same
 * deduped blob. Deleting the reference never removes another owner's row or blob while
 * any file row still points at the storage key.
 */
export function cloneFileReference(
  db: Database,
  userId: string,
  fileId: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): FileMeta {
  const source = getFileRow(db, userId, fileId);
  if (!source) throw new HttpError(404, "file_not_found", "File not found");
  const now = opts.now ?? new Date();
  const id = newId("file");
  const storageKey = source.storage_key ?? source.path;
  db.query(
    `INSERT INTO files (id, user_id, name, mime, size_bytes, path, sha256, created_at, storage_key)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  ).run(id, userId, source.name, source.mime ?? null, Number(source.size_bytes ?? 0), storageKey, source.sha256 ?? "", now.toISOString(), storageKey);
  Audit.record(db, { userId, event: "file.referenced", target: id, meta: { sourceFileId: source.id, size: Number(source.size_bytes ?? 0) } }, now);
  opts.metrics?.inc("files_referenced_total");
  const row = db.query("SELECT * FROM files WHERE id = ?").get(id) as FileRow;
  return mapMeta(row);
}

export function getFileMeta(db: Database, userId: string, id: string): FileMeta | null {
  const row = getFileRow(db, userId, id);
  return row ? mapMeta(row) : null;
}

export function listFiles(db: Database, userId: string): FileMeta[] {
  const rows = db
    .query("SELECT * FROM files WHERE user_id = ? AND deleted_at IS NULL ORDER BY created_at DESC, id DESC")
    .all(userId) as FileRow[];
  return rows.map((r) => mapMeta(r));
}

export interface FileContent {
  meta: FileMeta;
  data: Buffer;
}

export function readFileContent(db: Database, userId: string, id: string, dataDir: string): FileContent | null {
  const row = getFileRow(db, userId, id);
  if (!row) return null;
  const storageKey = row.storage_key ?? row.path;
  const absPath = resolveConfined(filesRoot(dataDir), storageKey);
  let data: Buffer;
  try {
    data = readFileSync(absPath);
  } catch {
    throw new HttpError(404, "file_content_missing", "File content is missing");
  }
  return { meta: mapMeta(row), data };
}

export interface DeleteFileResult {
  ok: true;
  id: string;
  blobRemoved: boolean;
}

export function deleteFile(
  db: Database,
  userId: string,
  id: string,
  dataDir: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): DeleteFileResult | null {
  const row = getFileRow(db, userId, id);
  if (!row) return null;
  const storageKey = row.storage_key ?? row.path;
  db.query("DELETE FROM files WHERE id = ? AND user_id = ?").run(id, userId);
  const remaining = db
    .query("SELECT COUNT(*) AS n FROM files WHERE user_id = ? AND COALESCE(storage_key, path) = ? AND deleted_at IS NULL")
    .get(userId, storageKey) as { n: number };
  let blobRemoved = false;
  if (Number(remaining?.n ?? 0) === 0) {
    try {
      const absPath = resolveConfined(filesRoot(dataDir), storageKey);
      unlinkSync(absPath);
      blobRemoved = true;
      rmSync(dirname(absPath), { recursive: false });
    } catch {
      // Blob may already be gone; deletion is still complete.
      blobRemoved = true;
    }
  }
  Audit.record(
    db,
    { userId, event: "file.deleted", target: id, meta: { blobRemoved } },
    opts.now ?? new Date(),
  );
  opts.metrics?.inc("files_deleted_total");
  return { ok: true, id, blobRemoved };
}
