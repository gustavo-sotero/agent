import { expect, test } from "bun:test";
import { Audit } from "../src/observability/audit";
import { signWebhook, verifyWebhookSignature } from "../src/webhooks/verify";
import { matchesFilter, normalizeFilter, resolveJsonPointer } from "../src/webhooks/filters";
import { recordReceipt } from "../src/webhooks/receipts";
import { encryptSecret, decryptSecret } from "../src/webhooks/store";
import { api, allowPolicy, makeTestApp, registerUser, TEST_GENERIC_KEY } from "./helpers/app";
import { loadFixture } from "./helpers/fixtures";

function signedHeaders(secret: string, deliveryId: string, body: string, timestampSec = Math.floor(Date.now() / 1000)) {
  const timestamp = String(timestampSec);
  return {
    "content-type": "application/json",
    "webhook-id": deliveryId,
    "webhook-timestamp": timestamp,
    "webhook-signature": signWebhook(secret, timestamp, deliveryId, body),
  };
}

test("webhook_delivery fixture contract: header names, signature formula and wrong fixture placeholder", () => {
  const fixture = loadFixture<any>("webhook_delivery");
  expect(Object.keys(fixture.headers).sort()).toEqual(["webhook-id", "webhook-signature", "webhook-timestamp"]);
  expect(fixture.deliveryId).toBe("wh-1");
  const rawBody = JSON.stringify(fixture.body);
  const timestamp = fixture.headers["webhook-timestamp"];
  const good = signWebhook("whsec_test_secret", timestamp, fixture.deliveryId, rawBody);
  expect(good.startsWith("sha256=")).toBe(true);
  expect(
    verifyWebhookSignature({
      secret: "whsec_test_secret",
      timestamp,
      deliveryId: fixture.deliveryId,
      signature: good,
      rawBody,
      nowMs: Number(timestamp) * 1000,
    }),
  ).toEqual({ ok: true });
  // Fixture placeholder signature is not valid.
  const bad = verifyWebhookSignature({
    secret: "whsec_test_secret",
    timestamp,
    deliveryId: fixture.deliveryId,
    signature: fixture.headers["webhook-signature"],
    rawBody,
    nowMs: Number(timestamp) * 1000,
  });
  expect(bad.ok).toBe(false);
  expect(bad.reason).toBe("invalid_signature");
});

test("webhook signature verification rejects old timestamps, tampered body and missing headers", () => {
  const secret = "whsec_test_secret";
  const timestamp = String(Math.floor(Date.now() / 1000));
  const body = '{"event_type":"change","data":{"id":"1"}}';
  const sig = signWebhook(secret, timestamp, "d1", body);
  const nowMs = Number(timestamp) * 1000;
  expect(verifyWebhookSignature({ secret, timestamp, deliveryId: "d1", signature: sig, rawBody: body, nowMs }).ok).toBe(true);
  expect(verifyWebhookSignature({ secret, timestamp, deliveryId: "d1", signature: sig, rawBody: body + " ", nowMs }).reason).toBe("invalid_signature");
  expect(verifyWebhookSignature({ secret, timestamp, deliveryId: "d2", signature: sig, rawBody: body, nowMs }).reason).toBe("invalid_signature");
  const old = String(Number(timestamp) - 301);
  const oldSig = signWebhook(secret, old, "d1", body);
  expect(verifyWebhookSignature({ secret, timestamp: old, deliveryId: "d1", signature: oldSig, rawBody: body, nowMs }).reason).toBe("timestamp_out_of_range");
  expect(verifyWebhookSignature({ secret, timestamp: null, deliveryId: "d1", signature: sig, rawBody: body, nowMs }).reason).toBe("missing_headers");
});

test("webhook filters: event_type, JSON Pointer bounds/case and nested arrays", () => {
  const filter = normalizeFilter({
    event_type: "change",
    pointers: [
      { pointer: "/data/id", equals: "1" },
      { pointer: "/data/tags/1", equals: "b" },
      { pointer: "/data/a~1b", exists: true },
    ],
  });
  expect(matchesFilter(filter, { event_type: "change", data: { id: "1", tags: ["a", "b"], "a/b": true } })).toBe(true);
  expect(matchesFilter(filter, { event_type: "other", data: { id: "1", tags: ["a", "b"], "a/b": true } })).toBe(false);
  expect(matchesFilter(filter, { event_type: "change", data: { id: "1", tags: ["a", "b"] } })).toBe(false);
  // Pointer case-sensitive.
  const caseFilter = normalizeFilter({ pointers: [{ pointer: "/Data/Id", equals: "1" }] });
  expect(matchesFilter(caseFilter, { data: { id: "1" } })).toBe(false);
  expect(matchesFilter(caseFilter, { Data: { Id: "1" } })).toBe(true);
  expect(resolveJsonPointer({ a: { "~x": 1 } }, "/a/~0x")).toEqual({ found: true, value: 1 });
  expect(() => normalizeFilter({ pointers: [{ pointer: "/" + "a".repeat(129), exists: true }] })).toThrow();
  expect(() => normalizeFilter({ pointers: [{ pointer: "no-slash", exists: true }] })).toThrow();
  expect(() => normalizeFilter({ bogus: true })).toThrow();
});

