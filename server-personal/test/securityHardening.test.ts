import { expect, test } from "bun:test";
import { existsSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { createLogger } from "../src/shared/log";
import { createApproval, getApprovalRow } from "../src/policy/approvals";
import { putPolicy } from "../src/policy/store";
import { pauseFlag, resumeFlag } from "../src/policy/killswitch";
import { Dispatcher } from "../src/jobs/dispatcher";
import { enqueueJob, getJob, cancelJob as cancelQueueJob } from "../src/jobs/queue";
import { createCommand, getCommandRow } from "../src/commands/commands";
import { acceptWebhookDelivery } from "../src/webhooks/dispatch";
import { createWebhook, getWebhookRow, updateWebhook } from "../src/webhooks/store";
import { createMonitor, getMonitorRow } from "../src/monitors/state";
import { MonitorScheduler } from "../src/monitors/scheduler";
import { passthroughSandboxOptions } from "./helpers/sandbox";
import { fireSentinelEvidence } from "../src/sentinels/fire";
import { WatchScheduler } from "../src/sentinels/scheduler";
import { createHost } from "../src/host/main";
import { InternalClient } from "../src/jobs/internalClient";
import { runOcrWorker, SystemOcrEngine } from "../src/host/workers/ocr";
import { runTranscribeWorker, LocalWhisperAdapter } from "../src/host/workers/transcribe";
import { runBrowserWorker, assertBrowserRequestAllowed } from "../src/host/workers/browser";
import { runBrowserSessionJob, validateSessionJobInput } from "../src/browser/worker";
import { getBrowserProfile, saveBrowserProfile } from "../src/browser/profiles";
import { runOAuthConnectionJob } from "../src/oauth/refresh";
import { createConnection } from "../src/oauth/connections";
import { createPaymentRequest } from "../src/vault/payment";
import { PartnerIssuerAdapter } from "../src/vault/issuerAdapter";
import { createOrUpdateSubscription } from "../src/guardian/subscriptions";
import { requestCancelOrDispute } from "../src/guardian/cancel";
import { handleStreamMessage, validateStreamInputAction } from "../src/browser/stream";
import { createInputGrant } from "../src/browser/takeover";
import { clientIp } from "../src/shared/http";
import { api, allowPolicy, makeTestApp, registerUser, TEST_SECRET } from "./helpers/app";
import { testProfileKeyFile } from "./helpers/profile";

const silentLogger = createLogger({ sink: () => {}, level: "error", canaries: [TEST_SECRET] });

function approve(db: any, id: string) {
  db.query("UPDATE approvals SET state='approved', decision='approve', decided_at=? WHERE id=?").run(new Date().toISOString(), id);
}

function makeRawEnv() {
  const dir = mkdtempSync(join(tmpdir(), "hardening-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "u1@example.test", "x", "2026-12-16T00:00:00Z");
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u2", "u2@example.test", "x", "2026-12-16T00:00:00Z");
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: TEST_SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
    APPROVAL_HMAC_KEY: "approval-hmac-key-0123456789abcdef",
  });
  return { dir, db, cfg };
}

test("G2/G1 dispatcher always gates jobs; default ask denies execution; per-user idempotency isolated", async () => {
  let calls = 0;
  const t = makeTestAppWithProfile(undefined, {
    hostClient: {
      async runJob() {
        calls += 1;
        return { state: "done", result: { ok: true } };
      },
      async cancelJob() {
        return { ok: true, cancelled: true };
      },
    } as any,
  });
  try {
    const u1 = await registerUser(t.app, "g2-u1@example.test");
    const u2 = await registerUser(t.app, "g2-u2@example.test");
    // Direct enqueue without any saved policy: default ask blocks host execution.
    const direct = enqueueJob(t.app.db, { userId: u1.userId, kind: "script", idempotencyKey: "no-policy", payload: { script: "1" } });
    const failed = await t.app.dispatcher.dispatchJob(direct.job.id);
    expect(failed?.state).toBe("failed");
    expect(String(failed?.error)).toContain("policy_ask");
    expect(calls).toBe(0);

    // Allow policy executes.
    await allowPolicy(t.app, u1.token);
    await allowPolicy(t.app, u2.token);
    const okJob = enqueueJob(t.app.db, { userId: u1.userId, kind: "script", idempotencyKey: "with-policy", payload: { script: "1" } });
    const done = await t.app.dispatcher.dispatchJob(okJob.job.id);
    expect(done?.state).toBe("done");
    expect(calls).toBe(1);

    // Same idempotency key for two accounts creates two distinct jobs and cannot be probed cross-account.
    const a = await api(t.app, "POST", "/v1/jobs", u1.token, { kind: "script", idempotencyKey: "shared-key", payload: { script: "1" }, dispatch: false });
    const b = await api(t.app, "POST", "/v1/jobs", u2.token, { kind: "script", idempotencyKey: "shared-key", payload: { script: "1" }, dispatch: false });
    expect(a.status).toBe(202);
    expect(b.status).toBe(202);
    expect(a.json.job.id).not.toBe(b.json.job.id);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM jobs WHERE idempotency_key = 'shared-key'").get() as any).n).toBe(2);
    expect((await api(t.app, "GET", `/v1/jobs/${a.json.job.id}`, u2.token)).status).toBe(404);
  } finally {
    await t.stop();
  }
});

test("G2/G3 job grant end-to-end: consumed once at execution; wrong hash/expired/denied never execute", async () => {
  let calls = 0;
  const t = makeTestAppWithProfile(undefined, {
    hostClient: {
      async runJob() {
        calls += 1;
        return { state: "done", result: { ok: true } };
      },
      async cancelJob() {
        return { ok: true, cancelled: true };
      },
    } as any,
  });
  try {
    const u = await registerUser(t.app, "grant-job@example.test");
    const payload = { script: "console.log(1)" };
    const apr = createApproval(t.app.db, {
      userId: u.userId,
      tool: "jobs",
      action: "script",
      scope: "job",
      actionData: payload,
      key: t.cfg.approvalHmacKey,
    });
    approve(t.app.db, apr.approval.id);
    // No saved policy -> ask; valid approved grant satisfies ask and enqueues.
    const res = await api(t.app, "POST", "/v1/jobs", u.token, { kind: "script", idempotencyKey: "grant-job-1", payload, grantId: apr.approval.id, dispatch: false });
    expect(res.status).toBe(202);
    expect(res.json.job.state).toBe("queued");
    const done = await t.app.dispatcher.dispatchJob(res.json.job.id);
    expect(done?.state).toBe("done");
    expect(calls).toBe(1);
    expect(getApprovalRow(t.app.db, apr.approval.id)?.consumed_at).toBeTruthy();
    // Same grant cannot be reused.
    const again = await api(t.app, "POST", "/v1/jobs", u.token, { kind: "script", idempotencyKey: "grant-job-2", payload, grantId: apr.approval.id, dispatch: false });
    expect(again.status).toBe(202);
    expect(again.json.approvalRequired).toBe(true);

    // Wrong hash / pending / denied / expired grant never executes host.
    await allowPolicy(t.app, u.token);
    const wrong = createApproval(t.app.db, { userId: u.userId, tool: "jobs", action: "script", scope: "job", actionData: { script: "other" }, key: t.cfg.approvalHmacKey });
    approve(t.app.db, wrong.approval.id);
    const j1 = enqueueJob(t.app.db, { userId: u.userId, kind: "script", idempotencyKey: "bad-hash", payload: { script: "x", _grantId: wrong.approval.id } });
    const r1 = await t.app.dispatcher.dispatchJob(j1.job.id);
    expect(r1?.state).toBe("failed");
    expect(String(r1?.error)).toContain("grant_invalid");
    expect(calls).toBe(1);

    const pending = createApproval(t.app.db, { userId: u.userId, tool: "jobs", action: "script", scope: "job", actionData: { script: "x" }, key: t.cfg.approvalHmacKey });
    const j2 = enqueueJob(t.app.db, { userId: u.userId, kind: "script", idempotencyKey: "pending-grant", payload: { script: "x", _grantId: pending.approval.id } });
    expect((await t.app.dispatcher.dispatchJob(j2.job.id))?.state).toBe("failed");

    const denied = createApproval(t.app.db, { userId: u.userId, tool: "jobs", action: "script", scope: "job", actionData: { script: "x" }, key: t.cfg.approvalHmacKey });
    t.app.db.query("UPDATE approvals SET state='denied', decision='deny' WHERE id=?").run(denied.approval.id);
    const j3 = enqueueJob(t.app.db, { userId: u.userId, kind: "script", idempotencyKey: "denied-grant", payload: { script: "x", _grantId: denied.approval.id } });
    expect((await t.app.dispatcher.dispatchJob(j3.job.id))?.state).toBe("failed");

    const expired = createApproval(t.app.db, { userId: u.userId, tool: "jobs", action: "script", scope: "job", actionData: { script: "x" }, ttl: 60, key: t.cfg.approvalHmacKey });
    approve(t.app.db, expired.approval.id);
    const future = new Date(Date.now() + 120_000);
    const futureDispatcher = new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: silentLogger,
      now: () => future,
      hostClient: {
        async runJob() {
          calls += 1;
          return { state: "done", result: {} };
        },
        async cancelJob() {
          return { ok: true, cancelled: true };
        },
      },
    });
    const j4 = enqueueJob(t.app.db, { userId: u.userId, kind: "script", idempotencyKey: "expired-grant", payload: { script: "x", _grantId: expired.approval.id } });
    const r4 = await futureDispatcher.dispatchJob(j4.job.id);
    expect(r4?.state).toBe("failed");
    expect(calls).toBe(1);
  } finally {
    await t.stop();
  }
});

