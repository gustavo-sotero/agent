import { expect, test } from "bun:test";
import { existsSync, mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { RETENTION_EXEMPTIONS, RETENTION_RULES, runRetention } from "../src/observability/retention";
import { sha256Hex } from "../src/shared/ids";
import { createMonitor } from "../src/monitors/state";
import { api, makeTestApp, registerUser } from "./helpers/app";

const DAY = 24 * 60 * 60 * 1000;

function setup() {
  const dir = mkdtempSync(join(tmpdir(), "retention-cleanup-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "u1@example.test",
    "x",
    "2020-01-01T00:00:00Z",
  );
  return { dir, db };
}

test("every sqlite_master table has a retention rule or documented exemption", () => {
  const { db } = setup();
  try {
    const tables = (
      db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name").all() as {
        name: string;
      }[]
    ).map((r) => r.name);
    expect(tables.length).toBeGreaterThan(30);
    const ruleTables = new Set(RETENTION_RULES.map((r) => r.table));
    const missing = tables.filter((table) => !ruleTables.has(table) && !(table in RETENTION_EXEMPTIONS));
    expect(missing).toEqual([]);
    for (const rule of RETENTION_RULES) {
      expect(rule.ttlDays).toBeGreaterThan(0);
      expect(rule.timeColumn.length).toBeGreaterThan(0);
    }
    // Tables called out by the audit must have explicit row TTLs, not just exemptions.
    for (const table of [
      "commands",
      "command_acks",
      "monitors",
      "share_links",
      "invites",
      "webhooks",
      "vault_origin_consents",
      "vault_issuer_consumed",
      "browser_sessions",
      "browser_profiles",
      "browser_input_grants",
    ]) {
      expect(ruleTables.has(table)).toBe(true);
    }
  } finally {
    db.close();
  }
});

test("retention purges old webhook large-body dirs and monitor workspaces", () => {
  const { dir, db } = setup();
  try {
    const now = new Date("2026-12-16T12:00:00Z");
    const oldIso = new Date(now.getTime() - 8 * DAY).toISOString();
    const newIso = new Date(now.getTime() - 1 * DAY).toISOString();
    db.query("INSERT INTO webhooks (id, user_id, name, enabled, created_at, updated_at) VALUES (?, 'u1', 'hook', 1, ?, ?)").run(
      "w-old",
      new Date(now.getTime() - 400 * DAY).toISOString(),
      new Date(now.getTime() - 400 * DAY).toISOString(),
    );
    db.query("INSERT INTO webhook_receipts (webhook_id, delivery_id, status, received_at) VALUES (?, ?, 'dispatched', ?)").run(
      "w-old",
      "delivery-old",
      oldIso,
    );
    db.query("INSERT INTO webhook_receipts (webhook_id, delivery_id, status, received_at) VALUES (?, ?, 'dispatched', ?)").run(
      "w-old",
      "delivery-new",
      newIso,
    );
    const oldBodyDir = join(dir, "files", "u1", `webhook-${sha256Hex("delivery-old").slice(0, 32)}`);
    const newBodyDir = join(dir, "files", "u1", `webhook-${sha256Hex("delivery-new").slice(0, 32)}`);
    mkdirSync(oldBodyDir, { recursive: true });
    mkdirSync(newBodyDir, { recursive: true });
    writeFileSync(join(oldBodyDir, "body.txt"), "old large body");
    writeFileSync(join(newBodyDir, "body.txt"), "new large body");

    db.query(
      `INSERT INTO monitors (id, user_id, name, kind, enabled, config_json, state_json, interval_seconds, next_run_at, created_at, updated_at)
       VALUES ('mon-old', 'u1', 'Old', 'script', 1, '{}', '{}', 900, NULL, ?, ?)`,
    ).run(new Date(now.getTime() - 400 * DAY).toISOString(), new Date(now.getTime() - 400 * DAY).toISOString());
    db.query(
      `INSERT INTO monitors (id, user_id, name, kind, enabled, config_json, state_json, interval_seconds, next_run_at, created_at, updated_at)
       VALUES ('mon-new', 'u1', 'New', 'script', 1, '{}', '{}', 900, NULL, ?, ?)`,
    ).run(now.toISOString(), now.toISOString());
    const oldMonitorDir = join(dir, "monitors", "mon-old");
    const orphanMonitorDir = join(dir, "monitors", "mon-orphan");
    const newMonitorDir = join(dir, "monitors", "mon-new");
    for (const d of [oldMonitorDir, orphanMonitorDir, newMonitorDir]) {
      mkdirSync(d, { recursive: true });
      writeFileSync(join(d, "state.txt"), "x");
    }

    const result = runRetention(db, { now, config: { dataDir: dir } });
    expect(result.failures).toEqual([]);
    expect(result.counts.webhook_receipts).toBe(1);
    expect(result.counts.monitors).toBe(1);
    expect(existsSync(oldBodyDir)).toBe(false);
    expect(existsSync(newBodyDir)).toBe(true);
    expect(existsSync(oldMonitorDir)).toBe(false);
    expect(existsSync(orphanMonitorDir)).toBe(false);
    expect(existsSync(newMonitorDir)).toBe(true);
    expect(db.query("SELECT delivery_id FROM webhook_receipts WHERE delivery_id = 'delivery-new'").get()).toBeTruthy();
    expect(db.query("SELECT id FROM monitors WHERE id = 'mon-new'").get()).toBeTruthy();
  } finally {
    db.close();
  }
});

test("deleting a webhook or monitor via API removes associated body/workspace dirs", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "cleanup-delete@example.test");
    const created = await api(t.app, "POST", "/v1/webhooks", user.token, { name: "Hook" });
    expect(created.status).toBe(201);
    const webhookId = created.json.webhook.id;
    const deliveryId = "delete-delivery-1";
    t.app.db
      .query("INSERT INTO webhook_receipts (webhook_id, delivery_id, status, received_at) VALUES (?, ?, 'dispatched', ?)")
      .run(webhookId, deliveryId, new Date().toISOString());
    const bodyDir = join(t.dir, "files", user.userId, `webhook-${sha256Hex(deliveryId).slice(0, 32)}`);
    mkdirSync(bodyDir, { recursive: true });
    writeFileSync(join(bodyDir, "body.txt"), "payload");
    expect((await api(t.app, "DELETE", `/v1/webhooks/${webhookId}`, user.token)).status).toBe(200);
    expect(existsSync(bodyDir)).toBe(false);

    const mon = createMonitor(
      t.app.db,
      user.userId,
      { name: "Watch", kind: "script", script: "console.log('{}')", intervalSeconds: 60 },
      new Date(),
    );
    const monDir = join(t.dir, "monitors", mon.id);
    mkdirSync(monDir, { recursive: true });
    writeFileSync(join(monDir, "output.txt"), "x");
    expect((await api(t.app, "DELETE", `/v1/monitors/${mon.id}`, user.token)).status).toBe(200);
    expect(existsSync(monDir)).toBe(false);
  } finally {
    await t.stop();
  }
});

