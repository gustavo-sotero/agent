import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Audit } from "../src/observability/audit";
import { parseWatcherOutput, runWatcherScript } from "../src/monitors/watchers";
import { runPageMonitor } from "../src/monitors/pageMonitor";
import { MonitorScheduler } from "../src/monitors/scheduler";
import { computeNextRun, createMonitor, getMonitorRow } from "../src/monitors/state";
import { type BrowserEngine } from "../src/host/workers/browser";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";
import { loadFixture } from "./helpers/fixtures";
import { passthroughSandboxOptions } from "./helpers/sandbox";
import type { HostJobClient } from "../src/jobs/internalClient";

function fakeMonitorHost(): HostJobClient {
  return {
    async runJob(job) {
      if (job.kind === "monitor.run") {
        const payload = (job.payload ?? {}) as any;
        if (String(payload.script ?? "").includes("not-json")) {
          return {
            state: "done",
            result: { ok: false, fire: false, message: "", state: payload.state ?? {}, error: "invalid_output: last line is not JSON" },
          };
        }
        const prev = payload.state && typeof payload.state === "object" ? payload.state : {};
        const n = Number((prev as any).n ?? 0) + 1;
        return { state: "done", result: { ok: true, fire: true, message: "changed " + n, state: { n } } };
      }
      if (job.kind === "pageMonitor.run") {
        return {
          state: "done",
          result: { ok: true, texts: ["item: in stock now"], lastText: "item: in stock now", steps: 2 },
        };
      }
      return { state: "failed", error: `unexpected_kind:${job.kind}` };
    },
  };
}

function fakeEngine(textValue = "hello world") {
  const calls: any[] = [];
  let closed = 0;
  const engine: BrowserEngine = {
    async goto(url) { calls.push(["goto", url]); },
    async click(selector) { calls.push(["click", selector]); },
    async type(selector, text) { calls.push(["type", selector, text]); },
    async waitFor(opts) { calls.push(["waitFor", opts]); },
    async text(selector) { calls.push(["text", selector]); return textValue; },
    async screenshot(name) { calls.push(["screenshot", name]); return "AAAA"; },
    async close() { closed += 1; },
  };
  return { engine, calls, get closed() { return closed; } };
}

test("watcher_state fixture contract and last-line parsing", () => {
  const fixture = loadFixture<any>("watcher_state");
  const parsed = parseWatcherOutput(JSON.stringify(fixture));
  expect(parsed.ok).toBe(true);
  expect(parsed.fire).toBe(false);
  expect(parsed.message).toBe("");
  expect(parsed.state).toEqual({ hash: "abc" });
  const withLogs = parseWatcherOutput('debug line\n{"other":1}\n' + JSON.stringify({ fire: true, message: "changed", state: { hash: "def" } }));
  expect(withLogs).toMatchObject({ ok: true, fire: true, message: "changed", state: { hash: "def" } });
  const invalidJson = parseWatcherOutput("not json", { old: 1 });
  expect(invalidJson.ok).toBe(false);
  expect(invalidJson.state).toEqual({ old: 1 });
  expect(parseWatcherOutput('{"fire":"yes","message":"","state":{}}').ok).toBe(false);
  expect(parseWatcherOutput('{"fire":true,"message":"x","state":[]}').ok).toBe(false);
  expect(parseWatcherOutput('{"fire":true,"message":"x"}').ok).toBe(false);
  expect(parseWatcherOutput("{}\n").ok).toBe(false);
});

test("watcher script contract: WATCH_STATE env and last stdout JSON line persist state between runs", async () => {
  const ws1 = mkdtempSync(join(tmpdir(), "watch-1-"));
  const script = `
    const prev = JSON.parse(process.env.WATCH_STATE || "{}");
    console.log("debug: start");
    const count = (prev.count || 0) + 1;
    console.log(JSON.stringify({ fire: count === 2, message: "count " + count, state: { count } }));
  `;
  const sandbox = passthroughSandboxOptions();
  const first = await runWatcherScript({ script, state: {}, workspace: ws1, timeoutMs: 15_000, sandbox });
  expect(first.ok).toBe(true);
  expect(first.fire).toBe(false);
  expect(first.state).toEqual({ count: 1 });
  const ws2 = mkdtempSync(join(tmpdir(), "watch-2-"));
  const second = await runWatcherScript({ script, state: first.state, workspace: ws2, timeoutMs: 15_000, sandbox });
  expect(second.ok).toBe(true);
  expect(second.fire).toBe(true);
  expect(second.message).toBe("count 2");
  expect(second.state).toEqual({ count: 2 });
});

