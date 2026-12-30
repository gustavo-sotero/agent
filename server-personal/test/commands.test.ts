import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { baseEnv, api, allowPolicy, makeTestApp, registerUser, TEST_SECRET } from "./helpers/app";
import { ackCommand, createCommand, createCommand as create, expireCommands, CommandError } from "../src/commands/commands";
import { FcmAwareNotifier } from "../src/fcm/notify";
import { loadFixture } from "./helpers/fixtures";
import { Audit } from "../src/observability/audit";
import { createApproval } from "../src/policy/approvals";

const future = (offsetMs: number) => new Date(Date.now() + offsetMs).toISOString();

test("sync_pull_command fixture contract: command change shape and payload keys", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "commands-contract@example.test");
    await allowPolicy(t.app, user.token);
    const fixture = loadFixture<any>("sync_pull_command");
    const expectedChange = fixture.response.changes[0];
    const input = {
      commandId: expectedChange.id,
      routineId: expectedChange.payload.routineId,
      prompt: expectedChange.payload.prompt,
      dueAt: future(60_000),
      payload: expectedChange.payload.payload,
      expiresAt: future(3_600_000),
    };
    const res = await api(t.app, "POST", "/v1/commands", user.token, input);
    expect(res.status).toBe(201);
    const pull = await api(t.app, "GET", "/v1/sync/pull?since=0&entity=command&wait=0", user.token);
    expect(pull.status).toBe(200);
    expect(Object.keys(pull.json).sort()).toEqual(Object.keys(fixture.response).sort());
    const change = pull.json.changes.find((c: any) => c.id === expectedChange.id);
    expect(change).toBeTruthy();
    expect(Object.keys(change).sort()).toEqual(Object.keys(expectedChange).sort());
    expect(change.entity).toBe("command");
    expect(change.deleted).toBe(false);
    expect(Object.keys(change.payload).sort()).toEqual(Object.keys(expectedChange.payload).sort());
    expect(change.payload.commandId).toBe(expectedChange.payload.commandId);
    expect(change.payload.routineId).toBe(expectedChange.payload.routineId);
    expect(change.payload.prompt).toBe(expectedChange.payload.prompt);
    expect(change.payload.payload).toEqual(expectedChange.payload.payload);
  } finally {
    await t.stop();
  }
});

test("sync_push_command_result fixture contract through sync push/pull and ack result change", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "commands-result@example.test");
    await allowPolicy(t.app, user.token);
    const fixture = loadFixture<any>("sync_push_command_result");
    const pushed = await api(t.app, "POST", "/v1/sync/push", user.token, fixture.request);
    expect(pushed.status).toBe(200);
    expect(pushed.json.changes[0].entity).toBe("command_result");
    expect(pushed.json.changes[0].id).toBe("command_result_cmd-1");
    const pull = await api(t.app, "GET", "/v1/sync/pull?since=0&entity=command_result&wait=0", user.token);
    const change = pull.json.changes.find((c: any) => c.id === "command_result_cmd-1");
    expect(change).toBeTruthy();
    expect(Object.keys(change.payload).sort()).toEqual(Object.keys(fixture.request.payload).sort());
    expect(change.payload).toEqual(fixture.request.payload);

    // Ack route writes a command_result change in the same shape.
    const cmdRes = await api(t.app, "POST", "/v1/commands", user.token, {
      commandId: "cmd-ack",
      prompt: "Run",
      dueAt: future(60_000),
      payload: {},
      expiresAt: future(3_600_000),
    });
    expect(cmdRes.status).toBe(201);
    const ack = await api(t.app, "POST", "/v1/commands/cmd-ack/ack", user.token, {
      commandId: "cmd-ack",
      state: "done",
      result: "ok",
      endedAt: new Date().toISOString(),
    });
    expect(ack.status).toBe(200);
    expect(ack.json.ok).toBe(true);
    expect(ack.json.seq).toBeGreaterThan(0);
    for (const key of Object.keys(fixture.response)) {
      expect(ack.json).toHaveProperty(key);
    }
    const resultPull = await api(t.app, "GET", "/v1/sync/pull?since=0&entity=command_result&wait=0", user.token);
    const resultChange = resultPull.json.changes.find((c: any) => c.payload.commandId === "cmd-ack");
    expect(resultChange).toBeTruthy();
    expect(Object.keys(resultChange.payload).sort()).toEqual(Object.keys(fixture.request.payload).sort());
    expect(resultChange.payload).toMatchObject({ commandId: "cmd-ack", state: "done", result: "ok" });
  } finally {
    await t.stop();
  }
});

