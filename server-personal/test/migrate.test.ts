import { expect, test } from "bun:test";
import { existsSync, mkdtempSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { listMigrations, migrationsDir, runMigrations } from "../src/db/migrate";
import { decryptBackup } from "../src/observability/backup";

const BACKUP_KEY = "migration-backup-key-0123456789";

function setupNextMigration(dir: string): { migDir: string; dbPath: string; nextVersion: number } {
  const fs = require("node:fs");
  const migDir = join(dir, "migrations");
  fs.mkdirSync(migDir, { recursive: true });
  const baseline = listMigrations(migrationsDir).map((m) => m.version);
  for (const f of readdirSync(migrationsDir)) fs.copyFileSync(join(migrationsDir, f), join(migDir, f));
  const nextVersion = Math.max(...baseline) + 1;
  const nextFile = `${String(nextVersion).padStart(3, "0")}_extra.sql`;
  writeFileSync(
    join(migDir, nextFile),
    "CREATE TABLE extra_probe (id TEXT PRIMARY KEY);\nCREATE INDEX idx_extra_probe ON extra_probe(id);\n",
  );
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.run("INSERT INTO users (id, email, password_hash, created_at) VALUES ('u1','a@b.c','hash','2026-12-16T00:00:00Z')");
  db.close();
  return { migDir, dbPath, nextVersion };
}

test("openDb sets WAL, busy_timeout and foreign_keys", () => {
  const dir = mkdtempSync(join(tmpdir(), "mig-pragma-"));
  const db = openDb(join(dir, "data.db"));
  expect((db.query("PRAGMA journal_mode").get() as any).journal_mode.toLowerCase()).toBe("wal");
  expect((db.query("PRAGMA busy_timeout").get() as any).timeout).toBe(5000);
  expect((db.query("PRAGMA foreign_keys").get() as any).foreign_keys).toBe(1);
  db.close();
});

test("migration from empty creates base tables, indices and schema_version checksums", () => {
  const dir = mkdtempSync(join(tmpdir(), "mig-empty-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  const expectedVersions = listMigrations(migrationsDir).map((m) => m.version);
  const latest = expectedVersions[expectedVersions.length - 1];
  const res = runMigrations(db, { dir: migrationsDir, dbPath });
  expect(res.applied).toEqual(expectedVersions);
  expect(res.currentVersion).toBe(latest);
  const tables = (db.query("SELECT name FROM sqlite_master WHERE type='table'").all() as any[]).map((r) => r.name);
  for (const t of [
    "schema_version", "users", "devices", "invites", "sync_changes", "jobs", "schedules",
    "schedule_runs", "webhooks", "webhook_receipts", "files", "usage", "audit", "routines", "kv_state",
    "policies", "approvals", "user_flags", "monitors", "commands", "command_acks",
    "mail_inbound_messages", "pages", "share_links", "vault_items",
  ]) {
    expect(tables).toContain(t);
  }
  const indexes = (db.query("SELECT name FROM sqlite_master WHERE type='index'").all() as any[]).map((r) => r.name);
  expect(indexes.length).toBeGreaterThan(5);
  const rows = db.query("SELECT version, checksum, applied_at FROM schema_version ORDER BY version").all() as any[];
  expect(rows.length).toBe(expectedVersions.length);
  expect(rows.map((r) => r.version)).toEqual(expectedVersions);
  for (const row of rows) {
    expect(row.checksum).toMatch(/^[0-9a-f]{64}$/);
    expect(row.applied_at).toBeTruthy();
  }

  // Re-running is a no-op.
  const again = runMigrations(db, { dir: migrationsDir, dbPath });
  expect(again.applied).toEqual([]);
  expect(again.currentVersion).toBe(latest);
  db.close();
});

test("migration makes an encrypted pre-migration backup and applies new migration transactionally", () => {
  const dir = mkdtempSync(join(tmpdir(), "mig-bak-"));
  const { migDir, dbPath, nextVersion } = setupNextMigration(dir);
  const db = openDb(dbPath);
  const res = runMigrations(db, { dir: migDir, dbPath, backupEncryptionKey: BACKUP_KEY });
  expect(res.applied).toEqual([nextVersion]);
  expect(res.currentVersion).toBe(nextVersion);
  expect(res.backupPath).toBeTruthy();
  expect(existsSync(res.backupPath!)).toBe(true);
  expect(res.backupPath!).toContain("data.db.bak.");
  expect(res.backupPath!.endsWith(".enc")).toBe(true);
  const raw = readFileSync(res.backupPath!);
  expect(raw.subarray(0, 15).toString("utf8")).not.toContain("SQLite format 3");
  const plaintext = decryptBackup(raw, BACKUP_KEY);
  expect(plaintext.subarray(0, 15).toString("utf8")).toBe("SQLite format 3");
  // backup carries pre-migration state with user row and no extra_probe table.
  const decryptedPath = join(dir, "decrypted-pre-migration.db");
  writeFileSync(decryptedPath, plaintext);
  const { Database } = require("bun:sqlite");
  const bak = new Database(decryptedPath, { readonly: true });
  expect((bak.query("SELECT email FROM users WHERE id='u1'").get() as any).email).toBe("a@b.c");
  const bakTables = (bak.query("SELECT name FROM sqlite_master WHERE type='table'").all() as any[]).map((r) => r.name);
  expect(bakTables).not.toContain("extra_probe");
  bak.close();
  // No plaintext `.bak` copy remains next to data.db.
  const bakFiles = readdirSync(dir).filter((n) => n.includes(".bak."));
  expect(bakFiles.length).toBeGreaterThan(0);
  expect(bakFiles.every((n) => n.endsWith(".enc"))).toBe(true);

  // Checksum mismatch is refused.
  db.run("UPDATE schema_version SET checksum='deadbeef' WHERE version=1");
  expect(() => runMigrations(db, { dir: migDir, dbPath })).toThrow(/checksum/i);
  db.close();
});

test("migration without a backup key never leaves a plaintext .bak copy", () => {
  const dir = mkdtempSync(join(tmpdir(), "mig-nokey-"));
  const { migDir, dbPath, nextVersion } = setupNextMigration(dir);
  const db = openDb(dbPath);
  const previousEnvKey = process.env.BACKUP_ENCRYPTION_KEY;
  const previousEnvKeyFile = process.env.BACKUP_ENCRYPTION_KEY_FILE;
  delete process.env.BACKUP_ENCRYPTION_KEY;
  delete process.env.BACKUP_ENCRYPTION_KEY_FILE;
  try {
    const res = runMigrations(db, { dir: migDir, dbPath });
    expect(res.applied).toEqual([nextVersion]);
    expect(res.currentVersion).toBe(nextVersion);
    expect(res.backupPath).toBeUndefined();
    const leftovers = readdirSync(dir).filter((n) => n.includes(".bak") || n.endsWith(".tmp"));
    expect(leftovers).toEqual([]);
    const tables = (db.query("SELECT name FROM sqlite_master WHERE type='table'").all() as any[]).map((r) => r.name);
    expect(tables).toContain("extra_probe");
    db.close();
  } finally {
    if (previousEnvKey !== undefined) process.env.BACKUP_ENCRYPTION_KEY = previousEnvKey;
    if (previousEnvKeyFile !== undefined) process.env.BACKUP_ENCRYPTION_KEY_FILE = previousEnvKeyFile;
  }
});

test("failed migration rolls back and does not record schema_version", () => {
  const dir = mkdtempSync(join(tmpdir(), "mig-fail-"));
  const migDir = join(dir, "migrations");
  const dbPath = join(dir, "data.db");
  const fs = require("node:fs");
  fs.mkdirSync(migDir, { recursive: true });
  writeFileSync(join(migDir, "001_ok.sql"), "CREATE TABLE ok_a (id TEXT PRIMARY KEY);\n");
  writeFileSync(join(migDir, "002_bad.sql"), "CREATE TABLE ok_b (id TEXT PRIMARY KEY);\nTHIS IS NOT SQL;\n");
  const db = openDb(dbPath);
  expect(() => runMigrations(db, { dir: migDir, dbPath })).toThrow();
  const tables = (db.query("SELECT name FROM sqlite_master WHERE type='table'").all() as any[]).map((r) => r.name);
  expect(tables).not.toContain("ok_b");
  const versions = (db.query("SELECT version FROM schema_version").all() as any[]).map((r) => r.version);
  expect(versions).toEqual([1]);
  db.close();
});

test("migration lock rejects concurrent run", () => {
  const dir = mkdtempSync(join(tmpdir(), "mig-lock-"));
  const dbPath = join(dir, "data.db");
  writeFileSync(dbPath + ".migrate.lock", "held");
  const db = openDb(dbPath);
  expect(() => runMigrations(db, { dir: migrationsDir, dbPath })).toThrow(/lock/i);
  db.close();
});

test("001 schema has no plaintext secret columns", () => {
  const sqlFiles = readdirSync(migrationsDir).filter((f) => f.endsWith(".sql"));
  for (const f of sqlFiles) {
    const sql = readFileSync(join(migrationsDir, f), "utf8").toLowerCase();
    expect(sql).not.toMatch(/\b(password|secret|token|api_key)\b(?!_hash)/);
  }
});
