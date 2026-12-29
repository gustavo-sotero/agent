import { expect, test } from "bun:test";
import { existsSync, mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { Metrics } from "../src/observability/metrics";
import { Audit } from "../src/observability/audit";
import { createLogger } from "../src/shared/log";
import { enqueueJob } from "../src/jobs/queue";
import { insertChange } from "../src/sync/changes";
import { RETENTION_RULES, purgeRule, runRetention, startRetentionLoop } from "../src/observability/retention";

const DAY = 24 * 60 * 60 * 1000;

function setup() {
  const dir = mkdtempSync(join(tmpdir(), "retention-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "u1@example.com",
    "$argon2id$fake",
    "2020-01-01T00:00:00Z",
  );
  return db;
}

test("retention rules cover the required TTLs", () => {
  const byTable = Object.fromEntries(RETENTION_RULES.map((r) => [r.table, r.ttlDays]));
  expect(byTable.sync_changes).toBe(30);
  expect(byTable.jobs).toBe(90);
  expect(byTable.webhook_receipts).toBe(7);
  expect(byTable.audit).toBe(400);
  expect(byTable.usage).toBe(730);
  expect(byTable.mail_messages).toBe(180);
  expect(byTable.approvals).toBe(400);
});

test("retention purges only rows older than each TTL, logs counts and records metrics/audit", () => {
  const db = setup();
  const now = new Date("2026-12-16T12:00:00Z");
  const old = (days: number) => new Date(now.getTime() - days * DAY);
  try {
    // sync_changes: 30d
    insertChange(db, "u1", { entity: "note", id: "old-sync", deleted: false, stamp: now.toISOString(), payload: {} }, old(31));
    insertChange(db, "u1", { entity: "note", id: "new-sync", deleted: false, stamp: now.toISOString(), payload: {} }, old(29));
    // jobs: 90d
    enqueueJob(db, { userId: "u1", kind: "script", idempotencyKey: "old-job", now: old(91) });
    enqueueJob(db, { userId: "u1", kind: "script", idempotencyKey: "new-job", now: old(89) });
    // webhook_receipts: 7d
    db.query("INSERT INTO webhooks (id, user_id, name, enabled, created_at, updated_at) VALUES (?, ?, ?, 1, ?, ?)").run(
      "w1",
      "u1",
      "hook",
      old(200).toISOString(),
      old(200).toISOString(),
    );
    db.query(
      "INSERT INTO webhook_receipts (webhook_id, delivery_id, status, received_at) VALUES (?, ?, ?, ?)",
    ).run("w1", "old-delivery", "ok", old(8).toISOString());
    db.query(
      "INSERT INTO webhook_receipts (webhook_id, delivery_id, status, received_at) VALUES (?, ?, ?, ?)",
    ).run("w1", "new-delivery", "ok", old(6).toISOString());
    // audit: 400d
    Audit.record(db, { userId: "u1", event: "old.audit" }, old(401));
    Audit.record(db, { userId: "u1", event: "new.audit" }, old(399));
    // usage: 24 months (~730d)
    db.query("INSERT INTO usage (user_id, kind, quantity, day, meta, created_at) VALUES (?, ?, 1, ?, NULL, ?)").run(
      "u1",
      "old.usage",
      old(800).toISOString().slice(0, 10),
      old(800).toISOString(),
    );
    db.query("INSERT INTO usage (user_id, kind, quantity, day, meta, created_at) VALUES (?, ?, 1, ?, NULL, ?)").run(
      "u1",
      "new.usage",
      old(700).toISOString().slice(0, 10),
      old(700).toISOString(),
    );
    // mail_messages 180d (migration 006 creates the table; keep legacy fallback for isolated schemas).
    const mailTableInfo = db.query("PRAGMA table_info(mail_messages)").all() as { name: string }[];
    if (mailTableInfo.length === 0) {
      db.exec("CREATE TABLE mail_messages (id TEXT PRIMARY KEY, user_id TEXT, created_at TEXT NOT NULL)");
      db.query("INSERT INTO mail_messages (id, user_id, created_at) VALUES (?, ?, ?)").run("old-mail", "u1", old(200).toISOString());
      db.query("INSERT INTO mail_messages (id, user_id, created_at) VALUES (?, ?, ?)").run("new-mail", "u1", old(100).toISOString());
    } else {
      db.query("INSERT INTO mail_threads (id, user_id, subject, created_at, updated_at) VALUES (?, ?, ?, ?, ?)").run(
        "thr-retention",
        "u1",
        "Retention",
        old(200).toISOString(),
        old(100).toISOString(),
      );
      db.query(
        "INSERT INTO mail_messages (id, user_id, thread_id, message_id, subject, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
      ).run("old-mail", "u1", "thr-retention", "old-mail", "old", old(200).toISOString(), old(200).toISOString());
      db.query(
        "INSERT INTO mail_messages (id, user_id, thread_id, message_id, subject, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
      ).run("new-mail", "u1", "thr-retention", "new-mail", "new", old(100).toISOString(), old(100).toISOString());
    }

    const logLines: string[] = [];
    const logger = createLogger({ sink: (line) => logLines.push(line), service: "test", level: "info" });
    const metrics = new Metrics();
    const result = runRetention(db, { now, metrics, logger });
    expect(result.failures).toEqual([]);
    expect(result.counts.sync_changes).toBe(1);
    expect(result.counts.jobs).toBe(1);
    expect(result.counts.webhook_receipts).toBe(1);
    expect(result.counts.audit).toBe(1);
    expect(result.counts.usage).toBe(1);
    expect(result.counts.mail_messages).toBe(1);
    expect(result.total).toBe(6);

    // Old rows are gone, new rows remain.
    expect(db.query("SELECT id FROM sync_changes WHERE id = 'old-sync'").get()).toBeNull();
    expect(db.query("SELECT id FROM sync_changes WHERE id = 'new-sync'").get()).toBeTruthy();
    expect(db.query("SELECT id FROM jobs WHERE idempotency_key = 'old-job'").get()).toBeNull();
    expect(db.query("SELECT id FROM jobs WHERE idempotency_key = 'new-job'").get()).toBeTruthy();
    expect(db.query("SELECT delivery_id FROM webhook_receipts WHERE delivery_id = 'old-delivery'").get()).toBeNull();
    expect(db.query("SELECT delivery_id FROM webhook_receipts WHERE delivery_id = 'new-delivery'").get()).toBeTruthy();
    expect(db.query("SELECT event FROM audit WHERE event = 'old.audit'").get()).toBeNull();
    expect(db.query("SELECT event FROM audit WHERE event = 'new.audit'").get()).toBeTruthy();
    expect(db.query("SELECT kind FROM usage WHERE kind = 'old.usage'").get()).toBeNull();
    expect(db.query("SELECT kind FROM usage WHERE kind = 'new.usage'").get()).toBeTruthy();
    expect(db.query("SELECT id FROM mail_messages WHERE id = 'old-mail'").get()).toBeNull();
    expect(db.query("SELECT id FROM mail_messages WHERE id = 'new-mail'").get()).toBeTruthy();

    expect(Audit.list(db).map((e) => e.event)).toContain("retention.purge");
    const text = metrics.render();
    expect(text).toContain("retention_runs_total");
    expect(text).toMatch(/retention_purged_rows_total\{[^}]*table="sync_changes"[^}]*\} 1/);
    expect(text).toMatch(/retention_purged_rows_total\{[^}]*table="mail_messages"[^}]*\} 1/);
    expect(logLines.join("\n")).toContain("retention purge completed");
    const kv = db.query("SELECT value FROM kv_state WHERE key = 'retention.last_purge'").get() as any;
    expect(JSON.parse(kv.value).total).toBe(6);
  } finally {
    db.close();
  }
});

