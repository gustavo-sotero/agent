import { Database } from "bun:sqlite";
import { createHash } from "node:crypto";
import {
  chmodSync,
  closeSync,
  existsSync,
  fsyncSync,
  mkdirSync,
  mkdtempSync,
  openSync,
  readSync,
  renameSync,
  rmSync,
  statSync,
  writeSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { basename, dirname, join } from "node:path";
import { randomToken } from "../shared/ids";
import type { Logger } from "../shared/log";
import { resolveConfined } from "../security/paths";
import { Audit } from "./audit";
import type { Metrics } from "./metrics";
import {
  BACKUP_FORMAT,
  decryptBackupFileToFile,
  normalizeBackupChunkSize,
  type BackupManifest,
} from "./backup";

export interface RestoreResult {
  ok: true;
  backupPath: string;
  restoredDbPath: string;
  restoredFilesDir: string;
  createdAt: string;
  schemaVersion: number;
  rowCounts: Record<string, number>;
  sample: { userEmail: string | null; syncMaxSeq: number };
  filesRestored: number;
  checkedAt: string;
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

function writeAllSync(fd: number, buf: Buffer, length = buf.length): void {
  let written = 0;
  while (written < length) {
    const n = writeSync(fd, buf, written, length - written);
    if (n <= 0) throw new Error("restore_io_error: short write");
    written += n;
  }
}

function atomicRename(tmpPath: string, targetPath: string): void {
  try {
    renameSync(tmpPath, targetPath);
  } catch (err) {
    if (existsSync(targetPath)) {
      try {
        rmSync(targetPath, { force: true });
        renameSync(tmpPath, targetPath);
        return;
      } catch {
        // fall through to original error
      }
    }
    throw err;
  }
}

/**
 * Streams `size` bytes from `inFd` at `offset` into `outPath`, hashing on the fly
 * and failing closed when the segment is truncated or the sha256 mismatches.
 */
function copyRangeVerified(
  inFd: number,
  offset: number,
  size: number,
  outPath: string,
  chunkSize: number,
  messages: { truncated: string; mismatch: string },
  expectedSha256?: string,
): void {
  const hash = createHash("sha256");
  const buf = Buffer.allocUnsafe(chunkSize);
  let outFd: number | null = openSync(outPath, "wx", 0o600);
  let success = false;
  try {
    let remaining = size;
    let pos = offset;
    while (remaining > 0) {
      const toRead = Math.min(buf.length, remaining);
      const read = readFullySync(inFd, buf, toRead, pos);
      if (read <= 0) throw new Error(messages.truncated);
      hash.update(buf.subarray(0, read));
      writeAllSync(outFd, buf, read);
      pos += read;
      remaining -= read;
    }
    const digest = hash.digest("hex");
    if (expectedSha256 !== undefined && digest !== expectedSha256) {
      throw new Error(messages.mismatch);
    }
    fsyncSync(outFd);
    closeSync(outFd);
    outFd = null;
    success = true;
  } finally {
    if (outFd !== null) {
      try {
        closeSync(outFd);
      } catch {
        // ignore
      }
    }
    if (!success) {
      try {
        rmSync(outPath, { force: true });
      } catch {
        // ignore
      }
    }
  }
}

interface StreamArchiveHeader {
  manifest: BackupManifest;
  dbOffset: number;
  fileOffset: number;
}

function readArchiveHeader(inFd: number, plaintextSize: number): StreamArchiveHeader {
  if (plaintextSize < 4) throw new Error("backup_corrupt: truncated archive");
  const lenBuf = Buffer.alloc(4);
  if (readFullySync(inFd, lenBuf, 4, 0) !== 4) throw new Error("backup_corrupt: truncated archive");
  const manifestLen = lenBuf.readUInt32BE(0);
  if (manifestLen <= 0 || 4 + manifestLen > plaintextSize) {
    throw new Error("backup_corrupt: invalid manifest length");
  }
  const manifestBuf = Buffer.alloc(manifestLen);
  if (readFullySync(inFd, manifestBuf, manifestLen, 4) !== manifestLen) {
    throw new Error("backup_corrupt: truncated archive");
  }
  let manifest: BackupManifest;
  try {
    manifest = JSON.parse(manifestBuf.toString("utf8"));
  } catch {
    throw new Error("backup_corrupt: manifest is not valid JSON");
  }
  if (!manifest || manifest.format !== BACKUP_FORMAT) {
    throw new Error("backup_corrupt: unsupported backup format");
  }
  const dbOffset = 4 + manifestLen;
  const dbSize = manifest.db?.size;
  if (typeof dbSize !== "number" || !Number.isSafeInteger(dbSize) || dbSize < 0) {
    throw new Error("backup_corrupt: invalid database size");
  }
  const fileOffset = dbOffset + dbSize;
  if (fileOffset > plaintextSize) throw new Error("backup_corrupt: truncated database snapshot");
  let offset = fileOffset;
  for (const entry of manifest.files ?? []) {
    if (!entry || typeof entry.size !== "number" || !Number.isSafeInteger(entry.size) || entry.size < 0) {
      throw new Error("backup_corrupt: invalid file size");
    }
    offset += entry.size;
    if (offset > plaintextSize) throw new Error("backup_corrupt: truncated file payload");
  }
  return { manifest, dbOffset, fileOffset };
}

export interface RestoreOptions {
  key: string;
  targetDir: string;
  now?: Date;
  /** Streaming I/O buffer size in bytes (bounded memory; default 1 MiB). */
  chunkSize?: number;
}

export function restoreBackup(backupPath: string, opts: RestoreOptions): RestoreResult {
  if (!opts.targetDir) throw new Error("targetDir is required");
  const now = opts.now ?? new Date();
  const chunkSize = normalizeBackupChunkSize(opts.chunkSize);
  const targetExisted = existsSync(opts.targetDir);
  mkdirSync(opts.targetDir, { recursive: true });
  // Stage the decrypted archive on the same data filesystem as the restore target
  // (not in memory/tmpfs) so multi-GB archives stream without holding plaintext in RAM.
  const workDir = mkdtempSync(join(opts.targetDir, ".restore-work-"));
  const plaintextPath = join(workDir, "archive.plain");
  let restoreFd: number | null = null;
  let success = false;
  const tempTargets: string[] = [];
  try {
    const plaintextSize = decryptBackupFileToFile(backupPath, plaintextPath, opts.key, { chunkSize });
    restoreFd = openSync(plaintextPath, "r");
    const header = readArchiveHeader(restoreFd, plaintextSize);
    const manifest = header.manifest;
    const tempSuffix = `${process.pid}-${randomToken(6)}`;

    const dbPath = join(opts.targetDir, "data.db");
    const dbTmp = join(opts.targetDir, `.data.db.restore-${tempSuffix}.tmp`);
    tempTargets.push(dbTmp);
    copyRangeVerified(
      restoreFd,
      header.dbOffset,
      manifest.db.size,
      dbTmp,
      chunkSize,
      {
        truncated: "backup_corrupt: truncated database snapshot",
        mismatch: "backup_corrupt: database sha256 mismatch",
      },
      manifest.db.sha256,
    );
    try {
      chmodSync(dbTmp, 0o600);
    } catch {
      // ignore on platforms without POSIX perms
    }
    atomicRename(dbTmp, dbPath);

    const filesDir = join(opts.targetDir, "files");
    mkdirSync(filesDir, { recursive: true });
    let offset = header.fileOffset;
    let tempCounter = 0;
    for (const entry of manifest.files ?? []) {
      const root = (entry as any).root as string | undefined;
      let baseDir = filesDir;
      let relPath = entry.path;
      if (root && root !== "files" && /^[A-Za-z0-9_.-]+$/.test(root)) {
        baseDir = join(opts.targetDir, root);
        relPath = entry.path.startsWith(`${root}/`) ? entry.path.slice(root.length + 1) : entry.path;
      }
      mkdirSync(baseDir, { recursive: true });
      const target = resolveConfined(baseDir, relPath);
      mkdirSync(dirname(target), { recursive: true });
      const fileTmp = join(
        dirname(target),
        `.${basename(target)}.restore-${tempSuffix}-${tempCounter++}.tmp`,
      );
      tempTargets.push(fileTmp);
      copyRangeVerified(
        restoreFd,
        offset,
        entry.size,
        fileTmp,
        chunkSize,
        {
          truncated: "backup_corrupt: truncated file payload",
          mismatch: "backup_corrupt: file sha256 mismatch",
        },
        entry.sha256,
      );
      try {
        chmodSync(fileTmp, 0o600);
      } catch {
        // ignore on platforms without POSIX perms
      }
      atomicRename(fileTmp, target);
      offset += entry.size;
    }
    closeSync(restoreFd);
    restoreFd = null;
    // Drop the decrypted archive before verifying the restored database.
    rmSync(workDir, { recursive: true, force: true });

    const db = new Database(dbPath, { readonly: true });
    try {
      const integrity = db.query("PRAGMA integrity_check").get() as Record<string, string>;
      const integrityValue = Object.values(integrity ?? {})[0];
      if (String(integrityValue).toLowerCase() !== "ok") {
        throw new Error(`restore_verification_failed: integrity_check returned ${String(integrityValue)}`);
      }
      const tables = (db
        .query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")
        .all() as { name: string }[]).map((r) => r.name);
      for (const [table, expected] of Object.entries(manifest.rowCounts ?? {})) {
        if (!tables.includes(table)) {
          throw new Error(`restore_verification_failed: table ${table} is missing`);
        }
        const row = db.query(`SELECT COUNT(*) AS n FROM "${table.replace(/"/g, '""')}"`).get() as { n: number };
        const actual = Number(row?.n ?? 0);
        if (actual !== expected) {
          throw new Error(`restore_verification_failed: table ${table} row count ${actual} != ${expected}`);
        }
      }
      let schemaVersion = 0;
      if (tables.includes("schema_version")) {
        const row = db.query("SELECT COALESCE(MAX(version), 0) AS v FROM schema_version").get() as { v: number };
        schemaVersion = Number(row?.v ?? 0);
      }
      if (schemaVersion !== manifest.schemaVersion) {
        throw new Error(`restore_verification_failed: schema_version ${schemaVersion} != ${manifest.schemaVersion}`);
      }
      let userEmail: string | null = null;
      if (tables.includes("users")) {
        const row = db.query("SELECT email FROM users ORDER BY id ASC LIMIT 1").get() as { email: string } | null;
        userEmail = row?.email ?? null;
      }
      let syncMaxSeq = 0;
      if (tables.includes("sync_changes")) {
        const row = db.query("SELECT COALESCE(MAX(seq), 0) AS seq FROM sync_changes").get() as { seq: number };
        syncMaxSeq = Number(row?.seq ?? 0);
      }
      if ((manifest.sample?.userEmail ?? null) !== userEmail || (manifest.sample?.syncMaxSeq ?? 0) !== syncMaxSeq) {
        throw new Error("restore_verification_failed: sample data mismatch");
      }
      success = true;
      return {
        ok: true,
        backupPath,
        restoredDbPath: dbPath,
        restoredFilesDir: filesDir,
        createdAt: manifest.createdAt,
        schemaVersion,
        rowCounts: manifest.rowCounts,
        sample: { userEmail, syncMaxSeq },
        filesRestored: manifest.files?.length ?? 0,
        checkedAt: now.toISOString(),
      };
    } finally {
      db.close();
    }
  } finally {
    if (restoreFd !== null) {
      try {
        closeSync(restoreFd);
      } catch {
        // ignore
      }
    }
    for (const tmp of tempTargets) {
      if (existsSync(tmp)) {
        try {
          rmSync(tmp, { force: true });
        } catch {
          // ignore
        }
      }
    }
    if (!success && !targetExisted) {
      try {
        rmSync(opts.targetDir, { recursive: true, force: true });
      } catch {
        // ignore
      }
    } else {
      try {
        rmSync(workDir, { recursive: true, force: true });
      } catch {
        // ignore
      }
    }
  }
}

export interface RestoreTestOptions {
  key: string;
  dataDir?: string;
  tempRoot?: string;
  now?: Date;
  metrics?: Metrics;
  logger?: Logger;
  db?: Database;
  keep?: boolean;
  chunkSize?: number;
}

export interface RestoreTestResult extends RestoreResult {
  testedAt: string;
}

function setKv(db: Database | undefined, key: string, value: unknown, now: Date): void {
  if (!db) return;
  try {
    db.query(
      "INSERT INTO kv_state (key, value, updated_at) VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
    ).run(key, JSON.stringify(value), now.toISOString());
  } catch {
    // optional
  }
}

/** Restores a backup into a fresh temp dir and verifies schema/row counts/sample data. */
export function restoreTest(backupPath: string, opts: RestoreTestOptions): RestoreTestResult {
  const now = opts.now ?? new Date();
  const parent = opts.tempRoot ?? join(opts.dataDir ?? tmpdir(), "restore-tests");
  mkdirSync(parent, { recursive: true });
  const targetDir = mkdtempSync(join(parent, "restore-"));
  try {
    const result = restoreBackup(backupPath, {
      key: opts.key,
      targetDir,
      now,
      chunkSize: opts.chunkSize,
    });
    const testedAt = now.toISOString();
    opts.metrics?.inc("backup_restore_tests_total");
    opts.metrics?.setGauge("backup_last_restore_test_timestamp_seconds", Math.floor(now.getTime() / 1000));
    setKv(opts.db, "backup.last_restore_test", { checkedAt: testedAt, backupPath, ok: true, schemaVersion: result.schemaVersion }, now);
    try {
      if (opts.db) {
        Audit.record(
          opts.db,
          {
            userId: null,
            event: "backup.restore_test",
            target: backupPath,
            meta: { checkedAt: testedAt, ok: true, schemaVersion: result.schemaVersion, rows: result.rowCounts },
          },
          now,
        );
      }
    } catch {
      // ignore audit failure
    }
    opts.logger?.info("backup restore test passed", {
      timestamp: testedAt,
      backupPath,
      schemaVersion: result.schemaVersion,
      filesRestored: result.filesRestored,
    });
    return { ...result, testedAt };
  } catch (err) {
    opts.metrics?.inc("backup_restore_test_failures_total");
    opts.logger?.error("backup restore test failed", {
      timestamp: now.toISOString(),
      backupPath,
      error: err instanceof Error ? err.message : String(err),
    });
    if (!opts.keep) {
      try {
        rmSync(targetDir, { recursive: true, force: true });
      } catch {
        // ignore
      }
    }
    throw err;
  }
}

if (import.meta.main) {
  const { readSecretFile } = await import("../security/secrets");
  const { openDb } = await import("../db/Db");
  const args = process.argv.slice(2);
  let backupPath = "";
  for (let i = 0; i < args.length; i++) {
    if (args[i] === "--backup" && args[i + 1]) backupPath = args[++i];
    else if (!args[i].startsWith("-") && !backupPath) backupPath = args[i];
  }
  const dataDir = process.env.DATA_DIR ?? "/data";
  if (!backupPath) {
    const backupsDir = join(dataDir, "backups");
    const { readdirSync } = await import("node:fs");
    if (existsSync(backupsDir)) {
      const names = readdirSync(backupsDir).filter((n) => n.endsWith(".enc")).sort();
      if (names.length) backupPath = join(backupsDir, names[names.length - 1]);
    }
  }
  if (!backupPath) {
    console.error(JSON.stringify({ ok: false, error: "no backup path provided or found" }));
    process.exit(1);
  }
  const key = process.env.BACKUP_ENCRYPTION_KEY_FILE
    ? readSecretFile(process.env.BACKUP_ENCRYPTION_KEY_FILE, "BACKUP_ENCRYPTION_KEY_FILE")
    : (process.env.BACKUP_ENCRYPTION_KEY ?? "");
  const dbPath = join(dataDir, "data.db");
  let db: Database | undefined;
  try {
    db = existsSync(dbPath) ? openDb(dbPath) : undefined;
    const result = restoreTest(backupPath, { key, dataDir, db });
    console.log(
      JSON.stringify({
        ok: true,
        testedAt: result.testedAt,
        backupPath: result.backupPath,
        schemaVersion: result.schemaVersion,
        filesRestored: result.filesRestored,
      }),
    );
  } catch (err) {
    console.error(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : String(err) }));
    process.exit(1);
  } finally {
    try {
      db?.close();
    } catch {
      // ignore
    }
  }
}
