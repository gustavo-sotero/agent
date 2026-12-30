import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { Metrics } from "../src/observability/metrics";
import { Audit } from "../src/observability/audit";
import { listChanges } from "../src/sync/changes";
import { pushChanges } from "../src/sync/push";
import { createHost } from "../src/host/main";
import { InternalClient } from "../src/jobs/internalClient";
import { Dispatcher, markScheduleRunState } from "../src/jobs/dispatcher";
import { getJob } from "../src/jobs/queue";
import { createLogger } from "../src/shared/log";
import { passthroughSandboxOptions } from "./helpers/sandbox";
import {
  MISSED_SLOT_THRESHOLD_MS,
  formatSlot,
  latestDueSlot,
  nextSlotAfter,
  normalizeSchedule,
  parseWeekly,
} from "../src/scheduler/slots";
import { deleteRoutine, getRoutine, listRoutines, upsertRoutine } from "../src/scheduler/routines";
import { AUTO_ONLINE_WINDOW_MS, createScheduler, resolveRoutineLocation, tick } from "../src/scheduler/scheduler";
import { createServer } from "../src/server/main";
import { putPolicy } from "../src/policy/store";

const SECRET = "host-internal-secret-0123456789abcdef";
const silentLogger = createLogger({ sink: () => {}, level: "error", canaries: [SECRET] });

function makeEnv() {
  const dir = mkdtempSync(join(tmpdir(), "sched-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "u1@example.com",
    "$argon2id$fake",
    "2026-12-01T00:00:00.000Z",
  );
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
  });
  putPolicy(db, "u1", { version: 1, rules: [{ id: "allow-all", scope: "global", decision: "allow" }] });
  return { dir, dbPath, db, cfg, metrics: new Metrics() };
}

function setDeviceLastSeen(db: any, lastSeen: string | null, revokedAt: string | null = null) {
  db.query("DELETE FROM devices WHERE user_id = ?").run("u1");
  db.query(
    "INSERT INTO devices (id, user_id, name, platform, token_hash, last_seen, revoked_at, push_token, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, NULL, ?)",
  ).run("dev1", "u1", "Phone", "android", "hash-dev1", lastSeen, revokedAt, "2026-12-01T00:00:00.000Z");
}

function addDevice(
  db: any,
  id: string,
  lastSeen: string | null,
  revokedAt: string | null = null,
  userId: string = "u1",
) {
  db.query(
    "INSERT INTO devices (id, user_id, name, platform, token_hash, last_seen, revoked_at, push_token, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, NULL, ?)",
  ).run(id, userId, "Phone", "android", `hash-${id}`, lastSeen, revokedAt, "2026-12-01T00:00:00.000Z");
}

test("slot math handles daily, weekly, at and interval schedules", () => {
  const daily = normalizeSchedule({ kind: "daily", spec: "09:30" });
  expect(latestDueSlot(daily, Date.parse("2026-12-16T09:29:59Z"))).toBe(Date.parse("2026-12-15T09:30:00Z"));
  expect(latestDueSlot(daily, Date.parse("2026-12-16T09:30:00Z"))).toBe(Date.parse("2026-12-16T09:30:00Z"));
  expect(formatSlot(nextSlotAfter(daily, Date.parse("2026-12-16T09:30:00Z"))!)).toBe("2026-12-17T09:30:00.000Z");

  expect(parseWeekly("MON,WED,FRI 07:15")).toEqual({ days: [1, 3, 5], hour: 7, minute: 15 });
  const weekly = normalizeSchedule({ kind: "weekly", spec: "MON,WED 07:15" });
  // 2026-12-16 is a Wednesday.
  expect(latestDueSlot(weekly, Date.parse("2026-12-16T08:00:00Z"))).toBe(Date.parse("2026-12-16T07:15:00Z"));
  expect(latestDueSlot(weekly, Date.parse("2026-12-16T07:14:59Z"))).toBe(Date.parse("2026-12-14T07:15:00Z"));

  const at = normalizeSchedule({ kind: "at", spec: "2026-12-16T10:00" });
  expect(latestDueSlot(at, Date.parse("2026-12-16T09:59:59Z"))).toBeNull();
  expect(latestDueSlot(at, Date.parse("2026-12-16T10:00:00Z"))).toBe(Date.parse("2026-12-16T10:00:00Z"));

  const interval = normalizeSchedule({ kind: "interval", spec: "15" });
  const created = Date.parse("2026-12-16T10:00:00Z");
  expect(latestDueSlot(interval, created + 14 * 60_000, created)).toBeNull();
  expect(latestDueSlot(interval, created + 15 * 60_000 + 1000, created)).toBe(created + 15 * 60_000);
  expect(MISSED_SLOT_THRESHOLD_MS).toBe(10 * 60_000);
  expect(() => normalizeSchedule({ kind: "daily", spec: "25:00" })).toThrow();
  expect(() => normalizeSchedule("nonsense")).toThrow();
});