test("meeting retention is per meeting: configured retentionDays > 30 is preserved, default 30 purges", () => {
  const { db } = setup();
  try {
    const now = new Date("2026-12-16T12:00:00Z");
    const old = new Date(now.getTime() - 45 * DAY).toISOString();
    const ts = now.toISOString();
    db.query(
      `INSERT INTO meetings (id, user_id, title, status, retention_days, created_at, updated_at)
       VALUES ('m-long', 'u1', 'Long retention', 'scheduled', 60, ?, ?), ('m-default', 'u1', 'Default retention', 'scheduled', 30, ?, ?)`,
    ).run(ts, ts, ts, ts);
    for (const meetingId of ["m-long", "m-default"]) {
      db.query(
        `INSERT INTO meeting_media (id, user_id, meeting_id, kind, consent_at, status, created_at, updated_at)
         VALUES (?, 'u1', ?, 'notes', ?, 'ready', ?, ?)`,
      ).run(`media-${meetingId}`, meetingId, old, old, old);
      db.query(
        `INSERT INTO meeting_transcripts (id, user_id, meeting_id, media_id, engine, text_ciphertext, created_at, updated_at)
         VALUES (?, 'u1', ?, ?, 'text', 'ciphertext', ?, ?)`,
      ).run(`tr-${meetingId}`, meetingId, `media-${meetingId}`, old, old);
      db.query(
        `INSERT INTO meeting_chunks (id, user_id, meeting_id, transcript_id, chunk_index, text_ciphertext, created_at)
         VALUES (?, 'u1', ?, ?, 0, 'ciphertext', ?)`,
      ).run(`chunk-${meetingId}`, meetingId, `tr-${meetingId}`, old);
      db.query(
        `INSERT INTO meeting_suggestions (id, user_id, meeting_id, kind, payload_ciphertext, created_at, updated_at)
         VALUES (?, 'u1', ?, 'task', 'ciphertext', ?, ?)`,
      ).run(`sug-${meetingId}`, meetingId, old, old);
    }
    const result = runRetention(db, { now });
    expect(result.failures).toEqual([]);
    const count = (table: string, meetingId: string) =>
      (db.query(`SELECT COUNT(*) AS n FROM ${table} WHERE meeting_id = ?`).get(meetingId) as any).n as number;
    for (const table of ["meeting_media", "meeting_transcripts", "meeting_chunks", "meeting_suggestions"]) {
      expect(count(table, "m-long")).toBe(1);
      expect(count(table, "m-default")).toBe(0);
    }
    // No global meeting_media rule remains in the static rule map.
    expect(RETENTION_RULES.some((r) => r.table.startsWith("meeting_"))).toBe(false);
  } finally {
    db.close();
  }
});
