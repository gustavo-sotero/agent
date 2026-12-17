import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadConfig } from "../src/shared/config";
import { createServer } from "../src/server/main";
import { hashPassword, verifyPassword } from "../src/auth/passwords";
import { hashToken } from "../src/shared/ids";
import { Audit } from "../src/observability/audit";

function makeApp(extraEnv: Record<string, string> = {}) {
  const dir = mkdtempSync(join(tmpdir(), "auth-"));
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: "host-internal-secret-0123456789abcdef",
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
    ...extraEnv,
  });
  return createServer(cfg, { port: 0 });
}

async function post(app: any, path: string, body: any, headers: Record<string, string> = {}) {
  const res = await fetch(`${app.url}${path}`, {
    method: "POST",
    headers: { "content-type": "application/json", ...headers },
    body: JSON.stringify(body),
  });
  return { res, body: await res.json() as any };
}

test("first register succeeds and later registration is closed without invite", async () => {
  const app = makeApp();
  try {
    const first = await post(app, "/v1/auth/register", { email: "Owner@Example.com", password: "correct-horse-1", deviceName: "Phone" });
    expect(first.res.status).toBe(201);
    expect(typeof first.body.token).toBe("string");
    expect(first.body.token.length).toBeGreaterThanOrEqual(32);
    expect(first.body.deviceId).toBeTruthy();

    const second = await post(app, "/v1/auth/register", { email: "other@example.com", password: "correct-horse-2" });
    expect(second.res.status).toBe(403);
    expect(second.body.error.code).toBe("registration_closed");
  } finally {
    await app.stop();
  }
});

test("ALLOW_REGISTRATION and SIGNUP_TOKEN allow additional accounts", async () => {
  const open = makeApp({ ALLOW_REGISTRATION: "1" });
  try {
    expect((await post(open, "/v1/auth/register", { email: "a@example.com", password: "correct-horse-1" })).res.status).toBe(201);
    expect((await post(open, "/v1/auth/register", { email: "b@example.com", password: "correct-horse-2" })).res.status).toBe(201);
  } finally {
    await open.stop();
  }

  const tokened = makeApp({ SIGNUP_TOKEN: "signup-token-0123456789" });
  try {
    expect((await post(tokened, "/v1/auth/register", { email: "a@example.com", password: "correct-horse-1" })).res.status).toBe(201);
    expect((await post(tokened, "/v1/auth/register", { email: "b@example.com", password: "correct-horse-2" })).res.status).toBe(403);
    expect(
      (await post(tokened, "/v1/auth/register", { email: "b@example.com", password: "correct-horse-2", signupToken: "wrong-token" })).res.status,
    ).toBe(403);
    expect(
      (await post(tokened, "/v1/auth/register", { email: "b@example.com", password: "correct-horse-2", signupToken: "signup-token-0123456789" })).res.status,
    ).toBe(201);
  } finally {
    await tokened.stop();
  }
});

test("invite is single-use, expires after 10 minutes, and is stored hashed", async () => {
  const app = makeApp();
  try {
    const owner = await post(app, "/v1/auth/register", { email: "owner@example.com", password: "correct-horse-1" });
    const inv = await post(app, "/v1/auth/invite", {}, { authorization: `Bearer ${owner.body.token}` });
    expect(inv.res.status).toBe(201);
    expect(typeof inv.body.token).toBe("string");
    expect(inv.body.invite.expiresAt).toBeTruthy();
    const stored = app.db.query("SELECT token_hash, expires_at FROM invites WHERE id = ?").get(inv.body.invite.id) as any;
    expect(stored.token_hash).toBe(hashToken(inv.body.token));
    expect(stored.token_hash).not.toBe(inv.body.token);

    const second = await post(app, "/v1/auth/register", {
      email: "second@example.com",
      password: "correct-horse-2",
      inviteToken: inv.body.token,
    });
    expect(second.res.status).toBe(201);
    expect(second.body.userId).not.toBe(owner.body.userId);

    const reuse = await post(app, "/v1/auth/register", {
      email: "third@example.com",
      password: "correct-horse-3",
      inviteToken: inv.body.token,
    });
    expect(reuse.res.status).toBe(403);
    expect(reuse.body.error.code).toBe("registration_closed");

    // Expired invite is refused.
    const inv2 = await post(app, "/v1/auth/invite", {}, { authorization: `Bearer ${owner.body.token}` });
    app.db.run("UPDATE invites SET expires_at = ? WHERE id = ?", ["2000-01-01T00:00:00.000Z", inv2.body.invite.id]);
    const expired = await post(app, "/v1/auth/register", {
      email: "fourth@example.com",
      password: "correct-horse-4",
      inviteToken: inv2.body.token,
    });
    expect(expired.res.status).toBe(403);

    // invite requires auth
    const anon = await post(app, "/v1/auth/invite", {});
    expect(anon.res.status).toBe(401);
  } finally {
    await app.stop();
  }
});

test("password is Argon2id hashed, never plaintext", async () => {
  const app = makeApp();
  try {
    const password = "correct-horse-battery";
    await post(app, "/v1/auth/register", { email: "hash@example.com", password });
    const row = app.db.query("SELECT password_hash FROM users WHERE email = ?").get("hash@example.com") as any;
    expect(row.password_hash).not.toBe(password);
    expect(row.password_hash).not.toContain(password);
    expect(row.password_hash).toStartWith("$argon2id$");
    expect(await verifyPassword(password, row.password_hash)).toBe(true);
    expect(await verifyPassword("wrong-password", row.password_hash)).toBe(false);
    const direct = await hashPassword("another-password");
    expect(direct).toStartWith("$argon2id$");
    expect(await verifyPassword("another-password", direct)).toBe(true);
  } finally {
    await app.stop();
  }
});