test("command creation is idempotent, gated by policy, and isolated by account", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "cmd-owner@example.test");
    const other = await registerUser(t.app, "cmd-other@example.test");
    // No policy -> default ask -> approval_required, no command written.
    const asked = await api(t.app, "POST", "/v1/commands", owner.token, { commandId: "cmd-ask", dueAt: future(1000), expiresAt: future(100000) });
    expect(asked.status).toBe(202);
    expect(asked.json.ok).toBe(false);
    expect(asked.json.approvalRequired).toBe(true);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM commands").get()).toEqual({ n: 0 });
    // Deny policy -> 403, no command.
    await api(t.app, "PUT", "/v1/policies", owner.token, {
      version: 1,
      rules: [{ id: "deny", tool: "command", action: "create", decision: "deny" }],
    });
    const denied = await api(t.app, "POST", "/v1/commands", owner.token, { commandId: "cmd-deny", dueAt: future(1000), expiresAt: future(100000) });
    expect(denied.status).toBe(403);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM commands").get()).toEqual({ n: 0 });
    // Allow policy -> created; duplicate commandId not duplicated in commands or sync changes.
    await api(t.app, "PUT", "/v1/policies", owner.token, {
      version: 2,
      rules: [{ id: "allow", tool: "command", action: "create", decision: "allow" }],
    });
    const payload = { commandId: "cmd-1", prompt: "Summarize", dueAt: future(60_000), payload: { x: 1 }, expiresAt: future(3600_000) };
    const first = await api(t.app, "POST", "/v1/commands", owner.token, payload);
    expect(first.status).toBe(201);
    expect(first.json.duplicate).toBe(false);
    const second = await api(t.app, "POST", "/v1/commands", owner.token, payload);
    expect(second.status).toBe(200);
    expect(second.json.duplicate).toBe(true);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM commands").get() as any).n).toBe(1);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE entity = 'command'").get() as any).n).toBe(1);

    // Account isolation: other user cannot ack or see the command.
    expect((await api(t.app, "POST", "/v1/commands/cmd-1/ack", other.token, { commandId: "cmd-1", state: "done" })).status).toBe(404);
    expect((await api(t.app, "GET", "/v1/commands/cmd-1", other.token)).status).toBe(404);
    expect((await api(t.app, "GET", "/v1/commands", other.token)).json.commands).toEqual([]);
    expect((await api(t.app, "POST", "/v1/commands/cmd-1/ack", undefined, { state: "done" })).status).toBe(401);
  } finally {
    await t.stop();
  }
});

