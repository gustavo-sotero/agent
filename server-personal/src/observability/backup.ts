import { Database } from "bun:sqlite";
import { createCipheriv, createDecipheriv, createHash, randomBytes } from "node:crypto";
import {
  chmodSync,
  closeSync,
  copyFileSync,
  existsSync,
  fsyncSync,
  lstatSync,
  mkdirSync,
  mkdtempSync,
  openSync,
  readFileSync,
  readSync,
  readdirSync,
  renameSync,
  rmSync,
  statSync,
  writeFileSync,
  writeSync,
} from "node:fs";
import { dirname, join, relative, sep } from "node:path";
import { sha256Hex } from "../shared/ids";
import type { Logger } from "../shared/log";
import { resolveConfined } from "../security/paths";
import { Audit } from "./audit";
import type { Metrics } from "./metrics";

export const BACKUP_FORMAT = "agent-backup-v1";
export const BACKUP_MAGIC = Buffer.from("AGBK1", "utf8");
export const BACKUP_AAD = Buffer.from("agent-backup-v1", "utf8");
export const IV_LEN = 12;
export const TAG_LEN = 16;
export const DAILY_BACKUPS = 14;
export const WEEKLY_BACKUPS = 8;
export const DEFAULT_STREAM_CHUNK_BYTES = 1024 * 1024;
const MAX_STREAM_CHUNK_BYTES = 16 * 1024 * 1024;

const SECRET_FILE_RE = /(^\.env|server_model_key|auto_review_key|backup_encryption_key|host_secret|(^|[._-])(secret|keys?|credentials?)([._-]|$)|\.pem$|\.p12$)/i;

export interface BackupManifestFile {
  path: string;
  size: number;
  sha256: string;
  /** Data directory root for non-`files` directories; omitted/`files` keeps the legacy layout. */
  root?: string;
}

export interface BackupManifest {
  format: typeof BACKUP_FORMAT;
  createdAt: string;
  app: string;
  schemaVersion: number;
  rowCounts: Record<string, number>;
  sample: { userEmail: string | null; syncMaxSeq: number };
  db: { size: number; sha256: string };
  files: BackupManifestFile[];
}

export const BACKUP_ROOTS = ["files", "watch", "rooms", "workspaces", "monitors", "browser-profiles"] as const;

export interface BackupResult {
  ok: true;
  path: string;
  createdAt: string;
  sizeBytes: number;
  schemaVersion: number;
  rowCounts: Record<string, number>;
  filesCount: number;
  kept: number;
  pruned: number;
  removed: string[];
}

export interface CreateBackupOptions {
  dataDir: string;
  key: string;
  now?: Date;
  backupDir?: string;
  dailyKeep?: number;
  weeklyKeep?: number;
  metrics?: Metrics;
  logger?: Logger;
  /** Streaming I/O buffer size in bytes (bounded memory; default 1 MiB). */
  chunkSize?: number;
}

export function normalizeBackupChunkSize(size?: number): number {
  if (size === undefined) return DEFAULT_STREAM_CHUNK_BYTES;
  if (!Number.isFinite(size) || size < 1) {
    throw new Error("backup_chunk_size_invalid: chunk size must be a positive number of bytes");
  }
  return Math.min(Math.floor(size), MAX_STREAM_CHUNK_BYTES);
}

export function deriveBackupKey(key: string): Buffer {
  if (typeof key !== "string" || key.trim().length < 8) {
    throw new Error("BACKUP_ENCRYPTION_KEY is required and must be at least 8 characters");
  }
  return createHash("sha256").update(key, "utf8").digest();
}

export function encryptBackup(plaintext: Buffer, key: string): Buffer {
  const keyBuf = deriveBackupKey(key);
  const iv = randomBytes(IV_LEN);
  const cipher = createCipheriv("aes-256-gcm", keyBuf, iv);
  cipher.setAAD(BACKUP_AAD);
  const ciphertext = Buffer.concat([cipher.update(plaintext), cipher.final()]);
  const tag = cipher.getAuthTag();
  return Buffer.concat([BACKUP_MAGIC, iv, tag, ciphertext]);
}

