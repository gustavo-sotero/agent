import { Database } from "bun:sqlite";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { randomToken } from "../shared/ids";
import type { Logger } from "../shared/log";
import { resolveConfined } from "../security/paths";
import { Audit } from "./audit";
import type { Metrics } from "./metrics";
import { backupTimestamp, decryptBackup, parseArchive } from "./backup";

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

export function restoreBackup(
  backupPath: string,
  opts: { key: string; targetDir: string; now?: Date },
): RestoreResult {
  if (!opts.targetDir) throw new Error("targetDir is required");
  const now = opts.now ?? new Date();
  const encrypted = readFileSync(backupPath);
  const plaintext = decryptBackup(encrypted, opts.key);
  const archive = parseArchive(plaintext);
  const manifest = archive.manifest;
  mkdirSync(opts.targetDir, { recursive: true });
  const dbPath = join(opts.targetDir, "data.db");
  writeFileSync(dbPath, archive.dbBuffer);
  const filesDir = join(opts.targetDir, "files");
  mkdirSync(filesDir, { recursive: true });
  for (const file of archive.files) {
    const target = resolveConfined(filesDir, file.path);
    mkdirSync(dirname(target), { recursive: true });
    writeFileSync(target, file.data);
  }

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
    return {
      ok: true,
      backupPath,
      restoredDbPath: dbPath,
      restoredFilesDir: filesDir,
      createdAt: manifest.createdAt,
      schemaVersion,
      rowCounts: manifest.rowCounts,
      sample: { userEmail, syncMaxSeq },
      filesRestored: archive.files.length,
      checkedAt: now.toISOString(),
    };
  } finally {
    db.close();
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
    const result = restoreBackup(backupPath, { key: opts.key, targetDir, now });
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