test("G3 commands/webhooks/monitors/sentinels grant propagation and single-use consumption", async () => {
  const { dir, db, cfg } = makeRawEnv();
  try {
    // Commands
    const future = new Date(Date.now() + 60_000).toISOString();
    const expires = new Date(Date.now() + 3_600_000).toISOString();
    const cmdInput = { commandId: "cmd-grant", routineId: null, prompt: "run", dueAt: future, payload: {}, expiresAt: expires };
    const cmdApr = createApproval(db, { userId: "u1", tool: "command", action: "create", scope: "routine", actionData: cmdInput, key: cfg.approvalHmacKey });
    approve(db, cmdApr.approval.id);
    const made = await createCommand(db, cfg, "u1", { ...cmdInput, grantId: cmdApr.approval.id });
    expect(made.ok).toBe(true);
    expect(getCommandRow(db, "u1", "cmd-grant")).toBeTruthy();
    const replay = await createCommand(db, cfg, "u1", { ...cmdInput, commandId: "cmd-grant-2", grantId: cmdApr.approval.id });
    expect(replay.ok).toBe(false);
    expect(getCommandRow(db, "u1", "cmd-grant-2")).toBeNull();
    const wrongCmd = createApproval(db, { userId: "u1", tool: "command", action: "create", scope: "routine", actionData: cmdInput, key: cfg.approvalHmacKey });
    approve(db, wrongCmd.approval.id);
    const deniedCmd = await createCommand(db, cfg, "u1", { ...cmdInput, commandId: "cmd-wrong", prompt: "changed", grantId: wrongCmd.approval.id });
    expect(deniedCmd.ok).toBe(false);
    expect(getCommandRow(db, "u1", "cmd-wrong")).toBeNull();

    // Webhooks
    const createdWh = createWebhook(db, "u1", { name: "hook", destinationUrl: "https://public.example.test/hook" }, cfg);
    const whRow = getWebhookRow(db, createdWh.webhook.id)!;
    const whPayload = { event_type: "change" };
    const whAction = {
      webhookId: whRow.id,
      eventType: "change",
      untrusted: true,
      bodyPreview: JSON.stringify(whPayload),
      bodyFile: null,
      truncated: false,
      payload: whPayload,
    };
    const whApr = createApproval(db, { userId: "u1", tool: "webhook", action: "dispatch", scope: "job", actionData: whAction, key: cfg.approvalHmacKey });
    approve(db, whApr.approval.id);
    const whAllowed = await acceptWebhookDelivery(db, cfg, whRow, whPayload, { grantId: whApr.approval.id, enqueue: false });
    expect(whAllowed.decision).toBe("allow");
    const whReplay = await acceptWebhookDelivery(db, cfg, whRow, whPayload, { grantId: whApr.approval.id, enqueue: false, deliveryId: "d2" });
    expect(whReplay.dispatched).toBe(false);
    const whNoGrant = await acceptWebhookDelivery(db, cfg, whRow, whPayload, { enqueue: false, deliveryId: "d3" });
    expect(whNoGrant.decision).toBe("ask");

    // Monitors: fixed message script, approved grant consumed once.
    const mon = createMonitor(db, "u1", {
      name: "M",
      kind: "script",
      script: 'console.log(JSON.stringify({fire:true,message:"fixed",state:{}}))',
      intervalSeconds: 60,
    }, new Date("2026-12-16T10:00:00Z"));
    const monAction = { monitorId: mon.id, name: "M", kind: "script", message: "fixed", untrusted: true };
    const monApr = createApproval(db, { userId: "u1", tool: "monitor", action: "fire", scope: "routine", actionData: monAction, key: cfg.approvalHmacKey });
    approve(db, monApr.approval.id);
    const monScheduler = new MonitorScheduler({
      db,
      config: cfg,
      grantId: monApr.approval.id,
      now: () => new Date("2026-12-16T10:01:00Z"),
      hostClient: {
        async runJob() {
          return { state: "done" as const, result: { ok: true, fire: true, message: "fixed", state: {} } };
        },
      },
    });
    const run1 = await monScheduler.runMonitor(getMonitorRow(db, mon.id)!, new Date("2026-12-16T10:01:00Z"));
    expect(run1.decision).toBe("allow");
    db.query("UPDATE monitors SET next_run_at = ? WHERE id = ?").run("2026-12-16T09:00:00.000Z", mon.id);
    const run2 = await monScheduler.runMonitor(getMonitorRow(db, mon.id)!, new Date("2026-12-16T10:02:00Z"));
    expect(run2.decision).not.toBe("allow");

    // Sentinels: fire grant + email output requires separate externalOutput gate/auto-review.
    const ts = new Date().toISOString();
    db.query("INSERT INTO watch_topics (id, user_id, name, objective, sources_json, schedule, filters_json, created_at, updated_at) VALUES (?, 'u1', ?, ?, '[]', '60', ?, ?, ?)").run(
      "wt_grant",
      "Topic",
      "objective",
      JSON.stringify({ threshold: 0.1, email: "owner@example.test" }),
      ts,
      ts,
    );
    const citation = { source: "https://example.test/", url: "https://example.test/", time: ts, sha256: "a".repeat(64), digest: "d" };
    const seedEvidence = (id: string) => {
      db.query(
        "INSERT INTO watch_evidence (id, user_id, topic_id, dedupe_key, source_url, content_sha256, changed, relevant, relevance, threshold, citations_json, summary, fired, captured_at, created_at) VALUES (?, 'u1', 'wt_grant', ?, 'https://example.test/', ?, 1, 1, 0.9, 0.1, ?, 'summary', 0, ?, ?)",
      ).run(id, id, "a".repeat(64), JSON.stringify([citation]), ts, ts);
    };
    seedEvidence("ev_grant1");
    const sentAction = { topicId: "wt_grant", evidenceId: "ev_grant1", objective: "objective", citations: [citation], untrusted: true, summary: "summary" };
    const sentApr = createApproval(db, { userId: "u1", tool: "sentinel", action: "fire", scope: "watch_topic", actionData: sentAction, key: cfg.approvalHmacKey });
    approve(db, sentApr.approval.id);
    let emails = 0;
    const fire = await fireSentinelEvidence(db, cfg, "u1", "wt_grant", "ev_grant1", {
      grantId: sentApr.approval.id,
      now: new Date(),
      sendEmail: async () => {
        emails += 1;
        return { ok: true };
      },
    });
    expect(fire.fired).toBe(true);
    // Default policy asks for email externalOutput -> no email sent.
    expect(emails).toBe(0);
    expect(fire.email).toBe("blocked");
    // Same grant replay cannot fire.
    seedEvidence("ev_grant2");
    const replayFire = await fireSentinelEvidence(db, cfg, "u1", "wt_grant", "ev_grant2", {
      grantId: sentApr.approval.id,
      now: new Date(),
      sendEmail: async () => {
        emails += 1;
        return { ok: true };
      },
    });
    expect(replayFire.fired).toBe(false);
    // Allow policy + auto-review allow sends email; auto-review deny blocks.
    putPolicy(db, "u1", { version: 1, rules: [{ id: "allow-all", scope: "global", decision: "allow" }] });
    cfg.autoReviewKey = "auto-review-key-0123456789abcdef";
    const allowFetch = (async () => new Response(JSON.stringify({ choices: [{ message: { content: '{"decision":"allow","reason":"ok"}' } }] }), { status: 200 })) as any;
    seedEvidence("ev_grant3");
    const sent = await fireSentinelEvidence(db, cfg, "u1", "wt_grant", "ev_grant3", {
      now: new Date(),
      gateDeps: { fetchImpl: allowFetch },
      sendEmail: async () => {
        emails += 1;
        return { ok: true };
      },
    });
    expect(sent.fired).toBe(true);
    expect(emails).toBe(1);
    expect(sent.email).toBe("sent");
    const denyFetch = (async () => new Response(JSON.stringify({ choices: [{ message: { content: '{"decision":"deny","reason":"bad"}' } }] }), { status: 200 })) as any;
    seedEvidence("ev_grant4");
    const blocked = await fireSentinelEvidence(db, cfg, "u1", "wt_grant", "ev_grant4", {
      now: new Date(),
      gateDeps: { fetchImpl: denyFetch },
      sendEmail: async () => {
        emails += 1;
        return { ok: true };
      },
    });
    expect(blocked.fired).toBe(true);
    expect(emails).toBe(1);
    expect(blocked.email).toBe("blocked");
  } finally {
    db.close();
  }
});

