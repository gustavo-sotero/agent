import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadConfig } from "../src/shared/config";
import { createServer } from "../src/server/main";
import { Audit } from "../src/observability/audit";
import { listPushDevices } from "../src/fcm/register";
import { api, makeTestApp, registerUser } from "./helpers/app";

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

test("PUT /v1/devices/self/push-token updates only the authenticated device and clears on null/empty", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "self-push-owner@example.test");
    const other = await registerUser(t.app, "self-push-other@example.test");
    const second = await api(t.app, "POST", "/v1/devices", owner.token, { name: "Tablet", platform: "android" });
    expect(second.status).toBe(201);
    const secondId = second.json.device.id as string;

    const unauth = await api(t.app, "PUT", "/v1/devices/self/push-token", undefined, { pushToken: "fcm-unauth" });
    expect(unauth.status).toBe(401);
    expect(unauth.json.error.code).toBe("unauthorized");

    const invalidBodies: any[] = [
      {},
      { pushToken: 12345 },
      { pushToken: { nested: true } },
      { pushToken: ["array"] },
      { pushToken: "line1\r\nline2" },
      { pushToken: "has space token" },
      { pushToken: "x".repeat(4097) },
      { pushToken: "sk-live-secret-canary-123456" },
      { pushToken: "Bearer abcdef012345" },
      { pushToken: "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signature" },
    ];
    for (const body of invalidBodies) {
      const res = await api(t.app, "PUT", "/v1/devices/self/push-token", owner.token, body);
      expect(res.status).toBe(422);
      expect(res.json.error.code).toBe("invalid_push_token");
      expect(res.text).not.toContain("sk-live-secret-canary");
      expect(res.text).not.toContain("line1");
      expect(res.text).not.toContain("eyJhbGci");
    }
    expect((t.app.db.query("SELECT push_token FROM devices WHERE id = ?").get(owner.deviceId) as any).push_token).toBeNull();

    const rawToken = "fcm-self-token_abc123:xyz-789";
    const ok = await api(t.app, "PUT", "/v1/devices/self/push-token", owner.token, { pushToken: `  ${rawToken}  ` });
    expect(ok.status).toBe(200);
    expect(ok.json).toEqual({ ok: true, updated: true, hasToken: true });
    expect(ok.text).not.toContain(rawToken);
    expect((t.app.db.query("SELECT push_token FROM devices WHERE id = ?").get(owner.deviceId) as any).push_token).toBe(rawToken);
    expect((t.app.db.query("SELECT push_token FROM devices WHERE id = ?").get(secondId) as any).push_token).toBeNull();
    expect(listPushDevices(t.app.db, owner.userId).map((d) => d.id)).toEqual([owner.deviceId]);
    expect(listPushDevices(t.app.db, other.userId)).toEqual([]);

    const auditText = JSON.stringify(Audit.list(t.app.db, owner.userId));
    expect(auditText).not.toContain(rawToken);
    const updateAudit = Audit.list(t.app.db, owner.userId).find((e) => e.event === "device.push_token_updated") as any;
    expect(updateAudit).toBeTruthy();
    expect(updateAudit.target).toBe(owner.deviceId);
    expect(JSON.parse(updateAudit.meta)).toEqual({ hasToken: true });
    expect(t.logs.join("\n")).not.toContain(rawToken);

    // Null clears; empty/whitespace string also clears.
    const cleared = await api(t.app, "PUT", "/v1/devices/self/push-token", owner.token, { pushToken: null });
    expect(cleared.status).toBe(200);
    expect(cleared.json).toEqual({ ok: true, updated: true, hasToken: false });
    expect((t.app.db.query("SELECT push_token FROM devices WHERE id = ?").get(owner.deviceId) as any).push_token).toBeNull();
    expect(listPushDevices(t.app.db, owner.userId)).toEqual([]);
    const clearedAudit = Audit.list(t.app.db, owner.userId).filter((e) => e.event === "device.push_token_updated").at(-1) as any;
    expect(JSON.parse(clearedAudit.meta)).toEqual({ hasToken: false });

    await api(t.app, "PUT", "/v1/devices/self/push-token", owner.token, { pushToken: "fcm-temp-token" });
    const emptyClear = await api(t.app, "PUT", "/v1/devices/self/push-token", owner.token, { pushToken: "   " });
    expect(emptyClear.status).toBe(200);
    expect(emptyClear.json).toEqual({ ok: true, updated: true, hasToken: false });
    expect((t.app.db.query("SELECT push_token FROM devices WHERE id = ?").get(owner.deviceId) as any).push_token).toBeNull();

    // Revoked device credentials receive 401 and cannot update push tokens.
    const revoked = await api(t.app, "POST", "/v1/devices/revoke", owner.token, { deviceId: owner.deviceId });
    expect(revoked.status).toBe(200);
    const afterRevoke = await api(t.app, "PUT", "/v1/devices/self/push-token", owner.token, { pushToken: "fcm-after-revoke" });
    expect(afterRevoke.status).toBe(401);
    expect(afterRevoke.json.error.code).toBe("unauthorized");
  } finally {
    await t.stop();
  }
});