test("scheduler tick claims a due slot once, prevents duplicates and stores the run", async () => {
  const env = makeEnv();
  try {
    const created = new Date("2026-12-16T08:00:00Z");
    const routine = upsertRoutine(
      env.db,
      "u1",
      {
        routineId: "r-brief",
        name: "Morning brief",
        prompt: "Summarize my day",
        location: "server",
        schedule: { kind: "daily", spec: "09:00" },
        enabled: true,
      },
      created,
    );
    expect(routine.routineId).toBe("r-brief");
    const schedule = env.db.query("SELECT * FROM schedules WHERE routine_id = 'r-brief'").get() as any;
    expect(schedule.enabled).toBe(1);
    expect(schedule.kind).toBe("daily");
    expect(JSON.parse(schedule.spec)).toEqual({ kind: "daily", spec: "09:00" });

    const now = new Date("2026-12-16T09:00:10Z");
    const first = await tick(env.db, { metrics: env.metrics }, now);
    expect(first.due).toBe(1);
    expect(first.claimed).toBe(1);
    expect(first.queued).toBe(1);
    expect(first.jobs.length).toBe(1);
    const runs = env.db.query("SELECT * FROM schedule_runs WHERE schedule_id = ?").all(schedule.id) as any[];
    expect(runs.length).toBe(1);
    expect(runs[0].slot).toBe("2026-12-16T09:00:00.000Z");
    expect(runs[0].state).toBe("queued");
    expect(runs[0].job_id).toBe(first.jobs[0]);

    const job = getJob(env.db, first.jobs[0])!;
    expect(job.kind).toBe("agent");
    expect(job.idempotencyKey).toBe(`sched:${schedule.id}:2026-12-16T09:00:00.000Z`);
    expect(job.payload).toMatchObject({
      routineId: "r-brief",
      routineName: "Morning brief",
      prompt: "Summarize my day",
      slot: "2026-12-16T09:00:00.000Z",
      effectiveLocation: "server",
      delayed: false,
    });

    const second = await tick(env.db, { metrics: env.metrics }, now);
    expect(second.claimed).toBe(0);
    expect(second.duplicatePrevented).toBe(1);
    const later = await tick(env.db, { metrics: env.metrics }, new Date("2026-12-16T09:05:00Z"));
    expect(later.claimed).toBe(0);
    expect(later.duplicatePrevented).toBe(1);
    expect((env.db.query("SELECT COUNT(*) AS n FROM schedule_runs").get() as any).n).toBe(1);
    expect((env.db.query("SELECT COUNT(*) AS n FROM jobs").get() as any).n).toBe(1);
    expect(env.db.query("SELECT state FROM schedule_runs").get()).toEqual({ state: "queued" });

    const events = Audit.list(env.db).map((e) => e.event);
    expect(events).toContain("scheduler.run_claimed");
    const metricsText = env.metrics.render();
    expect(metricsText).toContain("scheduler_ticks_total");
    expect(metricsText).toContain("scheduler_runs_claimed_total");
    expect(metricsText).toContain("scheduler_duplicate_prevented_total");
  } finally {
    env.db.close();
  }
});

