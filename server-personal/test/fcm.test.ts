import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { sendSyncWake } from "../src/fcm/send";
import { pinnedFetch } from "../src/net/pinnedFetch";
import { listPushDevices } from "../src/fcm/register";
import { FcmAwareNotifier } from "../src/fcm/notify";
import { Metrics } from "../src/observability/metrics";
import { baseEnv, api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";
import { serviceAccountJson, writeServiceAccountFile } from "./helpers/fcm";

// Tests fake the FCM endpoints on loopback; production keeps the default pinnedFetch without loopback.
const loopbackFetch = ((input: string | URL | Request, init?: RequestInit) =>
  pinnedFetch(input instanceof Request ? input.url : input, init, { allowLoopback: true })) as unknown as typeof fetch;

async function waitFor(check: () => boolean, timeoutMs = 1500): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  while (!check() && Date.now() < deadline) await Bun.sleep(10);
  if (!check()) throw new Error("condition not met before timeout");
}

test("FCM unconfigured is a no-op; push token registration is owner-scoped and not exposed in lists", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "fcm-unconfigured@example.test");
    const other = await registerUser(t.app, "fcm-other@example.test");
    const dev = await api(t.app, "POST", "/v1/devices", owner.token, {
      name: "Pixel",
      platform: "android",
      push_token: "fcm-token-owner-1",
    });
    expect(dev.status).toBe(201);
    expect(dev.json.device.pushToken).toBeUndefined();
    const row = t.app.db.query("SELECT user_id, push_token, platform FROM devices WHERE id = ?").get(dev.json.device.id) as any;
    expect(row.user_id).toBe(owner.userId);
    expect(row.push_token).toBe("fcm-token-owner-1");
    expect(row.platform).toBe("android");
    const ownerList = await api(t.app, "GET", "/v1/devices", owner.token);
    expect(ownerList.text).not.toContain("fcm-token-owner-1");
    const otherList = await api(t.app, "GET", "/v1/devices", other.token);
    expect(otherList.text).not.toContain("fcm-token-owner-1");
    expect(listPushDevices(t.app.db, other.userId)).toEqual([]);
    const wake = await sendSyncWake(t.app.db, t.cfg, owner.userId, {
      fetchImpl: (async () => {
        throw new Error("should not fetch when unconfigured");
      }) as any,
    });
    expect(wake).toMatchObject({ configured: false, sent: 0, failed: 0, removed: 0, skipped: "unconfigured" });

    // Command creation still works (unconfigured no-op) with allow policy.
    await allowPolicy(t.app, owner.token);
    const cmd = await api(t.app, "POST", "/v1/commands", owner.token, {
      commandId: "cmd-no-fcm",
      dueAt: new Date(Date.now() + 60_000).toISOString(),
      expiresAt: new Date(Date.now() + 3_600_000).toISOString(),
    });
    expect(cmd.status).toBe(201);
  } finally {
    await t.stop();
  }
});