test("G4 script sandbox compose separation and env allowlist/memory limit", async () => {
  const compose = readFileSync(join(import.meta.dir, "..", "docker-compose.yml"), "utf8");
  const hostStart = compose.indexOf("agent-host:");
  const hostEnd = Math.min(
    ...([compose.indexOf("\n  backup:", hostStart), compose.indexOf("\nvolumes:", hostStart)].filter((n) => n >= 0)),
  );
  const hostBlock = compose.slice(hostStart, hostEnd);
  expect(hostBlock).not.toContain("env_file");
  // Host data volume split (Task 3): host uses private agent-host-data:/data and the
  // shared agent-files:/data/files volume; agent-data (server DB) is never mounted on host.
  expect(hostBlock).not.toContain("agent-data:/data");
  expect(hostBlock).toContain("agent-host-data:/data");
  expect(hostBlock).toContain("agent-files:/data/files");
  expect(hostBlock).toContain("no-new-privileges:true");
  expect(compose).toContain("agent-host-data:");
  const dockerfile = readFileSync(join(import.meta.dir, "..", "Dockerfile"), "utf8");
  expect(dockerfile).toContain("Sandboxing notes");
  expect(dockerfile).toContain("bubblewrap");

  const dir = mkdtempSync(join(tmpdir(), "sandbox-host-"));
  const previous = process.env.HOST_INTERNAL_SECRET;
  process.env.HOST_INTERNAL_SECRET = "host-secret-should-never-leak";
  const host = createHost({ port: 0, hostname: "127.0.0.1", dataDir: dir, secret: TEST_SECRET, logger: silentLogger, sandbox: passthroughSandboxOptions() });
  try {
    const client = new InternalClient({ baseUrl: host.url, secret: TEST_SECRET });
    const res = await client.runJob({
      id: "job_sandbox_env",
      kind: "script",
      payload: {
        script: `console.log(JSON.stringify({ ram: process.env.BUN_JSC_forceRAMSize, ws: process.env.AGENT_WORKSPACE, path: process.env.PATH ? "set" : "none", secret: process.env.HOST_INTERNAL_SECRET ?? null }));`,
        env: { AGENT_WORKSPACE: "/evil", BUN_JSC_forceRAMSize: "1", HOST_INTERNAL_SECRET: "payload", PATH: "/evil" },
      },
    });
    expect(res.state).toBe("done");
    const out = JSON.parse((res.result as any).stdout.trim());
    expect(Number(out.ram)).toBe(256 * 1024 * 1024);
    expect(out.ws).toBe("/workspace");
    expect(out.secret).toBeNull();
    expect(out.path).toBe("set");
  } finally {
    await host.stop();
    if (previous === undefined) delete process.env.HOST_INTERNAL_SECRET;
    else process.env.HOST_INTERNAL_SECRET = previous;
  }
});