test("command gate injection: createCommand uses injected gate and never writes when denied", async () => {
  const dir = mkdtempSync(join(tmpdir(), "cmd-gate-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "c@example.test", "x", "2026-12-16T00:00:00Z");
  const cfg = loadConfig({ DATA_DIR: dir, ...baseEnv() });
  try {
    let called = 0;
    const denied = await create(db, cfg, "u1", { commandId: "cmd-x", dueAt: future(1000), expiresAt: future(100000) }, {
      gate: (input) => {
        called += 1;
        expect(input.tool).toBe("command");
        expect(input.action).toBe("create");
        return { decision: "deny", status: "denied", ruleId: "r", reason: "test", approvalRequired: false };
      },
    });
    expect(called).toBe(1);
    expect(denied.ok).toBe(false);
    expect(db.query("SELECT COUNT(*) AS n FROM commands").get()).toEqual({ n: 0 });
  } finally {
    db.close();
  }
});

test("ack is idempotent, returns prior ack on retry, and records audit once", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "cmd-ack@example.test");
    await allowPolicy(t.app, user.token);
    await api(t.app, "POST", "/v1/commands", user.token, { commandId: "cmd-a", dueAt: future(60_000), expiresAt: future(3600_000) });
    const body = { commandId: "cmd-a", state: "done", result: "finished", endedAt: new Date().toISOString() };
    const first = await api(t.app, "POST", "/v1/commands/cmd-a/ack", user.token, body);
    expect(first.status).toBe(200);
    expect(first.json.duplicate).toBe(false);
    expect(first.json.ack).toMatchObject({ commandId: "cmd-a", state: "done", result: "finished" });
    const retry = await api(t.app, "POST", "/v1/commands/cmd-a/ack", user.token, { ...body, result: "different" });
    expect(retry.status).toBe(200);
    expect(retry.json.duplicate).toBe(true);
    expect(retry.json.ack.state).toBe("done");
    expect(retry.json.ack.result).toBe("finished");
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM command_acks").get() as any).n).toBe(1);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE entity = 'command_result'").get() as any).n).toBe(1);
    const events = Audit.list(t.app.db, user.userId).map((e) => e.event);
    expect(events.filter((e) => e === "command.acked").length).toBe(1);
    // Validation errors.
    expect((await api(t.app, "POST", "/v1/commands/cmd-a/ack", user.token, { state: "bogus" })).status).toBe(422);
    expect((await api(t.app, "POST", "/v1/commands/cmd-missing/ack", user.token, { state: "done" })).status).toBe(404);
    expect((await api(t.app, "POST", "/v1/commands/cmd-a/ack", user.token, { commandId: "other", state: "done" })).status).toBe(422);
  } finally {
    await t.stop();
  }
});

test("command expiry is checked on pull and ack; expired result is written once", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "cmd-exp@example.test");
    await allowPolicy(t.app, user.token);
    await api(t.app, "POST", "/v1/commands", user.token, {
      commandId: "cmd-exp1",
      dueAt: future(10),
      expiresAt: new Date(Date.now() + 40).toISOString(),
    });
    await Bun.sleep(70);
    const rejected = await api(t.app, "POST", "/v1/commands/cmd-exp1/ack", user.token, { commandId: "cmd-exp1", state: "done", result: "late" });
    expect(rejected.status).toBe(410);
    expect(rejected.json.error.code).toBe("command_expired");
    expect(rejected.json.ack.state).toBe("expired");
    const row = t.app.db.query("SELECT state, ack_state FROM commands WHERE command_id = 'cmd-exp1'").get() as any;
    expect(row.state).toBe("expired");
    expect(row.ack_state).toBe("expired");
    const pulled = await api(t.app, "GET", "/v1/sync/pull?since=0&entity=command_result&wait=0", user.token);
    const expiredChanges = pulled.json.changes.filter((c: any) => c.payload.commandId === "cmd-exp1" && c.payload.state === "expired");
    expect(expiredChanges.length).toBe(1);
    // Explicit expired ack is accepted; retry returns prior ack.
    const ackExpired = await api(t.app, "POST", "/v1/commands/cmd-exp1/ack", user.token, { commandId: "cmd-exp1", state: "expired" });
    expect(ackExpired.status).toBe(200);
    expect(ackExpired.json.ack.state).toBe("expired");
    const retry = await api(t.app, "POST", "/v1/commands/cmd-exp1/ack", user.token, { commandId: "cmd-exp1", state: "expired" });
    expect(retry.status).toBe(200);
    expect(retry.json.duplicate).toBe(true);
    // Pull-triggered expiry writes command_result for still-pending commands.
    await api(t.app, "POST", "/v1/commands", user.token, {
      commandId: "cmd-exp2",
      dueAt: future(10),
      expiresAt: new Date(Date.now() + 30).toISOString(),
    });
    await Bun.sleep(50);
    const pull2 = await api(t.app, "GET", "/v1/sync/pull?since=0&entity=command_result&wait=0", user.token);
    const exp2 = pull2.json.changes.filter((c: any) => c.payload.commandId === "cmd-exp2");
    expect(exp2.length).toBe(1);
    expect(exp2[0].payload.state).toBe("expired");
    expect((t.app.db.query("SELECT state FROM commands WHERE command_id = 'cmd-exp2'").get() as any).state).toBe("expired");
  } finally {
    await t.stop();
  }
});