export function decryptBackup(encrypted: Buffer, key: string): Buffer {
  const keyBuf = deriveBackupKey(key);
  if (encrypted.length < BACKUP_MAGIC.length + IV_LEN + TAG_LEN || !encrypted.subarray(0, BACKUP_MAGIC.length).equals(BACKUP_MAGIC)) {
    throw new Error("backup_corrupt: invalid backup header");
  }
  const iv = encrypted.subarray(BACKUP_MAGIC.length, BACKUP_MAGIC.length + IV_LEN);
  const tag = encrypted.subarray(BACKUP_MAGIC.length + IV_LEN, BACKUP_MAGIC.length + IV_LEN + TAG_LEN);
  const ciphertext = encrypted.subarray(BACKUP_MAGIC.length + IV_LEN + TAG_LEN);
  try {
    const decipher = createDecipheriv("aes-256-gcm", keyBuf, iv);
    decipher.setAAD(BACKUP_AAD);
    decipher.setAuthTag(tag);
    return Buffer.concat([decipher.update(ciphertext), decipher.final()]);
  } catch {
    throw new Error("backup_decrypt_failed: wrong key or corrupt backup");
  }
}

function writeAllSync(fd: number, buf: Buffer, length = buf.length): void {
  let written = 0;
  while (written < length) {
    const n = writeSync(fd, buf, written, length - written);
    if (n <= 0) throw new Error("backup_io_error: short write");
    written += n;
  }
}

function readFullySync(fd: number, buf: Buffer, length: number, position: number): number {
  let total = 0;
  while (total < length) {
    const n = readSync(fd, buf, total, length - total, position + total);
    if (n <= 0) break;
    total += n;
  }
  return total;
}

interface StreamingCipherWriter {
  write(chunk: Buffer): void;
  finish(): number;
  abort(): void;
}

/**
 * Opens an AES-256-GCM writer for the legacy `AGBK1 || iv || tag || ciphertext`
 * format, streaming ciphertext to disk while reserving the header and patching
 * the auth tag into place on finish().
 */
function openEncryptedWriter(outPath: string, key: string): StreamingCipherWriter {
  const keyBuf = deriveBackupKey(key);
  const iv = randomBytes(IV_LEN);
  const cipher = createCipheriv("aes-256-gcm", keyBuf, iv);
  cipher.setAAD(BACKUP_AAD);
  const headerLen = BACKUP_MAGIC.length + IV_LEN + TAG_LEN;
  const header = Buffer.alloc(headerLen);
  BACKUP_MAGIC.copy(header, 0);
  iv.copy(header, BACKUP_MAGIC.length);
  let fd: number | null = openSync(outPath, "wx", 0o600);
  let total = headerLen;
  let finished = false;
  try {
    writeAllSync(fd, header);
  } catch (err) {
    try {
      closeSync(fd);
    } catch {
      // ignore
    }
    fd = null;
    try {
      rmSync(outPath, { force: true });
    } catch {
      // ignore
    }
    throw err;
  }
  return {
    write(chunk: Buffer): void {
      if (finished || fd === null) throw new Error("backup_io_error: writer is closed");
      if (chunk.length === 0) return;
      const encrypted = cipher.update(chunk);
      if (encrypted.length > 0) {
        writeAllSync(fd, encrypted);
        total += encrypted.length;
      }
    },
    finish(): number {
      if (finished || fd === null) throw new Error("backup_io_error: writer is closed");
      const tail = cipher.final();
      if (tail.length > 0) {
        writeAllSync(fd, tail);
        total += tail.length;
      }
      const tag = cipher.getAuthTag();
      writeSync(fd, tag, 0, TAG_LEN, BACKUP_MAGIC.length + IV_LEN);
      fsyncSync(fd);
      closeSync(fd);
      fd = null;
      finished = true;
      return total;
    },
    abort(): void {
      finished = true;
      if (fd !== null) {
        try {
          closeSync(fd);
        } catch {
          // ignore
        }
        fd = null;
      }
      try {
        rmSync(outPath, { force: true });
      } catch {
        // ignore
      }
    },
  };
}