test("purge batches in transactions, skips missing tables and validates identifiers", () => {
  const db = setup();
  const now = new Date("2026-12-16T12:00:00Z");
  try {
    const old = new Date(now.getTime() - 40 * DAY).toISOString();
    for (let i = 0; i < 7; i++) {
      db.query("INSERT INTO sync_changes (user_id, entity, id, deleted, stamp, payload, created_at) VALUES (?, ?, ?, 0, ?, '{}', ?)").run(
        "u1",
        "note",
        `bulk-${i}`,
        old,
        old,
      );
    }
    const deleted = purgeRule(db, { table: "sync_changes", timeColumn: "created_at", ttlDays: 30 }, now, 2);
    expect(deleted).toBe(7);
    expect((db.query("SELECT COUNT(*) AS n FROM sync_changes").get() as any).n).toBe(0);

    const metrics = new Metrics();
    const result = runRetention(db, {
      now,
      metrics,
      rules: [
        { table: "does_not_exist", timeColumn: "created_at", ttlDays: 1 },
        { table: "approvals", timeColumn: "created_at", ttlDays: 400 },
      ],
    });
    expect(result.failures).toEqual([]);
    expect(result.counts).toEqual({ does_not_exist: 0, approvals: 0 });
    expect(() => purgeRule(db, { table: "x; DROP TABLE users", timeColumn: "created_at", ttlDays: 1 }, now)).toThrow(
      /invalid retention rule/i,
    );
  } finally {
    db.close();
  }
});

