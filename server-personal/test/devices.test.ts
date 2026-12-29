import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadConfig } from "../src/shared/config";
import { createServer } from "../src/server/main";
import { Audit } from "../src/observability/audit";

function makeApp() {
  const dir = mkdtempSync(join(tmpdir(), "devices-"));
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: "host-internal-secret-0123456789abcdef",
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
  });
  return createServer(cfg, { port: 0 });
}

async function post(app: any, path: string, body: any, token?: string) {
  const headers: Record<string, string> = { "content-type": "application/json" };
  if (token) headers.authorization = `Bearer ${token}`;
  const res = await fetch(`${app.url}${path}`, { method: "POST", headers, body: JSON.stringify(body) });
  return { res, body: await res.json() as any };
}

async function patch(app: any, path: string, body: any, token?: string) {
  const headers: Record<string, string> = { "content-type": "application/json" };
  if (token) headers.authorization = `Bearer ${token}`;
  const res = await fetch(`${app.url}${path}`, { method: "PATCH", headers, body: JSON.stringify(body) });
  return { res, body: await res.json() as any };
}

async function get(app: any, path: string, token?: string) {
  const headers: Record<string, string> = {};
  if (token) headers.authorization = `Bearer ${token}`;
  const res = await fetch(`${app.url}${path}`, { headers });
  return { res, body: await res.json() as any };
}

test("login creates a device; list is owner-only and never exposes token hashes", async () => {
  const app = makeApp();
  try {
    const owner = await post(app, "/v1/auth/register", { email: "owner@example.com", password: "correct-horse-1", deviceName: "Phone", platform: "android" });
    const login = await post(app, "/v1/auth/login", { email: "owner@example.com", password: "correct-horse-1", deviceName: "Tablet", platform: "android" });
    const inv = await post(app, "/v1/auth/invite", {}, owner.body.token);
    const other = await post(app, "/v1/auth/register", { email: "other@example.com", password: "correct-horse-2", deviceName: "OtherPhone", platform: "ios", inviteToken: inv.body.token });

    const list = await get(app, "/v1/devices", owner.body.token);
    expect(list.res.status).toBe(200);
    expect(Array.isArray(list.body.devices)).toBe(true);
    expect(list.body.devices.length).toBe(2);
    expect(list.body.devices.map((d: any) => d.name).sort()).toEqual(["Phone", "Tablet"]);
    for (const d of list.body.devices) {
      expect(d.id).toBeTruthy();
      expect(typeof d.name).toBe("string");
      expect(d.platform).toBe("android");
      expect(d.lastSeen).toBeTruthy();
      expect(d.revoked).toBe(false);
      expect(JSON.stringify(d)).not.toContain("token");
      expect(JSON.stringify(d)).not.toMatch(/[0-9a-f]{64}/);
    }
    const raw = JSON.stringify(list.body);
    expect(raw).not.toContain(login.body.token);
    expect(raw).not.toContain(owner.body.token);
    expect(raw).not.toContain("token_hash");

    const otherList = await get(app, "/v1/devices", other.body.token);
    expect(otherList.res.status).toBe(200);
    expect(otherList.body.devices.length).toBe(1);
    expect(otherList.body.devices[0].name).toBe("OtherPhone");
    expect(otherList.body.devices[0].id).not.toBe(owner.body.deviceId);

    expect((await get(app, "/v1/devices")).res.status).toBe(401);
  } finally {
    await app.stop();
  }
});

test("POST /v1/devices registers an additional device with optional push token", async () => {
  const app = makeApp();
  try {
    const owner = await post(app, "/v1/auth/register", { email: "owner@example.com", password: "correct-horse-1", deviceName: "Phone" });
    const created = await post(
      app,
      "/v1/devices",
      { name: "Laptop", platform: "desktop", pushToken: "fcm-placeholder-value" },
      owner.body.token,
    );
    expect(created.res.status).toBe(201);
    expect(created.body.token).toBeTruthy();
    expect(created.body.device.name).toBe("Laptop");
    expect(created.body.device.platform).toBe("desktop");
    expect(created.body.device.revoked).toBe(false);

    const row = app.db.query("SELECT user_id, push_token, token_hash FROM devices WHERE id = ?").get(created.body.device.id) as any;
    expect(row.user_id).toBe(owner.body.userId);
    expect(row.push_token).toBe("fcm-placeholder-value");
    expect(row.token_hash).not.toBe(created.body.token);

    const list = await get(app, "/v1/devices", created.body.token);
    expect(list.res.status).toBe(200);
    expect(list.body.devices.length).toBe(2);
    expect(JSON.stringify(list.body)).not.toContain("fcm-placeholder-value");

    // push token is optional
    const plain = await post(app, "/v1/devices", { name: "Headless" }, owner.body.token);
    expect(plain.res.status).toBe(201);
  } finally {
    await app.stop();
  }
});

