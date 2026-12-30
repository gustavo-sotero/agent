import type { Database } from "bun:sqlite";
import { closeSync, existsSync, openSync, readFileSync, readdirSync, unlinkSync, writeSync } from "node:fs";
import { join } from "node:path";
import { sha256Hex } from "../shared/ids";
import { encryptBackupFileFromPath } from "../observability/backup";

export const migrationsDir = join(import.meta.dir, "migrations");

export interface Migration {
  version: number;
  name: string;
  file: string;
  checksum: string;
  sql: string;
}

export interface MigrateOptions {
  dir?: string;
  dbPath?: string;
  /** Optional key for encrypting the automatic pre-migration backup (env fallback also honored). */
  backupEncryptionKey?: string;
  backupEncryptionKeyFile?: string;
}

function migrationBackupKey(opts: MigrateOptions): string | undefined {
  if (opts.backupEncryptionKey && opts.backupEncryptionKey.trim().length >= 8) return opts.backupEncryptionKey.trim();
  const keyFile = opts.backupEncryptionKeyFile ?? process.env.BACKUP_ENCRYPTION_KEY_FILE;
  if (keyFile && keyFile.trim()) {
    try {
      const value = readFileSync(keyFile.trim(), "utf8").trim();
      if (value.length >= 8) return value;
    } catch {
      // fall through to env key / plaintext compatibility
    }
  }
  const envKey = process.env.BACKUP_ENCRYPTION_KEY;
  if (envKey && envKey.trim().length >= 8) return envKey.trim();
  return undefined;
}

export interface MigrateResult {
  applied: number[];
  currentVersion: number;
  latestVersion: number;
  backupPath?: string;
}

export function listMigrations(dir: string = migrationsDir): Migration[] {
  const files = readdirSync(dir)
    .filter((f) => /^\d+_.+\.sql$/.test(f))
    .sort((a, b) => {
      const na = Number(a.split("_")[0]);
      const nb = Number(b.split("_")[0]);
      return na - nb;
    });
  const seen = new Set<number>();
  return files.map((file) => {
    const version = Number(file.split("_")[0]);
    if (!Number.isInteger(version) || version <= 0) throw new Error(`Invalid migration filename: ${file}`);
    if (seen.has(version)) throw new Error(`Duplicate migration version ${version}`);
    seen.add(version);
    const sql = readFileSync(join(dir, file), "utf8");
    return { version, name: file, file, checksum: sha256Hex(sql), sql };
  });
}

function backupStamp(): string {
  return new Date().toISOString().replace(/[:.]/g, "-");
}

export function runMigrations(db: Database, opts: MigrateOptions = {}): MigrateResult {
  const dir = opts.dir ?? migrationsDir;
  const dbPath = opts.dbPath ?? (db as any).filename ?? ":memory:";
  const migrations = listMigrations(dir);
  const latestVersion = migrations.length ? migrations[migrations.length - 1].version : 0;

  let lockFd: number | null = null;
  const lockPath = dbPath !== ":memory:" ? `${dbPath}.migrate.lock` : null;
  if (lockPath) {
    try {
      lockFd = openSync(lockPath, "wx");
      writeSync(lockFd, JSON.stringify({ pid: process.pid, at: new Date().toISOString() }));
    } catch (err: any) {
      if (err?.code === "EEXIST") throw new Error(`Migration lock is held: ${lockPath}`);
      throw err;
    }
  }

  try {
    const hasSchemaVersion = Boolean(
      db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='schema_version'").get(),
    );
    const appliedRows = hasSchemaVersion
      ? (db.query("SELECT version, checksum FROM schema_version ORDER BY version").all() as { version: number; checksum: string }[])
      : [];
    const appliedMap = new Map(appliedRows.map((r) => [r.version, r.checksum]));

    // Verify checksums of already-applied migrations before touching anything.
    for (const m of migrations) {
      const stored = appliedMap.get(m.version);
      if (stored !== undefined && stored !== m.checksum) {
        throw new Error(`Migration ${m.version} checksum mismatch (stored ${stored}, file ${m.checksum})`);
      }
    }

    const pending = migrations.filter((m) => !appliedMap.has(m.version));

    let backupPath: string | undefined;
    if (pending.length > 0 && appliedRows.length > 0 && dbPath !== ":memory:" && existsSync(dbPath)) {
      try {
        db.exec("PRAGMA wal_checkpoint(TRUNCATE)");
      } catch {
        // best effort checkpoint before copying the main database file
      }
      const key = migrationBackupKey(opts);
      if (key) {
        const candidate = `${dbPath}.bak.${backupStamp()}.enc`;
        let target = candidate;
        let n = 1;
        while (existsSync(target)) target = `${candidate}-${n++}`;
        // Stream the encrypted pre-migration copy (mode 0600) without loading the DB into memory.
        encryptBackupFileFromPath(dbPath, target, key);
        backupPath = target;
      }
      // Without a configured backup key no plaintext `.bak` is ever persisted next to
      // data.db: the migration path stays transactional and relies on the encrypted
      // backup key for a retained pre-migration copy (documented in README).
    }

    db.exec(
      "CREATE TABLE IF NOT EXISTS schema_version (version INTEGER PRIMARY KEY, applied_at TEXT NOT NULL, checksum TEXT NOT NULL)",
    );

    const applied: number[] = [];
    for (const m of pending) {
      db.exec("BEGIN IMMEDIATE");
      try {
        db.exec(m.sql);
        db.query("INSERT INTO schema_version (version, applied_at, checksum) VALUES (?, ?, ?)").run(
          m.version,
          new Date().toISOString(),
          m.checksum,
        );
        db.exec("COMMIT");
        applied.push(m.version);
      } catch (err) {
        try {
          db.exec("ROLLBACK");
        } catch {
          // ignore
        }
        throw err;
      }
    }

    const currentRow = db.query("SELECT MAX(version) AS v FROM schema_version").get() as { v: number | null } | null;
    return { applied, currentVersion: currentRow?.v ?? 0, latestVersion, backupPath };
  } finally {
    if (lockFd !== null) {
      try {
        closeSync(lockFd);
      } catch {
        // ignore
      }
      if (lockPath) {
        try {
          unlinkSync(lockPath);
        } catch {
          // ignore
        }
      }
    }
  }
}

if (import.meta.main) {
  const { loadConfig } = await import("../shared/config");
  const { openDb } = await import("./Db");
  const config = loadConfig(process.env);
  const dbPath = join(config.dataDir, "data.db");
  const db = openDb(dbPath);
  const result = runMigrations(db, { dir: migrationsDir, dbPath });
  console.log(JSON.stringify({ ok: true, dbPath, ...result }));
  db.close();
}
