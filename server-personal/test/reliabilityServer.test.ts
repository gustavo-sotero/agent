import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { createCommand, expireCommands, getCommandRow } from "../src/commands/commands";
import { listChanges } from "../src/sync/changes";
import { Audit } from "../src/observability/audit";
import { Usage } from "../src/observability/usage";
import { enqueueJob } from "../src/jobs/queue";
import { api, allowPolicy, baseEnv, makeTestApp, registerUser, TEST_MAIL_INBOUND_SECRET } from "./helpers/app";
import { mailInboundSignature } from "../src/mail/inbound";

const future = (offsetMs: number) => new Date(Date.now() + offsetMs).toISOString();

test("command create is idempotent before gate/grant checks; expired commands are withdrawn and filtered", async () => {
  const dir = mkdtempSync(join(tmpdir(), "cmd-idem-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "u1@example.test",
    "x",
    "2026-12-16T00:00:00Z",
  );
  const cfg = loadConfig({ DATA_DIR: dir, ...baseEnv() });
  try {
    let gateCalls = 0;
    const input = { commandId: "cmd-retry-ask", dueAt: future(60_000), expiresAt: future(3_600_000), prompt: "hi" };
    const allowGate = () => ({
      decision: "allow" as const,
      status: "allowed" as const,
      ruleId: "allow",
      reason: "test",
      approvalRequired: false,
    });
    const first = await createCommand(db, cfg, "u1", input, { gate: () => (gateCalls++, allowGate()) });
    expect(first.ok).toBe(true);
    expect(first.duplicate).toBe(false);
    expect(gateCalls).toBe(1);
    // Retry under a policy/approval that would ask must return the original command without gating.
    const retry = await createCommand(db, cfg, "u1", input, {
      gate: () => {
        gateCalls += 1;
        return { decision: "ask", status: "approval_required", ruleId: "ask", reason: "ask", approvalRequired: true };
      },
    });
    expect(retry.ok).toBe(true);
    expect(retry.duplicate).toBe(true);
    expect(retry.command?.commandId).toBe("cmd-retry-ask");
    expect(gateCalls).toBe(1);
    expect((db.query("SELECT COUNT(*) AS n FROM commands").get() as any).n).toBe(1);

    // Expire: pending command sync change is deleted; listChanges also hides any stale row.
    const input2 = { commandId: "cmd-filter", dueAt: future(1000), expiresAt: future(2000), prompt: "exp" };
    await createCommand(db, cfg, "u1", input2, { gate: allowGate });
    db.query("UPDATE commands SET expires_at = '2000-01-01T00:00:00.000Z' WHERE command_id = 'cmd-filter'").run();
    const filtered = listChanges(db, "u1", { since: 0, entity: "command", now: new Date("2026-12-16T00:00:00Z") });
    expect(filtered.changes.some((c) => c.id === "cmd-filter")).toBe(false);
    const expired = expireCommands(db, "u1", new Date("2026-12-16T00:00:00Z"));
    expect(expired.expired).toContain("cmd-filter");
    expect(db.query("SELECT seq FROM sync_changes WHERE entity = 'command' AND id = 'cmd-filter'").get()).toBeNull();
    expect(db.query("SELECT seq FROM sync_changes WHERE entity = 'command_result' AND id = 'command_result_cmd-filter'").get()).toBeTruthy();
    expect(getCommandRow(db, "u1", "cmd-filter")?.state).toBe("expired");
  } finally {
    db.close();
  }

  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "cmd-expiry-pull@example.test");
    await allowPolicy(t.app, user.token);
    const created = await api(t.app, "POST", "/v1/commands", user.token, {
      commandId: "cmd-exp-api",
      dueAt: future(10),
      expiresAt: future(80),
    });
    expect(created.status).toBe(201);
    await Bun.sleep(120);
    // Expired pending command change must not be delivered; only command_result expired is.
    const pull = await api(t.app, "GET", "/v1/sync/pull?since=0", user.token);
    expect(pull.status).toBe(200);
    expect(pull.json.changes.some((c: any) => c.entity === "command" && c.id === "cmd-exp-api")).toBe(false);
    const result = pull.json.changes.find((c: any) => c.entity === "command_result" && c.payload?.commandId === "cmd-exp-api");
    expect(result?.payload?.state).toBe("expired");
    const cmdPull = await api(t.app, "GET", "/v1/sync/pull?since=0&entity=command", user.token);
    expect(cmdPull.json.changes).toEqual([]);

    // Long-poll wakes when a pending command expires and returns the expired result.
    await api(t.app, "POST", "/v1/commands", user.token, {
      commandId: "cmd-exp-wait",
      dueAt: future(10),
      expiresAt: new Date(Date.now() + 200).toISOString(),
    });
    const started = Date.now();
    const since = result?.seq ?? 0;
    const waited = await api(t.app, "GET", `/v1/sync/pull?since=${since}&entity=command_result&wait=3`, user.token);
    const elapsed = Date.now() - started;
    expect(waited.status).toBe(200);
    expect(elapsed).toBeLessThan(2200);
    expect(waited.json.changes.some((c: any) => c.payload?.commandId === "cmd-exp-wait" && c.payload.state === "expired")).toBe(true);
  } finally {
    await t.stop();
  }
});