function processFileChunks(
  path: string,
  chunkSize: number,
  onChunk?: (chunk: Buffer) => void,
): { size: number; sha256: string } {
  const fd = openSync(path, "r");
  const hash = createHash("sha256");
  const buf = Buffer.allocUnsafe(chunkSize);
  let size = 0;
  try {
    while (true) {
      const read = readSync(fd, buf, 0, buf.length, null);
      if (read <= 0) break;
      const view = buf.subarray(0, read);
      hash.update(view);
      onChunk?.(view);
      size += read;
    }
  } finally {
    closeSync(fd);
  }
  return { size, sha256: hash.digest("hex") };
}

/**
 * Streams a plaintext file into the encrypted backup format using bounded memory.
 * The encrypted file is written to a temporary sibling and atomically renamed.
 */
export function encryptBackupFileFromPath(
  inputPath: string,
  outputPath: string,
  key: string,
  opts: { chunkSize?: number } = {},
): number {
  const chunkSize = normalizeBackupChunkSize(opts.chunkSize);
  const dir = dirname(outputPath);
  mkdirSync(dir, { recursive: true });
  const tempPath = join(dir, `.${process.pid}-${Date.now()}-${randomBytes(6).toString("hex")}.backup.tmp`);
  const writer = openEncryptedWriter(tempPath, key);
  try {
    processFileChunks(inputPath, chunkSize, (chunk) => writer.write(chunk));
    const size = writer.finish();
    try {
      chmodSync(tempPath, 0o600);
    } catch {
      // ignore on platforms without POSIX perms
    }
    renameSync(tempPath, outputPath);
    return size;
  } catch (err) {
    writer.abort();
    throw err;
  }
}

/**
 * Streams decryption of an encrypted backup file to `outputPath` using bounded
 * memory, verifying the GCM auth tag after the last chunk before success.
 */
export function decryptBackupFileToFile(
  inputPath: string,
  outputPath: string,
  key: string,
  opts: { chunkSize?: number } = {},
): number {
  const chunkSize = normalizeBackupChunkSize(opts.chunkSize);
  const keyBuf = deriveBackupKey(key);
  const st = statSync(inputPath);
  const headerLen = BACKUP_MAGIC.length + IV_LEN + TAG_LEN;
  if (st.size < headerLen) throw new Error("backup_corrupt: invalid backup header");
  let inFd: number | null = openSync(inputPath, "r");
  let outFd: number | null = null;
  let success = false;
  try {
    const header = Buffer.alloc(headerLen);
    if (readFullySync(inFd, header, headerLen, 0) !== headerLen) {
      throw new Error("backup_corrupt: invalid backup header");
    }
    if (!header.subarray(0, BACKUP_MAGIC.length).equals(BACKUP_MAGIC)) {
      throw new Error("backup_corrupt: invalid backup header");
    }
    const iv = header.subarray(BACKUP_MAGIC.length, BACKUP_MAGIC.length + IV_LEN);
    const tag = header.subarray(BACKUP_MAGIC.length + IV_LEN, headerLen);
    const decipher = createDecipheriv("aes-256-gcm", keyBuf, iv);
    decipher.setAAD(BACKUP_AAD);
    decipher.setAuthTag(tag);
    outFd = openSync(outputPath, "wx", 0o600);
    const buf = Buffer.allocUnsafe(chunkSize);
    let pos = headerLen;
    let outBytes = 0;
    while (pos < st.size) {
      const toRead = Math.min(chunkSize, st.size - pos);
      const read = readFullySync(inFd, buf, toRead, pos);
      if (read <= 0) throw new Error("backup_corrupt: truncated encrypted payload");
      pos += read;
      const plain = decipher.update(buf.subarray(0, read));
      if (plain.length > 0) {
        writeAllSync(outFd, plain);
        outBytes += plain.length;
      }
    }
    let tail: Buffer;
    try {
      tail = decipher.final();
    } catch {
      throw new Error("backup_decrypt_failed: wrong key or corrupt backup");
    }
    if (tail.length > 0) {
      writeAllSync(outFd, tail);
      outBytes += tail.length;
    }
    fsyncSync(outFd);
    closeSync(outFd);
    outFd = null;
    closeSync(inFd);
    inFd = null;
    success = true;
    return outBytes;
  } finally {
    if (outFd !== null) {
      try {
        closeSync(outFd);
      } catch {
        // ignore
      }
    }
    if (inFd !== null) {
      try {
        closeSync(inFd);
      } catch {
        // ignore
      }
    }
    if (!success) {
      try {
        rmSync(outputPath, { force: true });
      } catch {
        // ignore
      }
    }
  }
}

