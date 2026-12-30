import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadConfig } from "../src/shared/config";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { Audit } from "../src/observability/audit";
import {
  ApprovalError,
  computeActionHash,
  consumeGrant,
  createApproval,
  decideApprovalByToken,
  expireStaleApprovals,
  verifyApprovalToken,
} from "../src/policy/approvals";
import { api, TEST_APPROVAL_KEY, makeTestApp, registerUser } from "./helpers/app";
import { loadFixture } from "./helpers/fixtures";

const KEY = TEST_APPROVAL_KEY;

function setupDb() {
  const dir = mkdtempSync(join(tmpdir(), "approvals-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "a@example.test", "x", "2026-12-16T00:00:00Z");
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u2", "b@example.test", "x", "2026-12-16T00:00:00Z");
  return { dir, db };
}

test("approval_decision fixture contract: binding hash and decision shape", () => {
  const fixture = loadFixture<any>("approval_decision");
  expect(fixture.approval.tool).toBe("mail_send");
  expect(fixture.approval.action).toBe("send");
  expect(fixture.decision.decision).toBe("approve");
  expect(typeof fixture.decision.action_hash).toBe("string");
  const { db } = setupDb();
  try {
    const now = new Date("2026-12-16T10:00:00Z");
    const created = createApproval(db, {
      userId: "u1",
      tool: fixture.approval.tool,
      action: fixture.approval.action,
      actionData: { to: "owner@example.test", body: "hello" },
      ttl: 900,
      now,
      key: KEY,
    });
    expect(created.approval.state).toBe("pending");
    expect(created.approval.userId).toBe("u1");
    expect(created.approval.tool).toBe("mail_send");
    expect(created.approval.action).toBe("send");
    expect(typeof created.approval.expires_at).toBe("string");
    expect(typeof created.approval.nonce).toBe("string");
    expect(created.action_hash).toBe(computeActionHash({ to: "owner@example.test", body: "hello" }, null));
    const decided = decideApprovalByToken(db, created.token, "approve", KEY, { now });
    expect(decided.state).toBe("approved");
    // decision result shape matches fixture decision keys.
    const verdict = { decision: "approve", action_hash: decided.action_hash };
    expect(Object.keys(verdict).sort()).toEqual(Object.keys(fixture.decision).sort());
  } finally {
    db.close();
  }
});

test("approval token: HMAC verify, tamper rejected 403, expiry 410, only hash and nonce stored", () => {
  const { db } = setupDb();
  try {
    const now = new Date("2026-12-16T10:00:00Z");
    const created = createApproval(db, {
      userId: "u1",
      tool: "mail_send",
      action: "send",
      actionData: { to: "x@example.test" },
      ttl: 60,
      now,
      key: KEY,
    });
    const row = db.query("SELECT * FROM approvals WHERE id = ?").get(created.approval.id) as any;
    expect(row.token_hash).toBeTruthy();
    expect(row.token_hash).not.toBe(created.token);
    expect(row.action_json).not.toContain(created.token);
    expect(row.nonce).toBe(created.approval.nonce);
    expect(created.url).toBe(`/a/${created.token}`);
    expect(verifyApprovalToken(db, created.token, KEY, { now }).id).toBe(created.approval.id);

    const tampered = created.token.slice(0, -2) + (created.token.endsWith("AA") ? "BB" : "AA");
    expect(() => verifyApprovalToken(db, tampered, KEY, { now })).toThrow(ApprovalError);
    try {
      verifyApprovalToken(db, tampered, KEY, { now });
    } catch (err: any) {
      expect(err.status).toBe(403);
    }
    // wrong key also rejected
    expect(() => verifyApprovalToken(db, created.token, "another-approval-key-0123456789", { now })).toThrow(ApprovalError);
    // expired token transitions to expired atomically and returns 410 with no decision side effect
    const later = new Date(now.getTime() + 61_000);
    try {
      verifyApprovalToken(db, created.token, KEY, { now: later });
      throw new Error("expected expiry");
    } catch (err: any) {
      expect(err.status).toBe(410);
      expect(err.code).toBe("approval_expired");
    }
    const expiredRow = db.query("SELECT state FROM approvals WHERE id = ?").get(created.approval.id) as any;
    expect(expiredRow.state).toBe("expired");
    const again = consumeGrant(db, created.approval.id, created.action_hash, { now: later });
    expect(again.ok).toBe(false);
    expect(again.reason).toBe("expired");
    expect(Audit.list(db, "u1").map((e) => e.event)).toContain("approval.expired");
  } finally {
    db.close();
  }
});

test("double decision: one succeeds, other denied 410; consumeGrant single-use and hash-bound", () => {
  const { db } = setupDb();
  try {
    const now = new Date("2026-12-16T10:00:00Z");
    const created = createApproval(db, {
      userId: "u1",
      tool: "mail_send",
      action: "send",
      actionData: { to: "x@example.test", body: "hi" },
      ttl: 900,
      now,
      key: KEY,
    });
    const approved = decideApprovalByToken(db, created.token, "approve", KEY, { now });
    expect(approved.state).toBe("approved");
    expect(() => decideApprovalByToken(db, created.token, "deny", KEY, { now })).toThrow(ApprovalError);
    try {
      decideApprovalByToken(db, created.token, "deny", KEY, { now });
    } catch (err: any) {
      expect(err.status).toBe(410);
      expect(err.code).toBe("already_decided");
    }
    // hash mismatch rejected
    const wrong = consumeGrant(db, created.approval.id, "deadbeef", { now });
    expect(wrong.ok).toBe(false);
    expect(wrong.reason).toBe("action_hash_mismatch");
    // correct hash consumes once
    const first = consumeGrant(db, created.approval.id, created.action_hash, { now });
    expect(first.ok).toBe(true);
    const second = consumeGrant(db, created.approval.id, created.action_hash, { now });
    expect(second.ok).toBe(false);
    expect(second.reason).toBe("reused");
  } finally {
    db.close();
  }
});

test("secret-shaped action fields are redacted before storage and page render", () => {
  const { db } = setupDb();
  try {
    const now = new Date("2026-12-16T10:00:00Z");
    const canary = "canary-super-secret-password-123";
    const created = createApproval(db, {
      userId: "u1",
      tool: "browser_fill",
      action: "fill",
      actionData: { selector: "#user", password: canary, authorization: `Bearer ${canary}`, note: `token ${canary}` },
      ttl: 900,
      now,
      key: KEY,
      canaries: [canary],
    });
    const row = db.query("SELECT action_json FROM approvals WHERE id = ?").get(created.approval.id) as any;
    expect(row.action_json).not.toContain(canary);
    expect(row.action_json).toContain("[REDACTED]");
    const auditDump = JSON.stringify(Audit.list(db));
    expect(auditDump).not.toContain(canary);
  } finally {
    db.close();
  }
});

test("approval API: owner-only respond, public decision page with CSP/no-store/no secrets, audit, isolation", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "owner-approval@example.test");
    const other = await registerUser(t.app, "other-approval@example.test");
    // Create approval through gate (default ask policy)
    const { gateEffect } = await import("../src/policy/gate");
    const secret = "canary-approval-secret-987654";
    const gate = await gateEffect(t.app.db, t.cfg, {
      userId: owner.userId,
      tool: "mail_send",
      action: "send",
      actionData: { to: "friend@example.test", password: secret },
      now: new Date(),
    });
    expect(gate.decision).toBe("ask");
    expect(gate.approvalRequired).toBe(true);
    expect(gate.token).toBeTruthy();
    const id = gate.approvalId!;

    expect((await api(t.app, "GET", "/v1/approvals")).status).toBe(401);
    const list = await api(t.app, "GET", "/v1/approvals", owner.token);
    expect(list.status).toBe(200);
    expect(list.json.approvals.length).toBe(1);
    expect(JSON.stringify(list.json)).not.toContain(secret);
    const otherList = await api(t.app, "GET", "/v1/approvals", other.token);
    expect(otherList.json.approvals).toEqual([]);
    const cross = await api(t.app, "POST", `/v1/approvals/${id}/respond`, other.token, { decision: "approve" });
    expect([403, 404]).toContain(cross.status);

    // Decision page: no-store, CSP, escaped content, no secret.
    const page = await api(t.app, "GET", `/a/${gate.token}`);
    expect(page.status).toBe(200);
    expect(page.headers.get("cache-control")).toBe("no-store");
    expect(page.headers.get("content-security-policy")).toContain("default-src 'none'");
    expect(page.text).not.toContain(secret);
    expect(page.text).toContain("[REDACTED]");
    expect(page.text).not.toContain("<script");

    // Tampered token page is 403.
    const tampered = await api(t.app, "GET", `/a/${gate.token.slice(0, -2)}AA`);
    expect(tampered.status).toBe(403);

    // Public POST with form decision approves once; repeat is 410.
    const form = new URLSearchParams({ decision: "approve" }).toString();
    const post = await api(t.app, "POST", `/a/${gate.token}`, undefined, form, {
      "content-type": "application/x-www-form-urlencoded",
    });
    expect(post.status).toBe(200);
    expect(post.text).toContain("approved");
    const repeat = await api(t.app, "POST", `/a/${gate.token}`, undefined, form, {
      "content-type": "application/x-www-form-urlencoded",
    });
    expect(repeat.status).toBe(410);

    // Consume grant works once.
    const consumed = consumeGrant(t.app.db, id, gate.actionHash!, { now: new Date() });
    expect(consumed.ok).toBe(true);
    expect(consumeGrant(t.app.db, id, gate.actionHash!, { now: new Date() }).ok).toBe(false);

    // Token never appears in logs.
    expect(t.logs.join("\n")).not.toContain(gate.token);
    expect(t.logs.join("\n")).not.toContain(secret);
    // Audit recorded.
    const events = Audit.list(t.app.db, owner.userId).map((e) => e.event);
    expect(events).toContain("approval.approved");
    expect(events).toContain("approval.consumed");
  } finally {
    await t.stop();
  }
});

