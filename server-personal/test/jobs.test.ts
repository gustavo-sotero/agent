import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { Metrics } from "../src/observability/metrics";
import { Audit } from "../src/observability/audit";
import {
  cancelJob,
  claimNextJob,
  completeJob,
  enqueueJob,
  failJobOrRetry,
  getJob,
  heartbeatJob,
  listJobs,
  queueStats,
  reclaimStaleJobs,
} from "../src/jobs/queue";
import { Dispatcher } from "../src/jobs/dispatcher";
import { createHost } from "../src/host/main";
import { InternalClient } from "../src/jobs/internalClient";
import { signInternalRequest } from "../src/security/hmac";
import { createServer } from "../src/server/main";
import { createLogger } from "../src/shared/log";
import { putPolicy } from "../src/policy/store";
import { passthroughSandboxOptions } from "./helpers/sandbox";

const SECRET = "host-internal-secret-0123456789abcdef";
const silentLogger = createLogger({ sink: () => {}, level: "error", canaries: [SECRET] });

function makeEnv(extraEnv: Record<string, string> = {}) {
  const dir = mkdtempSync(join(tmpdir(), "jobs-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "u1@example.com",
    "$argon2id$fake",
    new Date().toISOString(),
  );
  putPolicy(db, "u1", { version: 1, rules: [{ id: "allow-all", scope: "global", decision: "allow" }] });
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
    ...extraEnv,
  });
  const metrics = new Metrics();
  return { dir, dbPath, db, cfg, metrics };
}

function fakeHost(handler: (job: any) => Promise<any>) {
  const calls: any[] = [];
  const cancels: string[] = [];
  return {
    calls,
    cancels,
    client: {
      async runJob(job: any) {
        calls.push(job);
        return handler(job);
      },
      async cancelJob(jobId: string) {
        cancels.push(jobId);
        return { ok: true, cancelled: true };
      },
    },
  };
}

test("idempotency key: duplicate enqueue returns the same job and executes once", async () => {
  const env = makeEnv();
  try {
    const fake = fakeHost(async () => ({ state: "done", result: { ok: true } }));
    const dispatcher = new Dispatcher({
      db: env.db,
      config: env.cfg,
      logger: silentLogger,
      metrics: env.metrics,
      hostClient: fake.client,
    });
    const first = enqueueJob(env.db, {
      userId: "u1",
      kind: "script",
      idempotencyKey: "same-key",
      payload: { script: "console.log(1)" },
      metrics: env.metrics,
    });
    const second = enqueueJob(env.db, {
      userId: "u1",
      kind: "script",
      idempotencyKey: "same-key",
      payload: { script: "console.log(1)" },
      metrics: env.metrics,
    });
    expect(first.existing).toBe(false);
    expect(second.existing).toBe(true);
    expect(second.job.id).toBe(first.job.id);
    expect((env.db.query("SELECT COUNT(*) AS n FROM jobs").get() as any).n).toBe(1);

    const run1 = await dispatcher.runDueJobs();
    expect(run1.processed).toBe(1);
    expect(fake.calls.length).toBe(1);
    expect(fake.calls[0].id).toBe(first.job.id);
    const done = getJob(env.db, first.job.id);
    expect(done?.state).toBe("done");
    expect(done?.attempts).toBe(1);
    expect(done?.result).toEqual({ ok: true });

    const run2 = await dispatcher.runDueJobs();
    expect(run2.processed).toBe(0);
    expect(fake.calls.length).toBe(1);
    expect(env.metrics.render()).toContain("jobs_completed_total");
    expect(Audit.list(env.db).map((e) => e.event)).toContain("job.completed");
  } finally {
    env.db.close();
  }
});

test("lifecycle transitions queued -> running -> done and cancel cancels queued jobs", () => {
  const env = makeEnv();
  try {
    const { job } = enqueueJob(env.db, { userId: "u1", kind: "script", idempotencyKey: "k-life" });
    expect(job.state).toBe("queued");
    const claimed = claimNextJob(env.db, new Date("2026-12-16T10:00:00Z"));
    expect(claimed?.id).toBe(job.id);
    expect(claimed?.state).toBe("running");
    expect(claimed?.attempts).toBe(1);
    const done = completeJob(env.db, job.id, {
      state: "done",
      result: { stdout: "ok" },
      now: new Date("2026-12-16T10:00:05Z"),
    });
    expect(done?.state).toBe("done");
    expect(done?.endedAt).toBe("2026-12-16T10:00:05.000Z");

    const other = enqueueJob(env.db, { userId: "u1", kind: "script", idempotencyKey: "k-cancel" });
    const cancelled = cancelJob(env.db, other.job.id, { now: new Date("2026-12-16T10:01:00Z") });
    expect(cancelled.cancelled).toBe(true);
    expect(cancelled.job?.state).toBe("cancelled");
    expect(claimNextJob(env.db)).toBeNull();
    expect(listJobs(env.db, "u1").map((j) => j.state).sort()).toEqual(["cancelled", "done"]);
    const stats = queueStats(env.db, new Date("2026-12-16T10:02:00Z"));
    expect(stats.done).toBe(1);
    expect(stats.cancelled).toBe(1);
    expect(stats.queued).toBe(0);
  } finally {
    env.db.close();
  }
});

