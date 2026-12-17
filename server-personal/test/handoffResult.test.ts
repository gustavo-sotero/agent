import { expect, test } from "bun:test";
import { existsSync, mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { Metrics } from "../src/observability/metrics";
import { loadFixture } from "./helpers/fixtures";
import { writeCommandResult, writeHandoffResult, resultToString } from "../src/jobs/handoffResult";
import { enqueueJob } from "../src/jobs/queue";
import { Dispatcher } from "../src/jobs/dispatcher";
import { createLogger } from "../src/shared/log";
import { createServer } from "../src/server/main";
import { putPolicy } from "../src/policy/store";

const SECRET = "host-internal-secret-0123456789abcdef";
const silentLogger = createLogger({ sink: () => {}, level: "error", canaries: [SECRET] });

test("writeHandoffResult matches the Handoff Kotlin/client fixture contract and pulls via sync", async () => {
  const dir = mkdtempSync(join(tmpdir(), "handoff-"));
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
      body: JSON.stringify({ email: "handoff@example.com", password: "correct-horse-1" }),
    });
    const user = (await reg.json()) as any;
    const fixture = loadFixture<any>("sync_pull_handoff");
    const expectedPayload = fixture.response.changes[0].payload;

    const notified: string[] = [];
    const metrics = new Metrics();
    const written = writeHandoffResult(
      app.db,
      user.userId,
      {
        jobId: expectedPayload.jobId,
        ref: expectedPayload.ref,
        title: expectedPayload.title,
        state: expectedPayload.state,
        result: expectedPayload.result,
        host: expectedPayload.host,
        endedAt: expectedPayload.endedAt,
      },
      {
        metrics,
        now: new Date(expectedPayload.endedAt),
        notifier: {
          notify: (id: string) => notified.push(id),
          wait: async () => {},
        },
      },
    );
    expect(written.seq).toBe(1);
    expect(written.payload).toEqual(expectedPayload);
    expect(notified).toEqual([user.userId]);
    expect(metrics.render()).toContain("handoff_results_total");

    const pulledRes = await fetch(`${app.url}/v1/sync/pull?since=0&entity=handoff&wait=0`, {
      headers: { authorization: `Bearer ${user.token}` },
    });
    expect(pulledRes.status).toBe(200);
    const pulled = (await pulledRes.json()) as any;
    expect(Object.keys(pulled).sort()).toEqual(Object.keys(fixture.response).sort());
    expect(pulled.cursor).toBe(1);
    expect(pulled.changes.length).toBe(1);
    const row = pulled.changes[0];
    expect(row.entity).toBe("handoff");
    expect(row.deleted).toBe(false);
    expect(row.payload).toEqual(expectedPayload);
    expect(row.stamp).toBe(expectedPayload.endedAt);
    // Every field the Kotlin Handoff parser reads is a string.
    for (const k of ["jobId", "ref", "title", "state", "result", "host", "endedAt"]) {
      expect(typeof row.payload[k]).toBe("string");
    }
    expect(row.id || row.payload.jobId).toBeTruthy();
    expect(existsSync(join(dir, "agent.db"))).toBe(false);
  } finally {
    await app.stop();
  }
});

test("command_result entity matches fixture shape and failed handoff states are stored", () => {
  const dir = mkdtempSync(join(tmpdir(), "handoff-db-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "u1@example.com",
    "$argon2id$fake",
    "2026-12-01T00:00:00Z",
  );
  try {
    const fixture = loadFixture<any>("sync_push_command_result");
    const res = writeCommandResult(db, "u1", {
      commandId: fixture.request.payload.commandId,
      state: fixture.request.payload.state,
      result: fixture.request.payload.result,
      endedAt: fixture.request.payload.endedAt,
    });
    expect(res.payload).toMatchObject(fixture.request.payload);
    const row = db.query("SELECT entity, id, payload FROM sync_changes WHERE entity = 'command_result'").get() as any;
    expect(row.entity).toBe("command_result");
    expect(JSON.parse(row.payload)).toMatchObject(fixture.request.payload);

    const failed = writeHandoffResult(db, "u1", {
      jobId: "job-2",
      ref: "ref-2",
      title: "Failed job",
      state: "failed",
      result: { error: "boom" },
      host: "server",
      endedAt: "2026-12-16T11:00:00Z",
    });
    expect(failed.payload.state).toBe("failed");
    expect(failed.payload.result).toBe('{"error":"boom"}');
    expect(failed.payload.endedAt).toBe("2026-12-16T11:00:00Z");
    expect(resultToString(42)).toBe("42");
    expect(resultToString(undefined)).toBe("");
  } finally {
    db.close();
  }
});

test("failed routine job writes a failed handoff change via dispatcher", async () => {
  const dir = mkdtempSync(join(tmpdir(), "handoff-fail-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "u1@example.com",
    "$argon2id$fake",
    "2026-12-01T00:00:00Z",
  );
  putPolicy(db, "u1", { version: 1, rules: [{ id: "allow-all", scope: "global", decision: "allow" }] });
  try {
    const cfg = loadConfig({
      DATA_DIR: dir,
      HOST_INTERNAL_SECRET: SECRET,
      SERVER_MODEL_DAILY_LIMIT: "50",
      AUTO_REVIEW_DAILY_LIMIT: "100",
    });
    const metrics = new Metrics();
    const dispatcher = new Dispatcher({
      db,
      config: cfg,
      logger: silentLogger,
      metrics,
      now: () => new Date("2026-12-16T10:00:00Z"),
      retryBackoffBaseMs: 1000,
      hostClient: {
        async runJob() {
          return { state: "failed", error: "script_boom" };
        },
        async cancelJob() {
          return { ok: true, cancelled: true };
        },
      },
    });
    enqueueJob(db, {
      userId: "u1",
      kind: "script",
      idempotencyKey: "k-fail-handoff",
      payload: { routineId: "r-fail", routineName: "Failing routine", script: "x" },
      maxAttempts: 1,
      metrics,
    });
    await dispatcher.runDueJobs();
    const row = db.query("SELECT payload FROM sync_changes WHERE entity = 'handoff'").get() as any;
    expect(row).toBeTruthy();
    const payload = JSON.parse(row.payload);
    expect(payload.state).toBe("failed");
    expect(payload.ref).toBe("r-fail");
    expect(payload.title).toBe("Failing routine");
    expect(payload.result).toContain("script_boom");
    expect(payload.host).toBe("server");
  } finally {
    db.close();
  }
});

test("server-personal source never references the phone agent.db", () => {
  const srcDir = join(import.meta.dir, "..", "src");
  const glob = new Bun.Glob("**/*.ts");
  for (const rel of glob.scanSync(srcDir)) {
    const text = require("node:fs").readFileSync(join(srcDir, rel), "utf8");
    expect(text).not.toContain("agent.db");
  }
});