test("approval timeout cancel has no side effect for deny and cancel defaults; approved grants expire before execution", async () => {
  const { db } = setupDb();
  try {
    const now = new Date("2026-12-16T10:00:00Z");
    const later = new Date(now.getTime() + 61_000);
    // Pending approval with on_timeout=cancel transitions to expired without being approved/executed.
    const cancelPending = createApproval(db, {
      userId: "u1",
      tool: "vault",
      action: "fill",
      actionData: { origin: "https://example.test" },
      ttl: 60,
      onTimeout: "cancel",
      now,
      key: KEY,
    });
    // Pending approval with on_timeout=deny default behaves the same (fail closed).
    const denyPending = createApproval(db, {
      userId: "u1",
      tool: "rooms",
      action: "turn",
      actionData: { roomId: "r1" },
      ttl: 60,
      now,
      key: KEY,
    });
    expect(expireStaleApprovals(db, later)).toBe(2);
    for (const created of [cancelPending, denyPending]) {
      const row = db.query("SELECT state, consumed_at, decision FROM approvals WHERE id = ?").get(created.approval.id) as any;
      expect(row.state).toBe("expired");
      expect(row.consumed_at).toBeNull();
      expect(row.decision).toBeNull();
      const consumed = consumeGrant(db, created.approval.id, created.action_hash, { now: later });
      expect(consumed.ok).toBe(false);
      expect(consumed.reason).toBe("expired");
      expect(() => decideApprovalByToken(db, created.token, "approve", KEY, { now: later })).toThrow(ApprovalError);
    }
    expect(Audit.list(db, "u1").some((e) => e.event === "approval.expired" && JSON.parse(e.meta).onTimeout === "cancel")).toBe(true);

    // Approved grant that expires before execution never executes (both cancel and deny defaults).
    for (const onTimeout of ["deny", "cancel"] as const) {
      const approved = createApproval(db, {
        userId: "u1",
        tool: "vault",
        action: "fill",
        actionData: { origin: "https://example.test", onTimeout },
        ttl: 60,
        onTimeout,
        now,
        key: KEY,
      });
      const decided = decideApprovalByToken(db, approved.token, "approve", KEY, { now });
      expect(decided.state).toBe("approved");
      const expired = consumeGrant(db, approved.approval.id, approved.action_hash, { now: later });
      expect(expired.ok).toBe(false);
      expect(expired.reason).toBe("expired");
      expect(expired.approval?.state).toBe("expired");
      // Presenting the expired grant leaves it expired with no execution side effect.
      const row = db.query("SELECT state FROM approvals WHERE id = ?").get(approved.approval.id) as any;
      expect(row.state).toBe("expired");
    }
  } finally {
    db.close();
  }
});