test("commands notify and wake exactly once per mutation through FcmAwareNotifier (create/ack/expiry)", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "cmd-notify@example.test");
    const notifies: string[] = [];
    const wakes: string[] = [];
    const inner = {
      notify(userId: string) {
        notifies.push(userId);
      },
      async wait() {},
    };
    const notifier = new FcmAwareNotifier(inner, async (userId) => {
      wakes.push(userId);
    });
    const base = new Date("2026-12-25T12:00:00.000Z");
    const at = (offsetMs: number) => new Date(base.getTime() + offsetMs);
    const gate = async () =>
      ({ decision: "allow", status: "allowed", ruleId: "test", reason: "test-allow", approvalRequired: false }) as any;
    const db = t.app.db;
    const cfg = t.cfg;
    const userId = owner.userId;
    const expectCounts = (n: number) => {
      expect(notifies).toEqual(Array(n).fill(userId));
      expect(wakes).toEqual(Array(n).fill(userId));
    };

    const created = await createCommand(
      db,
      cfg,
      userId,
      { commandId: "cmd-n1", dueAt: at(60_000).toISOString(), expiresAt: at(3_600_000).toISOString() },
      { gate, notifier, now: base },
    );
    expect(created.ok).toBe(true);
    expectCounts(1);

    const duplicate = await createCommand(
      db,
      cfg,
      userId,
      { commandId: "cmd-n1", dueAt: at(60_000).toISOString(), expiresAt: at(3_600_000).toISOString() },
      { gate, notifier, now: base },
    );
    expect(duplicate.duplicate).toBe(true);
    expectCounts(1);

    const acked = ackCommand(db, userId, "cmd-n1", { state: "done", result: "finished" }, cfg, {
      notifier,
      now: at(1000),
    });
    expect(acked.duplicate).toBe(false);
    expectCounts(2);

    const ackRetry = ackCommand(db, userId, "cmd-n1", { state: "failed", result: "other" }, cfg, {
      notifier,
      now: at(2000),
    });
    expect(ackRetry.duplicate).toBe(true);
    expectCounts(2);

    const createdExp = await createCommand(
      db,
      cfg,
      userId,
      { commandId: "cmd-n2", dueAt: base.toISOString(), expiresAt: at(1000).toISOString() },
      { gate, notifier, now: base },
    );
    expect(createdExp.ok).toBe(true);
    expectCounts(3);

    const expired = expireCommands(db, userId, at(5000), { notifier, now: at(5000) });
    expect(expired.expired).toEqual(["cmd-n2"]);
    expectCounts(4);
    const expiredAgain = expireCommands(db, userId, at(5000), { notifier, now: at(5000) });
    expect(expiredAgain.expired).toEqual([]);
    expectCounts(4);

    const createdLate = await createCommand(
      db,
      cfg,
      userId,
      { commandId: "cmd-n3", dueAt: base.toISOString(), expiresAt: at(1000).toISOString() },
      { gate, notifier, now: base },
    );
    expect(createdLate.ok).toBe(true);
    expectCounts(5);

    let firstCode = "";
    try {
      ackCommand(db, userId, "cmd-n3", { state: "done", result: "late" }, cfg, { notifier, now: at(5000) });
    } catch (err) {
      expect(err).toBeInstanceOf(CommandError);
      firstCode = (err as CommandError).code;
    }
    expect(firstCode).toBe("command_expired");
    expectCounts(6);

    let retryCode = "";
    try {
      ackCommand(db, userId, "cmd-n3", { state: "done", result: "late-again" }, cfg, { notifier, now: at(6000) });
    } catch (err) {
      retryCode = err instanceof CommandError ? err.code : "unexpected";
    }
    expect(retryCode).toBe("command_expired");
    expectCounts(6);
  } finally {
    await t.stop();
  }
});