test("dispatcher executes script job through signed internal host", async () => {
  const env = makeEnv();
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: env.dir,
    secret: SECRET,
    logger: silentLogger,
    metrics: env.metrics,
    sandbox: passthroughSandboxOptions(),
  });
  try {
    const client = new InternalClient({ baseUrl: host.url, secret: SECRET });
    const dispatcher = new Dispatcher({
      db: env.db,
      config: env.cfg,
      logger: silentLogger,
      metrics: env.metrics,
      hostClient: client,
    });
    const { job } = enqueueJob(env.db, {
      userId: "u1",
      kind: "script",
      idempotencyKey: "real-host-key",
      payload: { script: 'console.log("via-host")' },
      metrics: env.metrics,
    });
    const res = await dispatcher.runDueJobs();
    expect(res.processed).toBe(1);
    const done = getJob(env.db, job.id)!;
    expect(done.state).toBe("done");
    expect((done.result as any).stdout).toContain("via-host");
    expect(env.metrics.render()).toContain("host_jobs_total");
    expect(env.metrics.render()).toContain("jobs_enqueued_total");
  } finally {
    await host.stop();
    env.db.close();
  }
});

test("failures retry with backoff and dead-letter at max attempts", async () => {
  const env = makeEnv();
  try {
    const fake = fakeHost(async () => ({ state: "failed", error: "worker_boom" }));
    const t0 = new Date("2026-12-16T10:00:00Z");
    const dispatcher = new Dispatcher({
      db: env.db,
      config: env.cfg,
      logger: silentLogger,
      metrics: env.metrics,
      hostClient: fake.client,
      now: () => t0,
      retryBackoffBaseMs: 1000,
    });
    const { job } = enqueueJob(env.db, {
      userId: "u1",
      kind: "script",
      idempotencyKey: "k-retry",
      payload: { script: "x" },
      maxAttempts: 2,
      now: t0,
      metrics: env.metrics,
    });
    await dispatcher.runDueJobs();
    const after1 = getJob(env.db, job.id)!;
    expect(after1.state).toBe("queued");
    expect(after1.attempts).toBe(1);
    expect(after1.error).toBe("worker_boom");
    expect(after1.notBefore).toBe("2026-12-16T10:00:01.000Z");
    expect(after1.deadLetter).toBe(false);
    expect(fake.calls.length).toBe(1);

    // Not due before backoff elapses.
    const early = await dispatcher.runDueJobs();
    expect(early.processed).toBe(0);
    expect(fake.calls.length).toBe(1);

    // Advance the clock past the backoff: second attempt dead-letters.
    const t1 = new Date("2026-12-16T10:00:02Z");
    const dispatcher2 = new Dispatcher({
      db: env.db,
      config: env.cfg,
      logger: silentLogger,
      metrics: env.metrics,
      hostClient: fake.client,
      now: () => t1,
      retryBackoffBaseMs: 1000,
    });
    await dispatcher2.runDueJobs();
    const after2 = getJob(env.db, job.id)!;
    expect(after2.state).toBe("failed");
    expect(after2.attempts).toBe(2);
    expect(after2.deadLetter).toBe(true);
    expect(after2.endedAt).toBe("2026-12-16T10:00:02.000Z");
    expect(fake.calls.length).toBe(2);
    const auditEvents = Audit.list(env.db).map((e) => e.event);
    expect(auditEvents).toContain("job.retry");
    expect(auditEvents).toContain("job.dead_letter");
    const metricsText = env.metrics.render();
    expect(metricsText).toContain("jobs_retried_total");
    expect(metricsText).toContain("jobs_dead_letter_total");
    expect((env.db.query("SELECT COUNT(*) AS n FROM jobs").get() as any).n).toBe(1);
  } finally {
    env.db.close();
  }
});