test("concurrent ticks and instances produce a single claim", async () => {
  const env = makeEnv();
  const db2 = openDb(env.dbPath);
  try {
    upsertRoutine(
      env.db,
      "u1",
      {
        routineId: "r-conc",
        name: "Concurrent",
        prompt: "p",
        location: "server",
        schedule: { kind: "daily", spec: "09:00" },
      },
      new Date("2026-12-16T08:00:00Z"),
    );
    const now = new Date("2026-12-16T09:00:05Z");
    const [a, b] = await Promise.all([
      tick(env.db, { metrics: env.metrics }, now),
      tick(db2, { metrics: env.metrics }, now),
    ]);
    expect(a.claimed + b.claimed).toBe(1);
    expect(a.jobs.length + b.jobs.length).toBe(1);
    expect((env.db.query("SELECT COUNT(*) AS n FROM schedule_runs").get() as any).n).toBe(1);
    expect((env.db.query("SELECT COUNT(*) AS n FROM jobs").get() as any).n).toBe(1);
    expect(a.duplicatePrevented + b.duplicatePrevented).toBe(1);

    // Same-db in-process overlap guard with a slow dispatch callback.
    upsertRoutine(
      env.db,
      "u1",
      {
        routineId: "r-conc2",
        name: "Concurrent2",
        prompt: "p",
        location: "server",
        schedule: { kind: "daily", spec: "09:00" },
      },
      new Date("2026-12-16T08:00:00Z"),
    );
    let release!: () => void;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    const sched = createScheduler({ db: env.db, metrics: env.metrics, dispatch: () => gate });
    const p1 = sched.tick(now);
    const p2 = await sched.tick(now);
    expect(p2.skippedOverlap).toBe(true);
    release();
    const r1 = await p1;
    expect(r1.claimed).toBe(1);
  } finally {
    await db2.close();
    env.db.close();
  }
});

test("missed slot (>10min late) runs once with a delay note", async () => {
  const env = makeEnv();
  try {
    upsertRoutine(
      env.db,
      "u1",
      {
        routineId: "r-miss",
        name: "Missed",
        prompt: "p",
        location: "server",
        schedule: { kind: "daily", spec: "09:00" },
      },
      new Date("2026-12-15T08:00:00Z"),
    );
    const lateNow = new Date("2026-12-17T10:30:00Z");
    const first = await tick(env.db, { metrics: env.metrics }, lateNow);
    expect(first.claimed).toBe(1);
    expect(first.missed).toBe(1);
    expect(first.queued).toBe(1);
    const run = env.db.query("SELECT * FROM schedule_runs").get() as any;
    expect(run.slot).toBe("2026-12-17T09:00:00.000Z");
    expect(run.state).toBe("queued");
    expect(String(run.detail)).toMatch(/delay|late|missed/i);
    expect(String(run.detail)).toContain("90m");

    const second = await tick(env.db, { metrics: env.metrics }, new Date("2026-12-17T10:31:00Z"));
    expect(second.claimed).toBe(0);
    expect(second.duplicatePrevented).toBe(1);
    expect((env.db.query("SELECT COUNT(*) AS n FROM schedule_runs").get() as any).n).toBe(1);
    expect((env.db.query("SELECT COUNT(*) AS n FROM jobs").get() as any).n).toBe(1);
    expect(env.metrics.render()).toContain("scheduler_missed_runs_total");
  } finally {
    env.db.close();
  }
});