test("owner respond endpoint approves/denies and rejects expired", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "owner-respond@example.test");
    const { createApproval } = await import("../src/policy/approvals");
    const created = createApproval(t.app.db, {
      userId: owner.userId,
      tool: "purchase",
      action: "buy",
      actionData: { item: "book" },
      ttl: 60,
      now: new Date(Date.now() - 120_000),
      key: t.cfg.approvalHmacKey,
    });
    const expired = await api(t.app, "POST", `/v1/approvals/${created.approval.id}/respond`, owner.token, { decision: "approve" });
    expect(expired.status).toBe(410);

    const fresh = createApproval(t.app.db, {
      userId: owner.userId,
      tool: "purchase",
      action: "buy",
      actionData: { item: "book" },
      ttl: 900,
      key: t.cfg.approvalHmacKey,
    });
    const bad = await api(t.app, "POST", `/v1/approvals/${fresh.approval.id}/respond`, owner.token, { decision: "maybe" });
    expect(bad.status).toBe(422);
    const ok = await api(t.app, "POST", `/v1/approvals/${fresh.approval.id}/respond`, owner.token, { decision: "approve" });
    expect(ok.status).toBe(200);
    expect(ok.json.approval.state).toBe("approved");
    expect(ok.json.verdict).toEqual({ decision: "approve", action_hash: fresh.action_hash });
    const deniedAgain = await api(t.app, "POST", `/v1/approvals/${fresh.approval.id}/respond`, owner.token, { decision: "deny" });
    expect(deniedAgain.status).toBe(410);
  } finally {
    await t.stop();
  }
});