test("G5 global pause stops watch scheduler; close/delete abort rooms and cancel jobs; OCR/transcribe/browser timeouts and cancels", async () => {
  const { db, cfg } = makeRawEnv();
  try {
    const ts = new Date().toISOString();
    db.query("INSERT INTO watch_topics (id, user_id, name, objective, sources_json, schedule, filters_json, enabled, paused, created_at, updated_at) VALUES ('wt_pause', 'u1', 'P', 'o', '[]', '60', '{}', 1, 0, ?, ?)").run(ts, ts);
    pauseFlag(db, { userId: "u1", scope: "global" });
    let fetched = 0;
    const ws = new WatchScheduler({ db, config: cfg, fetchImpl: (async () => { fetched += 1; return new Response("x"); }) as any });
    const skipped = await ws.runTopic("wt_pause", new Date());
    expect(skipped.status).toBe("skipped");
    expect(skipped.reason).toBe("killswitch_paused");
    expect(fetched).toBe(0);
    resumeFlag(db, { userId: "u1", scope: "global" });
  } finally {
    db.close();
  }

  // Rooms close/delete abort active run and cancel room jobs.
  const cancelled: string[] = [];
  const t = makeTestAppWithProfile(undefined, {
    dispatcher: {
      async cancelJob(jobId: string) {
        cancelled.push(jobId);
        return { found: true, cancelled: true, job: { id: jobId, state: "cancelled" } };
      },
    } as any,
  });
  try {
    const owner = await registerUser(t.app, "g5-rooms@example.test");
    await allowPolicy(t.app, owner.token);
    for (const action of ["close", "delete"] as const) {
      const room = await api(t.app, "POST", "/v1/rooms", owner.token, { title: `R-${action}`, objective: "x", maxAgents: 3 });
      const roomId = room.json.room.id;
      const agent = await api(t.app, "POST", `/v1/rooms/${roomId}/agents`, owner.token, { name: "Lead", role: "leader" });
      const jobId = `job_room_${action}`;
      t.app.db.query(
        "INSERT INTO jobs (id, user_id, kind, idempotency_key, state, payload, attempts, max_attempts, dead_letter, created_at, updated_at) VALUES (?, ?, 'agent', ?, 'queued', ?, 0, 3, 0, ?, ?)",
      ).run(jobId, owner.userId, `room-${action}`, JSON.stringify({ roomId }), new Date().toISOString(), new Date().toISOString());
      let started = false;
      const { runRoomTurn } = await import("../src/rooms/runner");
      const runPromise = runRoomTurn(t.app.db, t.cfg, owner.userId, roomId, {
        prompt: "long",
        modelProvider: () => {
          started = true;
          return new Promise((resolve) => setTimeout(() => resolve({ text: "late" }), 5000));
        },
      });
      for (let i = 0; i < 50 && !started; i++) await Bun.sleep(5);
      const res = action === "close"
        ? await api(t.app, "POST", `/v1/rooms/${roomId}/close`, owner.token, {})
        : await api(t.app, "DELETE", `/v1/rooms/${roomId}`, owner.token);
      expect(res.status).toBe(200);
      expect(res.json.cancelledJobs).toContain(jobId);
      expect(cancelled).toContain(jobId);
      const runRes = await runPromise;
      expect(runRes.ok).toBe(false);
      expect(["cancelled", "room_closed", "room_not_found"]).toContain(runRes.error);
      void agent;
    }
  } finally {
    await t.stop();
  }

  // Dispatcher does not emit a completed handoff if cancellation won the transition.
  const t2 = makeTestAppWithProfile(undefined, {
    hostClient: {
      async runJob() {
        await Bun.sleep(80);
        return { state: "done", result: "late" };
      },
      async cancelJob() {
        return { ok: true, cancelled: true };
      },
    } as any,
  });
  try {
    const u = await registerUser(t2.app, "g5-transition@example.test");
    await allowPolicy(t2.app, u.token);
    const { job } = enqueueJob(t2.app.db, {
      userId: u.userId,
      kind: "script",
      idempotencyKey: "transition-job",
      payload: { routineId: "r-trans", script: "1" },
    });
    const running = t2.app.dispatcher.dispatchJob(job.id);
    await Bun.sleep(15);
    cancelQueueJob(t2.app.db, job.id, { userId: u.userId });
    const finished = await running;
    expect(getJob(t2.app.db, job.id)?.state).toBe("cancelled");
    expect(finished?.state).toBe("cancelled");
    const handoffs = t2.app.db.query("SELECT * FROM sync_changes WHERE user_id = ? AND entity = 'handoff'").all(u.userId) as any[];
    expect(handoffs.length).toBe(0);
  } finally {
    await t2.stop();
  }

  // Host isPaused hook cancels before spawning work.
  const pausedHost = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: mkdtempSync(join(tmpdir(), "paused-host-")),
    secret: TEST_SECRET,
    logger: silentLogger,
    isPaused: () => true,
    sandbox: passthroughSandboxOptions(),
  });
  try {
    const res = await pausedHost.runner.run({ id: "paused_job", kind: "script", payload: { script: "console.log(1)" } });
    expect(res.state).toBe("cancelled");
    expect(res.error).toBe("paused");
  } finally {
    await pausedHost.stop();
  }

  // OCR/transcribe child process timeout and cancel kill the process quickly.
  const prevOcr = process.env.OCR_BIN;
  const prevWhisper = process.env.WHISPER_BIN;
  process.env.OCR_BIN = process.execPath;
  process.env.WHISPER_BIN = process.execPath;
  try {
    const script = Buffer.from("setInterval(() => {}, 1000);").toString("base64");
    const started = Date.now();
    const ocrTimeout = await runOcrWorker({
      payload: { dataBase64: script, fileName: "sleep.ts", mime: "application/octet-stream" },
      engine: new SystemOcrEngine(),
      timeoutMs: 200,
    });
    expect(ocrTimeout.ok).toBe(false);
    expect((ocrTimeout as any).error).toBe("ocr_timeout");
    expect(Date.now() - started).toBeLessThan(4000);
    const ac = new AbortController();
    setTimeout(() => ac.abort(new Error("cancelled")), 80);
    const ocrCancel = await runOcrWorker({
      payload: { dataBase64: script, fileName: "sleep.ts", mime: "application/octet-stream" },
      engine: new SystemOcrEngine(),
      signal: ac.signal,
    });
    expect(ocrCancel.ok).toBe(false);
    expect((ocrCancel as any).error).toBe("cancelled");
    const hangSpawn = ((_bin: string, _args?: string[]) => ({
      pid: 777,
      stdout: { getReader: () => ({ read: () => new Promise(() => {}), cancel: async () => {} }) },
      stderr: "",
      exited: new Promise<number>(() => {}),
      kill() {},
    })) as any;
    Object.defineProperty(hangSpawn, "length", { value: 3 });
    const trTimeout = await runTranscribeWorker(
      {
        payload: { dataBase64: script, fileName: "sleep.ts", mime: "application/octet-stream" },
        adapter: new LocalWhisperAdapter({ which: () => "/fake/bin", spawn: hangSpawn }),
        timeoutMs: 200,
      },
      undefined,
      {},
    );
    expect(trTimeout.ok).toBe(false);
    expect((trTimeout as any).error).toBe("timeout");
  } finally {
    if (prevOcr === undefined) delete process.env.OCR_BIN;
    else process.env.OCR_BIN = prevOcr;
    if (prevWhisper === undefined) delete process.env.WHISPER_BIN;
    else process.env.WHISPER_BIN = prevWhisper;
  }

  // Browser actions observe abort and close engine.
  const wsDir = mkdtempSync(join(tmpdir(), "abort-browser-"));
  let closed = 0;
  const ac = new AbortController();
  setTimeout(() => ac.abort(new Error("cancelled")), 40);
  const res = await runBrowserWorker({
    jobId: "browser_abort",
    payload: { actions: [{ type: "goto", url: "https://example.com/" }] },
    workspace: wsDir,
    limits: { timeoutMs: 5000, memoryMb: 256 },
    timeoutMs: 5000,
    nowMs: () => Date.now(),
    signal: ac.signal,
    lookup: async () => [{ address: "93.184.216.34", family: 4 }],
    engineFactory: async () => ({
      async goto() { await new Promise(() => {}); },
      async click() {},
      async type() {},
      async waitFor() {},
      async text() { return ""; },
      async screenshot() { return "AA=="; },
      async close() { closed += 1; },
    }),
  });
  expect(res.state).toBe("cancelled");
  expect(closed).toBe(1);
});