test("login right/wrong, generic errors, and token stored hashed", async () => {
  const app = makeApp();
  try {
    await post(app, "/v1/auth/register", { email: "user@example.com", password: "correct-horse-1" });
    const wrong = await post(app, "/v1/auth/login", { email: "user@example.com", password: "not-the-password" });
    const missing = await post(app, "/v1/auth/login", { email: "nobody@example.com", password: "not-the-password" });
    expect(wrong.res.status).toBe(401);
    expect(missing.res.status).toBe(401);
    expect(wrong.body.error.code).toBe("invalid_credentials");
    expect(missing.body.error.message).toBe(wrong.body.error.message);

    const good = await post(app, "/v1/auth/login", { email: "USER@example.com", password: "correct-horse-1", deviceName: "Tablet", platform: "android" });
    expect(good.res.status).toBe(200);
    expect(typeof good.body.token).toBe("string");
    const dev = app.db.query("SELECT token_hash FROM devices WHERE id = ?").get(good.body.deviceId) as any;
    expect(dev.token_hash).toBe(hashToken(good.body.token));
    expect(dev.token_hash).not.toBe(good.body.token);
    expect(dev.token_hash).toMatch(/^[0-9a-f]{64}$/);

    // Unknown email and wrong password are rate-limited together.
    for (let i = 0; i < 10; i++) {
      const r = await post(app, "/v1/auth/login", { email: "ratelimit@example.com", password: "bad-password" }, { "x-forwarded-for": "10.0.0.9" });
      expect(r.res.status).toBe(401);
    }
    const limited = await post(app, "/v1/auth/login", { email: "ratelimit@example.com", password: "bad-password" }, { "x-forwarded-for": "10.0.0.9" });
    expect(limited.res.status).toBe(429);
    expect(limited.body.error.code).toBe("rate_limited");
    expect(Number(limited.res.headers.get("retry-after"))).toBeGreaterThan(0);
    // Different IP is not blocked.
    const otherIp = await post(app, "/v1/auth/login", { email: "user@example.com", password: "correct-horse-1" }, { "x-forwarded-for": "10.0.0.10" });
    expect(otherIp.res.status).toBe(200);
  } finally {
    await app.stop();
  }
});

test("auth audit events are recorded and two accounts stay isolated", async () => {
  const app = makeApp();
  try {
    const first = await post(app, "/v1/auth/register", { email: "one@example.com", password: "correct-horse-1" });
    await post(app, "/v1/auth/login", { email: "one@example.com", password: "wrong-password" });
    await post(app, "/v1/auth/login", { email: "one@example.com", password: "correct-horse-1" });
    await post(app, "/v1/auth/register", { email: "closed@example.com", password: "correct-horse-9" });
    const inv = await post(app, "/v1/auth/invite", {}, { authorization: `Bearer ${first.body.token}` });
    const second = await post(app, "/v1/auth/register", { email: "two@example.com", password: "correct-horse-2", inviteToken: inv.body.token });

    expect(first.body.userId).not.toBe(second.body.userId);
    const d1 = app.db.query("SELECT user_id FROM devices WHERE id = ?").get(first.body.deviceId) as any;
    const d2 = app.db.query("SELECT user_id FROM devices WHERE id = ?").get(second.body.deviceId) as any;
    expect(d1.user_id).toBe(first.body.userId);
    expect(d2.user_id).toBe(second.body.userId);
    // Every device row belongs to exactly one user; sample query by user returns only own row.
    const oneDevices = app.db.query("SELECT id FROM devices WHERE user_id = ?").all(first.body.userId) as any[];
    expect(oneDevices.map((r) => r.id)).toContain(first.body.deviceId);
    expect(oneDevices.map((r) => r.id)).not.toContain(second.body.deviceId);
    const twoDevices = app.db.query("SELECT id FROM devices WHERE user_id = ?").all(second.body.userId) as any[];
    expect(twoDevices.map((r) => r.id)).toEqual([second.body.deviceId]);

    const events = Audit.list(app.db).map((r) => r.event);
    expect(events).toContain("auth.register");
    expect(events).toContain("auth.login");
    expect(events).toContain("auth.login_failed");
    expect(events).toContain("auth.invite_created");
    expect(events).toContain("auth.register_denied");
  } finally {
    await app.stop();
  }
});

test("validation refuses bad email or short password without leaking server errors", async () => {
  const app = makeApp();
  try {
    const badEmail = await post(app, "/v1/auth/register", { email: "not-an-email", password: "correct-horse-1" });
    expect(badEmail.res.status).toBe(422);
    const short = await post(app, "/v1/auth/register", { email: "ok@example.com", password: "short" });
    expect(short.res.status).toBe(422);
    const malformed = await fetch(`${app.url}/v1/auth/register`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: "{not json",
    });
    expect(malformed.status).toBe(400);
    expect((await malformed.json() as any).error.code).toBe("invalid_json");
  } finally {
    await app.stop();
  }
});