test("FCM configured exchanges a service-account JWT for OAuth and sends one data-only wake per mutation", async () => {
  const received: Array<{ headers: Record<string, string>; body: any }> = [];
  let tokenCalls = 0;
  const fakeToken = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    async fetch(req) {
      tokenCalls += 1;
      const form = new URLSearchParams(await req.text());
      if (form.get("grant_type") !== "urn:ietf:params:oauth:grant-type:jwt-bearer" || !form.get("assertion")) {
        return new Response("bad request", { status: 400 });
      }
      return new Response(JSON.stringify({ access_token: "oauth-access-token-1", expires_in: 3600 }), {
        status: 200,
        headers: { "content-type": "application/json" },
      });
    },
  });
  const fakeProvider = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    async fetch(req) {
      const body = await req.json();
      received.push({ headers: Object.fromEntries(req.headers.entries()), body });
      return new Response(JSON.stringify({ name: "projects/example-project/messages/1" }), {
        status: 200,
        headers: { "content-type": "application/json" },
      });
    },
  });
  const accountFile = writeServiceAccountFile();
  const privateKey = JSON.parse(serviceAccountJson()).private_key;
  const t = makeTestApp({
    FCM_SERVICE_ACCOUNT_FILE: accountFile,
    FCM_TOKEN_URL: `http://127.0.0.1:${fakeToken.port}/token`,
    FCM_ENDPOINT: `http://127.0.0.1:${fakeProvider.port}/v1/projects/example-project/messages:send`,
  }, { deps: { fetchImpl: loopbackFetch } });
  try {
    expect(t.cfg.fcmProjectId).toBe("example-project");
    const owner = await registerUser(t.app, "fcm-configured@example.test");
    await api(t.app, "POST", "/v1/devices", owner.token, { name: "Pixel", platform: "android", push_token: "fcm-token-1" });
    await allowPolicy(t.app, owner.token);
    const promptCanary = "prompt-secret-canary-should-not-go-to-fcm";
    const cmd = await api(t.app, "POST", "/v1/commands", owner.token, {
      commandId: "cmd-fcm-1",
      prompt: promptCanary,
      payload: { password: "payload-secret-canary" },
      dueAt: new Date(Date.now() + 60_000).toISOString(),
      expiresAt: new Date(Date.now() + 3_600_000).toISOString(),
    });
    expect(cmd.status).toBe(201);
    await waitFor(() => received.length === 1);
    await Bun.sleep(40);
    expect(received.length).toBe(1);
    const sent = received[0];
    expect(sent.headers.authorization).toBe("Bearer oauth-access-token-1");
    expect(sent.body).toEqual({ message: { token: "fcm-token-1", data: { type: "sync" } } });
    const raw = JSON.stringify(sent.body);
    expect(raw).not.toContain(promptCanary);
    expect(raw).not.toContain("payload-secret-canary");
    expect(raw).not.toContain("oauth-access-token-1");

    // Sync push also triggers exactly one data-only wake; the cached OAuth token is reused.
    const pushed = await api(t.app, "POST", "/v1/sync/push", owner.token, {
      entity: "note",
      id: "n1",
      payload: { secret: "note-secret-canary" },
    });
    expect(pushed.status).toBe(200);
    await waitFor(() => received.length === 2);
    await Bun.sleep(40);
    expect(received.length).toBe(2);
    expect(received[1].body).toEqual({ message: { token: "fcm-token-1", data: { type: "sync" } } });
    expect(JSON.stringify(received[1].body)).not.toContain("note-secret-canary");
    expect(tokenCalls).toBe(1);
    const logs = t.logs.join("\n");
    expect(logs).not.toContain(privateKey.slice(30, 80));
    expect(logs).not.toContain("oauth-access-token-1");
  } finally {
    await t.stop();
    await fakeProvider.stop(true);
    await fakeToken.stop(true);
  }
});

