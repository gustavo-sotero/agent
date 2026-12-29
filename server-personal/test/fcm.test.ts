import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { sendSyncWake } from "../src/fcm/send";
import { listPushDevices } from "../src/fcm/register";
import { baseEnv, api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";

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

test("FCM configured sends data-only {type:'sync'} through fake provider on command/sync creation; never payload/secrets", async () => {
  const received: any[] = [];
  const fakeProvider = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    async fetch(req) {
      const body = await req.json();
      received.push({ headers: Object.fromEntries(req.headers.entries()), body });
      return new Response(JSON.stringify({ name: "projects/p/messages/1" }), { status: 200, headers: { "content-type": "application/json" } });
    },
  });
  const t = makeTestApp({
    FCM_SERVER_KEY: "fcm-server-key-canary-123456",
    FCM_PROJECT_ID: "proj-test",
    FCM_ENDPOINT: `http://127.0.0.1:${fakeProvider.port}/v1/projects/proj-test/messages:send`,
  });
  try {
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
    expect(received.length).toBe(1);
    const sent = received[0];
    expect(sent.headers.authorization).toBe("Bearer fcm-server-key-canary-123456");
    expect(sent.body).toEqual({ message: { token: "fcm-token-1", data: { type: "sync" } } });
    const raw = JSON.stringify(sent.body);
    expect(raw).not.toContain(promptCanary);
    expect(raw).not.toContain("payload-secret-canary");
    expect(raw).not.toContain("fcm-server-key-canary-123456");
    expect(raw).not.toContain("//v1/sync/pull");

    // Sync push also triggers a data-only wake.
    const pushed = await api(t.app, "POST", "/v1/sync/push", owner.token, {
      entity: "note",
      id: "n1",
      payload: { secret: "note-secret-canary" },
    });
    expect(pushed.status).toBe(200);
    expect(received.length).toBe(2);
    expect(received[1].body).toEqual({ message: { token: "fcm-token-1", data: { type: "sync" } } });
    expect(JSON.stringify(received[1].body)).not.toContain("note-secret-canary");
  } finally {
    await t.stop();
    await fakeProvider.stop(true);
  }
});

test("FCM legacy server key uses the legacy endpoint with key auth", async () => {
  const dir = mkdtempSync(join(tmpdir(), "fcm-legacy-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "fl@example.test", "x", "2026-12-16T00:00:00Z");
  const cfg = loadConfig({
    DATA_DIR: dir,
    ...baseEnv({ FCM_SERVER_KEY: "legacy-key-1234567890", FCM_PROJECT_ID: "proj" }),
  });
  try {
    db.query("INSERT INTO devices (id, user_id, name, platform, token_hash, push_token, created_at) VALUES (?, 'u1', 'phone', 'android', 'h1', 'legacy-token', ?)").run(
      "dev1",
      new Date().toISOString(),
    );
    let seen: any;
    const res = await sendSyncWake(db, cfg, "u1", {
      fetchImpl: (async (url: any, init: any) => {
        seen = { url: String(url), headers: init?.headers, body: JSON.parse(String(init?.body)) };
        return new Response(JSON.stringify({ results: [{ error: "NotRegistered" }] }), { status: 200 });
      }) as any,
    });
    expect(res).toMatchObject({ configured: true, removed: 1 });
    expect(seen.url).toBe("https://fcm.googleapis.com/fcm/send");
    expect(seen.headers.authorization).toBe("key=legacy-key-1234567890");
    expect(seen.body).toEqual({ to: "legacy-token", data: { type: "sync" } });
    expect((db.query("SELECT push_token FROM devices WHERE id = 'dev1'").get() as any).push_token).toBeNull();
  } finally {
    db.close();
  }
});

test("FCM invalid token cleanup and provider failure does not fail command or sync creation", async () => {
  const dir = mkdtempSync(join(tmpdir(), "fcm-db-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "f1@example.test", "x", "2026-12-16T00:00:00Z");
  const cfg = loadConfig({
    DATA_DIR: dir,
    ...baseEnv({
      FCM_SERVER_KEY: "fcm-server-key-12345678",
      FCM_PROJECT_ID: "proj",
      FCM_ENDPOINT: "https://fcm.example.test/send",
    }),
  });
  try {
    db.query("INSERT INTO devices (id, user_id, name, platform, token_hash, push_token, created_at) VALUES (?, 'u1', 'phone', 'android', 'h1', 'bad-token', ?)").run(
      "dev1",
      new Date().toISOString(),
    );
    const invalid = await sendSyncWake(db, cfg, "u1", {
      fetchImpl: (async () =>
        new Response(JSON.stringify({ error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] } }), { status: 404 })) as any,
    });
    expect(invalid).toMatchObject({ configured: true, sent: 0, failed: 0, removed: 1 });
    expect((db.query("SELECT push_token FROM devices WHERE id = 'dev1'").get() as any).push_token).toBeNull();

    // Failure (500) retries then returns failed without throwing.
    db.query("UPDATE devices SET push_token = 'good-token' WHERE id = 'dev1'").run();
    let attempts = 0;
    const failed = await sendSyncWake(db, cfg, "u1", {
      maxAttempts: 2,
      retryDelayMs: 1,
      sleep: async () => {},
      fetchImpl: (async () => {
        attempts += 1;
        return new Response("down", { status: 500 });
      }) as any,
    });
    expect(attempts).toBe(2);
    expect(failed).toMatchObject({ configured: true, sent: 0, failed: 1, removed: 0 });
    expect((db.query("SELECT push_token FROM devices WHERE id = 'dev1'").get() as any).push_token).toBe("good-token");

    // Network error also swallowed.
    const networkErr = await sendSyncWake(db, cfg, "u1", {
      maxAttempts: 1,
      fetchImpl: (async () => {
        throw new Error("network down");
      }) as any,
    });
    expect(networkErr.failed).toBe(1);
  } finally {
    db.close();
  }

  // Provider failure does not fail command/sync creation through the API.
  const t = makeTestApp({
    FCM_SERVER_KEY: "fcm-server-key-12345678",
    FCM_PROJECT_ID: "proj",
    FCM_ENDPOINT: "http://127.0.0.1:1/unreachable",
  });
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
  } finally {
    await t.stop();
  }
});