test("watcher script timeout and invalid output are handled without corrupting state", async () => {
  const ws = mkdtempSync(join(tmpdir(), "watch-timeout-"));
  const started = Date.now();
  const sandbox = passthroughSandboxOptions();
  const timed = await runWatcherScript({
    script: "setInterval(() => {}, 1000);",
    state: { keep: true },
    workspace: ws,
    timeoutMs: 250,
    sandbox,
  });
  expect(timed.ok).toBe(false);
  expect(timed.error).toBe("timeout");
  expect(timed.state).toEqual({ keep: true });
  expect(Date.now() - started).toBeLessThan(5000);

  const ws2 = mkdtempSync(join(tmpdir(), "watch-invalid-"));
  const invalid = await runWatcherScript({
    script: 'console.log("not-json");',
    state: { keep: 2 },
    workspace: ws2,
    timeoutMs: 15_000,
    sandbox,
  });
  expect(invalid.ok).toBe(false);
  expect(invalid.state).toEqual({ keep: 2 });
});

test("page monitor DSL runs goto/click/type/waitFor/text through fake engine; blocks SSRF and closes context", async () => {
  const fake = fakeEngine("Price: 42");
  const res = await runPageMonitor({
    engine: fake.engine,
    timeoutMs: 2000,
    lookup: async () => [{ address: "93.184.216.34", family: 4 }],
    actions: [
      { type: "goto", url: "https://example.com/item" },
      { type: "waitFor", selector: "#price" },
      { type: "click", selector: "#load" },
      { type: "type", selector: "#q", text: "book" },
      { type: "text", selector: "#price" },
    ],
  });
  expect(res.ok).toBe(true);
  expect(res.lastText).toBe("Price: 42");
  expect(fake.calls.map((c) => c[0])).toEqual(["goto", "waitFor", "click", "type", "text"]);
  expect(fake.closed).toBe(1);

  const blocked = fakeEngine();
  const ssrf = await runPageMonitor({
    engine: blocked.engine,
    actions: [{ type: "goto", url: "http://169.254.169.254/latest/meta-data/" }],
    lookup: async () => [{ address: "93.184.216.34", family: 4 }],
  });
  expect(ssrf.ok).toBe(false);
  expect(ssrf.ssrf).toBe(true);
  expect(blocked.calls).toEqual([]);
  expect(blocked.closed).toBe(1);

  const hang = fakeEngine();
  hang.engine.text = async () => new Promise(() => {});
  const timed = await runPageMonitor({ engine: hang.engine, actions: [{ type: "text" }], timeoutMs: 50 });
  expect(timed.ok).toBe(false);
  expect(String(timed.error)).toContain("timeout");
  expect(hang.closed).toBe(1);
});

test("monitor CRUD API owner-only and next-run math", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "mon-owner@example.test");
    const other = await registerUser(t.app, "mon-other@example.test");
    expect((await api(t.app, "GET", "/v1/monitors")).status).toBe(401);
    const created = await api(t.app, "POST", "/v1/monitors", owner.token, {
      name: "Price watch",
      kind: "script",
      script: 'console.log(JSON.stringify({fire:false,message:"",state:{}}))',
      intervalSeconds: 300,
    });
    expect(created.status).toBe(201);
    const id = created.json.monitor.id;
    expect(created.json.monitor.enabled).toBe(true);
    expect(created.json.monitor.intervalSeconds).toBe(300);
    expect((await api(t.app, "GET", "/v1/monitors", owner.token)).json.monitors.length).toBe(1);
    expect((await api(t.app, "GET", "/v1/monitors", other.token)).json.monitors).toEqual([]);
    expect((await api(t.app, "GET", `/v1/monitors/${id}`, other.token)).status).toBe(404);
    expect((await api(t.app, "PATCH", `/v1/monitors/${id}`, other.token, { enabled: false })).status).toBe(404);
    const patched = await api(t.app, "PATCH", `/v1/monitors/${id}`, owner.token, { enabled: false, intervalSeconds: 60 });
    expect(patched.json.monitor.enabled).toBe(false);
    expect(patched.json.monitor.intervalSeconds).toBe(60);
    const bad = await api(t.app, "POST", "/v1/monitors", owner.token, { name: "bad", kind: "script" });
    expect(bad.status).toBe(422);
    expect((await api(t.app, "DELETE", `/v1/monitors/${id}`, owner.token)).status).toBe(200);
    expect((await api(t.app, "GET", `/v1/monitors/${id}`, owner.token)).status).toBe(404);

    const now = new Date("2026-12-16T10:00:00Z");
    expect(computeNextRun(now, 900)).toBe("2026-12-16T10:15:00.000Z");
    const mon = createMonitor(t.app.db, owner.userId, {
      name: "due test",
      kind: "script",
      script: "console.log('{}')",
      intervalSeconds: 120,
    }, now);
    expect(mon.nextRunAt).toBe("2026-12-16T10:02:00.000Z");
  } finally {
    await t.stop();
  }
});