test("resolveRoutineLocation: explicit locations and auto presence boundaries", () => {
  const env = makeEnv();
  try {
    const nowMs = Date.parse("2026-12-16T09:00:00.000Z");
    const iso = (offsetMs: number) => new Date(nowMs - offsetMs).toISOString();

    // Explicit locations never consult device presence.
    expect(resolveRoutineLocation(env.db, "u1", "phone", nowMs)).toEqual({
      location: "phone",
      reason: "location=phone",
    });
    expect(resolveRoutineLocation(env.db, "u1", "server", nowMs)).toEqual({
      location: "server",
      reason: "location=server",
    });
    setDeviceLastSeen(env.db, iso(1_000));
    expect(resolveRoutineLocation(env.db, "u1", "phone", nowMs).location).toBe("phone");
    expect(resolveRoutineLocation(env.db, "u1", "server", nowMs).location).toBe("server");

    // Online within window: 30s -> phone.
    setDeviceLastSeen(env.db, iso(30_000));
    expect(resolveRoutineLocation(env.db, "u1", "auto", nowMs)).toEqual({
      location: "phone",
      reason: "auto=phone_online",
    });

    // Inclusive boundary at exactly AUTO_ONLINE_WINDOW_MS (60s) -> phone.
    expect(AUTO_ONLINE_WINDOW_MS).toBe(60_000);
    setDeviceLastSeen(env.db, iso(AUTO_ONLINE_WINDOW_MS));
    expect(resolveRoutineLocation(env.db, "u1", "auto", nowMs)).toEqual({
      location: "phone",
      reason: "auto=phone_online",
    });

    // 61s offline -> server.
    setDeviceLastSeen(env.db, iso(AUTO_ONLINE_WINDOW_MS + 1_000));
    expect(resolveRoutineLocation(env.db, "u1", "auto", nowMs)).toEqual({
      location: "server",
      reason: "auto=server_offline",
    });

    // No devices -> server (offline).
    env.db.query("DELETE FROM devices WHERE user_id = ?").run("u1");
    expect(resolveRoutineLocation(env.db, "u1", "auto", nowMs)).toEqual({
      location: "server",
      reason: "auto=server_offline",
    });

    // Null last_seen -> server (offline).
    setDeviceLastSeen(env.db, null);
    expect(resolveRoutineLocation(env.db, "u1", "auto", nowMs).location).toBe("server");

    // Multiple devices: one recent keeps the routine on the phone.
    env.db.query("DELETE FROM devices WHERE user_id = ?").run("u1");
    addDevice(env.db, "dev-old", iso(120_000));
    addDevice(env.db, "dev-recent", iso(15_000));
    addDevice(env.db, "dev-revoked", iso(1_000), "2026-12-16T08:00:00.000Z");
    expect(resolveRoutineLocation(env.db, "u1", "auto", nowMs)).toEqual({
      location: "phone",
      reason: "auto=phone_online",
    });

    // Revoked recent device is ignored; only the old active device remains -> server.
    env.db.query("DELETE FROM devices WHERE id = 'dev-recent'").run();
    expect(resolveRoutineLocation(env.db, "u1", "auto", nowMs)).toEqual({
      location: "server",
      reason: "auto=server_offline",
    });

    // Another user's recent device does not make this user online.
    env.db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
      "u2",
      "u2@example.com",
      "$argon2id$fake",
      "2026-12-01T00:00:00.000Z",
    );
    addDevice(env.db, "dev-u2", iso(1_000), null, "u2");
    expect(resolveRoutineLocation(env.db, "u1", "auto", nowMs).location).toBe("server");
    expect(resolveRoutineLocation(env.db, "u2", "auto", nowMs).location).toBe("phone");
  } finally {
    env.db.close();
  }
});