test("command ack replay returns prior status/result/ackedAt and consumed-grant retry returns original result", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "cmd-replay@example.test");
    await allowPolicy(t.app, user.token);

    // Ack replay returns the stored ack shape including status alias and ackedAt.
    const dueAt = new Date(Date.now() + 60_000).toISOString();
    const expiresAt = new Date(Date.now() + 3_600_000).toISOString();
    const created = await api(t.app, "POST", "/v1/commands", user.token, {
      commandId: "cmd-replay-ack",
      prompt: "Run",
      dueAt,
      payload: {},
      expiresAt,
    });
    expect(created.status).toBe(201);
    const firstAck = await api(t.app, "POST", "/v1/commands/cmd-replay-ack/ack", user.token, {
      commandId: "cmd-replay-ack",
      state: "done",
      result: "original-result",
      endedAt: new Date().toISOString(),
    });
    expect(firstAck.status).toBe(200);
    expect(firstAck.json.ack.state).toBe("done");
    expect(firstAck.json.ack.status).toBe("done");
    expect(typeof firstAck.json.ack.ackedAt).toBe("string");
    const secondAck = await api(t.app, "POST", "/v1/commands/cmd-replay-ack/ack", user.token, {
      commandId: "cmd-replay-ack",
      state: "failed",
      result: "different-result",
    });
    expect(secondAck.status).toBe(200);
    expect(secondAck.json.duplicate).toBe(true);
    expect(secondAck.json.ack).toMatchObject({
      commandId: "cmd-replay-ack",
      state: "done",
      status: "done",
      result: "original-result",
      ackedAt: firstAck.json.ack.ackedAt,
    });
    // Consumed grant retry on command creation returns the original command (ok) instead of non_ok.
    const input = { commandId: "cmd-grant-replay", routineId: null, prompt: "granted", dueAt, payload: { x: 1 }, expiresAt };
    const approval = createApproval(t.app.db, {
      userId: user.userId,
      tool: "command",
      action: "create",
      scope: "routine",
      actionData: input,
      key: t.cfg.approvalHmacKey,
    });
    t.app.db.query("UPDATE approvals SET state = 'approved', decision = 'approve', decided_at = ? WHERE id = ?").run(
      new Date().toISOString(),
      approval.approval.id,
    );
    const withGrant = { ...input, grantId: approval.approval.id };
    const firstCreate = await api(t.app, "POST", "/v1/commands", user.token, withGrant);
    expect(firstCreate.status).toBe(201);
    expect(firstCreate.json.ok).toBe(true);
    expect(firstCreate.json.command.commandId).toBe("cmd-grant-replay");
    const retryCreate = await api(t.app, "POST", "/v1/commands", user.token, withGrant);
    expect(retryCreate.status).toBe(200);
    expect(retryCreate.json.ok).toBe(true);
    expect(retryCreate.json.duplicate).toBe(true);
    expect(retryCreate.json.command.commandId).toBe("cmd-grant-replay");
    expect(retryCreate.json.command.state).toBe("pending");
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM commands WHERE command_id = 'cmd-grant-replay'").get() as any).n).toBe(1);
    const grantRow = t.app.db.query("SELECT consumed_at FROM approvals WHERE id = ?").get(approval.approval.id) as any;
    expect(grantRow.consumed_at).toBeTruthy();
  } finally {
    await t.stop();
  }
});

void createCommand;
void TEST_SECRET;