export function packageArchive(manifest: BackupManifest, dbBuffer: Buffer, fileBuffers: Buffer[]): Buffer {
  const manifestJson = Buffer.from(JSON.stringify(manifest), "utf8");
  const header = Buffer.alloc(4);
  header.writeUInt32BE(manifestJson.length, 0);
  return Buffer.concat([header, manifestJson, dbBuffer, ...fileBuffers]);
}

export interface ParsedArchive {
  manifest: BackupManifest;
  dbBuffer: Buffer;
  files: { path: string; data: Buffer; root?: string }[];
}

export function parseArchive(plaintext: Buffer): ParsedArchive {
  if (plaintext.length < 4) throw new Error("backup_corrupt: truncated archive");
  const manifestLen = plaintext.readUInt32BE(0);
  if (manifestLen <= 0 || 4 + manifestLen > plaintext.length) throw new Error("backup_corrupt: invalid manifest length");
  let manifest: BackupManifest;
  try {
    manifest = JSON.parse(plaintext.subarray(4, 4 + manifestLen).toString("utf8"));
  } catch {
    throw new Error("backup_corrupt: manifest is not valid JSON");
  }
  if (!manifest || manifest.format !== BACKUP_FORMAT) throw new Error("backup_corrupt: unsupported backup format");
  const dbStart = 4 + manifestLen;
  const dbEnd = dbStart + manifest.db.size;
  if (dbEnd > plaintext.length) throw new Error("backup_corrupt: truncated database snapshot");
  const dbBuffer = plaintext.subarray(dbStart, dbEnd);
  if (sha256Hex(dbBuffer) !== manifest.db.sha256) throw new Error("backup_corrupt: database sha256 mismatch");
  const files: { path: string; data: Buffer; root?: string }[] = [];
  let offset = dbEnd;
  for (const entry of manifest.files ?? []) {
    const end = offset + entry.size;
    if (end > plaintext.length) throw new Error("backup_corrupt: truncated file payload");
    const data = plaintext.subarray(offset, end);
    if (data.length !== entry.size) throw new Error("backup_corrupt: file size mismatch");
    if (sha256Hex(data) !== entry.sha256) throw new Error("backup_corrupt: file sha256 mismatch");
    files.push({ path: entry.path, data, ...(entry.root ? { root: entry.root } : {}) });
    offset = end;
  }
  return { manifest, dbBuffer, files };
}