test("stale reclaim requeues the same job row/idempotency key after missed heartbeat", async () => {
  const env = makeEnv();
  try {
    const { job } = enqueueJob(env.db, {
      userId: "u1",
      kind: "script",
      idempotencyKey: "k-stale",
      payload: { script: "x" },
      now: new Date("2026-12-16T10:00:00Z"),
    });
    const t0 = new Date("2026-12-16T10:00:00Z");
    const claimed = claimNextJob(env.db, t0);
    expect(claimed?.state).toBe("running");
    heartbeatJob(env.db, job.id, new Date("2026-12-16T10:00:10Z"));
    const reclaim = reclaimStaleJobs(env.db, {
      now: new Date("2026-12-16T10:02:00Z"),
      staleMs: 60_000,
      metrics: env.metrics,
    });
    expect(reclaim.reclaimed.length).toBe(1);
    expect(reclaim.reclaimed[0].id).toBe(job.id);
    expect(reclaim.reclaimed[0].idempotencyKey).toBe("k-stale");
    expect(reclaim.reclaimed[0].state).toBe("queued");
    expect(reclaim.reclaimed[0].attempts).toBe(1);
    expect((env.db.query("SELECT COUNT(*) AS n FROM jobs").get() as any).n).toBe(1);

    const fake = fakeHost(async () => ({ state: "done", result: "recovered" }));
    const t1 = new Date("2026-12-16T10:02:00Z");
    const dispatcher = new Dispatcher({
      db: env.db,
      config: env.cfg,
      logger: silentLogger,
      metrics: env.metrics,
      hostClient: fake.client,
      now: () => t1,
    });
    await dispatcher.runDueJobs();
    const final = getJob(env.db, job.id)!;
    expect(final.id).toBe(job.id);
    expect(final.state).toBe("done");
    expect(final.attempts).toBe(2);
    expect(fake.calls.length).toBe(1);
    expect(env.metrics.render()).toContain("jobs_reclaimed_total");
  } finally {
    env.db.close();
  }
});

test("failJobOrRetry respects maxAttempts and computes exponential backoff", () => {
  const env = makeEnv();
  try {
    const t0 = new Date("2026-12-16T10:00:00Z");
    const { job } = enqueueJob(env.db, {
      userId: "u1",
      kind: "script",
      idempotencyKey: "k-expo",
      maxAttempts: 3,
      now: t0,
    });
    claimNextJob(env.db, t0);
    const r1 = failJobOrRetry(env.db, job.id, { error: "e1", now: t0, backoffBaseMs: 1000 });
    expect(r1?.retried).toBe(true);
    expect(r1?.job.notBefore).toBe("2026-12-16T10:00:01.000Z");
    const t1 = new Date("2026-12-16T10:00:01Z");
    claimNextJob(env.db, t1);
    const r2 = failJobOrRetry(env.db, job.id, { error: "e2", now: t1, backoffBaseMs: 1000 });
    expect(r2?.job.notBefore).toBe("2026-12-16T10:00:03.000Z");
    db_try_claim: {
      const t2 = new Date("2026-12-16T10:00:03Z");
      expect(claimNextJob(env.db, t2)?.attempts).toBe(3);
      const r3 = failJobOrRetry(env.db, job.id, { error: "e3", now: t2, backoffBaseMs: 1000 });
      expect(r3?.deadLettered).toBe(true);
      expect(r3?.job.state).toBe("failed");
    }
  } finally {
    env.db.close();
  }
});

test("internal job callback verifies HMAC and rejects missing/wrong signatures", async () => {
  const dir = mkdtempSync(join(tmpdir(), "jobs-callback-"));
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
  });
  const app = createServer(cfg, {
    port: 0,
    logger: silentLogger,
    metrics: new Metrics(),
    hostClient: fakeHost(async () => ({ state: "done" })).client,
  });
  try {
    const reg = await fetch(`${app.url}/v1/auth/register`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ email: "cb@example.com", password: "correct-horse-1" }),
    });
    const user = (await reg.json()) as any;
    const { job } = enqueueJob(app.db, {
      userId: user.userId,
      kind: "script",
      idempotencyKey: "k-callback",
      payload: { script: "x" },
    });
    claimNextJob(app.db, new Date());

    const body = JSON.stringify({ jobId: job.id, state: "done", result: { stdout: "callback" } });
    const unsigned = await fetch(`${app.url}/internal/jobs/callback`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body,
    });
    expect(unsigned.status).toBe(401);
    expect(getJob(app.db, job.id)?.state).toBe("running");

    const wrong = signInternalRequest("wrong-secret-0123456789abcdefghij", {
      method: "POST",
      path: "/internal/jobs/callback",
      body,
    });
    const badSig = await fetch(`${app.url}/internal/jobs/callback`, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "x-agent-timestamp": wrong.timestamp,
        "x-agent-signature": wrong.signature,
      },
      body,
    });
    expect(badSig.status).toBe(401);
    expect(getJob(app.db, job.id)?.state).toBe("running");

    const good = signInternalRequest(SECRET, {
      method: "POST",
      path: "/internal/jobs/callback",
      body,
    });
    const ok = await fetch(`${app.url}/internal/jobs/callback`, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "x-agent-timestamp": good.timestamp,
        "x-agent-signature": good.signature,
      },
      body,
    });
    expect(ok.status).toBe(200);
    const finished = getJob(app.db, job.id)!;
    expect(finished.state).toBe("done");
    expect(finished.result).toEqual({ stdout: "callback" });
  } finally {
    await app.stop();
  }
});

