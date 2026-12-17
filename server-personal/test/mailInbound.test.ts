import { expect, test } from "bun:test";
import { existsSync, mkdtempSync, readFileSync, readdirSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { Audit } from "../src/observability/audit";
import { normalizeInboundMail, mailInboundSignature } from "../src/mail/inbound";
import { api, makeTestApp, registerUser, TEST_MAIL_INBOUND_SECRET } from "./helpers/app";
import { loadFixture } from "./helpers/fixtures";

function mailHeaders(secret: string, rawBody: string, timestampSec = Math.floor(Date.now() / 1000)) {
  const timestamp = String(timestampSec);
  return {
    "content-type": "application/json",
    "x-mail-timestamp": timestamp,
    "x-mail-signature": mailInboundSignature(secret, timestamp, rawBody),
  };
}

test("mail_inbound fixture contract: normalized external data marked untrusted", () => {
  const fixture = loadFixture<any>("mail_inbound");
  const normalized = normalizeInboundMail(fixture, new Date("2026-12-16T10:00:00Z"));
  expect(normalized.messageId).toBe("msg-1");
  expect(normalized.from).toBe("owner@example.test");
  expect(normalized.to).toBe("agente@example.test");
  expect(normalized.subject).toBe("Hello");
  expect(normalized.text).toBe("Canary body");
  expect(normalized.headers["message-id"]).toBe("msg-1");
  expect(normalized.untrusted).toBe(true);
  expect(normalized.trust).toBe("external_data");
  expect(normalized.receivedAt).toBe("2026-12-16T10:00:00.000Z");
});

test("POST /v1/mail/inbound: disabled without secret, HMAC/window validation, dedupe and untrusted audit", async () => {
  const disabled = makeTestApp();
  try {
    const user = await registerUser(disabled.app, "mail-disabled@example.test");
    const body = JSON.stringify({ message_id: "m0", from: "a@example.test", to: "b@example.test", body: "hi" });
    const res = await api(disabled.app, "POST", "/v1/mail/inbound", undefined, body, {
      "content-type": "application/json",
      "x-mail-timestamp": String(Math.floor(Date.now() / 1000)),
      "x-mail-signature": mailInboundSignature("whatever-secret-0123456789", "1", body),
    });
    expect(res.status).toBe(503);
    expect(res.json.error.code).toBe("mail_inbound_not_configured");
    void user;
  } finally {
    await disabled.stop();
  }

  const t = makeTestApp({ MAIL_INBOUND_SECRET: TEST_MAIL_INBOUND_SECRET });
  try {
    const owner = await registerUser(t.app, "mail-owner@example.test");
    const payload = { message_id: "msg-1", from: "owner@example.test", to: "agente@example.test", subject: "Hello", body: "Canary body" };
    const raw = JSON.stringify(payload);

    // Missing/invalid/old signature -> 401.
    expect((await api(t.app, "POST", "/v1/mail/inbound", undefined, raw, { "content-type": "application/json" })).status).toBe(401);
    const bad = await api(t.app, "POST", "/v1/mail/inbound", undefined, raw, {
      "content-type": "application/json",
      "x-mail-timestamp": String(Math.floor(Date.now() / 1000)),
      "x-mail-signature": "deadbeef",
    });
    expect(bad.status).toBe(401);
    const oldTs = Math.floor(Date.now() / 1000) - 400;
    const old = await api(t.app, "POST", "/v1/mail/inbound", undefined, raw, mailHeaders(TEST_MAIL_INBOUND_SECRET, raw, oldTs));
    expect(old.status).toBe(401);
    expect(old.json.error.code).toBe("timestamp_out_of_range");

    // Valid request.
    const ok = await api(t.app, "POST", "/v1/mail/inbound", undefined, raw, mailHeaders(TEST_MAIL_INBOUND_SECRET, raw));
    expect(ok.status).toBe(202);
    expect(ok.json.accepted).toBe(true);
    expect(ok.json.duplicate).toBe(false);
    expect(ok.json.message.messageId).toBe("msg-1");
    expect(ok.json.message.untrusted).toBe(true);
    expect(ok.json.message.trust).toBe("external_data");
    const row = t.app.db.query("SELECT * FROM mail_inbound_messages").get() as any;
    expect(row.user_id).toBe(owner.userId);
    expect(row.untrusted).toBe(1);
    expect(row.body_preview).toBeNull();
    expect(row.raw_json).toBe("{}");
    expect(row.body_preview_ciphertext).toBeTruthy();
    expect(row.raw_ciphertext).toBeTruthy();
    expect(row.raw_ciphertext).not.toContain("Canary body");
    const { decryptInboundPreview, decryptInboundRaw } = await import("../src/mail/inbound");
    expect(decryptInboundPreview(row, t.cfg)).toBe("Canary body");
    expect(decryptInboundRaw(row, t.cfg).untrusted).toBe(true);
    expect(decryptInboundRaw(row, t.cfg).trust).toBe("external_data");
    const events = Audit.list(t.app.db, owner.userId).map((e) => e.event);
    expect(events).toContain("mail.inbound_received");
    expect(Audit.list(t.app.db).map((e) => e.event)).toContain("mail.inbound_rejected");
    // Body canary is never written to logs.
    expect(t.logs.join("\n")).not.toContain("Canary body");

    // Duplicate message id returns accepted once and stores one row.
    const dup = await api(t.app, "POST", "/v1/mail/inbound", undefined, raw, mailHeaders(TEST_MAIL_INBOUND_SECRET, raw));
    expect(dup.status).toBe(202);
    expect(dup.json.duplicate).toBe(true);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM mail_inbound_messages").get() as any).n).toBe(1);

    // Body cap -> 413.
    const bigCap = JSON.stringify({ message_id: "m-cap", from: "a@example.test", to: "b@example.test", body: "z".repeat(1024 * 1024 + 10) });
    const cap = await api(t.app, "POST", "/v1/mail/inbound", undefined, bigCap, mailHeaders(TEST_MAIL_INBOUND_SECRET, bigCap));
    expect(cap.status).toBe(413);

    // >60k body saved to file with preview only.
    const largeText = "b".repeat(70_000);
    const largeRaw = JSON.stringify({ message_id: "m-large", from: "a@example.test", to: "b@example.test", body: largeText });
    const large = await api(t.app, "POST", "/v1/mail/inbound", undefined, largeRaw, mailHeaders(TEST_MAIL_INBOUND_SECRET, largeRaw));
    expect(large.status).toBe(202);
    expect(large.json.message.truncated).toBe(true);
    expect(large.json.message.bodyFile).toBeTruthy();
    expect(large.json.message.preview.length).toBeLessThanOrEqual(500);
    const largeRow = t.app.db.query("SELECT * FROM mail_inbound_messages WHERE message_id = 'm-large'").get() as any;
    expect(largeRow.body_chars).toBe(70_000);
    expect(largeRow.raw_json).toBe("{}");
    expect(largeRow.raw_ciphertext).toBeTruthy();
    expect(largeRow.body_preview_ciphertext).toBeTruthy();
    const filePath = join(t.dir, largeRow.body_file);
    expect(existsSync(filePath)).toBe(true);
    expect(readFileSync(filePath, "utf8")).not.toContain(largeText);
    const { decryptInboundBodyFile } = await import("../src/mail/inbound");
    expect(decryptInboundBodyFile(t.dir, largeRow.body_file, t.cfg)).toBe(largeText);
  } finally {
    await t.stop();
  }
});

test("inbound mail requires explicit userId when multiple accounts exist", async () => {
  const t = makeTestApp({ MAIL_INBOUND_SECRET: TEST_MAIL_INBOUND_SECRET });
  try {
    const u1 = await registerUser(t.app, "multi1@example.test");
    await registerUser(t.app, "multi2@example.test");
    const raw = JSON.stringify({ message_id: "m-multi", from: "a@example.test", to: "b@example.test", body: "hi" });
    const ambiguous = await api(t.app, "POST", "/v1/mail/inbound", undefined, raw, mailHeaders(TEST_MAIL_INBOUND_SECRET, raw));
    expect(ambiguous.status).toBe(422);
    const rawWithUser = JSON.stringify({ message_id: "m-multi", from: "a@example.test", to: "b@example.test", body: "hi", userId: u1.userId });
    const ok = await api(t.app, "POST", "/v1/mail/inbound", undefined, rawWithUser, mailHeaders(TEST_MAIL_INBOUND_SECRET, rawWithUser));
    expect(ok.status).toBe(202);
  } finally {
    await t.stop();
  }
});

test("mail modules never open SMTP ports or listeners", () => {
  const root = join(import.meta.dir, "..", "src", "mail");
  const files = readdirSync(root, { recursive: true } as any).filter((f: any) => String(f).endsWith(".ts"));
  for (const rel of files) {
    const source = readFileSync(join(root, String(rel)), "utf8");
    expect(source).not.toMatch(/Bun\.listen\s*\(/);
    expect(source).not.toMatch(/net\.createServer|tls\.createServer|createConnection\s*\(/);
    expect(source).not.toMatch(/require\(["'](node:)?net["']\)/);
    expect(source).not.toMatch(/new\s+SMTPConnection/);
  }
});