test("receipts dedupe within 7 days and refresh after the window", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "receipts@example.test");
    const created = await api(t.app, "POST", "/v1/webhooks", user.token, { name: "hook" });
    const webhookId = created.json.webhook.id;
    const now = new Date("2026-12-01T00:00:00Z");
    expect(recordReceipt(t.app.db, webhookId, "d1", "received", now).duplicate).toBe(false);
    expect(recordReceipt(t.app.db, webhookId, "d1", "received", new Date(now.getTime() + 6 * 24 * 3600 * 1000)).duplicate).toBe(true);
    expect(recordReceipt(t.app.db, webhookId, "d1", "received", new Date(now.getTime() + 8 * 24 * 3600 * 1000)).duplicate).toBe(false);
  } finally {
    await t.stop();
  }
});

test("webhook CRUD: secret shown once, encrypted at rest with configured key, never listed/logged; rotate/disable/delete; owner isolation", async () => {
  const t = makeTestApp({ GENERIC_SECRET_KEY: TEST_GENERIC_KEY });
  try {
    const owner = await registerUser(t.app, "wh-owner@example.test");
    const other = await registerUser(t.app, "wh-other@example.test");
    expect((await api(t.app, "POST", "/v1/webhooks", undefined, { name: "h" })).status).toBe(401);
    const created = await api(t.app, "POST", "/v1/webhooks", owner.token, {
      name: "GitHub hook",
      kind: "inbound",
      filter: { event_type: "change" },
    });
    expect(created.status).toBe(201);
    const secret = created.json.secret;
    expect(secret).toStartWith("whsec_");
    const id = created.json.webhook.id;
    // Encrypted at rest: no plaintext secret in DB columns.
    const row = t.app.db.query("SELECT * FROM webhooks WHERE id = ?").get(id) as any;
    expect(row.secret_ciphertext).toBeTruthy();
    expect(JSON.stringify(row)).not.toContain(secret);
    expect(decryptSecret(row, t.cfg)).toBe(secret);
    const enc = encryptSecret(secret, t.cfg);
    expect(enc.ciphertext).not.toContain(secret);
    expect(decryptSecret({ secret_ciphertext: enc.ciphertext, secret_iv: enc.iv, secret_tag: enc.tag }, t.cfg)).toBe(secret);

    const list = await api(t.app, "GET", "/v1/webhooks", owner.token);
    expect(list.status).toBe(200);
    expect(list.text).not.toContain(secret);
    const one = await api(t.app, "GET", `/v1/webhooks/${id}`, owner.token);
    expect(one.text).not.toContain(secret);
    expect(one.json.webhook.name).toBe("GitHub hook");
    expect(one.json.webhook.filter).toEqual({ event_type: "change" });
    expect((await api(t.app, "GET", `/v1/webhooks/${id}`, other.token)).status).toBe(404);
    expect((await api(t.app, "GET", "/v1/webhooks", other.token)).json.webhooks).toEqual([]);
    expect((await api(t.app, "PATCH", `/v1/webhooks/${id}`, other.token, { name: "steal" })).status).toBe(404);

    // Rotate returns a new secret once; old secret no longer verifies.
    const rotated = await api(t.app, "POST", `/v1/webhooks/${id}/rotate`, owner.token);
    expect(rotated.status).toBe(200);
    const newSecret = rotated.json.secret;
    expect(newSecret).not.toBe(secret);
    const body = JSON.stringify({ event_type: "change", data: { id: "1" } });
    const oldTry = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signedHeaders(secret, "d-old", body));
    expect(oldTry.status).toBe(401);
    const newTry = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signedHeaders(newSecret, "d-new", body));
    expect(newTry.status).toBe(202);

    // Disable rejects deliveries; patch without rotate never returns secret.
    const disabled = await api(t.app, "PATCH", `/v1/webhooks/${id}`, owner.token, { enabled: false });
    expect(disabled.status).toBe(200);
    expect(disabled.json.webhook.enabled).toBe(false);
    expect(disabled.text).not.toContain(newSecret);
    const disabledTry = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signedHeaders(newSecret, "d-disabled", body));
    expect(disabledTry.status).toBe(410);

    // Delete.
    const del = await api(t.app, "DELETE", `/v1/webhooks/${id}`, owner.token);
    expect(del.status).toBe(200);
    expect((await api(t.app, "GET", `/v1/webhooks/${id}`, owner.token)).status).toBe(404);

    // No secret canary in logs or audit.
    const allLogs = t.logs.join("\n") + JSON.stringify(Audit.list(t.app.db));
    expect(allLogs).not.toContain(secret);
    expect(allLogs).not.toContain(newSecret);
    const events = Audit.list(t.app.db, owner.userId).map((e) => e.event);
    expect(events).toContain("webhook.created");
    expect(events).toContain("webhook.secret_rotated");
    expect(events).toContain("webhook.disabled");
    expect(events).toContain("webhook.deleted");
  } finally {
    await t.stop();
  }
});