test("monitor scheduler runs script, persists state, fires gated notification/handoff (no direct model), and handles errors", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "mon-sched@example.test");
    const script = `
      const prev = JSON.parse(process.env.WATCH_STATE || "{}");
      const n = (prev.n || 0) + 1;
      console.log(JSON.stringify({ fire: true, message: "changed " + n, state: { n } }));
    `;
    const mon = createMonitor(t.app.db, user.userId, {
      name: "Watch",
      kind: "script",
      script,
      intervalSeconds: 60,
    }, new Date("2026-12-16T10:00:00Z"));
    // Default policy -> gate ask -> no handoff/notification, approval created.
    const scheduler = new MonitorScheduler({ db: t.app.db, config: t.cfg, hostClient: fakeMonitorHost() });
    const tick1 = await scheduler.tick(new Date("2026-12-16T10:01:00Z"));
    expect(tick1.checked).toBe(1);
    expect(tick1.results[0].status).toBe("ok");
    expect(tick1.results[0].fire).toBe(true);
    expect(tick1.results[0].decision).toBe("ask");
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE entity IN ('handoff','notification')").get() as any).n).toBe(0);
    let row = getMonitorRow(t.app.db, mon.id)!;
    expect(JSON.parse(row.state_json)).toEqual({ n: 1 });
    expect(row.last_status).toBe("ok");
    expect(row.next_run_at).toBe("2026-12-16T10:02:00.000Z");

    // Allow monitor fire -> handoff + notification sync changes, no agent job.
    await allowPolicy(t.app, user.token);
    const tick2 = await scheduler.tick(new Date("2026-12-16T10:02:01Z"));
    expect(tick2.results[0].decision).toBe("allow");
    const handoffs = t.app.db.query("SELECT payload FROM sync_changes WHERE entity = 'handoff'").all() as any[];
    const notifications = t.app.db.query("SELECT payload FROM sync_changes WHERE entity = 'notification'").all() as any[];
    expect(handoffs.length).toBe(1);
    expect(notifications.length).toBe(1);
    expect(JSON.parse(notifications[0].payload)).toMatchObject({ source: "monitor", monitorId: mon.id, untrusted: true, body: "changed 2" });
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM jobs WHERE kind = 'agent'").get() as any).n).toBe(0);
    row = getMonitorRow(t.app.db, mon.id)!;
    expect(JSON.parse(row.state_json)).toEqual({ n: 2 });
    expect(Audit.list(t.app.db, user.userId).map((e) => e.event)).toContain("monitor.fired");

    // Not due yet -> no run.
    const notDue = await scheduler.tick(new Date("2026-12-16T10:02:30Z"));
    expect(notDue.checked).toBe(0);

    // Error keeps previous state intact.
    const badMon = createMonitor(t.app.db, user.userId, {
      name: "Bad",
      kind: "script",
      script: 'console.log("not-json");',
      intervalSeconds: 60,
      nextRunAt: "2026-12-16T10:03:00Z",
    }, new Date("2026-12-16T10:00:00Z"));
    t.app.db.query("UPDATE monitors SET state_json = ? WHERE id = ?").run(JSON.stringify({ keep: 5 }), badMon.id);
    const tick3 = await scheduler.tick(new Date("2026-12-16T10:03:00Z"));
    const badRes = tick3.results.find((r) => r.monitorId === badMon.id)!;
    expect(badRes.status).toBe("error");
    const badRow = getMonitorRow(t.app.db, badMon.id)!;
    expect(JSON.parse(badRow.state_json)).toEqual({ keep: 5 });
    expect(badRow.last_status).toBe("error");

    // Disabled monitors never run.
    t.app.db.query("UPDATE monitors SET enabled = 0 WHERE id = ?").run(mon.id);
    const tick4 = await scheduler.tick(new Date("2026-12-16T11:00:00Z"));
    expect(tick4.results.find((r) => r.monitorId === mon.id)).toBeUndefined();

    // Pause blocks monitor ticks.
    t.app.db.query("UPDATE monitors SET enabled = 1 WHERE id = ?").run(mon.id);
    t.app.db.query(
      "INSERT INTO user_flags (user_id, scope, target_id, paused, paused_at, updated_at) VALUES (?, 'routine', ?, 1, ?, ?)",
    ).run(user.userId, mon.id, new Date().toISOString(), new Date().toISOString());
    const tick5 = await scheduler.tick(new Date("2026-12-16T12:00:00Z"));
    const pausedRes = tick5.results.find((r) => r.monitorId === mon.id);
    expect(pausedRes?.status).toBe("paused");
  } finally {
    await t.stop();
  }
});

