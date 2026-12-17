import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadConfig } from "../src/shared/config";
import { createServer } from "../src/server/main";
import { Audit } from "../src/observability/audit";

function makeApp() {
  const dir = mkdtempSync(join(tmpdir(), "sync-"));
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: "host-internal-secret-0123456789abcdef",
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
  });
  return createServer(cfg, { port: 0 });
}

async function req(app: any, method: string, path: string, token?: string, body?: any, headers: Record<string, string> = {}) {
  const h: Record<string, string> = { ...headers };
  if (token) h.authorization = `Bearer ${token}`;
  if (body !== undefined) h["content-type"] = "application/json";
  const res = await fetch(`${app.url}${path}`, {
    method,
    headers: h,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  let json: any = null;
  try {
    json = await res.json();
  } catch {
    // ignore
  }
  return { res, body: json };
}

async function register(app: any, email: string, name = "Phone") {
  const r = await req(app, "POST", "/v1/auth/register", undefined, {
    email,
    password: "correct-horse-1",
    deviceName: name,
  });
  expect(r.res.status).toBe(201);
  return r.body as { token: string; deviceId: string; userId: string };
}

async function registerSecond(app: any, ownerToken: string, email: string) {
  const inv = await req(app, "POST", "/v1/auth/invite", ownerToken, {});
  expect(inv.res.status).toBe(201);
  const r = await req(app, "POST", "/v1/auth/register", undefined, {
    email,
    password: "correct-horse-2",
    deviceName: "Other",
    inviteToken: inv.body.token,
  });
  expect(r.res.status).toBe(201);
  return r.body as { token: string; deviceId: string; userId: string };
}

test("push assigns monotonic seq and pull returns ordered rows with cursor", async () => {
  const app = makeApp();
  try {
    const user = await register(app, "a@example.com");
    const push1 = await req(app, "POST", "/v1/sync/push", user.token, {
      device: "phone",
      changes: [
        { entity: "note", id: "n1", deleted: false, stamp: "2026-12-16T10:00:00Z", payload: { text: "hi" } },
      ],
    });
    expect(push1.res.status).toBe(200);
    expect(push1.body.changes[0].seq).toBe(1);
    expect(push1.body.cursor).toBe(1);

    const push2 = await req(app, "POST", "/v1/sync/push", user.token, {
      entity: "note",
      id: "n2",
      payload: { text: "second" },
    });
    expect(push2.res.status).toBe(200);
    expect(push2.body.changes[0].seq).toBe(2);

    const pull = await req(app, "GET", "/v1/sync/pull?since=0", user.token);
    expect(pull.res.status).toBe(200);
    expect(pull.body.changes.length).toBe(2);
    expect(pull.body.changes[0]).toEqual({
      seq: 1,
      id: "n1",
      entity: "note",
      deleted: false,
      stamp: "2026-12-16T10:00:00Z",
      payload: { text: "hi" },
    });
    expect(pull.body.changes[1].seq).toBe(2);
    expect(pull.body.changes[1].payload).toEqual({ text: "second" });
    expect(typeof pull.body.changes[1].stamp).toBe("string");
    expect(pull.body.cursor).toBe(2);

    const since1 = await req(app, "GET", "/v1/sync/pull?since=1", user.token);
    expect(since1.body.changes.map((c: any) => c.seq)).toEqual([2]);
    expect(since1.body.cursor).toBe(2);

    const empty = await req(app, "GET", "/v1/sync/pull?since=2", user.token);
    expect(empty.body.changes).toEqual([]);
    expect(empty.body.cursor).toBe(2);

    // String payloads and entries shape roundtrip too.
    const strPush = await req(app, "POST", "/v1/sync/push", user.token, {
      entity: "note",
      entries: [{ id: "n3", payload: "plain-string", deleted: false }],
    });
    expect(strPush.res.status).toBe(200);
    const strPull = await req(app, "GET", "/v1/sync/pull?since=2&entity=note", user.token);
    expect(strPull.body.changes.length).toBe(1);
    expect(strPull.body.changes[0].payload).toBe("plain-string");

    // Deleted rows are returned with deleted=true.
    await req(app, "POST", "/v1/sync/push", user.token, {
      entity: "note",
      id: "n4",
      deleted: true,
      payload: {},
    });
    const delPull = await req(app, "GET", "/v1/sync/pull?since=3&entity=note", user.token);
    expect(delPull.body.changes[0].deleted).toBe(true);
  } finally {
    await app.stop();
  }
});

test("push validates body and entries", async () => {
  const app = makeApp();
  try {
    const user = await register(app, "a@example.com");
    expect((await req(app, "POST", "/v1/sync/push", user.token, { changes: "nope" })).res.status).toBe(422);
    expect((await req(app, "POST", "/v1/sync/push", user.token, { entity: "note", entries: [{ payload: {} }] })).res.status).toBe(422);
    expect((await req(app, "POST", "/v1/sync/push", user.token, { changes: [{ id: "x", payload: {} }] })).res.status).toBe(422);
    expect((await req(app, "POST", "/v1/sync/push", user.token, { entity: "note", id: "x", deleted: "yes" })).res.status).toBe(422);
    expect((await req(app, "POST", "/v1/sync/push", undefined, { entity: "note", id: "x", payload: {} })).res.status).toBe(401);
    const badQuery = await req(app, "GET", "/v1/sync/pull?since=-1", user.token);
    expect(badQuery.res.status).toBe(422);
    const badWait = await req(app, "GET", "/v1/sync/pull?wait=abc", user.token);
    expect(badWait.res.status).toBe(422);
  } finally {
    await app.stop();
  }
});

test("entity filter returns only matching entity", async () => {
  const app = makeApp();
  try {
    const user = await register(app, "a@example.com");
    await req(app, "POST", "/v1/sync/push", user.token, {
      changes: [
        { entity: "handoff", id: "h1", payload: { jobId: "j1" } },
        { entity: "note", id: "n1", payload: { x: 1 } },
        { entity: "handoff", id: "h2", payload: { jobId: "j2" } },
      ],
    });
    const handoffs = await req(app, "GET", "/v1/sync/pull?since=0&entity=handoff", user.token);
    expect(handoffs.body.changes.map((c: any) => c.id)).toEqual(["h1", "h2"]);
    expect(handoffs.body.cursor).toBe(3);
    const notes = await req(app, "GET", "/v1/sync/pull?since=0&entity=note", user.token);
    expect(notes.body.changes.map((c: any) => c.id)).toEqual(["n1"]);
    expect(notes.body.cursor).toBe(2);
    const none = await req(app, "GET", "/v1/sync/pull?since=0&entity=missing", user.token);
    expect(none.body.changes).toEqual([]);
    expect(none.body.cursor).toBe(0);
  } finally {
    await app.stop();
  }
});

test("batch is bounded to 200 per response", async () => {
  const app = makeApp();
  try {
    const user = await register(app, "a@example.com");
    const entries = Array.from({ length: 250 }, (_, i) => ({ id: `item-${i}`, payload: { i } }));
    const push = await req(app, "POST", "/v1/sync/push", user.token, { entity: "item", entries });
    expect(push.res.status).toBe(200);
    expect(push.body.changes.length).toBe(250);

    const page1 = await req(app, "GET", "/v1/sync/pull?since=0&entity=item", user.token);
    expect(page1.body.changes.length).toBe(200);
    expect(page1.body.changes[0].seq).toBe(1);
    expect(page1.body.changes[199].seq).toBe(200);
    expect(page1.body.cursor).toBe(200);

    const page2 = await req(app, "GET", "/v1/sync/pull?since=200&entity=item", user.token);
    expect(page2.body.changes.length).toBe(50);
    expect(page2.body.changes[0].seq).toBe(201);
    expect(page2.body.cursor).toBe(250);
  } finally {
    await app.stop();
  }
});

test("cross-account isolation: pull and push are scoped to the bearer account", async () => {
  const app = makeApp();
  try {
    const a = await register(app, "a@example.com");
    const b = await registerSecond(app, a.token, "b@example.com");

    await req(app, "POST", "/v1/sync/push", a.token, {
      entity: "handoff",
      id: "secret-a",
      payload: { jobId: "ja", title: "only a" },
    });
    const bPull = await req(app, "GET", "/v1/sync/pull?since=0", b.token);
    expect(bPull.res.status).toBe(200);
    expect(bPull.body.changes).toEqual([]);
    expect(bPull.body.cursor).toBe(0);

    await req(app, "POST", "/v1/sync/push", b.token, {
      entity: "handoff",
      id: "secret-b",
      payload: { jobId: "jb", title: "only b" },
    });
    const aPull = await req(app, "GET", "/v1/sync/pull?since=0", a.token);
    expect(aPull.body.changes.map((c: any) => c.id)).toEqual(["secret-a"]);
    expect(JSON.stringify(aPull.body)).not.toContain("secret-b");
    const bPull2 = await req(app, "GET", "/v1/sync/pull?since=0", b.token);
    expect(bPull2.body.changes.map((c: any) => c.id)).toEqual(["secret-b"]);
    expect(bPull2.body.cursor).toBe(2);
  } finally {
    await app.stop();
  }
});

test("long-poll returns early when a change arrives", async () => {
  const app = makeApp();
  try {
    const user = await register(app, "a@example.com");
    const started = Date.now();
    const pullPromise = req(app, "GET", "/v1/sync/pull?since=0&entity=handoff&wait=5", user.token);
    await Bun.sleep(150);
    await req(app, "POST", "/v1/sync/push", user.token, {
      entity: "handoff",
      id: "h-live",
      payload: { jobId: "j-live", state: "done" },
    });
    const pull = await pullPromise;
    const elapsed = Date.now() - started;
    expect(pull.res.status).toBe(200);
    expect(pull.body.changes.length).toBe(1);
    expect(pull.body.changes[0].id).toBe("h-live");
    expect(pull.body.cursor).toBe(1);
    expect(elapsed).toBeGreaterThanOrEqual(140);
    expect(elapsed).toBeLessThan(2500);
  } finally {
    await app.stop();
  }
});

test("long-poll times out cleanly with empty changes and unchanged cursor", async () => {
  const app = makeApp();
  try {
    const user = await register(app, "a@example.com");
    const started = Date.now();
    const pull = await req(app, "GET", "/v1/sync/pull?since=0&wait=1", user.token);
    const elapsed = Date.now() - started;
    expect(pull.res.status).toBe(200);
    expect(pull.body).toEqual({ changes: [], cursor: 0 });
    expect(elapsed).toBeGreaterThanOrEqual(850);
    expect(elapsed).toBeLessThan(3000);
    // wait is clamped to 25s max: invalid values rejected, huge value does not fail validation.
    expect((await req(app, "GET", "/v1/sync/pull?wait=abc", user.token)).res.status).toBe(422);
  } finally {
    await app.stop();
  }
});

test("sync push/pull audits and metrics, and notify stub responds ok", async () => {
  const app = makeApp();
  try {
    const user = await register(app, "a@example.com");
    await req(app, "POST", "/v1/sync/push", user.token, {
      entity: "handoff",
      id: "h1",
      payload: { jobId: "j1" },
    });
    await req(app, "GET", "/v1/sync/pull?since=0", user.token);
    const events = Audit.list(app.db, user.userId).map((e) => e.event);
    expect(events).toContain("sync.push");
    expect(events).toContain("sync.pull");
    const metricsText = app.metrics.render();
    expect(metricsText).toContain("sync_changes_pushed_total");
    expect(metricsText).toContain("sync_pull_requests_total");

    const notify = await req(app, "POST", "/v1/notify", user.token, { type: "sync" });
    expect(notify.res.status).toBe(200);
    expect(notify.body.ok).toBe(true);
    const unauth = await req(app, "POST", "/v1/notify", undefined, { type: "sync" });
    expect(unauth.res.status).toBe(401);
  } finally {
    await app.stop();
  }
});