test("long-poll re-checks device revocation and wakes on revoke with 401", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "revoke-wait@example.test");
    const started = Date.now();
    const waitPromise = api(t.app, "GET", "/v1/sync/pull?since=0&wait=5", user.token);
    await Bun.sleep(150);
    const rev = await api(t.app, "POST", "/v1/devices/revoke", user.token, { deviceId: user.deviceId });
    expect(rev.status).toBe(200);
    const result = await waitPromise;
    const elapsed = Date.now() - started;
    expect(result.status).toBe(401);
    expect(result.json.changes).toBeUndefined();
    expect(elapsed).toBeLessThan(2500);
    // Revoked token is rejected immediately on next request too.
    expect((await api(t.app, "GET", "/v1/sync/pull?since=0", user.token)).status).toBe(401);
  } finally {
    await t.stop();
  }
});

test("concurrent inbound mail deliveries with the same message_id return 202 duplicate instead of 500", async () => {
  const t = makeTestApp({ MAIL_INBOUND_SECRET: TEST_MAIL_INBOUND_SECRET });
  try {
    await registerUser(t.app, "mail-race@example.test");
    const payload = { message_id: "race-msg-1", from: "a@example.test", to: "b@example.test", body: "hello" };
    const raw = JSON.stringify(payload);
    const ts = String(Math.floor(Date.now() / 1000));
    const headers = {
      "content-type": "application/json",
      "x-mail-timestamp": ts,
      "x-mail-signature": mailInboundSignature(TEST_MAIL_INBOUND_SECRET, ts, raw),
    };
    const [a, b] = await Promise.all([
      api(t.app, "POST", "/v1/mail/inbound", undefined, raw, headers),
      api(t.app, "POST", "/v1/mail/inbound", undefined, raw, headers),
    ]);
    expect(a.status).toBe(202);
    expect(b.status).toBe(202);
    expect([a.json.duplicate, b.json.duplicate].sort()).toEqual([false, true]);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM mail_inbound_messages WHERE message_id = 'race-msg-1'").get() as any).n).toBe(1);
  } finally {
    await t.stop();
  }
});

