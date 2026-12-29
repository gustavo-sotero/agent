import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { createLogger } from "../src/shared/log";
import { createHost } from "../src/host/main";
import { InternalClient } from "../src/jobs/internalClient";
import { Dispatcher } from "../src/jobs/dispatcher";
import { enqueueJob, getJob, claimNextJob, claimJobById } from "../src/jobs/queue";
import { Scheduler } from "../src/scheduler/scheduler";
import { Audit } from "../src/observability/audit";
import { Usage } from "../src/observability/usage";
import { isPaused, pauseFlag, resumeFlag } from "../src/policy/killswitch";
import { putPolicy } from "../src/policy/store";
import { api, allowPolicy, makeTestApp, registerUser, TEST_SECRET } from "./helpers/app";
import { signWebhook } from "../src/webhooks/verify";

const silentLogger = createLogger({ sink: () => {}, level: "error" });

function setupDb() {
  const dir = mkdtempSync(join(tmpdir(), "killswitch-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "k@example.test", "x", "2026-12-16T00:00:00Z");
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u2", "k2@example.test", "x", "2026-12-16T00:00:00Z");
  putPolicy(db, "u1", { version: 1, rules: [{ id: "allow-all", scope: "global", decision: "allow" }] });
  putPolicy(db, "u2", { version: 1, rules: [{ id: "allow-all", scope: "global", decision: "allow" }] });
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: TEST_SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
  });
  return { dir, db, cfg };
}

test("kill-switch API auth, pause/resume audit and flag isolation", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "kill-owner@example.test");
    const other = await registerUser(t.app, "kill-other@example.test");
    expect((await api(t.app, "POST", "/v1/control/pause", undefined, { scope: "global" })).status).toBe(401);
    const bad = await api(t.app, "POST", "/v1/control/pause", owner.token, { scope: "routine" });
    expect(bad.status).toBe(422);
    const badScope = await api(t.app, "POST", "/v1/control/pause", owner.token, { scope: "bogus" });
    expect(badScope.status).toBe(422);

    const paused = await api(t.app, "POST", "/v1/control/pause", owner.token, { scope: "routine", id: "r-1", reason: "maintenance" });
    expect(paused.status).toBe(200);
    expect(paused.json.flag.paused).toBe(true);
    expect(isPaused(t.app.db, owner.userId, { routineId: "r-1" })).toEqual({ paused: true, scope: "routine", targetId: "r-1" });
    expect(isPaused(t.app.db, owner.userId, { routineId: "r-2" }).paused).toBe(false);
    expect(isPaused(t.app.db, other.userId, { routineId: "r-1" }).paused).toBe(false);

    const resumed = await api(t.app, "POST", "/v1/control/resume", owner.token, { scope: "routine", id: "r-1" });
    expect(resumed.status).toBe(200);
    expect(isPaused(t.app.db, owner.userId, { routineId: "r-1" }).paused).toBe(false);
    const events = Audit.list(t.app.db, owner.userId).map((e) => e.event);
    expect(events).toContain("control.paused");
    expect(events).toContain("control.resumed");
  } finally {
    await t.stop();
  }
});