test("job HTTP routes enqueue idempotently, list, inspect and cancel", async () => {
  const dir = mkdtempSync(join(tmpdir(), "jobs-route-"));
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
  });
  const app = createServer(cfg, {
    port: 0,
    logger: silentLogger,
    metrics: new Metrics(),
    hostClient: fakeHost(async () => ({ state: "done" })).client,
  });
  try {
    const reg = await fetch(`${app.url}/v1/auth/register`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ email: "jobs-http@example.com", password: "correct-horse-1" }),
    });
    const user = (await reg.json()) as any;
    const auth = { authorization: `Bearer ${user.token}`, "content-type": "application/json" };
    await fetch(`${app.url}/v1/policies`, {
      method: "PUT",
      headers: auth,
      body: JSON.stringify({ version: 1, rules: [{ id: "allow-all", scope: "global", decision: "allow" }] }),
    });

    const unauth = await fetch(`${app.url}/v1/jobs`);
    expect(unauth.status).toBe(401);

    const created = await fetch(`${app.url}/v1/jobs`, {
      method: "POST",
      headers: auth,
      body: JSON.stringify({
        kind: "script",
        idempotencyKey: "route-key",
        payload: { script: "console.log(1)" },
        dispatch: false,
      }),
    });
    expect(created.status).toBe(202);
    const createdBody = (await created.json()) as any;
    expect(createdBody.job.state).toBe("queued");
    expect(createdBody.existing).toBe(false);

    const dup = await fetch(`${app.url}/v1/jobs`, {
      method: "POST",
      headers: auth,
      body: JSON.stringify({ kind: "script", idempotencyKey: "route-key", payload: {}, dispatch: false }),
    });
    expect(dup.status).toBe(200);
    const dupBody = (await dup.json()) as any;
    expect(dupBody.existing).toBe(true);
    expect(dupBody.job.id).toBe(createdBody.job.id);

    const list = await fetch(`${app.url}/v1/jobs`, { headers: auth });
    expect(list.status).toBe(200);
    const listBody = (await list.json()) as any;
    expect(listBody.jobs.length).toBe(1);
    expect(listBody.jobs[0].id).toBe(createdBody.job.id);

    const one = await fetch(`${app.url}/v1/jobs/${createdBody.job.id}`, { headers: auth });
    expect(one.status).toBe(200);

    const badKind = await fetch(`${app.url}/v1/jobs`, {
      method: "POST",
      headers: auth,
      body: JSON.stringify({ kind: "bogus", idempotencyKey: "bogus" }),
    });
    expect(badKind.status).toBe(422);
    expect(((await badKind.json()) as any).error.code).toBe("unsupported_job_kind");

    // Non-runnable limits rows (transcode/files) are rejected at the route instead of reaching the host.
    for (const kind of ["transcode", "files"]) {
      const res = await fetch(`${app.url}/v1/jobs`, {
        method: "POST",
        headers: auth,
        body: JSON.stringify({ kind, idempotencyKey: `unsupported-${kind}`, payload: {} }),
      });
      expect(res.status).toBe(422);
      expect(((await res.json()) as any).error.code).toBe("unsupported_job_kind");
    }
    expect((await fetch(`${app.url}/v1/jobs`, { headers: auth }).then((r) => r.json()) as any).jobs.length).toBe(1);

    // Implemented dispatcher kind agent remains accepted (dispatch disabled so no model call is attempted here).
    const agentJob = await fetch(`${app.url}/v1/jobs`, {
      method: "POST",
      headers: auth,
      body: JSON.stringify({ kind: "agent", idempotencyKey: "route-agent-key", payload: { prompt: "hello" }, dispatch: false }),
    });
    expect(agentJob.status).toBe(202);
    expect(((await agentJob.json()) as any).job.kind).toBe("agent");

    const cancelled = await fetch(`${app.url}/v1/jobs/${createdBody.job.id}/cancel`, {
      method: "POST",
      headers: auth,
      body: "{}",
    });
    expect(cancelled.status).toBe(200);
    const cancelledBody = (await cancelled.json()) as any;
    expect(cancelledBody.cancelled).toBe(true);
    expect(cancelledBody.job.state).toBe("cancelled");
  } finally {
    await app.stop();
  }
});