test("FCM invalid token cleanup, retries, auth failure metric and swallowed errors", async () => {
  const dir = mkdtempSync(join(tmpdir(), "fcm-db-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "f1@example.test", "x", "2026-12-16T00:00:00Z");
  const accountFile = writeServiceAccountFile(dir);
  const cfg = loadConfig({
    DATA_DIR: dir,
    ...baseEnv({
      FCM_SERVICE_ACCOUNT_FILE: accountFile,
      FCM_PROJECT_ID: "proj",
      FCM_ENDPOINT: "https://fcm.example.test/send",
    }),
  });
  const tokenProvider = { getAccessToken: async () => "oauth-token" };
  try {
    db.query("INSERT INTO devices (id, user_id, name, platform, token_hash, push_token, created_at) VALUES (?, 'u1', 'phone', 'android', 'h1', 'bad-token', ?)").run(
      "dev1",
      new Date().toISOString(),
    );
    const invalid = await sendSyncWake(db, cfg, "u1", {
      tokenProvider,
      fetchImpl: (async () =>
        new Response(JSON.stringify({ error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] } }), { status: 404 })) as any,
    });
    expect(invalid).toMatchObject({ configured: true, sent: 0, failed: 0, removed: 1 });
    expect((db.query("SELECT push_token FROM devices WHERE id = 'dev1'").get() as any).push_token).toBeNull();

    // INVALID_ARGUMENT with an invalid registration token message also clears the token.
    db.query("UPDATE devices SET push_token = 'bad-token-2' WHERE id = 'dev1'").run();
    const invalidArg = await sendSyncWake(db, cfg, "u1", {
      tokenProvider,
      fetchImpl: (async () =>
        new Response(JSON.stringify({ error: { code: 400, status: "INVALID_ARGUMENT", message: "The registration token is not a valid FCM registration token" } }), { status: 400 })) as any,
    });
    expect(invalidArg).toMatchObject({ configured: true, sent: 0, failed: 0, removed: 1 });
    expect((db.query("SELECT push_token FROM devices WHERE id = 'dev1'").get() as any).push_token).toBeNull();

    // Failure (500) retries then returns failed without throwing.
    db.query("UPDATE devices SET push_token = 'good-token' WHERE id = 'dev1'").run();
    let attempts = 0;
    let lastAuth = "";
    const failed = await sendSyncWake(db, cfg, "u1", {
      tokenProvider,
      maxAttempts: 2,
      retryDelayMs: 1,
      sleep: async () => {},
      fetchImpl: (async (_url: any, init: any) => {
        attempts += 1;
        lastAuth = String(init.headers.authorization);
        return new Response("down", { status: 500 });
      }) as any,
    });
    expect(attempts).toBe(2);
    expect(lastAuth).toBe("Bearer oauth-token");
    expect(failed).toMatchObject({ configured: true, sent: 0, failed: 1, removed: 0 });
    expect((db.query("SELECT push_token FROM devices WHERE id = 'dev1'").get() as any).push_token).toBe("good-token");

    // Network error also swallowed.
    const networkErr = await sendSyncWake(db, cfg, "u1", {
      tokenProvider,
      maxAttempts: 1,
      fetchImpl: (async () => {
        throw new Error("network down");
      }) as any,
    });
    expect(networkErr.failed).toBe(1);

    // Auth failures are counted and never throw.
    const metrics = new Metrics();
    const authFailed = await sendSyncWake(db, cfg, "u1", {
      metrics,
      tokenProvider: {
        getAccessToken: async () => {
          throw new Error("token endpoint down");
        },
      },
    });
    expect(authFailed).toMatchObject({ configured: true, sent: 0, failed: 0, removed: 0, skipped: "fcm_auth_failed" });
    expect(metrics.render()).toContain("fcm_auth_failures_total 1");
  } finally {
    db.close();
  }

  // Provider failure does not fail command/sync creation through the API and logs no secrets.
  let failingTokenCalls = 0;
  const failingToken = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    fetch() {
      failingTokenCalls += 1;
      return new Response("token server down", { status: 500 });
    },
  });
  const t = makeTestApp({
    FCM_SERVICE_ACCOUNT_FILE: accountFile,
    FCM_TOKEN_URL: `http://127.0.0.1:${failingToken.port}/token`,
    FCM_ENDPOINT: `http://127.0.0.1:${failingToken.port}/unreachable`,
  }, { deps: { fetchImpl: loopbackFetch } });
  try {
    const owner = await registerUser(t.app, "fcm-fail@example.test");
    await api(t.app, "POST", "/v1/devices", owner.token, { name: "Pixel", push_token: "fcm-token-fail" });
    await allowPolicy(t.app, owner.token);
    const cmd = await api(t.app, "POST", "/v1/commands", owner.token, {
      commandId: "cmd-fail",
      dueAt: new Date(Date.now() + 60_000).toISOString(),
      expiresAt: new Date(Date.now() + 3_600_000).toISOString(),
    });
    expect(cmd.status).toBe(201);
    const pushed = await api(t.app, "POST", "/v1/sync/push", owner.token, { entity: "note", id: "n1", payload: {} });
    expect(pushed.status).toBe(200);
    await waitFor(() => t.app.metrics.render().includes("fcm_auth_failures_total"));
    expect(failingTokenCalls).toBeGreaterThanOrEqual(1);
    expect(t.logs.join("\n")).not.toContain("fcm-token-fail");
    expect(t.logs.join("\n")).not.toContain("token server down");
  } finally {
    await t.stop();
    await failingToken.stop(true);
  }

  // FcmAwareNotifier notifies inner synchronously, fires wake async, delegates wait and logs code only.
  const innerEvents: string[] = [];
  const inner = {
    notify(userId: string) {
      innerEvents.push(`notify:${userId}`);
    },
    async wait(userId: string, entity: string, timeoutMs: number) {
      innerEvents.push(`wait:${userId}:${entity}:${timeoutMs}`);
    },
  };
  const logged: Array<{ code: string }> = [];
  const logger = {
    warn(_msg: string, meta?: Record<string, unknown>) {
      logged.push({ code: String(meta?.code) });
    },
  } as any;
  const notifier = new FcmAwareNotifier(inner, async (userId) => {
    innerEvents.push(`wake:${userId}`);
    throw Object.assign(new Error("secret-canary-message"), { code: "fcm_auth_failed" });
  }, logger);
  notifier.notify("u2");
  expect(innerEvents[0]).toBe("notify:u2");
  await notifier.wait("u2", "command", 123);
  expect(innerEvents).toContain("wait:u2:command:123");
  await waitFor(() => logged.length === 1);
  expect(logged).toEqual([{ code: "fcm_auth_failed" }]);
  expect(JSON.stringify(logged)).not.toContain("secret-canary-message");
});
