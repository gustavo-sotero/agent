import { Database } from "bun:sqlite";
import { createCipheriv, createDecipheriv, createHash, randomBytes } from "node:crypto";
import {
  chmodSync,
  existsSync,
  lstatSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  renameSync,
  rmSync,
  statSync,
  unlinkSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { join, relative, sep } from "node:path";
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

const SECRET_FILE_RE = /(^\.env|server_model_key|auto_review_key|backup_encryption_key|host_secret|(^|[._-])(secret|keys?|credentials?)([._-]|$)|\.pem$|\.p12$)/i;

export interface BackupManifest {
  format: typeof BACKUP_FORMAT;
  createdAt: string;
  app: string;
  schemaVersion: number;
  rowCounts: Record<string, number>;
  sample: { userEmail: string | null; syncMaxSeq: number };
  db: { size: number; sha256: string };
  files: { path: string; size: number; sha256: string }[];
}

export interface BackupResult {
  ok: true;
  path: string;
  offsitePath?: string;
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
  /** Optional off-host directory (mounted external copy target); encrypted file is copied 0600. */
  offsiteDir?: string;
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

export function packageArchive(manifest: BackupManifest, dbBuffer: Buffer, fileBuffers: Buffer[]): Buffer {
  const manifestJson = Buffer.from(JSON.stringify(manifest), "utf8");
  const header = Buffer.alloc(4);
  header.writeUInt32BE(manifestJson.length, 0);
  return Buffer.concat([header, manifestJson, dbBuffer, ...fileBuffers]);
}

export interface ParsedArchive {
  manifest: BackupManifest;
  dbBuffer: Buffer;
  files: { path: string; data: Buffer }[];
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
  const files: { path: string; data: Buffer }[] = [];
  let offset = dbEnd;
  for (const entry of manifest.files ?? []) {
    const end = offset + entry.size;
    if (end > plaintext.length) throw new Error("backup_corrupt: truncated file payload");
    const data = plaintext.subarray(offset, end);
    if (data.length !== entry.size) throw new Error("backup_corrupt: file size mismatch");
    if (sha256Hex(data) !== entry.sha256) throw new Error("backup_corrupt: file sha256 mismatch");
    files.push({ path: entry.path, data });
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
    writeFileSync(snapshotPath, readFileSync(filename));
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

function collectFiles(dataDir: string): { manifest: BackupManifest["files"]; buffers: Buffer[] } {
  const filesRoot = join(dataDir, "files");
  if (!existsSync(filesRoot)) return { manifest: [], buffers: [] };
  const manifest: BackupManifest["files"] = [];
  const buffers: Buffer[] = [];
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
      const rel = relative(filesRoot, full).split(sep).join("/");
      if (SECRET_FILE_RE.test(entry.name) || SECRET_FILE_RE.test(rel)) continue;
      let resolved: string;
      try {
        resolved = resolveConfined(filesRoot, rel);
      } catch {
        continue;
      }
      const st = lstatSync(resolved);
      if (!st.isFile()) continue;
      const data = readFileSync(resolved);
      manifest.push({ path: rel, size: data.length, sha256: sha256Hex(data) });
      buffers.push(data);
    }
  };
  walk(filesRoot);
  return { manifest, buffers };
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

function utcDayStartMs(ms: number): number {
  const d = new Date(ms);
  return Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate());
}

/**
 * Keeps the newest backup per UTC day for up to `dailyKeep` days, plus the newest
 * file for each of up to `weeklyKeep` older ISO weeks. Multiple backups on the same
 * day only retain the newest one and never consume another day's slot.
 */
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
  const keptSet = new Set<typeof files[number]>();
  const dailyDays = new Set<string>();
  let oldestDailyDayMs = Number.POSITIVE_INFINITY;
  for (const file of files) {
    if (dailyDays.size >= dailyKeep) break;
    const dayKey = new Date(file.at).toISOString().slice(0, 10);
    if (dailyDays.has(dayKey)) continue;
    dailyDays.add(dayKey);
    keptSet.add(file);
    oldestDailyDayMs = Math.min(oldestDailyDayMs, utcDayStartMs(file.at));
  }
  const weeks = new Set<string>();
  let weeklyCount = 0;
  for (const file of files) {
    if (weeklyCount >= weeklyKeep) break;
    if (keptSet.has(file)) continue;
    // Weekly archives only cover days older than the daily window so same-day
    // bursts can never slip in as a weekly representative.
    if (dailyKeep > 0 && utcDayStartMs(file.at) >= oldestDailyDayMs) continue;
    const key = weekKey(file.at);
    if (weeks.has(key)) continue;
    weeks.add(key);
    keptSet.add(file);
    weeklyCount += 1;
  }
  const kept = files.filter((file) => keptSet.has(file));
  const removed = files.filter((file) => !keptSet.has(file)).map((file) => file.path);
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
  const tempDir = mkdtempSync(join(tmpdir(), "agent-backup-"));
  let metrics = opts.metrics;
  try {
    deriveBackupKey(opts.key);
    const snapshotPath = join(tempDir, "snapshot.db");
    snapshotDatabase(db, snapshotPath);
    const dbBuffer = readFileSync(snapshotPath);
    const manifest = collectSnapshotMetadata(snapshotPath, createdAt);
    manifest.db = { size: dbBuffer.length, sha256: sha256Hex(dbBuffer) };
    const collected = collectFiles(opts.dataDir);
    manifest.files = collected.manifest;
    const plaintext = packageArchive(manifest, dbBuffer, collected.buffers);
    const encrypted = encryptBackup(plaintext, opts.key);

    const backupDir = opts.backupDir ?? join(opts.dataDir, "backups");
    mkdirSync(backupDir, { recursive: true });
    try {
      chmodSync(backupDir, 0o700);
    } catch {
      // Windows / non-POSIX filesystem
    }
    let filename = `backup-${backupTimestamp(now)}.enc`;
    let target = join(backupDir, filename);
    let n = 1;
    while (existsSync(target)) {
      filename = `backup-${backupTimestamp(now)}-${n++}.enc`;
      target = join(backupDir, filename);
    }
    writeFileSync(target, encrypted, { mode: 0o600 });
    try {
      chmodSync(target, 0o600);
    } catch {
      // ignore on platforms without POSIX perms
    }

    let offsitePath: string | undefined;
    if (opts.offsiteDir) {
      const offsiteDir = opts.offsiteDir;
      try {
        mkdirSync(offsiteDir, { recursive: true });
        const offsiteTarget = join(offsiteDir, filename);
        const tmpOffsite = `${offsiteTarget}.tmp-${process.pid}-${Date.now()}`;
        writeFileSync(tmpOffsite, encrypted, { mode: 0o600 });
        try {
          chmodSync(tmpOffsite, 0o600);
        } catch {
          // ignore non-POSIX filesystems
        }
        try {
          renameSync(tmpOffsite, offsiteTarget);
        } catch {
          writeFileSync(offsiteTarget, encrypted, { mode: 0o600 });
          try {
            unlinkSync(tmpOffsite);
          } catch {
            // ignore temp cleanup
          }
        }
        offsitePath = offsiteTarget;
        metrics?.inc("backup_offsite_copies_total");
      } catch (err) {
        metrics?.inc("backup_offsite_failures_total");
        opts.logger?.error("backup offsite copy failed", { offsiteDir, error: err instanceof Error ? err.message : String(err) });
        throw err;
      }
    }

    const prune = pruneBackups(backupDir, { dailyKeep: opts.dailyKeep, weeklyKeep: opts.weeklyKeep });
    try {
      db.query(
        "INSERT INTO kv_state (key, value, updated_at) VALUES ('backup.last_success', ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
      ).run(JSON.stringify({ path: target, createdAt, sizeBytes: encrypted.length }), createdAt);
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
          meta: { createdAt, sizeBytes: encrypted.length, schemaVersion: manifest.schemaVersion, files: manifest.files.length },
        },
        now,
      );
    } catch {
      // audit optional
    }
    metrics?.inc("backup_runs_total");
    metrics?.setGauge("backup_last_success_timestamp_seconds", Math.floor(now.getTime() / 1000));
    opts.logger?.info("backup created", { createdAt, sizeBytes: encrypted.length, kept: prune.kept.length, pruned: prune.pruned });
    return {
      ok: true,
      path: target,
      ...(offsitePath ? { offsitePath } : {}),
      createdAt,
      sizeBytes: encrypted.length,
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
    try {
      rmSync(tempDir, { recursive: true, force: true });
    } catch {
      // ignore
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