test("POST /v1/devices rejects invalid push tokens with 422 invalid_push_token and creates no device", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "post-push-owner@example.test");
    const invalidTokens: any[] = [
      "line1\r\nline2",
      "token with space",
      "sk-live-secret-canary-1234567890",
      "Bearer abcdef0123456789",
      "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signature",
      "x".repeat(4097),
      12345,
      { nested: "value" },
    ];
    for (const bad of invalidTokens) {
      const res = await api(t.app, "POST", "/v1/devices", owner.token, {
        name: "Bad Device",
        platform: "android",
        pushToken: bad,
      });
      expect(res.status).toBe(422);
      expect(res.json.error.code).toBe("invalid_push_token");
      if (typeof bad === "string" && bad.length <= 64) expect(res.text).not.toContain(bad);
    }
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM devices WHERE user_id = ?").get(owner.userId)).toEqual({ n: 1 });
    expect((await api(t.app, "GET", "/v1/devices", owner.token)).json.devices.length).toBe(1);

    const validToken = "fcm-valid-token_abc123:xyz-789";
    const created = await api(t.app, "POST", "/v1/devices", owner.token, {
      name: "Valid Device",
      platform: "android",
      pushToken: `  ${validToken}  `,
    });
    expect(created.status).toBe(201);
    expect(created.text).not.toContain(validToken);
    const row = t.app.db.query("SELECT push_token FROM devices WHERE id = ?").get(created.json.device.id) as any;
    expect(row.push_token).toBe(validToken);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM devices WHERE user_id = ?").get(owner.userId)).toEqual({ n: 2 });

    // The self push-token endpoint keeps its existing contract/error code.
    const selfInvalid = await api(t.app, "PUT", "/v1/devices/self/push-token", owner.token, { pushToken: "line1\r\nline2" });
    expect(selfInvalid.status).toBe(422);
    expect(selfInvalid.json.error.code).toBe("invalid_push_token");
    const selfOk = await api(t.app, "PUT", "/v1/devices/self/push-token", owner.token, { pushToken: validToken });
    expect(selfOk.status).toBe(200);
    expect(selfOk.json).toEqual({ ok: true, updated: true, hasToken: true });
  } finally {
    await t.stop();
  }
});