test("auto routine runs on phone when device is online, server when offline", async () => {
  const env = makeEnv();
  try {
    const created = new Date("2026-12-16T08:00:00Z");
    upsertRoutine(
      env.db,
      "u1",
      {
        routineId: "r-auto",
        name: "Auto",
        prompt: "p",
        location: "auto",
        schedule: { kind: "daily", spec: "09:00" },
      },
      created,
    );
    const now = new Date("2026-12-16T09:00:05Z");
    setDeviceLastSeen(env.db, new Date(now.getTime() - 60_000).toISOString());
    const online = await tick(env.db, { metrics: env.metrics }, now);
    expect(online.claimed).toBe(1);
    expect(online.phone).toBe(1);
    expect(online.queued).toBe(0);
    expect(online.jobs.length).toBe(0);
    const run1 = env.db.query("SELECT * FROM schedule_runs").get() as any;
    expect(run1.state).toBe("phone");
    expect(run1.location).toBe("phone");
    expect(run1.job_id).toBeNull();
    expect(String(run1.detail)).toContain("auto=phone_online");

    // Offline for 61s: server owns and queues the job.
    upsertRoutine(
      env.db,
      "u1",
      {
        routineId: "r-auto-off",
        name: "AutoOff",
        prompt: "p",
        location: "auto",
        schedule: { kind: "daily", spec: "09:10" },
      },
      created,
    );
    const later = new Date("2026-12-16T09:10:00Z");
    setDeviceLastSeen(env.db, new Date(later.getTime() - 61_000).toISOString());
    const offline = await tick(env.db, { metrics: env.metrics }, later);
    expect(offline.claimed).toBe(1);
    expect(offline.queued).toBe(1);
    expect(offline.phone).toBe(0);
    const serverRun = env.db
      .query("SELECT * FROM schedule_runs WHERE schedule_id = (SELECT id FROM schedules WHERE routine_id = 'r-auto-off')")
      .get() as any;
    expect(serverRun.state).toBe("queued");
    expect(serverRun.location).toBe("server");
    expect(String(serverRun.detail)).toContain("auto=server_offline");

    // Revoked device is ignored even if last_seen is recent -> server.
    upsertRoutine(
      env.db,
      "u1",
      {
        routineId: "r-auto-revoked",
        name: "AutoRevoked",
        prompt: "p",
        location: "auto",
        schedule: { kind: "daily", spec: "09:20" },
      },
      created,
    );
    const t3 = new Date("2026-12-16T09:20:00Z");
    setDeviceLastSeen(env.db, new Date(t3.getTime() - 1000).toISOString(), "2026-12-16T09:00:00.000Z");
    const revoked = await tick(env.db, { metrics: env.metrics }, t3);
    expect(revoked.queued).toBe(1);
    expect(revoked.phone).toBe(0);

    // Explicit phone location never dispatches a server job.
    upsertRoutine(
      env.db,
      "u1",
      {
        routineId: "r-phone",
        name: "Phone only",
        prompt: "p",
        location: "phone",
        schedule: { kind: "daily", spec: "09:30" },
      },
      created,
    );
    const t4 = new Date("2026-12-16T09:30:00Z");
    const phone = await tick(env.db, { metrics: env.metrics }, t4);
    expect(phone.phone).toBe(1);
    expect(phone.queued).toBe(0);
    const phoneRun = env.db
      .query("SELECT * FROM schedule_runs WHERE schedule_id = (SELECT id FROM schedules WHERE routine_id = 'r-phone')")
      .get() as any;
    expect(phoneRun.state).toBe("phone");
    expect(phoneRun.job_id).toBeNull();
  } finally {
    env.db.close();
  }
});