test("page monitor scheduler writes state and fires on matching text through gate", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "mon-page@example.test");
    await allowPolicy(t.app, user.token);
    const mon = createMonitor(t.app.db, user.userId, {
      name: "Page",
      kind: "page",
      actions: [{ type: "goto", url: "https://example.com/item" }, { type: "text" }],
      fireOnText: "in stock",
      message: "Back in stock",
      intervalSeconds: 60,
    }, new Date("2026-12-16T10:00:00Z"));
    const scheduler = new MonitorScheduler({
      db: t.app.db,
      config: t.cfg,
      hostClient: fakeMonitorHost(),
      lookup: async () => [{ address: "93.184.216.34", family: 4 }],
      engineFactory: async () => fakeEngine("item: in stock now").engine,
    });
    const tick = await scheduler.tick(new Date("2026-12-16T10:01:00Z"));
    expect(tick.checked).toBe(1);
    expect(tick.results[0]).toMatchObject({ status: "ok", fire: true, decision: "allow" });
    const row = getMonitorRow(t.app.db, mon.id)!;
    expect(JSON.parse(row.state_json).lastText).toContain("in stock");
    const notifications = t.app.db.query("SELECT payload FROM sync_changes WHERE entity = 'notification'").all() as any[];
    expect(notifications.length).toBe(1);
    expect(JSON.parse(notifications[0].payload).body).toBe("Back in stock");
  } finally {
    await t.stop();
  }
});

test("page monitor scheduler notifies once per fire (no duplicate FCM wake)", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "mon-wake-once@example.test");
    await allowPolicy(t.app, user.token);
    createMonitor(t.app.db, user.userId, {
      name: "WakeOnce",
      kind: "page",
      actions: [{ type: "goto", url: "https://example.com/item" }, { type: "text" }],
      fireOnText: "in stock",
      message: "Back in stock",
      intervalSeconds: 60,
    }, new Date("2026-12-16T10:00:00Z"));
    let notifyCount = 0;
    const notifier = {
      notify(userId: string) {
        expect(userId).toBe(user.userId);
        notifyCount += 1;
      },
      async wait() {},
    };
    const scheduler = new MonitorScheduler({
      db: t.app.db,
      config: t.cfg,
      notifier,
      hostClient: fakeMonitorHost(),
      lookup: async () => [{ address: "93.184.216.34", family: 4 }],
      engineFactory: async () => fakeEngine("item: in stock now").engine,
    });
    const tick = await scheduler.tick(new Date("2026-12-16T10:01:00Z"));
    expect(tick.results[0]).toMatchObject({ status: "ok", fire: true, decision: "allow" });
    expect(notifyCount).toBe(1);
  } finally {
    await t.stop();
  }
});