test("G6 browser session jobs enforce origin/allowlist, apply/save profile; OAuth job helper gates token", async () => {
  const t = makeTestAppWithProfile({ BROWSER_SITE_ALLOWLIST: "example.test", OAUTH_CLIENT_ID: "client", OAUTH_CLIENT_SECRET: "secret-0123456789", OAUTH_TOKEN_URL: "https://provider.example.test/oauth/token", OAUTH_AUTHORIZE_URL: "https://provider.example.test/oauth/authorize", OAUTH_REDIRECT_BASE: "https://agent.example.test/v1/oauth/callback" });
  try {
    const owner = await registerUser(t.app, "g6-owner@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id;
    saveBrowserProfile(t.app.db, t.cfg, owner.userId, sessionId, { cookies: [{ name: "old", value: "old-val" }], storage: {} });
    // Route rejects cross-origin and oversized actions.
    expect((await api(t.app, "POST", "/v1/browser/jobs", owner.token, { sessionId, actions: [{ type: "goto", url: "https://evil.test/" }], dispatch: false })).status).toBe(403);
    expect((await api(t.app, "POST", "/v1/browser/jobs", owner.token, { sessionId, actions: [{ type: "type", selector: "#x", text: "a".repeat(17000) }], dispatch: false })).status).toBe(422);
    let applied: any = null;
    const fakeEngine = {
      async goto() {},
      async click() {},
      async type() {},
      async waitFor() {},
      async text() { return "ok"; },
      async screenshot() { return "AA=="; },
      async close() {},
      async exportProfile() {
        return { cookies: [{ name: "new", value: "new-cookie" }], storage: { token: "stored" } };
      },
    };
    const ok = await runBrowserSessionJob(
      t.app.db,
      t.cfg,
      owner.userId,
      sessionId,
      [{ type: "goto", url: "https://example.test/page" }] as any,
      {
        workspace: mkdtempSync(join(tmpdir(), "g6-ws-")),
        engineFactory: async () => fakeEngine as any,
        applyProfile: (_engine, profile) => { applied = profile; },
        lookup: async () => [{ address: "93.184.216.34", family: 4 }],
      },
    );
    expect(ok.state).toBe("done");
    expect(applied.cookies[0].value).toBe("old-val");
    const saved = getBrowserProfile(t.app.db, t.cfg, owner.userId, sessionId)!;
    expect(saved.cookies[0].value).toBe("new-cookie");
    expect(saved.storage.token).toBe("stored");
    const bad = await runBrowserSessionJob(t.app.db, t.cfg, owner.userId, sessionId, [{ type: "goto", url: "https://evil.test/" }] as any, {
      workspace: mkdtempSync(join(tmpdir(), "g6-ws2-")),
      engineFactory: async () => fakeEngine as any,
      lookup: async () => [{ address: "93.184.216.34", family: 4 }],
    });
    expect(bad.state).toBe("failed");
    expect(String(bad.error)).toContain("origin_mismatch");

    // Dispatcher routes session jobs through the session runner.
    await allowPolicy(t.app, owner.token);
    const seen: any[] = [];
    const dispatcher = new Dispatcher({
      db: t.app.db,
      config: t.cfg,
      logger: silentLogger,
      browserSessionRunner: async (input) => {
        seen.push(input);
        return { ok: true, state: "done", result: { lastText: "from-session-runner" } };
      },
    });
    const { job } = enqueueJob(t.app.db, { userId: owner.userId, kind: "browser", idempotencyKey: "g6-dispatch", payload: { sessionId, actions: [{ type: "text" }], site: "https://example.test" } });
    const done = await dispatcher.dispatchJob(job.id);
    expect(done?.state).toBe("done");
    expect(seen[0].sessionId).toBe(sessionId);

    // OAuth job helper: default ask blocks token use; allow policy passes token only to callback; token never returned/logged/audited.
    t.app.db.query("DELETE FROM policies WHERE user_id = ?").run(owner.userId);
    const conn = createConnection(t.app.db, t.cfg, owner.userId, { provider: "example", accessToken: "oauth-access-canary-123456", scopes: ["read"] });
    let tokenSeen = "";
    const blocked = await runOAuthConnectionJob(t.app.db, t.cfg, owner.userId, conn.id, async (token) => { tokenSeen = token; return "should-not"; });
    expect(blocked.ok).toBe(false);
    expect((blocked as any).approvalRequired).toBe(true);
    expect(tokenSeen).toBe("");
    await allowPolicy(t.app, owner.token);
    const allowed = await runOAuthConnectionJob(t.app.db, t.cfg, owner.userId, conn.id, async (token) => { tokenSeen = token; return "api-result"; });
    expect(allowed.ok).toBe(true);
    expect(tokenSeen).toBe("oauth-access-canary-123456");
    expect(JSON.stringify(allowed)).not.toContain("oauth-access-canary-123456");
    expect(t.logs.join("\n")).not.toContain("oauth-access-canary-123456");
    expect(JSON.stringify(t.app.db.query("SELECT * FROM audit").all())).not.toContain("oauth-access-canary-123456");
  } finally {
    await t.stop();
  }
});

test("G7 vault fill host uses ephemeral workspace and always removes it; no secret persists", async () => {
  const dataDir = mkdtempSync(join(tmpdir(), "vault-clean-"));
  const workspaces: string[] = [];
  let closed = 0;
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir,
    secret: TEST_SECRET,
    logger: silentLogger,
    sandbox: passthroughSandboxOptions(),
    browserEngineFactory: async (ctx) => {
      workspaces.push(ctx.workspace);
      writeFileSync(join(ctx.workspace, "profile-secret.tmp"), "ephemeral-profile-data");
      return {
        async goto() {},
        async click() {},
        async type() {},
        async waitFor() {},
        async text() { return ""; },
        async screenshot() { return "AA=="; },
        async close() { closed += 1; },
      };
    },
  });
  try {
    const client = new InternalClient({ baseUrl: host.url, secret: TEST_SECRET });
    const canary = "vault-relay-secret-canary-123456";
    const res = await client.vaultFill({
      grantId: "vg_ephemeral",
      userId: "u1",
      deviceId: "d1",
      browserSessionId: "bs1",
      origin: "https://example.test",
      selector: "#pw",
      kind: "login",
      valueBase64: Buffer.from(canary).toString("base64"),
    });
    expect(res.filled).toBe(true);
    expect(JSON.stringify(res)).not.toContain(canary);
    expect(closed).toBe(1);
    expect(workspaces.length).toBe(1);
    expect(existsSync(workspaces[0])).toBe(false);
    expect(existsSync(join(dataDir, "vault-relay"))).toBe(false);
  } finally {
    await host.stop();
  }
});