test("PUT /v1/devices/:id/push-token updates only the caller's device with a validated data-only token", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "push-owner@example.test");
    const other = await registerUser(t.app, "push-other@example.test");
    const ownerDeviceId = owner.deviceId;
    const createdSecond = await api(t.app, "POST", "/v1/devices", owner.token, { name: "Tablet", platform: "android" });
    expect(createdSecond.status).toBe(201);
    const secondDeviceId = createdSecond.json.device.id as string;
    const path = `/v1/devices/${ownerDeviceId}/push-token`;
    const token = "fcm-valid-token_abc123:xyz-789";
    const body = { token, platform: "android" };

    // Unauthorized calls are rejected with the standard error envelope.
    const unauth = await api(t.app, "PUT", path, undefined, body);
    expect(unauth.status).toBe(401);
    expect(unauth.json.error.code).toBe("unauthorized");

    // Cross-account device ids are hidden (404); same-user other devices are binding-mismatched (403).
    const cross = await api(t.app, "PUT", path, other.token, body);
    expect(cross.status).toBe(404);
    const sameUserOther = await api(t.app, "PUT", `/v1/devices/${secondDeviceId}/push-token`, owner.token, body);
    expect(sameUserOther.status).toBe(403);
    expect(sameUserOther.json.error.code).toBe("device_binding_mismatch");
    const unknown = await api(t.app, "PUT", "/v1/devices/dev_missing/push-token", owner.token, body);
    expect(unknown.status).toBe(404);
    expect((t.app.db.query("SELECT push_token FROM devices WHERE id = ?").get(secondDeviceId) as any).push_token).toBeNull();

    // Invalid token/platform shapes and secret-like values are 422 and never echoed back.
    const invalidCases: any[] = [
      { token: "", platform: "android" },
      { token: "   ", platform: "android" },
      { token: 12345 },
      { token: { nested: "value" } },
      { token: ["array"] },
      { token: "line1\r\nline2" },
      { token: "has space token" },
      { token: "x".repeat(4097) },
      { token: "sk-live-secret-canary-123456" },
      { token: "Bearer abcdef012345" },
      { token: "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signature" },
      { token: "fcm-good-token-123", platform: 42 },
    ];
    for (const bad of invalidCases) {
      const res = await api(t.app, "PUT", path, owner.token, bad);
      expect(res.status).toBe(422);
      expect(res.json.error.code).toBe("validation_error");
      expect(res.text).not.toContain("sk-live-secret-canary");
      expect(res.text).not.toContain("line1");
      expect(res.text).not.toContain("eyJhbGci");
    }
    expect((t.app.db.query("SELECT push_token FROM devices WHERE id = ?").get(ownerDeviceId) as any).push_token).toBeNull();

    // Success returns only {ok, deviceId}; raw token is stored but never returned/logged/audited.
    const ok = await api(t.app, "PUT", path, owner.token, body);
    expect(ok.status).toBe(200);
    expect(ok.json).toEqual({ ok: true, deviceId: ownerDeviceId });
    expect(ok.text).not.toContain(token);
    const row = t.app.db.query("SELECT push_token, platform FROM devices WHERE id = ?").get(ownerDeviceId) as any;
    expect(row.push_token).toBe(token);
    expect(row.platform).toBe("android");
    const list = await api(t.app, "GET", "/v1/devices", owner.token);
    expect(list.status).toBe(200);
    expect(JSON.stringify(list.json)).not.toContain(token);
    const auditText = JSON.stringify(Audit.list(t.app.db, owner.userId));
    expect(auditText).not.toContain(token);
    const updateAudit = Audit.list(t.app.db, owner.userId).find((e) => e.event === "device.push_token_updated") as any;
    expect(updateAudit).toBeTruthy();
    expect(updateAudit.target).toBe(ownerDeviceId);
    const updateMeta = JSON.parse(updateAudit.meta);
    expect(updateMeta.tokenLength).toBe(token.length);
    expect(JSON.stringify(updateMeta)).not.toContain(token);
    expect(t.logs.join("\n")).not.toContain(token);

    // PATCH is accepted as an alias; omitting platform keeps the stored platform.
    const token2 = "fcm-updated-token-456";
    const patched = await api(t.app, "PATCH", path, owner.token, { token: token2 });
    expect(patched.status).toBe(200);
    expect(patched.json).toEqual({ ok: true, deviceId: ownerDeviceId });
    const row2 = t.app.db.query("SELECT push_token, platform FROM devices WHERE id = ?").get(ownerDeviceId) as any;
    expect(row2.push_token).toBe(token2);
    expect(row2.platform).toBe("android");
    expect(t.logs.join("\n")).not.toContain(token2);

    // Revoking a device also clears its stored push token so no wake can be sent to it anymore.
    const revoked = await api(t.app, "POST", "/v1/devices/revoke", owner.token, { deviceId: ownerDeviceId });
    expect(revoked.status).toBe(200);
    const afterRevoke = await api(t.app, "PUT", path, owner.token, { token: "fcm-after-revoke-789" });
    expect(afterRevoke.status).toBe(401);
    expect(afterRevoke.json.error.code).toBe("unauthorized");
    expect((t.app.db.query("SELECT push_token FROM devices WHERE id = ?").get(ownerDeviceId) as any).push_token).toBeNull();
  } finally {
    await t.stop();
  }
});