test("disabled and deleted routines are skipped; sync push mirrors enable/disable/delete", async () => {
  const env = makeEnv();
  try {
    const created = new Date("2026-12-16T08:00:00Z");
    upsertRoutine(
      env.db,
      "u1",
      {
        routineId: "r-disabled",
        name: "Disabled",
        prompt: "p",
        location: "server",
        schedule: { kind: "daily", spec: "09:00" },
        enabled: false,
      },
      created,
    );
    const skipped = await tick(env.db, {}, new Date("2026-12-16T09:00:10Z"));
    expect(skipped.claimed).toBe(0);
    expect((env.db.query("SELECT COUNT(*) AS n FROM schedule_runs").get() as any).n).toBe(0);

    // Routine arrives through sync push mirror.
    const pushed = pushChanges(
      env.db,
      "u1",
      {
        entity: "routine",
        entries: [
          {
            id: "r-sync",
            payload: {
              routineId: "r-sync",
              name: "Synced",
              prompt: "Do it",
              location: "server",
              schedule: { kind: "daily", spec: "10:00" },
              enabled: true,
            },
          },
        ],
      },
      undefined,
      new Date("2026-12-16T08:00:00Z"),
    );
    expect(pushed.changes.length).toBe(1);
    expect(getRoutine(env.db, "u1", "r-sync")?.enabled).toBe(true);
    expect(listRoutines(env.db, "u1").map((r) => r.routineId).sort()).toEqual(["r-disabled", "r-sync"]);

    const ran = await tick(env.db, {}, new Date("2026-12-16T10:00:05Z"));
    expect(ran.queued).toBe(1);
    expect((env.db.query("SELECT COUNT(*) AS n FROM jobs").get() as any).n).toBe(1);

    // Disable via sync push: schedule disabled, no run next day.
    pushChanges(
      env.db,
      "u1",
      {
        entity: "routine",
        entries: [
          {
            id: "r-sync",
            payload: {
              routineId: "r-sync",
              name: "Synced",
              prompt: "Do it",
              location: "server",
              schedule: { kind: "daily", spec: "10:00" },
              enabled: false,
            },
          },
        ],
      },
      undefined,
      new Date("2026-12-16T11:00:00Z"),
    );
    expect(getRoutine(env.db, "u1", "r-sync")?.enabled).toBe(false);
    const off = await tick(env.db, {}, new Date("2026-12-17T10:00:05Z"));
    expect(off.queued).toBe(0);

    // Delete via sync push.
    pushChanges(
      env.db,
      "u1",
      {
        entity: "routine",
        entries: [{ id: "r-sync", deleted: true, payload: {} }],
      },
      undefined,
      new Date("2026-12-17T11:00:00Z"),
    );
    expect(getRoutine(env.db, "u1", "r-sync")?.deleted).toBe(true);
    const afterDelete = await tick(env.db, {}, new Date("2026-12-18T10:00:05Z"));
    expect(afterDelete.queued).toBe(0);
    expect(deleteRoutine(env.db, "u1", "r-missing")).toBe(false);
  } finally {
    env.db.close();
  }
});

test("overlap guard blocks a second run while the previous slot is still queued/running", async () => {
  const env = makeEnv();
  try {
    upsertRoutine(
      env.db,
      "u1",
      {
        routineId: "r-overlap",
        name: "Overlap",
        prompt: "p",
        location: "server",
        schedule: { kind: "daily", spec: "09:00" },
      },
      new Date("2026-12-15T08:00:00Z"),
    );
    const day1 = await tick(env.db, { metrics: env.metrics }, new Date("2026-12-16T09:00:05Z"));
    expect(day1.queued).toBe(1);
    const day2 = await tick(env.db, { metrics: env.metrics }, new Date("2026-12-17T09:00:05Z"));
    expect(day2.overlapSkipped).toBe(1);
    expect(day2.claimed).toBe(0);
    expect((env.db.query("SELECT COUNT(*) AS n FROM schedule_runs").get() as any).n).toBe(1);
    expect((env.db.query("SELECT COUNT(*) AS n FROM jobs").get() as any).n).toBe(1);

    const scheduleId = (env.db.query("SELECT id FROM schedules WHERE routine_id = 'r-overlap'").get() as any).id;
    markScheduleRunState(env.db, scheduleId, "2026-12-16T09:00:00.000Z", "done");
    const day3 = await tick(env.db, { metrics: env.metrics }, new Date("2026-12-18T09:00:05Z"));
    expect(day3.claimed).toBe(1);
    expect(day3.queued).toBe(1);
    expect(env.metrics.render()).toContain("scheduler_overlap_skipped_total");
  } finally {
    env.db.close();
  }
});