test("G13 payment manual consumes grant; issuer validates action hash atomically; guardian cancel hashes actions", async () => {
  const tManual = makeTestAppWithProfile();
  try {
    const owner = await registerUser(tManual.app, "g13-manual@example.test");
    await allowPolicy(tManual.app, owner.token);
    // Manual payment consumes a matching grant once.
    const manualData = { mode: "manual", merchant: "Store", amountCents: 1250, currency: "BRL", privateForm: true, manualPurchase: true };
    const manualApr = createApproval(tManual.app.db, { userId: owner.userId, tool: "vault", action: "payment_request", scope: "vault", actionData: manualData, key: tManual.cfg.approvalHmacKey });
    approve(tManual.app.db, manualApr.approval.id);
    const first = await api(tManual.app, "POST", "/v1/vault/payment-request", owner.token, { merchant: "Store", value: 12.5, currency: "BRL", grantId: manualApr.approval.id });
    expect(first.status).toBe(200);
    expect(first.json.status).toBe("manual_required");
    expect(getApprovalRow(tManual.app.db, manualApr.approval.id)?.consumed_at).toBeTruthy();
    const replay = await api(tManual.app, "POST", "/v1/vault/payment-request", owner.token, { merchant: "Store", value: 12.5, currency: "BRL", grantId: manualApr.approval.id });
    expect(replay.status).toBe(403);
  } finally {
    await tManual.stop();
  }
  const t = makeTestAppWithProfile({ CARD_ISSUER_PARTNER: "acme_pay" });
  try {
    const owner = await registerUser(t.app, "g13-owner@example.test");
    await allowPolicy(t.app, owner.token);

    // Partner adapter rejects mismatched action hash and rolls back token consumption atomically.
    const partnerCfg = { partner: "acme_pay", ceilingCents: 5000, merchant: "Store", currency: "BRL" };
    const adapter = new PartnerIssuerAdapter(partnerCfg);
    const goodData = { mode: "partner", merchant: "Store", amountCents: 1250, currency: "BRL", privateForm: false, manualPurchase: false };
    const mismatch = createApproval(t.app.db, { userId: owner.userId, tool: "vault", action: "payment_request", scope: "vault", actionData: { ...goodData, amountCents: 999 }, key: t.cfg.approvalHmacKey });
    approve(t.app.db, mismatch.approval.id);
    await expect(
      createPaymentRequest(t.app.db, t.cfg, owner.userId, { merchant: "Store", value: 12.5, currency: "BRL", biometric: true, approvalId: mismatch.approval.id, paymentToken: "paytok_mismatch_123" }, { issuerAdapter: adapter, partnerConfig: partnerCfg, gate: () => ({ decision: "allow", status: "allowed", ruleId: "x", reason: "x", approvalRequired: false }) }),
    ).rejects.toMatchObject({ code: "action_hash_mismatch" });
    expect(getApprovalRow(t.app.db, mismatch.approval.id)?.consumed_at).toBeNull();
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM vault_issuer_consumed").get() as any).n).toBe(0);

    // Trigger forces approval update failure after token insert; transaction rolls back token row.
    const atomicApr = createApproval(t.app.db, { userId: owner.userId, tool: "vault", action: "payment_request", scope: "vault", actionData: goodData, key: t.cfg.approvalHmacKey });
    approve(t.app.db, atomicApr.approval.id);
    t.app.db.exec("CREATE TRIGGER fail_approval_update BEFORE UPDATE ON approvals BEGIN SELECT RAISE(ABORT, 'forced'); END;");
    await expect(
      createPaymentRequest(t.app.db, t.cfg, owner.userId, { merchant: "Store", value: 12.5, currency: "BRL", biometric: true, approvalId: atomicApr.approval.id, paymentToken: "paytok_atomic_123" }, { issuerAdapter: adapter, partnerConfig: partnerCfg, gate: () => ({ decision: "allow", status: "allowed", ruleId: "x", reason: "x", approvalRequired: false }) }),
    ).rejects.toBeTruthy();
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM vault_issuer_consumed").get() as any).n).toBe(0);
    t.app.db.exec("DROP TRIGGER fail_approval_update;");

    // Guardian cancel approval binds actions; changed actions are rejected.
    const cancelUser = await registerUser(t.app, "g13-cancel@example.test");
    const sub = createOrUpdateSubscription(t.app.db, t.cfg, cancelUser.userId, { merchant: "CancelMe", amountCents: 500, currency: "BRL" });
    const blocked = await requestCancelOrDispute(t.app.db, t.cfg, cancelUser.userId, { subscriptionId: sub.subscription.id, kind: "cancel" });
    expect(blocked.ok).toBe(false);
    expect(blocked.approvalId).toBeTruthy();
    approve(t.app.db, blocked.approvalId!);
    const changed = await requestCancelOrDispute(t.app.db, t.cfg, cancelUser.userId, {
      subscriptionId: sub.subscription.id,
      kind: "cancel",
      grantId: blocked.approvalId,
      actions: [{ type: "goto", url: "https://evil.example.test/" }],
    });
    expect(changed.ok).toBe(false);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM jobs WHERE kind = 'browser'").get() as any).n).toBe(0);
    const okCancel = await requestCancelOrDispute(t.app.db, t.cfg, cancelUser.userId, {
      subscriptionId: sub.subscription.id,
      kind: "cancel",
      grantId: blocked.approvalId,
    });
    expect(okCancel.ok).toBe(true);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM jobs WHERE kind = 'browser'").get() as any).n).toBe(1);
  } finally {
    await t.stop();
  }
});

