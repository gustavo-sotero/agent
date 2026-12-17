import { expect, test } from "bun:test";
import { existsSync, mkdtempSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";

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
  const res = runMigrations(db, { dir: migrationsDir, dbPath });
  expect(res.applied).toEqual([1, 2]);
  expect(res.currentVersion).toBe(2);
  const tables = (db.query("SELECT name FROM sqlite_master WHERE type='table'").all() as any[]).map((r) => r.name);
  for (const t of [
    "schema_version", "users", "devices", "invites", "sync_changes", "jobs", "schedules",
    "schedule_runs", "webhooks", "webhook_receipts", "files", "usage", "audit", "routines", "kv_state",
  ]) {
    expect(tables).toContain(t);
  }
  const indexes = (db.query("SELECT name FROM sqlite_master WHERE type='index'").all() as any[]).map((r) => r.name);
  expect(indexes.length).toBeGreaterThan(5);
  const rows = db.query("SELECT version, checksum, applied_at FROM schema_version").all() as any[];
  expect(rows.length).toBe(2);
  expect(rows[0].version).toBe(1);
  expect(rows[1].version).toBe(2);
  for (const row of rows) {
    expect(row.checksum).toMatch(/^[0-9a-f]{64}$/);
    expect(row.applied_at).toBeTruthy();
  }

  // Re-running is a no-op.
  const again = runMigrations(db, { dir: migrationsDir, dbPath });
  expect(again.applied).toEqual([]);
  expect(again.currentVersion).toBe(2);
  db.close();
});

test("migration makes a pre-migration backup and applies new migration transactionally", () => {
  const dir = mkdtempSync(join(tmpdir(), "mig-bak-"));
  const migDir = join(dir, "migrations");
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.run("INSERT INTO users (id, email, password_hash, created_at) VALUES ('u1','a@b.c','hash','2026-12-16T00:00:00Z')");

  // Copy migrations + add 003.
  const fs = require("node:fs");
  fs.mkdirSync(migDir, { recursive: true });
  for (const f of readdirSync(migrationsDir)) fs.copyFileSync(join(migrationsDir, f), join(migDir, f));
  writeFileSync(
    join(migDir, "003_extra.sql"),
    "CREATE TABLE extra_probe (id TEXT PRIMARY KEY);\nCREATE INDEX idx_extra_probe ON extra_probe(id);\n",
  );
  const res = runMigrations(db, { dir: migDir, dbPath });
  expect(res.applied).toEqual([3]);
  expect(res.currentVersion).toBe(3);
  expect(res.backupPath).toBeTruthy();
  expect(existsSync(res.backupPath!)).toBe(true);
  expect(res.backupPath!).toContain("data.db.bak.");
  // backup carries pre-002 state with user row and no extra_probe table.
  const { Database } = require("bun:sqlite");
  const bak = new Database(res.backupPath!, { readonly: true });
  expect((bak.query("SELECT email FROM users WHERE id='u1'").get() as any).email).toBe("a@b.c");
  const bakTables = (bak.query("SELECT name FROM sqlite_master WHERE type='table'").all() as any[]).map((r) => r.name);
  expect(bakTables).not.toContain("extra_probe");
  bak.close();

  // Checksum mismatch is refused.
  db.run("UPDATE schema_version SET checksum='deadbeef' WHERE version=1");
  expect(() => runMigrations(db, { dir: migDir, dbPath })).toThrow(/checksum/i);
  db.close();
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