function escapeSqlString(value: string): string {
  return value.replace(/'/g, "''");
}

function snapshotDatabase(db: Database, snapshotPath: string): void {
  try {
    db.exec(`VACUUM INTO '${escapeSqlString(snapshotPath)}'`);
    if (existsSync(snapshotPath) && statSync(snapshotPath).size > 0) return;
  } catch {
    // fall through to serialize/copy fallback
  }
  rmSync(snapshotPath, { force: true });
  const anyDb = db as any;
  if (typeof anyDb.serialize === "function") {
    writeFileSync(snapshotPath, Buffer.from(anyDb.serialize()));
    return;
  }
  const filename = anyDb.filename;
  if (typeof filename === "string" && existsSync(filename)) {
    try {
      db.exec("PRAGMA wal_checkpoint(TRUNCATE)");
    } catch {
      // best effort
    }
    copyFileSync(filename, snapshotPath);
    return;
  }
  throw new Error("Could not snapshot database");
}

function collectSnapshotMetadata(snapshotPath: string, createdAt: string): BackupManifest {
  const snapshot = new Database(snapshotPath, { readonly: true });
  try {
    const tables = (snapshot
      .query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")
      .all() as { name: string }[]).map((r) => r.name);
    const rowCounts: Record<string, number> = {};
    for (const table of tables) {
      try {
        const row = snapshot.query(`SELECT COUNT(*) AS n FROM "${table.replace(/"/g, '""')}"`).get() as { n: number };
        rowCounts[table] = Number(row?.n ?? 0);
      } catch {
        rowCounts[table] = 0;
      }
    }
    let schemaVersion = 0;
    if (tables.includes("schema_version")) {
      const row = snapshot.query("SELECT COALESCE(MAX(version), 0) AS v FROM schema_version").get() as { v: number };
      schemaVersion = Number(row?.v ?? 0);
    }
    let userEmail: string | null = null;
    if (tables.includes("users")) {
      const row = snapshot.query("SELECT email FROM users ORDER BY id ASC LIMIT 1").get() as { email: string } | null;
      userEmail = row?.email ?? null;
    }
    let syncMaxSeq = 0;
    if (tables.includes("sync_changes")) {
      const row = snapshot.query("SELECT COALESCE(MAX(seq), 0) AS seq FROM sync_changes").get() as { seq: number };
      syncMaxSeq = Number(row?.seq ?? 0);
    }
    return {
      format: BACKUP_FORMAT,
      createdAt,
      app: "agent-personal-server",
      schemaVersion,
      rowCounts,
      sample: { userEmail, syncMaxSeq },
      db: { size: 0, sha256: "" },
      files: [],
    };
  } finally {
    snapshot.close();
  }
}

interface CollectedBackupFile {
  entry: BackupManifestFile;
  fullPath: string;
}

function collectBackupFiles(dataDir: string, chunkSize: number): CollectedBackupFile[] {
  const collected: CollectedBackupFile[] = [];
  for (const root of BACKUP_ROOTS) {
    const rootDir = join(dataDir, root);
    if (!existsSync(rootDir)) continue;
    const walk = (dir: string): void => {
      const entries = readdirSync(dir, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name));
      for (const entry of entries) {
        const full = join(dir, entry.name);
        if (entry.isSymbolicLink()) continue;
        if (entry.isDirectory()) {
          walk(full);
          continue;
        }
        if (!entry.isFile()) continue;
        const rel = relative(rootDir, full).split(sep).join("/");
        if (SECRET_FILE_RE.test(entry.name) || SECRET_FILE_RE.test(rel)) continue;
        let resolved: string;
        try {
          resolved = resolveConfined(rootDir, rel);
        } catch {
          continue;
        }
        const st = lstatSync(resolved);
        if (!st.isFile()) continue;
        const digest = processFileChunks(resolved, chunkSize);
        if (root === "files") {
          collected.push({ entry: { path: rel, size: digest.size, sha256: digest.sha256 }, fullPath: resolved });
        } else {
          collected.push({
            entry: { path: `${root}/${rel}`, size: digest.size, sha256: digest.sha256, root },
            fullPath: resolved,
          });
        }
      }
    };
    walk(rootDir);
  }
  return collected;
}

export function backupTimestamp(now: Date): string {
  return now.toISOString().replace(/[-:.]/g, "");
}

function parseBackupTimestamp(filename: string, fallbackPath: string): number {
  const m = /^backup-(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})(\d{3})Z\.enc$/.exec(filename);
  if (m) {
    const ms = Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3]), Number(m[4]), Number(m[5]), Number(m[6]), Number(m[7]));
    if (Number.isFinite(ms)) return ms;
  }
  try {
    return statSync(fallbackPath).mtimeMs;
  } catch {
    return 0;
  }
}

function weekKey(ms: number): string {
  const d = new Date(ms);
  const day = d.getUTCDay(); // 0 = Sunday
  const diff = (day + 6) % 7; // days since Monday
  const monday = new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate() - diff));
  return monday.toISOString().slice(0, 10);
}

export interface PruneResult {
  kept: string[];
  removed: string[];
  pruned: number;
}