test("G15/G18/G22 SSRF destination validation, metrics/register/XFF/rate limits, stream pause and input bounds", async () => {
  const t = makeTestAppWithProfile({ METRICS_TOKEN: "metrics-token-0123456789abcdef" });
  try {
    const owner = await registerUser(t.app, "g15-owner@example.test");
    for (const bad of ["http://127.0.0.1/hook", "http://169.254.169.254/latest", "http://10.0.0.1/", "file:///etc/passwd", "http://user:pass@example.com/"]) {
      expect((await api(t.app, "POST", "/v1/webhooks", owner.token, { name: "bad", destinationUrl: bad })).status).toBe(422);
    }
    const ok = await api(t.app, "POST", "/v1/webhooks", owner.token, { name: "ok", destinationUrl: "https://public.example.test/hook" });
    expect(ok.status).toBe(201);
    expect((await api(t.app, "PATCH", `/v1/webhooks/${ok.json.webhook.id}`, owner.token, { destinationUrl: "http://192.168.1.1/" })).status).toBe(422);
    for (const blocked of ["file:///etc/passwd", "data:text/html,hi", "blob:https://example.test/x", "http://127.0.0.1/", "http://169.254.169.254/", "http://[::1]/", "http://10.0.0.1/"]) {
      await expect(assertBrowserRequestAllowed(blocked, { lookup: async () => [{ address: "10.0.0.5", family: 4 }] })).rejects.toThrow();
    }
    expect((await assertBrowserRequestAllowed("https://example.com/", { lookup: async () => [{ address: "93.184.216.34", family: 4 }] })).hostname).toBe("example.com");

    // /metrics auth: none -> 401; static token -> 200; device token -> 200.
    expect((await fetch(`${t.app.url}/metrics`)).status).toBe(401);
    expect((await fetch(`${t.app.url}/metrics`, { headers: { "x-metrics-token": "metrics-token-0123456789abcdef" } })).status).toBe(200);
    expect((await fetch(`${t.app.url}/metrics`, { headers: { authorization: `Bearer ${owner.token}` } })).status).toBe(200);
    // Generic duplicate registration error.
    const dup = await api(t.app, "POST", "/v1/auth/register", undefined, { email: owner.email, password: "correct-horse-2" });
    expect(dup.status).toBe(409);
    expect(dup.json.error.code).toBe("registration_failed");
    expect(dup.json.error.message).not.toContain("exists");
    // XFF trusted only from trusted proxies.
    const req = new Request("http://local/x", { headers: { "x-forwarded-for": "1.2.3.4" } });
    expect(clientIp(req, { peer: "203.0.113.9", trustedProxies: ["127.0.0.1"] })).toBe("203.0.113.9");
    expect(clientIp(req, { peer: "127.0.0.1", trustedProxies: ["127.0.0.1"] })).toBe("1.2.3.4");
    // Public endpoint rate limiting (oauth callback 60/min).
    let limited = false;
    for (let i = 0; i < 65; i++) {
      const res = await fetch(`${t.app.url}/v1/oauth/callback?state=bad&code=x`);
      if (res.status === 429) {
        limited = true;
        expect(Number(res.headers.get("retry-after"))).toBeGreaterThan(0);
        break;
      }
    }
    expect(limited).toBe(true);

    // G22 stream input bounds and global pause.
    const session = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = session.json.session.id;
    const sent: any[] = [];
    const conn = {
      state: { userId: owner.userId, deviceId: owner.deviceId, sessionId, createdAt: Date.now(), lastActivityAt: Date.now(), messageTimes: [], closed: false },
      send(text: string) { sent.push(JSON.parse(text)); },
      close() {},
    };
    const grant = createInputGrant(t.app.db, { userId: owner.userId, deviceId: owner.deviceId, sessionId, ttlSeconds: 30, now: new Date() });
    const hugeText = handleStreamMessage(t.app.db, t.cfg, conn as any, JSON.stringify({ type: "input", grantId: grant.id, action: { type: "type", selector: "#x", text: "a".repeat(16001) } }), { now: new Date() });
    expect(hugeText.code).toBe("input_text_too_large");
    const forbidden = handleStreamMessage(t.app.db, t.cfg, conn as any, JSON.stringify({ type: "input", grantId: grant.id, action: { type: "download", url: "https://example.test/f" } }), { now: new Date() });
    expect(forbidden.code).toBe("input_action_forbidden");
    const badSelector = handleStreamMessage(t.app.db, t.cfg, conn as any, JSON.stringify({ type: "click", grantId: grant.id, action: { type: "click", selector: "x".repeat(600) } }), { now: new Date() });
    expect(badSelector.code).toBe("invalid_selector");
    expect(validateStreamInputAction({ type: "key", key: "x".repeat(100) }).code).toBe("invalid_key");
    pauseFlag(t.app.db, { userId: owner.userId, scope: "global" });
    const paused = handleStreamMessage(t.app.db, t.cfg, conn as any, JSON.stringify({ type: "input", grantId: grant.id, action: { type: "click", selector: "#x" } }), { now: new Date() });
    expect(paused.code).toBe("input_paused");
    resumeFlag(t.app.db, { userId: owner.userId, scope: "global" });
  } finally {
    await t.stop();
  }
});

function makeTestAppWithProfile(env: Record<string, string | undefined> = {}, opts: any = {}) { return makeTestApp({ BROWSER_PROFILE_KEY_FILE: testProfileKeyFile(), ...env }, opts); }