test("PATCH /v1/devices/me registers, rotates and clears only the current device push token", async () => {
  const app = makeApp();
  try {
    const owner = await post(app, "/v1/auth/register", { email: "owner@example.com", password: "correct-horse-1", deviceName: "Phone", platform: "android" });
    const otherDevice = await post(app, "/v1/auth/login", { email: "owner@example.com", password: "correct-horse-1", deviceName: "Tablet", platform: "android" });

    const first = await patch(app, "/v1/devices/me", { pushToken: "fcm-token-1" }, owner.body.token);
    expect(first.res.status).toBe(200);
    expect(first.body.ok).toBe(true);
    expect(JSON.stringify(first.body)).not.toContain("fcm-token-1");
    expect(JSON.stringify(first.body)).not.toContain(owner.body.token);
    expect(app.db.query("SELECT push_token FROM devices WHERE id = ?").get(owner.body.deviceId) as any).toMatchObject({ push_token: "fcm-token-1" });
    expect(app.db.query("SELECT push_token FROM devices WHERE id = ?").get(otherDevice.body.deviceId) as any).toMatchObject({ push_token: null });

    // Token rotation overwrites the old token (snake_case accepted too).
    const rotated = await patch(app, "/v1/devices/me", { push_token: "fcm-token-2", platform: "android" }, owner.body.token);
    expect(rotated.res.status).toBe(200);
    expect(app.db.query("SELECT push_token FROM devices WHERE id = ?").get(owner.body.deviceId) as any).toMatchObject({ push_token: "fcm-token-2" });

    // Listing still never exposes the push token.
    const list = await get(app, "/v1/devices", owner.body.token);
    expect(JSON.stringify(list.body)).not.toContain("fcm-token-2");

    // Empty/null clears the token (sign-out).
    const cleared = await patch(app, "/v1/devices/me", { pushToken: null }, owner.body.token);
    expect(cleared.res.status).toBe(200);
    expect(app.db.query("SELECT push_token FROM devices WHERE id = ?").get(owner.body.deviceId) as any).toMatchObject({ push_token: null });

    expect((await patch(app, "/v1/devices/me", { pushToken: "x" })).res.status).toBe(401);
    expect((await patch(app, "/v1/devices/me", { pushToken: 123 }, owner.body.token)).res.status).toBe(422);
    const events = Audit.list(app.db, owner.body.userId).map((e) => e.event);
    expect(events).toContain("device.push_updated");
  } finally {
    await app.stop();
  }
});

test("revoke enforces ownership and rejects the revoked token on the very next request", async () => {
  const app = makeApp();
  try {
    const owner = await post(app, "/v1/auth/register", { email: "owner@example.com", password: "correct-horse-1", deviceName: "Phone" });
    const secondDevice = await post(app, "/v1/auth/login", { email: "owner@example.com", password: "correct-horse-1", deviceName: "Tablet" });
    const inv = await post(app, "/v1/auth/invite", {}, owner.body.token);
    const other = await post(app, "/v1/auth/register", { email: "other@example.com", password: "correct-horse-2", deviceName: "Other", inviteToken: inv.body.token });

    // Cannot revoke another account's device.
    const cross = await post(app, "/v1/devices/revoke", { deviceId: other.body.deviceId }, owner.body.token);
    expect(cross.res.status).toBe(404);
    expect((await get(app, "/v1/devices", other.body.token)).res.status).toBe(200);

    // Unknown device is 404.
    const unknown = await post(app, "/v1/devices/revoke", { deviceId: "dev_missing" }, owner.body.token);
    expect(unknown.res.status).toBe(404);

    // Revoke own second device and verify immediate rejection.
    const revoked = await post(app, "/v1/devices/revoke", { deviceId: secondDevice.body.deviceId }, owner.body.token);
    expect(revoked.res.status).toBe(200);
    expect(revoked.body.ok).toBe(true);
    expect((await get(app, "/v1/devices", secondDevice.body.token)).res.status).toBe(401);

    // The owner's other token still works, and list shows revoked status.
    const list = await get(app, "/v1/devices", owner.body.token);
    expect(list.res.status).toBe(200);
    const tab = list.body.devices.find((d: any) => d.id === secondDevice.body.deviceId);
    expect(tab.revoked).toBe(true);
    expect(tab.revokedAt).toBeTruthy();

    // Revoking an already revoked device is idempotent.
    const again = await post(app, "/v1/devices/revoke", { deviceId: secondDevice.body.deviceId }, owner.body.token);
    expect(again.res.status).toBe(200);
  } finally {
    await app.stop();
  }
});

test("last_seen updates on authenticated requests", async () => {
  const app = makeApp();
  try {
    const owner = await post(app, "/v1/auth/register", { email: "owner@example.com", password: "correct-horse-1", deviceName: "Phone" });
    const before = app.db.query("SELECT last_seen FROM devices WHERE id = ?").get(owner.body.deviceId) as any;
    await Bun.sleep(20);
    const list = await get(app, "/v1/devices", owner.body.token);
    expect(list.res.status).toBe(200);
    const after = app.db.query("SELECT last_seen FROM devices WHERE id = ?").get(owner.body.deviceId) as any;
    expect(after.last_seen).not.toBe(before.last_seen);
    expect(new Date(after.last_seen).getTime()).toBeGreaterThan(new Date(before.last_seen).getTime());
    const listed = list.body.devices.find((d: any) => d.id === owner.body.deviceId);
    expect(listed.lastSeen).toBe(after.last_seen);
  } finally {
    await app.stop();
  }
});

test("device creation and revocation are audited", async () => {
  const app = makeApp();
  try {
    const owner = await post(app, "/v1/auth/register", { email: "owner@example.com", password: "correct-horse-1", deviceName: "Phone" });
    const extra = await post(app, "/v1/devices", { name: "Extra" }, owner.body.token);
    await post(app, "/v1/devices/revoke", { deviceId: extra.body.device.id }, owner.body.token);
    const events = Audit.list(app.db, owner.body.userId).map((e) => e.event);
    expect(events).toContain("device.created");
    expect(events).toContain("device.revoked");
  } finally {
    await app.stop();
  }
});