/** Keeps the newest `dailyKeep` backups plus up to `weeklyKeep` older backups (one per week). */
export function pruneBackups(
  backupDir: string,
  opts: { dailyKeep?: number; weeklyKeep?: number } = {},
): PruneResult {
  const dailyKeep = Math.max(0, opts.dailyKeep ?? DAILY_BACKUPS);
  const weeklyKeep = Math.max(0, opts.weeklyKeep ?? WEEKLY_BACKUPS);
  if (!existsSync(backupDir)) return { kept: [], removed: [], pruned: 0 };
  const files = readdirSync(backupDir)
    .filter((name) => name.endsWith(".enc") && name.startsWith("backup-"))
    .map((name) => ({ name, path: join(backupDir, name), at: parseBackupTimestamp(name, join(backupDir, name)) }))
    .sort((a, b) => (b.at - a.at) || b.name.localeCompare(a.name));
  const kept: typeof files = [];
  for (let i = 0; i < files.length && i < dailyKeep; i++) kept.push(files[i]);
  const weeks = new Set<string>();
  let weeklyCount = 0;
  const removed: string[] = [];
  for (const file of files.slice(dailyKeep)) {
    const key = weekKey(file.at);
    if (weeklyCount < weeklyKeep && !weeks.has(key)) {
      weeks.add(key);
      kept.push(file);
      weeklyCount += 1;
      continue;
    }
    removed.push(file.path);
  }
  for (const path of removed) {
    try {
      rmSync(path, { force: true });
    } catch {
      // ignore deletion failure; count only what we removed
    }
  }
  return { kept: kept.map((f) => f.path), removed, pruned: removed.length };
}

export function createBackup(db: Database, opts: CreateBackupOptions): BackupResult {
  const now = opts.now ?? new Date();
  const createdAt = now.toISOString();
  const chunkSize = normalizeBackupChunkSize(opts.chunkSize);
  let tempDir: string | undefined;
  let metrics = opts.metrics;
  try {
    deriveBackupKey(opts.key);
    const backupDir = opts.backupDir ?? join(opts.dataDir, "backups");
    mkdirSync(backupDir, { recursive: true });
    try {
      chmodSync(backupDir, 0o700);
    } catch {
      // Windows / non-POSIX filesystem
    }
    // Keep snapshot/temp staging on the same data filesystem as the backups (not tmpfs).
    tempDir = mkdtempSync(join(backupDir, ".tmp-backup-"));
    const snapshotPath = join(tempDir, "snapshot.db");
    snapshotDatabase(db, snapshotPath);
    const dbDigest = processFileChunks(snapshotPath, chunkSize);
    const manifest = collectSnapshotMetadata(snapshotPath, createdAt);
    manifest.db = { size: dbDigest.size, sha256: dbDigest.sha256 };
    const collected = collectBackupFiles(opts.dataDir, chunkSize);
    manifest.files = collected.map((c) => c.entry);

    let filename = `backup-${backupTimestamp(now)}.enc`;
    let target = join(backupDir, filename);
    let n = 1;
    while (existsSync(target)) {
      filename = `backup-${backupTimestamp(now)}-${n++}.enc`;
      target = join(backupDir, filename);
    }
    const tempTarget = join(
      backupDir,
      `.${filename}.${process.pid}.${randomBytes(6).toString("hex")}.tmp`,
    );
    const writer = openEncryptedWriter(tempTarget, opts.key);
    let sizeBytes: number;
    try {
      const manifestJson = Buffer.from(JSON.stringify(manifest), "utf8");
      const header = Buffer.alloc(4);
      header.writeUInt32BE(manifestJson.length, 0);
      writer.write(header);
      writer.write(manifestJson);
      processFileChunks(snapshotPath, chunkSize, (chunk) => writer.write(chunk));
      for (const file of collected) {
        const streamed = processFileChunks(file.fullPath, chunkSize, (chunk) => writer.write(chunk));
        if (streamed.size !== file.entry.size || streamed.sha256 !== file.entry.sha256) {
          throw new Error(`backup_corrupt: source file changed during backup: ${file.entry.path}`);
        }
      }
      sizeBytes = writer.finish();
      try {
        chmodSync(tempTarget, 0o600);
      } catch {
        // ignore on platforms without POSIX perms
      }
      renameSync(tempTarget, target);
    } catch (err) {
      writer.abort();
      try {
        rmSync(tempTarget, { force: true });
      } catch {
        // ignore
      }
      throw err;
    }
    try {
      chmodSync(target, 0o600);
    } catch {
      // ignore on platforms without POSIX perms
    }

    const prune = pruneBackups(backupDir, { dailyKeep: opts.dailyKeep, weeklyKeep: opts.weeklyKeep });
    try {
      db.query(
        "INSERT INTO kv_state (key, value, updated_at) VALUES ('backup.last_success', ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
      ).run(JSON.stringify({ path: target, createdAt, sizeBytes }), createdAt);
    } catch {
      // kv_state optional
    }
    try {
      Audit.record(
        db,
        {
          userId: null,
          event: "backup.created",
          target: filename,
          meta: { createdAt, sizeBytes, schemaVersion: manifest.schemaVersion, files: manifest.files.length },
        },
        now,
      );
    } catch {
      // audit optional
    }
    metrics?.inc("backup_runs_total");
    metrics?.setGauge("backup_last_success_timestamp_seconds", Math.floor(now.getTime() / 1000));
    opts.logger?.info("backup created", { createdAt, sizeBytes, kept: prune.kept.length, pruned: prune.pruned });
    return {
      ok: true,
      path: target,
      createdAt,
      sizeBytes,
      schemaVersion: manifest.schemaVersion,
      rowCounts: manifest.rowCounts,
      filesCount: manifest.files.length,
      kept: prune.kept.length,
      pruned: prune.pruned,
      removed: prune.removed,
    };
  } catch (err) {
    metrics?.inc("backup_failures_total");
    opts.logger?.error("backup failed", { error: err instanceof Error ? err.message : String(err) });
    throw err;
  } finally {
    if (tempDir) {
      try {
        rmSync(tempDir, { recursive: true, force: true });
      } catch {
        // ignore
      }
    }
  }
}

