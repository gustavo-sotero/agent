import { expect, test } from "bun:test";
import { Database } from "bun:sqlite";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { listMigrations, migrationsDir, runMigrations } from "../src/db/migrate";
import { Metrics } from "../src/observability/metrics";
import { createLogger } from "../src/shared/log";
import { insertChange } from "../src/sync/changes";
import { Audit } from "../src/observability/audit";
import {
  createBackup,
  decryptBackup,
  parseArchive,
  pruneBackups,
  BACKUP_MAGIC,
} from "../src/observability/backup";
import { restoreBackup, restoreTest } from "../src/observability/restore";

const KEY = "backup-encryption-key-0123456789";
const CANARY = "secret-file-canary-should-not-be-in-backup";
const silentLogger = createLogger({ sink: () => {}, level: "error" });

function setup() {
  const dir = mkdtempSync(join(tmpdir(), "backup-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "owner@example.com",
    "$argon2id$fakehash",
    "2026-12-16T09:00:00Z",
  );
  insertChange(
    db,
    "u1",
    { entity: "note", id: "n1", deleted: false, stamp: "2026-12-16T09:10:00Z", payload: { text: "hello backup" } },
    new Date("2026-12-16T09:10:00Z"),
  );
  Audit.record(db, { userId: "u1", event: "test.backup" }, new Date("2026-12-16T09:15:00Z"));

  mkdirSync(join(dir, "files", "notes"), { recursive: true });
  writeFileSync(join(dir, "files", "notes", "hello.txt"), "library content", "utf8");
  writeFileSync(join(dir, "server_model_key"), CANARY, "utf8");
  writeFileSync(join(dir, ".env"), `HOST_INTERNAL_SECRET=${CANARY}\n`, "utf8");
  writeFileSync(join(dir, "files", "server_model_key"), CANARY, "utf8");
  return { dir, db };
}

function listFilesRecursive(root: string): string[] {
  if (!existsSync(root)) return [];
  const out: string[] = [];
  const walk = (d: string, prefix: string) => {
    for (const entry of readdirSync(d, { withFileTypes: true })) {
      const rel = prefix ? `${prefix}/${entry.name}` : entry.name;
      if (entry.isDirectory()) walk(join(d, entry.name), rel);
      else out.push(rel);
    }
  };
  walk(root, "");
  return out;
}

test("encrypted backup roundtrip restores schema, row counts, sample data and files without secret keys", () => {
  const { dir, db } = setup();
  const metrics = new Metrics();
  try {
    const now = new Date("2026-12-16T10:00:00Z");
    const result = createBackup(db, { dataDir: dir, key: KEY, now, metrics, logger: silentLogger });
    expect(result.ok).toBe(true);
    expect(result.path).toContain(join(dir, "backups"));
    expect(result.path.endsWith(".enc")).toBe(true);
    expect(existsSync(result.path)).toBe(true);
    expect(result.schemaVersion).toBe(listMigrations(migrationsDir).at(-1)!.version);
    expect(result.rowCounts.users).toBe(1);
    expect(result.rowCounts.sync_changes).toBe(1);
    expect(result.filesCount).toBe(1);

    const raw = readFileSync(result.path);
    expect(raw.subarray(0, BACKUP_MAGIC.length).equals(BACKUP_MAGIC)).toBe(true);
    expect(raw.toString("latin1")).not.toContain("SQLite format 3");
    expect(raw.toString("latin1")).not.toContain(CANARY);
    expect(raw.toString("latin1")).not.toContain("library content");

    // Decrypted archive still excludes secret files/keys (only the DB snapshot + files/hello.txt).
    const plaintext = decryptBackup(raw, KEY);
    const archive = parseArchive(plaintext);
    expect(archive.manifest.files.map((f: any) => f.path)).toEqual(["notes/hello.txt"]);
    expect(archive.manifest.sample.userEmail).toBe("owner@example.com");
    expect(archive.manifest.sample.syncMaxSeq).toBe(1);
    expect(plaintext.toString("utf8")).not.toContain(CANARY);
    expect(plaintext.toString("utf8")).not.toContain("server_model_key");

    const restored = restoreTest(result.path, {
      key: KEY,
      dataDir: dir,
      tempRoot: join(dir, "restore-tests"),
      now: new Date("2026-12-16T10:05:00Z"),
      db,
      metrics,
      logger: silentLogger,
    });
    expect(restored.ok).toBe(true);
    expect(restored.schemaVersion).toBe(listMigrations(migrationsDir).at(-1)!.version);
    expect(restored.rowCounts.users).toBe(1);
    expect(restored.rowCounts.sync_changes).toBe(1);
    expect(restored.filesRestored).toBe(1);
    expect(restored.sample).toEqual({ userEmail: "owner@example.com", syncMaxSeq: 1 });
    expect(existsSync(restored.restoredDbPath)).toBe(true);

    const restoredDb = new Database(restored.restoredDbPath, { readonly: true });
    try {
      expect((restoredDb.query("SELECT email FROM users WHERE id = 'u1'").get() as any).email).toBe("owner@example.com");
      const payload = JSON.parse((restoredDb.query("SELECT payload FROM sync_changes WHERE id = 'n1'").get() as any).payload);
      expect(payload).toEqual({ text: "hello backup" });
      const versions = restoredDb.query("SELECT MAX(version) AS v FROM schema_version").get() as any;
      expect(versions.v).toBe(listMigrations(migrationsDir).at(-1)!.version);
    } finally {
      restoredDb.close();
    }
    expect(readFileSync(join(restored.restoredFilesDir, "notes", "hello.txt"), "utf8")).toBe("library content");
    const restoredNames = listFilesRecursive(join(dir, "restore-tests"));
    expect(restoredNames.some((n) => n.includes("server_model_key") || n.includes(".env"))).toBe(false);

    const metricsText = metrics.render();
    expect(metricsText).toContain("backup_runs_total");
    expect(metricsText).toContain("backup_restore_tests_total");
    expect(metricsText).toContain("backup_last_success_timestamp_seconds");
    expect(metricsText).toContain("backup_last_restore_test_timestamp_seconds");
    const kvSuccess = db.query("SELECT value FROM kv_state WHERE key = 'backup.last_success'").get() as any;
    expect(JSON.parse(kvSuccess.value).path).toBe(result.path);
    const kvRestore = db.query("SELECT value FROM kv_state WHERE key = 'backup.last_restore_test'").get() as any;
    expect(JSON.parse(kvRestore.value).ok).toBe(true);
  } finally {
    db.close();
  }
});

test("restore fails on wrong key and on a corrupt backup", () => {
  const { dir, db } = setup();
  const metrics = new Metrics();
  try {
    const result = createBackup(db, { dataDir: dir, key: KEY, now: new Date("2026-12-16T10:00:00Z"), metrics });
    expect(() =>
      restoreTest(result.path, {
        key: "a-completely-different-key",
        dataDir: dir,
        tempRoot: join(dir, "restore-wrong"),
        metrics,
        db,
      }),
    ).toThrow(/decrypt|wrong key|corrupt/i);
    expect(() =>
      restoreBackup(result.path, { key: "a-completely-different-key", targetDir: join(dir, "direct-wrong") }),
    ).toThrow(/decrypt|wrong key|corrupt/i);

    const bytes = readFileSync(result.path);
    const corrupted = Buffer.from(bytes);
    corrupted[Math.floor(corrupted.length / 2)] ^= 0xff;
    const corruptPath = join(dir, "corrupt.enc");
    writeFileSync(corruptPath, corrupted);
    expect(() =>
      restoreTest(corruptPath, { key: KEY, dataDir: dir, tempRoot: join(dir, "restore-corrupt"), metrics, db }),
    ).toThrow(/corrupt|decrypt/i);

    const truncatedPath = join(dir, "truncated.enc");
    writeFileSync(truncatedPath, bytes.subarray(0, 20));
    expect(() => restoreBackup(truncatedPath, { key: KEY, targetDir: join(dir, "direct-trunc") })).toThrow(/corrupt/i);

    const text = metrics.render();
    expect(text).toContain("backup_restore_test_failures_total");
    expect(text).toMatch(/backup_restore_test_failures_total \d+/);
  } finally {
    db.close();
  }
});

test("backup fails cleanly without key and records failure metric", () => {
  const { dir, db } = setup();
  const metrics = new Metrics();
  try {
    expect(() => createBackup(db, { dataDir: dir, key: "", metrics })).toThrow(/BACKUP_ENCRYPTION_KEY/);
    expect(metrics.render()).toMatch(/backup_failures_total \d+/);
    expect(existsSync(join(dir, "backups"))).toBe(false);
  } finally {
    db.close();
  }
});

test("pruneBackups keeps 14 daily + 8 weekly snapshots and deletes older ones", () => {
  const dir = mkdtempSync(join(tmpdir(), "prune-"));
  const backupDir = join(dir, "backups");
  mkdirSync(backupDir, { recursive: true });
  const names: string[] = [];
  // 120 consecutive daily backups.
  const start = Date.UTC(2026, 7, 1, 2, 0, 0);
  for (let i = 0; i < 120; i++) {
    const d = new Date(start + i * 24 * 60 * 60 * 1000);
    const stamp = d.toISOString().replace(/[-:.]/g, "");
    const name = `backup-${stamp}.enc`;
    names.push(name);
    writeFileSync(join(backupDir, name), "x");
  }
  const res = pruneBackups(backupDir, { dailyKeep: 14, weeklyKeep: 8 });
  expect(res.kept.length).toBe(22);
  expect(res.pruned).toBe(98);
  const remaining = readdirSync(backupDir).sort();
  expect(remaining.length).toBe(22);
  // Newest 14 are all kept.
  for (const name of names.slice(-14)) {
    expect(remaining).toContain(name);
  }
  // Older kept ones are at most 8 and one per distinct week.
  const olderKept = names.slice(0, -14).filter((n) => remaining.includes(n));
  expect(olderKept.length).toBe(8);
  expect(olderKept.length).toBeLessThanOrEqual(8);
  expect(remaining).not.toContain(names[0]);
});

test("createBackup prunes old snapshots according to retention", () => {
  const { dir, db } = setup();
  const metrics = new Metrics();
  try {
    const dates = [
      "2026-12-01T10:00:00Z",
      "2026-12-08T10:00:00Z",
      "2026-12-15T10:00:00Z",
      "2026-12-22T10:00:00Z",
    ];
    const paths: string[] = [];
    let last: any = null;
    for (const date of dates) {
      last = createBackup(db, {
        dataDir: dir,
        key: KEY,
        now: new Date(date),
        dailyKeep: 2,
        weeklyKeep: 1,
        metrics,
      });
      paths.push(last.path);
    }
    // Newest 2 daily + 1 older weekly.
    expect(last.kept).toBe(3);
    expect(last.pruned).toBe(1);
    expect(existsSync(paths[0])).toBe(false);
    expect(existsSync(paths[1])).toBe(true);
    expect(existsSync(paths[2])).toBe(true);
    expect(existsSync(paths[3])).toBe(true);
    expect(statSync(paths[3]).size).toBeGreaterThan(100);
  } finally {
    db.close();
  }
});

