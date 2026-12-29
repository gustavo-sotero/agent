import { expect, test } from "bun:test";
import { existsSync, mkdtempSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { listMigrations, migrationsDir, runMigrations } from "../src/db/migrate";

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

test("migration makes a pre-migration backup and applies new migration transactionally", () => {
  const dir = mkdtempSync(join(tmpdir(), "mig-bak-"));
  const migDir = join(dir, "migrations");
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  const baseline = listMigrations(migrationsDir).map((m) => m.version);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.run("INSERT INTO users (id, email, password_hash, created_at) VALUES ('u1','a@b.c','hash','2026-12-16T00:00:00Z')");

  // Copy migrations + add the next numbered migration.
  const fs = require("node:fs");
  fs.mkdirSync(migDir, { recursive: true });
  for (const f of readdirSync(migrationsDir)) fs.copyFileSync(join(migrationsDir, f), join(migDir, f));
  const nextVersion = Math.max(...baseline) + 1;
  const nextFile = `${String(nextVersion).padStart(3, "0")}_extra.sql`;
  writeFileSync(
    join(migDir, nextFile),
    "CREATE TABLE extra_probe (id TEXT PRIMARY KEY);\nCREATE INDEX idx_extra_probe ON extra_probe(id);\n",
  );
  const res = runMigrations(db, { dir: migDir, dbPath });
  expect(res.applied).toEqual([nextVersion]);
  expect(res.currentVersion).toBe(nextVersion);
  expect(res.backupPath).toBeTruthy();
  expect(existsSync(res.backupPath!)).toBe(true);
  expect(res.backupPath!).toContain("data.db.bak.");
  // backup carries pre-migration state with user row and no extra_probe table.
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

test("migration lock with a dead pid or stale age is reclaimed", () => {
  const dir = mkdtempSync(join(tmpdir(), "mig-stale-"));
  const dbPath = join(dir, "data.db");
  writeFileSync(dbPath + ".migrate.lock", JSON.stringify({ pid: 999999, at: Date.now() }));
  const db = openDb(dbPath);
  expect(() => runMigrations(db, { dir: migrationsDir, dbPath })).not.toThrow();
  db.close();
  expect(existsSync(dbPath + ".migrate.lock")).toBe(false);
});

test("001 schema has no plaintext secret columns", () => {
  const sqlFiles = readdirSync(migrationsDir).filter((f) => f.endsWith(".sql"));
  for (const f of sqlFiles) {
    const sql = readFileSync(join(migrationsDir, f), "utf8").toLowerCase();
    expect(sql).not.toMatch(/\b(password|secret|token|api_key)\b(?!_hash)/);
  }
});

test("per-migration upgrade preserves rows, constraints and reaches latest", () => {
  const all = readdirSync(migrationsDir).filter((f) => f.endsWith(".sql")).sort();
  const latest = all.length;
  expect(latest).toBeGreaterThanOrEqual(13);
  const stageTables: Record<number, string[]> = {
    2: ["routines", "kv_state"],
    3: ["policies", "approvals", "user_flags"],
    4: ["monitors"],
    5: ["commands", "command_acks", "mail_inbound_messages", "pages", "share_links", "vault_items"],
    6: ["mail_identities", "mail_owners", "mail_aliases", "mail_threads", "mail_messages", "mail_drafts", "library_items", "library_chunks", "library_derivatives", "library_shares", "receipts", "subscriptions", "obligations"],
    7: ["browser_sessions", "browser_profiles", "browser_input_grants", "oauth_states", "connections", "mcp_clients", "mcp_tokens", "mcp_requests", "app_data_snapshots"],
    8: ["watch_topics", "watch_evidence", "meetings", "meeting_media", "meeting_transcripts", "meeting_chunks", "meeting_suggestions"],
    9: ["rooms", "room_agents", "room_tasks", "room_messages", "room_shared_files", "room_agent_memory"],
    10: ["vault_fill_grants", "vault_origin_consents", "vault_issuer_consumed"],
  };
  for (let v = 2; v <= latest; v++) {
    const dir = mkdtempSync(join(tmpdir(), `mig-upgrade-${v}-`));
    const partial = join(dir, "partial");
    const dbPath = join(dir, "data.db");
    const fs = require("node:fs");
    fs.mkdirSync(partial, { recursive: true });
    for (const file of all.slice(0, v - 1)) {
      fs.copyFileSync(join(migrationsDir, file), join(partial, file));
    }
    const db = openDb(dbPath);
    const first = runMigrations(db, { dir: partial, dbPath });
    expect(first.currentVersion).toBe(v - 1);
    db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
      "u1", "keep@example.test", "hash", "2026-12-16T00:00:00Z",
    );
    const second = runMigrations(db, { dir: migrationsDir, dbPath });
    expect(second.currentVersion).toBe(latest);
    expect(second.applied).toEqual(Array.from({ length: latest - (v - 1) }, (_, i) => v + i));
    const user = db.query("SELECT email FROM users WHERE id = 'u1'").get() as any;
    expect(user?.email).toBe("keep@example.test");
    const tables = (db.query("SELECT name FROM sqlite_master WHERE type='table'").all() as any[]).map((r) => r.name);
    for (const [stage, names] of Object.entries(stageTables)) {
      if (Number(stage) <= v) for (const table of names) expect(tables).toContain(table);
    }
    if (v >= 13) {
      const cols = (db.query("PRAGMA table_info(approvals)").all() as any[]).map((r) => r.name);
      expect(cols).toContain("decided_by");
    }
    expect(db.query("PRAGMA foreign_key_check").all()).toEqual([]);
    db.close();
  }
});
