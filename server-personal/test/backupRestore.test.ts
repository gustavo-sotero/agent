import { expect, test } from "bun:test";
import { Database } from "bun:sqlite";
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { insertChange } from "../src/sync/changes";
import { backupAll, decryptBackup, parseArchive } from "../src/observability/backup";
import { restoreBackup, restoreTest } from "../src/observability/restore";

const KEY = "backup-restore-key-0123456789";
const CANARY = "backup-canary-not-plaintext-0123456789";

function writeFile(dir: string, rel: string, content: string) {
  const full = join(dir, rel);
  mkdirSync(join(full, ".."), { recursive: true });
  writeFileSync(full, content, "utf8");
}

test("backupAll archives and restoreBackup restores files, watch, rooms, workspaces, monitors and browser-profiles encrypted", () => {
  const dataDir = mkdtempSync(join(tmpdir(), "backup-all-"));
  const outDir = mkdtempSync(join(tmpdir(), "backup-out-"));
  const dbPath = join(dataDir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "owner@example.test",
    "$argon2id$fake",
    "2026-12-16T09:00:00Z",
  );
  insertChange(
    db,
    "u1",
    { entity: "note", id: "n1", deleted: false, stamp: "2026-12-16T09:10:00Z", payload: { text: CANARY } },
    new Date("2026-12-16T09:10:00Z"),
  );
  db.close();

  const roots: Record<string, [string, string]> = {
    files: ["notes/hello.txt", `library-${CANARY}`],
    watch: ["topic-1/snapshots/page.txt", "watch-snapshot-content"],
    rooms: ["room-1/shared/spec.md", "room-shared-content"],
    workspaces: ["job_1/output.txt", "workspace-output-content"],
    monitors: ["mon-1/state.json", "{\"monitor\":true}"],
    "browser-profiles": ["u1/s1/profile.enc", "encrypted-profile-ciphertext"],
  };
  for (const [root, [rel, content]] of Object.entries(roots)) writeFile(dataDir, `${root}/${rel}`, content);
  // Secret files never enter the archive.
  writeFile(dataDir, ".env", `SECRET=${CANARY}`);
  writeFile(dataDir, "server_model_key", CANARY);

  const result = backupAll(dataDir, outDir, KEY, { now: new Date("2026-12-16T10:00:00Z") });
  expect(result.ok).toBe(true);
  expect(result.filesCount).toBe(6);
  expect(existsSync(result.path)).toBe(true);

  const raw = readFileSync(result.path);
  expect(raw.toString("latin1")).not.toContain(CANARY);
  expect(raw.toString("latin1")).not.toContain("library-");
  const archive = parseArchive(decryptBackup(raw, KEY));
  const paths = archive.manifest.files.map((f: any) => f.path);
  expect(paths).toContain("notes/hello.txt");
  for (const [root, [rel]] of Object.entries(roots)) {
    if (root === "files") continue;
    expect(paths).toContain(`${root}/${rel}`);
  }
  expect(paths.some((p: string) => p.includes(".env") || p.includes("server_model_key"))).toBe(false);

  const restoredDir = join(dataDir, "restored");
  const restored = restoreBackup(result.path, { key: KEY, targetDir: restoredDir, now: new Date("2026-12-16T10:05:00Z") });
  expect(restored.ok).toBe(true);
  expect(restored.filesRestored).toBe(6);
  for (const [root, [rel, content]] of Object.entries(roots)) {
    expect(readFileSync(join(restoredDir, root, rel), "utf8")).toBe(content);
  }
  const restoredDb = new Database(restored.restoredDbPath, { readonly: true });
  try {
    const row = restoredDb.query("SELECT payload FROM sync_changes WHERE id = 'n1'").get() as any;
    expect(JSON.parse(row.payload).text).toBe(CANARY);
  } finally {
    restoredDb.close();
  }

  // restoreTest also verifies all files and reports the full count.
  const tested = restoreTest(result.path, { key: KEY, dataDir, tempRoot: join(dataDir, "restore-tests") });
  expect(tested.ok).toBe(true);
  expect(tested.filesRestored).toBe(6);
  expect(() =>
    restoreBackup(result.path, { key: "wrong-key-0123456789", targetDir: join(dataDir, "wrong") }),
  ).toThrow(/decrypt|wrong key|corrupt/i);
});

test("pre-migration backup is encrypted when the backup key is configured", () => {
  const dir = mkdtempSync(join(tmpdir(), "mig-backup-enc-"));
  const migDir = join(dir, "migrations");
  mkdirSync(migDir, { recursive: true });
  for (const name of readdirSync(migrationsDir).filter((f) => /^\d+_.+\.sql$/.test(f))) {
    if (Number(name.split("_")[0]) <= 14) copyFileSync(join(migrationsDir, name), join(migDir, name));
  }
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  try {
    runMigrations(db, { dir: migDir, dbPath });
    db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "u1@example.test", "x", "2026-12-16T00:00:00Z");
    const result = runMigrations(db, { dir: migrationsDir, dbPath, backupEncryptionKey: KEY });
    expect(result.applied).toContain(15);
    expect(result.backupPath).toContain(".bak.");
    expect(result.backupPath!.endsWith(".enc")).toBe(true);
    const raw = readFileSync(result.backupPath!);
    expect(raw.subarray(0, 15).toString("utf8")).not.toContain("SQLite format 3");
    const plaintext = decryptBackup(raw, KEY);
    expect(plaintext.subarray(0, 15).toString("utf8")).toBe("SQLite format 3");
  } finally {
    db.close();
  }
});
