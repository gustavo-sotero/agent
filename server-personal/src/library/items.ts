import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import type { Config } from "../shared/config";
import { validateFileName, saveFile, getFileRow, readFileContent } from "../files/store";
import { sha256Bytes } from "../files/hash";
import { insertChange } from "../sync/changes";
import { cryptoSecretFor, decryptString, encryptString } from "../security/crypto";

export const LIBRARY_ORIGINS = ["email", "upload", "meeting", "camera", "page"] as const;
export type LibraryOrigin = (typeof LIBRARY_ORIGINS)[number];

export interface LibraryItemView {
  id: string;
  title: string;
  origin: string;
  mime: string | null;
  sizeBytes: number;
  sha256: string;
  fileId: string | null;
  sensitive: boolean;
  encrypted: boolean;
  status: string;
  error: string | null;
  retries: number;
  chunks: number;
  engine: string | null;
  pendingDelete: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface LibraryItemRow {
  id: string;
  user_id: string;
  title: string;
  origin: string;
  mime: string | null;
  size_bytes: number;
  sha256: string;
  file_id: string | null;
  sensitive: number;
  encrypted: number;
  status: string;
  error: string | null;
  retries: number;
  chunks_count: number;
  engine: string | null;
  pending_delete: number;
  deleted_at: string | null;
  created_at: string;
  updated_at: string;
}

export function libraryItemView(row: LibraryItemRow): LibraryItemView {
  return {
    id: row.id,
    title: row.title,
    origin: row.origin,
    mime: row.mime ?? null,
    sizeBytes: Number(row.size_bytes ?? 0),
    sha256: row.sha256,
    fileId: row.file_id ?? null,
    sensitive: Boolean(row.sensitive),
    encrypted: Boolean(row.encrypted),
    status: row.status,
    error: row.error ?? null,
    retries: Number(row.retries ?? 0),
    chunks: Number(row.chunks_count ?? 0),
    engine: row.engine ?? null,
    pendingDelete: Boolean(row.pending_delete),
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function getLibraryItemRow(db: Database, userId: string, id: string): LibraryItemRow | null {
  return (
    (db.query("SELECT * FROM library_items WHERE id = ? AND user_id = ? AND deleted_at IS NULL").get(id, userId) as LibraryItemRow | null) ??
    null
  );
}

export function listLibraryItems(db: Database, userId: string, opts: { origin?: string } = {}): LibraryItemView[] {
  const rows = opts.origin
    ? (db
        .query("SELECT * FROM library_items WHERE user_id = ? AND origin = ? AND deleted_at IS NULL ORDER BY created_at DESC, id DESC")
        .all(userId, opts.origin) as LibraryItemRow[])
    : (db
        .query("SELECT * FROM library_items WHERE user_id = ? AND deleted_at IS NULL ORDER BY created_at DESC, id DESC")
        .all(userId) as LibraryItemRow[]);
  return rows.map(libraryItemView);
}

export function getLibraryItem(db: Database, userId: string, id: string): LibraryItemView | null {
  const row = getLibraryItemRow(db, userId, id);
  return row ? libraryItemView(row) : null;
}

export function recordLibrarySync(db: Database, userId: string, row: LibraryItemRow, now: Date, deleted = false): void {
  try {
    insertChange(
      db,
      userId,
      {
        entity: "library_item",
        id: row.id,
        deleted,
        stamp: now.toISOString(),
        payload: deleted
          ? { id: row.id, deleted: true, updatedAt: now.toISOString() }
          : {
              id: row.id,
              title: row.title,
              origin: row.origin,
              sha256: row.sha256,
              status: row.status,
              chunks: Number(row.chunks_count ?? 0),
              updatedAt: now.toISOString(),
            },
      },
      now,
    );
  } catch {
    // sync change is a best-effort summary; never hide item creation
  }
}

export interface CreateLibraryInput {
  title?: unknown;
  name?: unknown;
  origin?: unknown;
  mime?: unknown;
  sensitive?: unknown;
  data?: Uint8Array;
  fileId?: unknown;
  process?: boolean;
  adapter?: any;
}

export interface CreateLibraryOptions {
  now?: Date;
  metrics?: Metrics;
  process?: boolean;
  ocrEngine?: any;
  transcribeAdapter?: any;
  hostClient?: any;
  useHostIndex?: boolean;
  fetchImpl?: typeof fetch;
  embeddingEngine?: string;
  maxRetries?: number;
  jobFailure?: (attempt: number) => Error | null;
}

function sanitizeTitle(title: unknown, fallback: string): string {
  if (typeof title === "string" && title.trim() !== "") return title.trim().slice(0, 256);
  return fallback;
}

function fileNameFromTitle(title: string, mime: string | null): string {
  const cleaned = title.replace(/[^A-Za-z0-9_.-]+/g, "_").replace(/^[._]+/, "").slice(0, 120) || "upload.bin";
  if (cleaned.includes(".") && cleaned.length > 1) return cleaned;
  const ext = mime?.startsWith("text/") ? ".txt" : mime === "application/pdf" ? ".pdf" : mime?.startsWith("image/") ? ".img" : mime?.startsWith("audio/") ? ".audio" : ".bin";
  return `${cleaned}${ext}`;
}

/** Reads the original bytes of a library item, decrypting sensitive payloads in memory. */
export function readLibraryOriginal(db: Database, config: Config, userId: string, item: LibraryItemRow): Buffer | null {
  if (!item.file_id) return null;
  const content = readFileContent(db, userId, item.file_id, config.dataDir);
  if (!content) return null;
  if (!item.encrypted) return content.data;
  const secret = cryptoSecretFor(config, "library-original");
  const b64 = decryptString(content.data.toString("utf8"), secret, "library-original");
  return Buffer.from(b64, "base64");
}

export async function createLibraryItem(
  db: Database,
  config: Config,
  userId: string,
  input: CreateLibraryInput,
  opts: CreateLibraryOptions = {},
): Promise<{ item: LibraryItemView; existing: boolean }> {
  const now = opts.now ?? new Date();
  const originRaw = typeof input.origin === "string" && input.origin.trim() !== "" ? input.origin.trim().toLowerCase() : "upload";
  if (!LIBRARY_ORIGINS.includes(originRaw as LibraryOrigin)) {
    throw new HttpError(422, "validation_error", "origin must be email, upload, meeting, camera or page");
  }
  const origin = originRaw;
  const sensitive = input.sensitive === true || input.sensitive === "true" || input.sensitive === 1;
  const mime = typeof input.mime === "string" && input.mime.trim() !== "" ? input.mime.trim().slice(0, 128) : null;

  let original: Uint8Array | null = null;
  let sizeBytes = 0;
  let sha256 = "";
  let title = sanitizeTitle(input.title ?? input.name, "Library item");
  let sourceFileId: string | null = null;
  if (typeof input.fileId === "string" && input.fileId.trim() !== "") {
    const row = getFileRow(db, userId, input.fileId.trim());
    if (!row) throw new HttpError(404, "file_not_found", "File not found");
    sourceFileId = row.id;
    if (!input.title && !input.name) title = row.name;
    sizeBytes = Number(row.size_bytes ?? 0);
    sha256 = row.sha256 ?? "";
    if (!sha256 || sensitive) {
      const content = readFileContent(db, userId, row.id, config.dataDir);
      if (!content) throw new HttpError(404, "file_not_found", "File not found");
      original = content.data;
      sizeBytes = original.byteLength;
      sha256 = sha256 || sha256Bytes(original);
    }
  } else if (input.data) {
    original = input.data instanceof Uint8Array ? input.data : Buffer.from(input.data as any);
    sizeBytes = original.byteLength;
    sha256 = sha256Bytes(original);
  } else {
    throw new HttpError(422, "validation_error", "Provide file data or a fileId");
  }
  if (sizeBytes > 500 * 1024 * 1024) throw new HttpError(413, "file_too_large", "File exceeds the 500 MB limit");

  // sha256 dedupe within the user. Existing item is returned without duplicating blobs/chunks.
  const existingRow = db
    .query("SELECT * FROM library_items WHERE user_id = ? AND sha256 = ? AND deleted_at IS NULL")
    .get(userId, sha256) as LibraryItemRow | null;
  if (existingRow) {
    // A later explicit upload/room/meeting reuse makes the item independent from a
    // mail-origin attachment so deleting that mail thread cannot remove it.
    if (origin !== "email" && existingRow.origin === "email") {
      db.query("UPDATE library_items SET origin = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(origin, now.toISOString(), existingRow.id, userId);
      existingRow.origin = origin;
      existingRow.updated_at = now.toISOString();
    }
    return { item: libraryItemView(existingRow), existing: true };
  }

  const id = newId("lib");
  const ts = now.toISOString();
  let fileId = sourceFileId;
  let encrypted = false;
  if (input.data || sensitive) {
    if (!original) {
      const content = sourceFileId ? readFileContent(db, userId, sourceFileId, config.dataDir) : null;
      if (!content) throw new HttpError(404, "file_not_found", "File not found");
      original = content.data;
    }
    const safeName = validateFileName(fileNameFromTitle(title, mime));
    let storedData: Uint8Array = original;
    if (sensitive) {
      const secret = cryptoSecretFor(config, "library-original");
      const cipher = encryptString(Buffer.from(original).toString("base64"), secret, "library-original");
      storedData = Buffer.from(cipher, "utf8");
      encrypted = true;
    }
    const saved = saveFile(
      db,
      userId,
      { name: sensitive ? `${safeName}.enc` : safeName, mime: sensitive ? "application/octet-stream" : mime, data: storedData },
      { dataDir: config.dataDir, now, metrics: opts.metrics, maxFileBytes: 500 * 1024 * 1024, maxUserBytes: 5 * 1024 * 1024 * 1024 },
    );
    fileId = saved.id;
  }

  db.query(
    `INSERT INTO library_items (id, user_id, title, origin, mime, size_bytes, sha256, file_id, sensitive, encrypted,
       status, retries, chunks_count, pending_delete, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'pending', 0, 0, 0, ?, ?)`,
  ).run(id, userId, title, origin, mime, sizeBytes, sha256, fileId, sensitive ? 1 : 0, encrypted ? 1 : 0, ts, ts);
  Audit.record(
    db,
    {
      userId,
      event: "library.item_created",
      target: id,
      meta: { origin, sizeBytes, sha256Prefix: sha256.slice(0, 12), sensitive },
    },
    now,
  );
  opts.metrics?.inc("library_items_created_total", { origin });
  let row = getLibraryItemRow(db, userId, id)!;
  recordLibrarySync(db, userId, row, now, false);

  const shouldProcess = opts.process !== false && input.process !== false;
  if (shouldProcess) {
    const { processLibraryItem } = await import("./ingest");
    await processLibraryItem(db, config, userId, id, {
      now,
      metrics: opts.metrics,
      ocrEngine: opts.ocrEngine,
      transcribeAdapter: opts.transcribeAdapter,
      hostClient: opts.hostClient,
      useHostIndex: opts.useHostIndex,
      fetchImpl: opts.fetchImpl,
      embeddingEngine: opts.embeddingEngine,
      maxRetries: opts.maxRetries,
      jobFailure: opts.jobFailure,
    });
    row = getLibraryItemRow(db, userId, id) ?? row;
  }
  return { item: libraryItemView(row), existing: false };
}
