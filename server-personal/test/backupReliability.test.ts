import { expect, test } from "bun:test";
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { pruneBackups } from "../src/observability/backup";
import { createServer, runBackupMaintenance } from "../src/server/main";
import { loadConfig } from "../src/shared/config";
import { createLogger } from "../src/shared/log";
import { Metrics } from "../src/observability/metrics";

const SECRET = "host-internal-secret-0123456789abcdef";
const silentLogger = createLogger({ sink: () => {}, level: "error", canaries: [SECRET] });
const DAY = 24 * 60 * 60 * 1000;

function stamp(d: Date): string {
  return d.toISOString().replace(/[-:.]/g, "");
}

test("pruneBackups keeps only the newest backup per UTC day for the daily window", () => {
  const dir = mkdtempSync(join(tmpdir(), "prune-sameday-"));
  const backupDir = join(dir, "backups");
  mkdirSync(backupDir, { recursive: true });
  const names: string[] = [];
  const start = Date.UTC(2026, 0, 1, 0, 0, 0);
  for (let day = 0; day < 20; day++) {
    for (const hour of [0, 5]) {
      const d = new Date(start + day * DAY + hour * 60 * 60 * 1000);
      const name = `backup-${stamp(d)}.enc`;
      names.push(name);
      writeFileSync(join(backupDir, name), "x");
    }
  }
  const res = pruneBackups(backupDir, { dailyKeep: 14, weeklyKeep: 0 });
  expect(res.kept.length).toBe(14);
  expect(res.pruned).toBe(26);
  const keptNames = readdirSync(backupDir);
  expect(keptNames.length).toBe(14);
  // Newest file of each of the last 14 distinct days, never both same-day copies.
  for (let day = 6; day < 20; day++) {
    const latest = names[day * 2 + 1];
    const earlier = names[day * 2];
    expect(keptNames).toContain(latest);
    expect(keptNames).not.toContain(earlier);
  }
  for (let day = 0; day < 6; day++) {
    expect(keptNames).not.toContain(names[day * 2]);
    expect(keptNames).not.toContain(names[day * 2 + 1]);
  }
});

test("pruneBackups keeps one per older ISO week and never promotes same-day extras to weekly", () => {
  const dir = mkdtempSync(join(tmpdir(), "prune-weekly-"));
  const backupDir = join(dir, "backups");
  mkdirSync(backupDir, { recursive: true });
  const start = Date.UTC(2026, 0, 1, 2, 0, 0);
  // 70 consecutive days plus 3 same-day bursts on the newest day.
  const all: { name: string; day: number; burst: boolean }[] = [];
  for (let i = 0; i < 70; i++) {
    const d = new Date(start + i * DAY);
    const name = `backup-${stamp(d)}.enc`;
    all.push({ name, day: i, burst: false });
    writeFileSync(join(backupDir, name), "x");
  }
  for (let h = 1; h <= 3; h++) {
    const d = new Date(start + 69 * DAY + h * 60 * 60 * 1000);
    const name = `backup-${stamp(d)}.enc`;
    all.push({ name, day: 69, burst: true });
    writeFileSync(join(backupDir, name), "x");
  }
  const res = pruneBackups(backupDir, { dailyKeep: 14, weeklyKeep: 8 });
  expect(res.kept.length).toBe(22);
  const remaining = new Set(readdirSync(backupDir));
  // Only the newest of the 4 newest-day backups is kept.
  const bursts = all.filter((x) => x.day === 69).map((x) => x.name);
  expect(bursts.filter((n) => remaining.has(n)).length).toBe(1);
  // Older kept files are in distinct ISO weeks.
  const older = all.filter((x) => remaining.has(x.name) && x.day < 69 - 13);
  const weeks = new Set(
    older.map((x) => {
      const d = new Date(start + x.day * DAY);
      const diff = (d.getUTCDay() + 6) % 7;
      return new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate() - diff)).toISOString().slice(0, 10);
    }),
  );
  expect(older.length).toBeGreaterThanOrEqual(1);
  expect(weeks.size).toBe(older.length);
});

test("scheduled backup maintenance creates backups, runs restore-test once due, copies offsite and cleans temp dirs", async () => {
  const dir = mkdtempSync(join(tmpdir(), "backup-maint-"));
  const offsite = mkdtempSync(join(tmpdir(), "backup-offsite-"));
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
    BACKUP_ENCRYPTION_KEY: "backup-key-0123456789abcdef",
    BACKUP_OFFSITE_DIR: offsite,
  });
  const app = createServer(cfg, { port: 0, logger: silentLogger, metrics: new Metrics() });
  try {
    const t0 = new Date("2026-12-16T10:00:00Z");
    const first = runBackupMaintenance(app, { now: t0 });
    expect(first.backup?.ok).toBe(true);
    expect(first.restoreTest?.ok).toBe(true);
    expect(first.restoreTestError).toBeUndefined();
    expect(existsSync(first.backup!.path)).toBe(true);
    const offsiteCopies = readdirSync(offsite).filter((n) => n.endsWith(".enc"));
    expect(offsiteCopies.length).toBe(1);
    expect(readFileSync(join(offsite, offsiteCopies[0])).equals(readFileSync(first.backup!.path))).toBe(true);
    const kvSuccess = JSON.parse((app.db.query("SELECT value FROM kv_state WHERE key = 'backup.last_success'").get() as any).value);
    expect(kvSuccess.createdAt).toBe(t0.toISOString());
    const kvRestore = JSON.parse(
      (app.db.query("SELECT value FROM kv_state WHERE key = 'backup.last_restore_test'").get() as any).value,
    );
    expect(kvRestore.ok).toBe(true);
    const restoreTestsDir = join(dir, "restore-tests");
    if (existsSync(restoreTestsDir)) expect(readdirSync(restoreTestsDir)).toEqual([]);

    // Same clock: neither backup nor restore-test is due again.
    const second = runBackupMaintenance(app, { now: t0 });
    expect(second.backup).toBeNull();
    expect(second.restoreTest).toBeNull();

    // Two hours later with hourly restore-test interval: restore runs but backup is not due.
    const t2 = new Date(t0.getTime() + 2 * 60 * 60 * 1000);
    const third = runBackupMaintenance(app, { now: t2, restoreTestDueMs: 60 * 60 * 1000 });
    expect(third.backup).toBeNull();
    expect(third.restoreTest?.ok).toBe(true);
    expect(third.restoreTest?.testedAt).toBe(t2.toISOString());
    if (existsSync(restoreTestsDir)) expect(readdirSync(restoreTestsDir)).toEqual([]);

    // Next day: backup is due and offsite gets a second copy (restore test also 24h+ due).
    const t3 = new Date(t0.getTime() + DAY + 3 * 60 * 60 * 1000);
    const fourth = runBackupMaintenance(app, { now: t3, restoreTestDueMs: DAY });
    expect(fourth.backup?.ok).toBe(true);
    expect(fourth.restoreTest?.ok).toBe(true);
    expect(readdirSync(offsite).filter((n) => n.endsWith(".enc")).length).toBe(2);
  } finally {
    await app.stop();
  }
});