test("auxiliary retention purges expired/consumed terminal rows and keeps live user/session data", () => {
  const dir = mkdtempSync(join(tmpdir(), "retention-aux-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  const now = new Date("2026-12-16T12:00:00Z");
  const old = (days: number) => new Date(now.getTime() - days * DAY).toISOString();
  const future = new Date(now.getTime() + 30 * DAY).toISOString();
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "u1@example.com",
    "x",
    old(500),
  );
  try {
    // commands: terminal/done and stale pending purged; live pending and fresh terminal retained.
    const insertCommand = db.query(
      `INSERT INTO commands (id, user_id, command_id, due_at, expires_at, payload_json, state, created_at, updated_at, ended_at)
       VALUES (?, 'u1', ?, ?, ?, '{}', ?, ?, ?, ?)`,
    );
    insertCommand.run("c_old_done", "cmd-old-done", old(45), old(44), "done", old(45), old(40), old(40));
    insertCommand.run("c_old_pending", "cmd-old-pending", old(70), old(45), "pending", old(70), old(70), null);
    insertCommand.run("c_recent_done", "cmd-recent-done", old(15), old(14), "done", old(15), old(15), old(15));
    insertCommand.run("c_live_pending", "cmd-live-pending", now.toISOString(), future, "pending", now.toISOString(), now.toISOString(), null);
    // command_acks: old ack purged, recent ack kept.
    db.query("INSERT INTO command_acks (user_id, command_id, state, acked_at) VALUES ('u1', 'cmd-old-done', 'done', ?)").run(old(40));
    db.query("INSERT INTO command_acks (user_id, command_id, state, acked_at) VALUES ('u1', 'cmd-recent-done', 'done', ?)").run(old(10));
    // invites: expired/used old purged; active future invite kept.
    const inv = db.query("INSERT INTO invites (id, user_id, token_hash, expires_at, used_at, created_at) VALUES (?, 'u1', ?, ?, ?, ?)");
    inv.run("inv_old", "th_inv_old", old(2), null, old(2));
    inv.run("inv_used", "th_inv_used", old(2), old(2), old(2));
    inv.run("inv_live", "th_inv_live", future, null, now.toISOString());
    // share_links: expired/revoked old purged; live link kept.
    const share = db.query(
      `INSERT INTO share_links (id, user_id, kind, content, share_token_hash, expires_at, revoked_at, created_at, updated_at)
       VALUES (?, 'u1', 'page', 'content', ?, ?, ?, ?, ?)`,
    );
    share.run("sh_expired", "hash_expired", old(40), null, old(80), old(40));
    share.run("sh_revoked", "hash_revoked", future, old(40), old(40), now.toISOString());
    share.run("sh_live", "hash_live", future, null, now.toISOString(), now.toISOString());
    // app_data_snapshots: expired old purged; live kept.
    const snap = db.query("INSERT INTO app_data_snapshots (id, user_id, kind, payload_json, expires_at, created_at) VALUES (?, 'u1', 'tasks', '{}', ?, ?)");
    snap.run("snap_old", old(5), old(10));
    snap.run("snap_live", future, now.toISOString());
    // browser_sessions: revoked and expired-active old rows + profile dir purged; live kept.
    const bs = db.query(
      `INSERT INTO browser_sessions (id, user_id, site, origin, status, ttl_seconds, expires_at, created_at, updated_at)
       VALUES (?, 'u1', 'https://example.test', 'https://example.test', ?, 3600, ?, ?, ?)`,
    );
    bs.run("bs_old_revoked", "revoked", future, old(80), old(40));
    bs.run("bs_old_expired", "active", old(40), old(80), old(80));
    bs.run("bs_live", "active", future, now.toISOString(), now.toISOString());
    db.query("INSERT INTO browser_profiles (session_id, user_id, ciphertext, nonce, updated_at) VALUES ('bs_old_revoked', 'u1', 'ct', 'n', ?), ('bs_live', 'u1', 'ct', 'n', ?)").run(old(40), now.toISOString());
    const profileDir = join(dir, "browser-profiles", "u1", "bs_old_revoked");
    mkdirSync(profileDir, { recursive: true });
    writeFileSync(join(profileDir, "profile.enc"), "ciphertext");
    // browser_input_grants + vault grants: expired old purged; live kept.
    db.query(
      `INSERT INTO browser_input_grants (id, user_id, device_id, session_id, state, expires_at, created_at, updated_at)
       VALUES ('big_old', 'u1', 'd1', 'bs_live', 'released', ?, ?, ?), ('big_live', 'u1', 'd1', 'bs_live', 'active', ?, ?, ?)`,
    ).run(old(2), old(2), old(2), future, now.toISOString(), now.toISOString());
    const vfg = db.query(
      `INSERT INTO vault_fill_grants (id, user_id, device_id, browser_session_id, origin, selector, ttl_seconds, kind,
         biometric_at, consent_at, state, expires_at, created_at, updated_at)
       VALUES (?, 'u1', 'd1', 'bs_live', 'https://example.test', '#pwd', 60, 'login', ?, ?, 'approved', ?, ?, ?)`,
    );
    vfg.run("vfg_old", old(2), old(2), old(2), old(2), old(2));
    vfg.run("vfg_live", now.toISOString(), now.toISOString(), future, now.toISOString(), now.toISOString());
    db.query("INSERT INTO vault_origin_consents (user_id, origin, consented_at) VALUES ('u1', 'https://example.test', ?)").run(now.toISOString());
    // oauth pending state old purged; live state kept.
    db.query(
      `INSERT INTO oauth_states (id, user_id, provider, state_hash, verifier_ciphertext, redirect_uri, expires_at, created_at)
       VALUES (?, 'u1', 'fake', ?, 'ct', 'https://agent.example.test/v1/oauth/callback', ?, ?)`,
    ).run("ost_old", "osh_old", old(2), old(2));
    db.query(
      `INSERT INTO oauth_states (id, user_id, provider, state_hash, verifier_ciphertext, redirect_uri, expires_at, created_at)
       VALUES (?, 'u1', 'fake', ?, 'ct', 'https://agent.example.test/v1/oauth/callback', ?, ?)`,
    ).run("ost_live", "osh_live", future, now.toISOString());
    // Live user pages have no expiry and must not be deleted.
    db.query("INSERT INTO pages (id, user_id, title, markdown, created_at, updated_at) VALUES ('page_live', 'u1', 'Notes', 'keep me', ?, ?)").run(
      old(500),
      old(500),
    );

    const result = runRetention(db, { now });
    expect(result.failures).toEqual([]);
    expect((result.counts.commands ?? 0)).toBe(2);
    expect((result.counts.command_acks ?? 0)).toBe(1);
    expect((result.counts.invites ?? 0)).toBe(2);
    expect((result.counts.share_links ?? 0)).toBe(2);
    expect((result.counts.app_data_snapshots ?? 0)).toBe(1);
    expect((result.counts.browser_sessions ?? 0)).toBe(2);
    expect((result.counts.browser_input_grants ?? 0)).toBe(1);
    expect((result.counts.vault_fill_grants ?? 0)).toBe(1);
    expect((result.counts.oauth_states ?? 0)).toBe(1);

    const idsLeft = (table: string) => (db.query(`SELECT id FROM ${table} ORDER BY id`).all() as any[]).map((r) => r.id);
    expect(idsLeft("commands")).toEqual(["c_live_pending", "c_recent_done"]);
    expect((db.query("SELECT command_id FROM command_acks ORDER BY command_id").all() as any[]).map((r) => r.command_id)).toEqual([
      "cmd-recent-done",
    ]);
    expect(idsLeft("invites")).toEqual(["inv_live"]);
    expect(idsLeft("share_links")).toEqual(["sh_live"]);
    expect(idsLeft("app_data_snapshots")).toEqual(["snap_live"]);
    expect(idsLeft("browser_sessions")).toEqual(["bs_live"]);
    expect(idsLeft("browser_input_grants")).toEqual(["big_live"]);
    expect(idsLeft("vault_fill_grants")).toEqual(["vfg_live"]);
    expect(idsLeft("oauth_states")).toEqual(["ost_live"]);
    expect(idsLeft("pages")).toEqual(["page_live"]);
    expect(db.query("SELECT 1 AS ok FROM vault_origin_consents WHERE user_id = 'u1' AND origin = 'https://example.test'").get()).toBeTruthy();
    expect(db.query("SELECT 1 AS ok FROM browser_profiles WHERE session_id = 'bs_old_revoked'").get()).toBeNull();
    expect(db.query("SELECT 1 AS ok FROM browser_profiles WHERE session_id = 'bs_live'").get()).toBeTruthy();
    expect(existsSync(profileDir)).toBe(false);
  } finally {
    db.close();
  }
});

test("startRetentionLoop exposes runNow and stops cleanly", () => {
  const db = setup();
  try {
    const metrics = new Metrics();
    const loop = startRetentionLoop(db, { intervalMs: 60_000, metrics, now: () => new Date("2026-12-16T12:00:00Z") });
    const result = loop.runNow();
    expect(result.total).toBe(0);
    expect(metrics.render()).toContain("retention_runs_total");
    loop.stop();
  } finally {
    db.close();
  }
});
