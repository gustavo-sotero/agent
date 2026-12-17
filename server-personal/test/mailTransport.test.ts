import { expect, test } from "bun:test";
import { generateKeyPairSync } from "node:crypto";
import { mkdtempSync, readdirSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { ProviderWebhookInboundAdapter, defaultInboundAdapter } from "../src/mail/transport/inbound";
import {
  MailAuthError,
  MailConfigError,
  MailDailyLimitError,
  MailValidationError,
  MailDeliveryError,
} from "../src/mail/transport/outbound";
import {
  OutboundRelay,
  createRelayFromConfig,
  formatRelayError,
} from "../src/mail/transport/relay";
import { baseEnv } from "./helpers/app";
import { loadFixture } from "./helpers/fixtures";

function setupDb() {
  const dir = mkdtempSync(join(tmpdir(), "mail-transport-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "m@example.test", "x", "2026-12-16T00:00:00Z");
  return { dir, db };
}

test("inbound adapter normalizes provider webhook payload", () => {
  const fixture = loadFixture<any>("mail_inbound");
  const adapter = defaultInboundAdapter();
  expect(adapter.name).toBe("provider_webhook");
  const normalized = new ProviderWebhookInboundAdapter().normalize(fixture, new Date("2026-12-16T10:00:00Z"));
  expect(normalized.messageId).toBe("msg-1");
  expect(normalized.untrusted).toBe(true);
  expect(normalized.trust).toBe("external_data");
});

test("relay refuses clearly when config missing, invalid or non-HTTPS/443", async () => {
  const cfg = loadConfig(baseEnv({ ALLOW_REGISTRATION: "1" }));
  const unconfigured = createRelayFromConfig(cfg);
  expect(unconfigured.isConfigured()).toBe(false);
  await expect(
    unconfigured.send({} as any, "u1", { to: "to@example.test", subject: "Hi", text: "Body" }),
  ).rejects.toMatchObject({ code: "mail_egress_not_configured" });
  // Missing credentials/from refuse clearly.
  expect(() => new OutboundRelay({ endpoint: "https://relay.example.test/v1/send", apiKey: "", from: "a@example.test" })).toThrow(MailConfigError);
  expect(() => new OutboundRelay({ endpoint: "https://relay.example.test/v1/send", apiKey: "k", from: "" })).toThrow(MailConfigError);
  // Non-HTTPS and non-443 ports refused.
  for (const endpoint of ["http://relay.example.test/v1/send", "https://relay.example.test:8443/v1/send", "https://relay.example.test:80/v1/send"]) {
    expect(() => new OutboundRelay({ endpoint, apiKey: "k", from: "a@example.test" })).toThrow(/HTTPS on port 443|https/i);
  }
  const err = formatRelayError(new MailConfigError("mail_egress_not_configured", "missing"));
  expect(err).toEqual({ code: "mail_egress_not_configured", message: "missing", retryable: false });
});

test("outbound relay sends DKIM/DMARC/auth over HTTPS with idempotency key; fake relay", async () => {
  const { db } = setupDb();
  try {
    const { privateKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
    const pem = privateKey.export({ type: "pkcs8", format: "pem" }).toString();
    const calls: any[] = [];
    const fakeFetch = (async (url: any, init: any) => {
      const body = JSON.parse(init.body);
      calls.push({ url: String(url), headers: init.headers, body });
      return new Response(JSON.stringify({ id: "relay-1" }), { status: 200 });
    }) as any;
    const relay = new OutboundRelay({
      endpoint: "https://relay.example.test/v1/send",
      apiKey: "relay-api-key-123456",
      from: "agent@example.test",
      dkimDomain: "example.test",
      dkimSelector: "s1",
      dkimPrivateKey: pem,
      dmarcPolicy: "reject",
      fetchImpl: fakeFetch,
      dailyLimit: 5,
    });
    const res = await relay.send(db, "u1", {
      to: ["friend@example.test"],
      subject: "Hello",
      text: "Body text",
      idempotencyKey: "idem-1",
      headers: { "Reply-To": "agent@example.test" },
    }, { now: new Date("2026-12-16T10:00:00Z") });
    expect(res.ok).toBe(true);
    expect(res.id).toBe("relay-1");
    expect(res.idempotencyKey).toBe("idem-1");
    expect(calls.length).toBe(1);
    expect(new URL(calls[0].url).protocol).toBe("https:");
    expect(calls[0].headers.authorization).toBe("Bearer relay-api-key-123456");
    expect(calls[0].headers["idempotency-key"]).toBe("idem-1");
    expect(calls[0].body.idempotencyKey).toBe("idem-1");
    expect(calls[0].body.headers["DKIM-Signature"]).toMatch(/^v=1; a=rsa-sha256; c=relaxed\/simple; d=example.test; s=s1;/);
    expect(calls[0].body.headers["DKIM-Signature"]).toMatch(/b=[A-Za-z0-9+/=]+/);
    expect(calls[0].body.headers["X-DMARC-Policy"]).toContain("v=DMARC1; p=reject");
    expect(calls[0].body.dkim).toMatchObject({ domain: "example.test", selector: "s1", signature: "rsa-sha256" });
    expect(calls[0].body.dmarc).toEqual({ domain: "example.test", policy: "reject" });
    expect(calls[0].body.text).toBe("Body text");
  } finally {
    db.close();
  }
});

test("outbound relay daily limit hook, retries on 5xx and error mapping", async () => {
  const { db } = setupDb();
  try {
    const attempts: number[] = [];
    let count = 0;
    const flakyFetch = (async () => {
      count += 1;
      attempts.push(count);
      if (count === 1) return new Response("oops", { status: 503 });
      return new Response(JSON.stringify({ id: "ok-2" }), { status: 200 });
    }) as any;
    const sleeps: number[] = [];
    const relay = new OutboundRelay({
      endpoint: "https://relay.example.test/v1/send",
      apiKey: "relay-key-12345678",
      from: "agent@example.test",
      dailyLimit: 1,
      maxAttempts: 3,
      retryDelayMs: 10,
      fetchImpl: flakyFetch,
    });
    const ok = await relay.send(db, "u1", { to: "Friend@example.test", subject: "Hi", text: "Body" }, {
      now: new Date("2026-12-16T10:00:00Z"),
      sleep: async (ms) => { sleeps.push(ms); },
    });
    expect(ok.ok).toBe(true);
    expect(ok.attempts).toBe(2);
    expect(sleeps.length).toBe(1);
    // Daily limit reached -> clear refusal, no second provider call.
    await expect(
      relay.send(db, "u1", { to: "friend@example.test", subject: "Hi", text: "Body again" }, { now: new Date("2026-12-16T10:05:00Z") }),
    ).rejects.toBeInstanceOf(MailDailyLimitError);
    expect(count).toBe(2);

    // 401 -> auth error no retry.
    let authCalls = 0;
    const authRelay = new OutboundRelay({
      endpoint: "https://relay.example.test/v1/send",
      apiKey: "relay-key-12345678",
      from: "agent@example.test",
      fetchImpl: (async () => {
        authCalls += 1;
        return new Response("no", { status: 401 });
      }) as any,
    });
    await expect(authRelay.send(db, "u1", { to: "to@example.test", subject: "S", text: "B" })).rejects.toBeInstanceOf(MailAuthError);
    expect(authCalls).toBe(1);

    // 400 -> validation error no retry.
    const badRelay = new OutboundRelay({
      endpoint: "https://relay.example.test/v1/send",
      apiKey: "relay-key-12345678",
      from: "agent@example.test",
      fetchImpl: (async () => new Response("bad", { status: 400 })) as any,
    });
    await expect(badRelay.send(db, "u1", { to: "to@example.test", subject: "S", text: "B" })).rejects.toBeInstanceOf(MailValidationError);

    // 500 exhausted -> MailDeliveryError retryable.
    const failRelay = new OutboundRelay({
      endpoint: "https://relay.example.test/v1/send",
      apiKey: "relay-key-12345678",
      from: "agent@example.test",
      maxAttempts: 2,
      retryDelayMs: 1,
      fetchImpl: (async () => new Response("down", { status: 500 })) as any,
    });
    try {
      await failRelay.send(db, "u1", { to: "to@example.test", subject: "S", text: "B" }, { sleep: async () => {} });
      throw new Error("expected failure");
    } catch (err: any) {
      expect(err).toBeInstanceOf(MailDeliveryError);
      expect(err.retryable).toBe(true);
      expect(formatRelayError(err).code).toBe("mail_relay_error");
    }
    // Invalid recipient -> validation error.
    await expect(
      relay.send(db, "u1", { to: "not-an-email", subject: "S", text: "B" }, { now: new Date("2026-12-17T10:00:00Z") }),
    ).rejects.toBeInstanceOf(MailValidationError);
  } finally {
    db.close();
  }
});

test("transport modules open no SMTP sockets", () => {
  const root = join(import.meta.dir, "..", "src", "mail", "transport");
  for (const f of readdirSync(root)) {
    if (!f.endsWith(".ts")) continue;
    const src = readFileSync(join(root, f), "utf8");
    expect(src).not.toMatch(/Bun\.listen\s*\(|createServer\s*\(|new\s+SMTPConnection/);
  }
});