test("webhook receive: size cap, malformed body, replay dedupe returns 202 then 200 without second job, filter routing", async () => {
  const t = makeTestApp({ GENERIC_SECRET_KEY: TEST_GENERIC_KEY });
  try {
    const user = await registerUser(t.app, "wh-receive@example.test");
    expect((await allowPolicy(t.app, user.token)).status).toBe(200);
    const created = await api(t.app, "POST", "/v1/webhooks", user.token, {
      name: "filtered",
      filter: { event_type: "change", pointers: [{ pointer: "/data/kind", equals: "note" }] },
    });
    const secret = created.json.secret;
    const id = created.json.webhook.id;
    const body = JSON.stringify({ event_type: "change", data: { kind: "note", id: "1" } });

    // Valid first delivery -> 202 and job created once.
    const first = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signedHeaders(secret, "del-1", body));
    expect(first.status).toBe(202);
    expect(first.json.accepted).toBe(true);
    expect(first.json.duplicate).toBe(false);
    expect(first.json.dispatched).toBe(true);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM jobs").get() as any).n).toBe(1);
    // Duplicate same delivery -> 200, no refire.
    const dup = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signedHeaders(secret, "del-1", body));
    expect(dup.status).toBe(200);
    expect(dup.json.duplicate).toBe(true);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM jobs").get() as any).n).toBe(1);

    // Wrong signature / old timestamp.
    const bad = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, {
      "content-type": "application/json",
      "webhook-id": "del-x",
      "webhook-timestamp": String(Math.floor(Date.now() / 1000)),
      "webhook-signature": "sha256=invalid",
    });
    expect(bad.status).toBe(401);
    const oldTs = Math.floor(Date.now() / 1000) - 400;
    const old = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, signedHeaders(secret, "del-old", body, oldTs));
    expect(old.status).toBe(401);
    expect(old.json.error.code).toBe("timestamp_out_of_range");

    // Missing headers -> 400; malformed JSON -> 400; oversized -> 413.
    const missing = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, body, { "content-type": "application/json" });
    expect(missing.status).toBe(400);
    const malformed = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, "{not-json", signedHeaders(secret, "del-bad", "{not-json"));
    expect(malformed.status).toBe(400);
    const big = JSON.stringify({ event_type: "change", data: { kind: "note", pad: "a".repeat(600 * 1024) } });
    const oversized = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, big, signedHeaders(secret, "del-big", big));
    expect(oversized.status).toBe(413);

    // Filter mismatch: accepted (202) but not dispatched and no new job.
    const otherBody = JSON.stringify({ event_type: "change", data: { kind: "other" } });
    const filtered = await api(t.app, "POST", `/v1/webhooks/${id}`, undefined, otherBody, signedHeaders(secret, "del-f", otherBody));
    expect(filtered.status).toBe(202);
    expect(filtered.json.filtered).toBe(true);
    expect(filtered.json.dispatched).toBe(false);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM jobs").get() as any).n).toBe(1);

    const events = Audit.list(t.app.db, user.userId).map((e) => e.event);
    expect(events).toContain("webhook.received");
    expect(events).toContain("webhook.duplicate");
    expect(events).toContain("webhook.filtered");
    expect(events).toContain("webhook.rejected");
  } finally {
    await t.stop();
  }
});

test("config refuses configured generic secret key file that is missing or insecure", async () => {
  const { loadConfig } = await import("../src/shared/config");
  expect(() =>
    loadConfig({
      HOST_INTERNAL_SECRET: "host-internal-secret-0123456789abcdef",
      SERVER_MODEL_DAILY_LIMIT: "10",
      AUTO_REVIEW_DAILY_LIMIT: "10",
      GENERIC_SECRET_KEY_FILE: "/definitely/missing/key",
    }),
  ).toThrow();
  expect(() =>
    loadConfig({
      HOST_INTERNAL_SECRET: "host-internal-secret-0123456789abcdef",
      SERVER_MODEL_DAILY_LIMIT: "10",
      AUTO_REVIEW_DAILY_LIMIT: "10",
      GENERIC_SECRET_KEY: "short",
    }),
  ).toThrow();
});