test("MCP-created commands and server-authored handoffs send best-effort FCM wakes", async () => {
  const received: any[] = [];
  const fakeProvider = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    async fetch(req) {
      received.push(await req.json());
      return Response.json({ name: "projects/p/messages/1" });
    },
  });
  const t = makeTestApp(
    {
      FCM_SERVER_KEY: "fcm-server-key-canary-123456",
      FCM_PROJECT_ID: "proj-test",
      FCM_ENDPOINT: `http://127.0.0.1:${fakeProvider.port}/v1/projects/proj-test/messages:send`,
    },
    {
      hostClient: {
        async runJob() {
          return { state: "done", result: { ok: true } };
        },
        async cancelJob() {
          return { ok: true, cancelled: false };
        },
      } as any,
    },
  );
  try {
    const owner = await registerUser(t.app, "mcp-fcm@example.test");
    await api(t.app, "POST", "/v1/devices", owner.token, { name: "Pixel", push_token: "fcm-token-mcp" });
    await allowPolicy(t.app, owner.token);
    const client = await api(t.app, "POST", "/v1/mcp/clients", owner.token, {
      name: "Writer",
      scopes: ["write:*", "run:*"],
    });
    const tok = await api(t.app, "POST", `/v1/mcp/clients/${client.json.client.id}/tokens`, owner.token, {});
    const plain = tok.json.token;
    const call = await api(t.app, "POST", "/v1/mcp", plain, {
      jsonrpc: "2.0",
      id: 1,
      method: "tools/call",
      params: { name: "app_task_create", arguments: { title: "Wake test", idempotencyKey: "mcp-wake-cmd" } },
    });
    expect(call.status).toBe(200);
    expect(received.length).toBe(1);
    expect(received[0].message.data).toEqual({ type: "sync" });

    // Routine result / handoff written by dispatcher notifies with a wake too.
    const { job } = enqueueJob(t.app.db, {
      userId: owner.userId,
      kind: "script",
      idempotencyKey: "handoff-wake-job",
      payload: { script: "1", routineId: "r-wake", routineName: "Wake routine" },
    });
    const done = await t.app.dispatcher.dispatchJob(job.id);
    expect(done?.state).toBe("done");
    await t.app.flushWakes();
    expect(received.length).toBe(2);
    expect(received[1].message.data).toEqual({ type: "sync" });
    expect(received.some((body) => JSON.stringify(body).includes("Wake test"))).toBe(false);
  } finally {
    await t.stop();
    await fakeProvider.stop(true);
  }
});

test("manual monitor run route reaches agent-host with monitor/user identity", async () => {
  const calls: any[] = [];
  const t = makeTestApp(undefined, {
    hostClient: {
      async runJob() {
        return { state: "done", result: {} };
      },
      async cancelJob() {
        return { ok: true, cancelled: true };
      },
      async runMonitor(input: any) {
        calls.push(input);
        return { ok: true, fire: false, message: "", state: { checked: 2 } };
      },
    } as any,
  });
  try {
    const user = await registerUser(t.app, "monitor-route@example.test");
    await allowPolicy(t.app, user.token);
    const created = await api(t.app, "POST", "/v1/monitors", user.token, {
      name: "Manual",
      kind: "script",
      script: 'console.log(JSON.stringify({fire:false,message:"",state:{checked:2}}))',
      intervalSeconds: 300,
    });
    expect(created.status).toBe(201);
    const id = created.json.monitor.id;
    const run = await api(t.app, "POST", `/v1/monitors/${id}/run`, user.token, {});
    expect(run.status).toBe(200);
    expect(run.json.result.status).toBe("ok");
    expect(calls.length).toBe(1);
    expect(calls[0]).toMatchObject({ kind: "script", monitorId: id, jobId: id, userId: user.userId });
    expect(JSON.parse((t.app.db.query("SELECT state_json FROM monitors WHERE id = ?").get(id) as any).state_json)).toEqual({
      checked: 2,
    });
  } finally {
    await t.stop();
  }
});

test("activity weekly summary is the last 7 days before `to`, independent of the query range", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "activity-week@example.test");
    const to = new Date("2026-12-16T12:00:00Z");
    const old = new Date(to.getTime() - 20 * 24 * 60 * 60 * 1000);
    const recent = new Date(to.getTime() - 2 * 24 * 60 * 60 * 1000);
    Audit.record(t.app.db, { userId: user.userId, event: "policy.allowed", target: "old", meta: {} }, old);
    Audit.record(t.app.db, { userId: user.userId, event: "policy.allowed", target: "recent", meta: {} }, recent);
    Usage.record(t.app.db, { userId: user.userId, kind: "tokens", quantity: 500, meta: {} }, old);
    Usage.record(t.app.db, { userId: user.userId, kind: "tokens", quantity: 100, meta: {} }, recent);
    const from = new Date(to.getTime() - 30 * 24 * 60 * 60 * 1000).toISOString();
    const res = await api(
      t.app,
      "GET",
      `/v1/activity?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to.toISOString())}`,
      user.token,
    );
    expect(res.status).toBe(200);
    expect(res.json.actions.length).toBe(2);
    expect(res.json.costs.tokens).toBe(600);
    expect(res.json.weekly.from).toBe(new Date(to.getTime() - 7 * 24 * 60 * 60 * 1000).toISOString());
    expect(res.json.weekly.to).toBe(to.toISOString());
    expect(res.json.weekly.actions).toBe(1);
    expect(res.json.weekly.costs.tokens).toBe(100);
  } finally {
    await t.stop();
  }
});