test("global kill switch denies gated mail/browser/MCP/webhook/guardian/vault payment routes; scoped routine pause denies only that routine", async () => {
  const t = makeTestApp(undefined, {
    hostClient: {
      async runJob() { return { state: "done", result: {} }; },
      async cancelJob() { return { ok: true, cancelled: true }; },
      async pause() { return { ok: true }; },
      async resume() { return { ok: true }; },
    } as any,
  });
  try {
    const owner = await registerUser(t.app, "kill-routes@example.test");
    await allowPolicy(t.app, owner.token);
    // Resources created before pause (creation is not an external effect).
    const mcpClient = await api(t.app, "POST", "/v1/mcp/clients", owner.token, { name: "PausedClient", scopes: ["write:*"] });
    const mcpTok = await api(t.app, "POST", `/v1/mcp/clients/${mcpClient.json.client.id}/tokens`, owner.token, {});
    const mcpToken = mcpTok.json.token;
    const session = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = session.json.session.id;
    const webhook = await api(t.app, "POST", "/v1/webhooks", owner.token, { name: "paused", destinationUrl: "https://public.example.test/hook" });
    expect(webhook.status).toBe(201);
    const sub = await api(t.app, "POST", "/v1/subscriptions", owner.token, { merchant: "CancelMe", amountCents: 500, currency: "BRL" });
    expect(sub.status).toBe(201);
    const subId = sub.json.subscription.id;

    const paused = await api(t.app, "POST", "/v1/control/pause", owner.token, { scope: "global", reason: "freeze" });
    expect(paused.status).toBe(200);
    const approvalsBefore = (t.app.db.query("SELECT COUNT(*) AS n FROM approvals WHERE user_id = ?").get(owner.userId) as any).n;
    const jobsBefore = (t.app.db.query("SELECT COUNT(*) AS n FROM jobs WHERE user_id = ?").get(owner.userId) as any).n;

    const mail = await api(t.app, "POST", "/v1/mail/send", owner.token, { to: ["friend@example.test"], subject: "Hi", body: "hello" });
    expect(mail.status).toBe(403);
    expect(mail.json.reason).toBe("killswitch_paused");

    const browserJob = await api(t.app, "POST", "/v1/browser/jobs", owner.token, {
      sessionId,
      actions: [{ type: "text" }],
      dispatch: false,
      idempotencyKey: "paused-browser-job",
    });
    expect(browserJob.status).toBe(403);
    expect(String(browserJob.json.error.message)).toContain("killswitch_paused");
    const takeover = await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/takeover`, owner.token, {});
    expect(takeover.status).toBe(403);
    expect(takeover.json.reason).toBe("killswitch_paused");

    const mcp = await api(t.app, "POST", "/v1/mcp", mcpToken, {
      jsonrpc: "2.0",
      id: 1,
      method: "tools/call",
      params: { name: "app_task_create", arguments: { title: "blocked" } },
    });
    expect(mcp.status).toBe(200);
    expect(mcp.json.result.isError).toBe(true);
    expect(mcp.json.result.structuredContent.reason).toBe("killswitch_paused");

    const body = JSON.stringify({ event_type: "change", data: {} });
    const ts = String(Math.floor(Date.now() / 1000));
    const custom = await api(t.app, "POST", `/v1/webhooks/${webhook.json.webhook.id}`, undefined, body, {
      "content-type": "application/json",
      "webhook-id": "paused-delivery",
      "webhook-timestamp": ts,
      "webhook-signature": signWebhook(webhook.json.secret, ts, "paused-delivery", body),
    });
    expect(custom.status).toBe(202);
    expect(custom.json.decision).toBe("deny");
    expect(custom.json.dispatched).toBe(false);
    const webhookDenied = Audit.list(t.app.db, owner.userId).find((e) => e.event === "webhook.denied") as any;
    expect(webhookDenied).toBeTruthy();
    expect(JSON.parse(webhookDenied.meta).reason).toBe("killswitch_paused");

    const cancel = await api(t.app, "POST", `/v1/subscriptions/${subId}/cancel`, owner.token, {});
    expect(cancel.status).toBe(403);
    expect(cancel.json.reason).toBe("killswitch_paused");

    const payment = await api(t.app, "POST", "/v1/vault/payment-request", owner.token, {
      merchant: "Example Store",
      value: 10,
      currency: "BRL",
      biometric: true,
    });
    expect(payment.status).toBe(403);
    expect(payment.json.reason).toBe("killswitch_paused");

    expect((t.app.db.query("SELECT COUNT(*) AS n FROM approvals WHERE user_id = ?").get(owner.userId) as any).n).toBe(approvalsBefore);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM jobs WHERE user_id = ?").get(owner.userId) as any).n).toBe(jobsBefore);
    await api(t.app, "POST", "/v1/control/resume", owner.token, { scope: "global" });

    // Scoped routine pause blocks same routine route but not another routine.
    const rBody = (id: string) => ({
      routineId: id,
      name: id,
      prompt: "hi",
      location: "server",
      schedule: { kind: "daily", spec: "09:00" },
    });
    const rPause = await api(t.app, "POST", "/v1/control/pause", owner.token, { scope: "routine", id: "r-frozen" });
    expect(rPause.status).toBe(200);
    const blockedRoutine = await api(t.app, "POST", "/v1/routines", owner.token, rBody("r-frozen"));
    expect(blockedRoutine.status).toBe(403);
    expect(String(blockedRoutine.json.error.message)).toContain("killswitch_paused");
    const otherRoutine = await api(t.app, "POST", "/v1/routines", owner.token, rBody("r-other"));
    expect(otherRoutine.status).toBe(201);
    await api(t.app, "POST", "/v1/control/resume", owner.token, { scope: "routine", id: "r-frozen" });
  } finally {
    await t.stop();
  }
});

test("global pause blocks queue claim and dispatcher start; resume restores", async () => {
  const { db, cfg, dir } = setupDb();
  try {
    const ran: string[] = [];
    const dispatcher = new Dispatcher({
      db,
      config: cfg,
      logger: silentLogger,
      hostClient: {
        async runJob(job: any) {
          ran.push(job.id);
          return { state: "done", result: { ok: true } };
        },
        async cancelJob() {
          return { ok: true, cancelled: true };
        },
      },
    });
    const { job } = enqueueJob(db, { userId: "u1", kind: "script", idempotencyKey: "ks-1", payload: { script: "1" } });
    pauseFlag(db, { userId: "u1", scope: "global" });
    expect(claimNextJob(db)).toBeNull();
    expect(claimJobById(db, job.id)).toBeNull();
    const pausedRun = await dispatcher.dispatchJob(job.id);
    expect(pausedRun?.state).toBe("queued");
    expect(ran).toEqual([]);
    // other user is not blocked
    const { job: otherJob } = enqueueJob(db, { userId: "u2", kind: "script", idempotencyKey: "ks-2", payload: { script: "1" } });
    expect(claimJobById(db, otherJob.id)?.id).toBe(otherJob.id);

    resumeFlag(db, { userId: "u1", scope: "global" });
    const run = await dispatcher.runDueJobs();
    expect(run.processed).toBe(1);
    expect(ran).toEqual([job.id]);
    expect(getJob(db, job.id)?.state).toBe("done");
  } finally {
    db.close();
  }
});

test("routine-scoped pause skips only that routine in scheduler tick", async () => {
  const { db, cfg } = setupDb();
  try {
    const created = new Date("2026-12-15T08:00:00Z");
    for (const id of ["r-a", "r-b"]) {
      db.query(
        `INSERT INTO routines (routine_id, user_id, name, prompt, location, schedule_kind, schedule_spec, schedule_json, enabled, deleted, executor, created_at, updated_at)
         VALUES (?, 'u1', ?, 'hi', 'server', 'daily', '09:00', ?, 1, 0, 'model', ?, ?)`,
      ).run(id, id, JSON.stringify({ kind: "daily", spec: "09:00" }), created.toISOString(), created.toISOString());
      db.query(
        `INSERT INTO schedules (id, user_id, routine_id, kind, spec, enabled, created_at, updated_at)
         VALUES (?, 'u1', ?, 'daily', ?, 1, ?, ?)`,
      ).run(`s-${id}`, id, JSON.stringify({ kind: "daily", spec: "09:00" }), created.toISOString(), created.toISOString());
    }
    pauseFlag(db, { userId: "u1", scope: "routine", id: "r-a" });
    const scheduler = new Scheduler({ db, logger: silentLogger });
    const tick = await scheduler.tick(new Date("2026-12-16T10:05:00Z"));
    // Only r-b gets queued; r-a is skipped while paused.
    expect(tick.queued).toBe(1);
    const jobs = db.query("SELECT payload FROM jobs").all() as any[];
    expect(jobs.length).toBe(1);
    expect(JSON.parse(jobs[0].payload).routineId).toBe("r-b");
    // global pause blocks the remaining routine too.
    pauseFlag(db, { userId: "u1", scope: "global" });
    const scheduler2 = new Scheduler({ db, logger: silentLogger });
    const caught = await scheduler2.tick(new Date("2026-12-16T11:05:00Z"));
    expect(caught.queued).toBe(0);
  } finally {
    db.close();
  }
});

test("pause cancels running job through host and kills short child process under 5s", async () => {
  const dir = mkdtempSync(join(tmpdir(), "ks-child-"));
  const host = createHost({ port: 0, hostname: "127.0.0.1", dataDir: dir, secret: TEST_SECRET, logger: silentLogger });
  try {
    const client = new InternalClient({ baseUrl: host.url, secret: TEST_SECRET });
    const started = Date.now();
    const running = client.runJob({
      id: "job_sleep",
      kind: "script",
      payload: { script: "setTimeout(() => {}, 30000);", timeoutMs: 30_000 },
    });
    // Give the child a moment to start.
    await Bun.sleep(150);
    const cancel = await client.cancelJob("job_sleep");
    expect(cancel.cancelled).toBe(true);
    const res = await running;
    expect(res.state).toBe("cancelled");
    expect(Date.now() - started).toBeLessThan(5000);
  } finally {
    await host.stop();
  }
});

test("pause cancels active jobs with dispatcher and audit records cancelled job IDs", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "kill-jobs@example.test");
    const hostCalls: string[] = [];
    // Create a queued job directly, then pause global; it must be cancelled.
    const { job } = enqueueJob(t.app.db, {
      userId: owner.userId,
      kind: "script",
      idempotencyKey: "pause-job-1",
      payload: { script: "1" },
    });
    const res = await api(t.app, "POST", "/v1/control/pause", owner.token, { scope: "global", reason: "stop" });
    expect(res.status).toBe(200);
    expect(res.json.cancelledJobs).toContain(job.id);
    expect(getJob(t.app.db, job.id)?.state).toBe("cancelled");
    const audit = Audit.list(t.app.db, owner.userId).map((e) => e.event);
    expect(audit).toContain("control.paused");
    expect(audit).toContain("control.jobs_cancelled");
  } finally {
    await t.stop();
  }
});

test("GET /v1/activity aggregates actions/costs/denials and redacts secrets", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "activity-owner@example.test");
    const other = await registerUser(t.app, "activity-other@example.test");
    expect((await api(t.app, "GET", "/v1/activity")).status).toBe(401);
    const now = new Date("2026-12-16T12:00:00Z");
    const canary = "canary-activity-secret-123456";
    Audit.record(t.app.db, { userId: owner.userId, event: "policy.allowed", target: "mail_send", meta: { action: "send", token: canary } }, now);
    Audit.record(t.app.db, { userId: owner.userId, event: "policy.denied", target: "purchase", meta: { reason: "quiet_hours", detail: canary } }, now);
    Audit.record(t.app.db, { userId: other.userId, event: "policy.denied", target: "other", meta: {} }, now);
    Usage.record(t.app.db, { userId: owner.userId, kind: "money_cents", quantity: 42, meta: {} }, now);
    Usage.record(t.app.db, { userId: owner.userId, kind: "tokens", quantity: 100, meta: {} }, now);
    enqueueJob(t.app.db, { userId: owner.userId, kind: "script", idempotencyKey: "act-job", payload: { script: "1" }, now });
    t.app.db.query("UPDATE jobs SET state='done', ended_at=? WHERE user_id=?").run(now.toISOString(), owner.userId);

    const res = await api(t.app, "GET", "/v1/activity?from=2026-12-15T00:00:00Z&to=2026-12-17T00:00:00Z", owner.token);
    expect(res.status).toBe(200);
    expect(typeof res.json.from).toBe("string");
    expect(typeof res.json.to).toBe("string");
    expect(Array.isArray(res.json.actions)).toBe(true);
    expect(Array.isArray(res.json.denials)).toBe(true);
    expect(res.json.costs).toEqual({ tokens: 100, cents: 42 });
    expect(res.json.denials.length).toBe(1);
    expect(res.json.denials[0].reason).toBe("quiet_hours");
    expect(res.json.outputs.length).toBe(1);
    expect(res.json.weekly.actions).toBeGreaterThanOrEqual(1);
    expect(res.text).not.toContain(canary);
    expect(res.text).not.toContain("other");
    expect((await api(t.app, "GET", "/v1/activity?from=bad", owner.token)).status).toBe(422);
    expect((await api(t.app, "GET", "/v1/activity?from=2026-12-17T00:00:00Z&to=2026-12-15T00:00:00Z", owner.token)).status).toBe(422);
  } finally {
    await t.stop();
  }
});