/**
 * Archives all backup-covered directories (`files`, `watch`, `rooms`, `workspaces`,
 * `monitors`, `browser-profiles`) plus the SQLite snapshot into one encrypted archive.
 */
export function backupAll(
  dataDir: string,
  outDir: string,
  encryptionKey: string,
  opts: Omit<CreateBackupOptions, "dataDir" | "backupDir" | "key" | "db"> & { db?: Database } = {},
): BackupResult {
  const { db: providedDb, ...rest } = opts;
  const db = providedDb ?? new Database(join(dataDir, "data.db"));
  try {
    return createBackup(db, {
      ...rest,
      dataDir,
      backupDir: outDir,
      key: encryptionKey,
    });
  } finally {
    if (!providedDb) {
      try {
        db.close();
      } catch {
        // ignore close errors after backup
      }
    }
  }
}

if (import.meta.main) {
  const { openDb } = await import("../db/Db");
  const { runMigrations, migrationsDir } = await import("../db/migrate");
  const { readSecretFile } = await import("../security/secrets");
  const dataDir = process.env.DATA_DIR ?? "/data";
  const key = process.env.BACKUP_ENCRYPTION_KEY_FILE
    ? readSecretFile(process.env.BACKUP_ENCRYPTION_KEY_FILE, "BACKUP_ENCRYPTION_KEY_FILE")
    : (process.env.BACKUP_ENCRYPTION_KEY ?? "");
  const dbPath = join(dataDir, "data.db");
  const db = openDb(dbPath);
  try {
    runMigrations(db, { dir: migrationsDir, dbPath });
    const result = createBackup(db, { dataDir, key });
    console.log(JSON.stringify({ ok: result.ok, path: result.path, createdAt: result.createdAt, sizeBytes: result.sizeBytes, kept: result.kept, pruned: result.pruned }));
  } catch (err) {
    console.error(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : String(err) }));
    process.exit(1);
  } finally {
    db.close();
  }
}