test("script routine executes end-to-end, stores run outcome and writes a handoff change", async () => {
  const env = makeEnv();
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: env.dir,
    secret: SECRET,
    logger: silentLogger,
    sandbox: passthroughSandboxOptions(),
  });
  try {
    upsertRoutine(
      env.db,
      "u1",
      {
        routineId: "r-script",
        name: "Script routine",
        location: "server",
        executor: "script",
        payload: { script: 'console.log("routine-ran")' },
        schedule: { kind: "daily", spec: "09:00" },
      },
      new Date("2026-12-16T08:00:00Z"),
    );
    const client = new InternalClient({ baseUrl: host.url, secret: SECRET });
    const dispatcher = new Dispatcher({
      db: env.db,
      config: env.cfg,
      logger: silentLogger,
      metrics: env.metrics,
      hostClient: client,
    });
    const scheduler = createScheduler({
      db: env.db,
      metrics: env.metrics,
      dispatch: async (jobId) => {
        await dispatcher.dispatchJob(jobId);
      },
    });
    const result = await scheduler.tick(new Date("2026-12-16T09:00:10Z"));
    expect(result.queued).toBe(1);
    const job = getJob(env.db, result.jobs[0])!;
    expect(job.kind).toBe("script");
    expect(job.state).toBe("done");
    expect((job.result as any).stdout).toContain("routine-ran");
    const run = env.db.query("SELECT * FROM schedule_runs").get() as any;
    expect(run.state).toBe("done");
    expect(run.job_id).toBe(job.id);

    const handoffs = listChanges(env.db, "u1", { since: 0, entity: "handoff" });
    expect(handoffs.changes.length).toBe(1);
    const payload = handoffs.changes[0].payload as any;
    expect(payload.jobId).toBe(job.id);
    expect(payload.ref).toBe("r-script");
    expect(payload.title).toBe("Script routine");
    expect(payload.state).toBe("done");
    expect(payload.host).toBe("server");
    expect(payload.result).toContain("routine-ran");
    expect(typeof payload.endedAt).toBe("string");
  } finally {
    await host.stop();
    env.db.close();
  }
});

test("routine HTTP API upserts, lists, emits sync change and deletes", async () => {
  const dir = mkdtempSync(join(tmpdir(), "sched-api-"));
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
  });
  const app = createServer(cfg, { port: 0, logger: silentLogger, metrics: new Metrics() });
  try {
    const reg = await fetch(`${app.url}/v1/auth/register`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ email: "routines@example.com", password: "correct-horse-1" }),
    });
    const user = (await reg.json()) as any;
    const auth = { authorization: `Bearer ${user.token}`, "content-type": "application/json" };
    await fetch(`${app.url}/v1/policies`, {
      method: "PUT",
      headers: auth,
      body: JSON.stringify({ version: 1, rules: [{ id: "allow-all", scope: "global", decision: "allow" }] }),
    });
    const created = await fetch(`${app.url}/v1/routines`, {
      method: "POST",
      headers: auth,
      body: JSON.stringify({
        routineId: "r-api",
        name: "API routine",
        prompt: "hi",
        location: "auto",
        schedule: { kind: "daily", spec: "09:00" },
        enabled: true,
      }),
    });
    expect(created.status).toBe(201);
    const createdBody = (await created.json()) as any;
    expect(createdBody.routine.routineId).toBe("r-api");
    expect(createdBody.routine.schedule).toEqual({ kind: "daily", spec: "09:00" });

    const list = await fetch(`${app.url}/v1/routines`, { headers: auth });
    expect(list.status).toBe(200);
    expect(((await list.json()) as any).routines.length).toBe(1);

    const pulled = await fetch(`${app.url}/v1/sync/pull?since=0&entity=routine`, { headers: auth });
    const pullBody = (await pulled.json()) as any;
    expect(pullBody.changes.length).toBe(1);
    expect(pullBody.changes[0].payload.routineId).toBe("r-api");

    const invalid = await fetch(`${app.url}/v1/routines`, {
      method: "POST",
      headers: auth,
      body: JSON.stringify({ routineId: "bad", location: "moon", schedule: "09:00" }),
    });
    expect(invalid.status).toBe(422);

    const gone = await fetch(`${app.url}/v1/routines/r-api`, { method: "DELETE", headers: auth });
    expect(gone.status).toBe(200);
    const pullAfter = await fetch(`${app.url}/v1/sync/pull?since=0&entity=routine`, { headers: auth });
    const changes = ((await pullAfter.json()) as any).changes;
    expect(changes[changes.length - 1].deleted).toBe(true);
  } finally {
    await app.stop();
  }
});
