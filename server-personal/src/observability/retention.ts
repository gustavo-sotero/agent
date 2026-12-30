import type { Database } from "bun:sqlite";
import type { Logger } from "../shared/log";
import type { Metrics } from "./metrics";
import { Audit } from "./audit";
import { withTransaction } from "../db/Db";
import { sha256Hex } from "../shared/ids";

export interface RetentionRule {
  table: string;
  timeColumn: string;
  ttlDays: number;
  /** Static SQL predicate (code constant only) to restrict purge to terminal/expired rows. */
  where?: string;
}

/** Extensible retention map (VPS §13). Tables that do not exist yet are skipped. */
export const RETENTION_RULES: RetentionRule[] = [
  { table: "sync_changes", timeColumn: "created_at", ttlDays: 30 },
  { table: "jobs", timeColumn: "created_at", ttlDays: 90 },
  { table: "webhook_receipts", timeColumn: "received_at", ttlDays: 7 },
  { table: "audit", timeColumn: "created_at", ttlDays: 400 },
  { table: "usage", timeColumn: "created_at", ttlDays: 730 },
  // Revision 2 tables added as phases land (skipped until the table/column exists).
  { table: "mail_messages", timeColumn: "created_at", ttlDays: 180 },
  { table: "mail_inbound_messages", timeColumn: "created_at", ttlDays: 180 },
  { table: "watch_evidence", timeColumn: "captured_at", ttlDays: 90 },
  { table: "receipts", timeColumn: "created_at", ttlDays: 730 },
  { table: "subscriptions", timeColumn: "created_at", ttlDays: 730 },
  { table: "obligations", timeColumn: "created_at", ttlDays: 730 },
  { table: "room_messages", timeColumn: "created_at", ttlDays: 90 },
  { table: "mcp_requests", timeColumn: "created_at", ttlDays: 30 },
  { table: "approvals", timeColumn: "created_at", ttlDays: 400 },
  // Meeting media/transcript/chunk/suggestion retention is owned per meeting via
  // meetings.retention_days (default 30, configurable) and purged by purgeExpiredMeetingData.
  { table: "mail_drafts", timeColumn: "created_at", ttlDays: 180 },
  { table: "sync_push_idempotency", timeColumn: "created_at", ttlDays: 30 },
  { table: "library_upload_idempotency", timeColumn: "created_at", ttlDays: 30 },
  { table: "oauth_states", timeColumn: "created_at", ttlDays: 1 },
  // Auxiliary expiring/sensitive tables: only terminal or already-expired rows are purged;
  // live pending/locked rows stay untouched.
  { table: "commands", timeColumn: "updated_at", ttlDays: 30, where: "state IN ('done','failed','expired')" },
  { table: "commands", timeColumn: "expires_at", ttlDays: 30, where: "state = 'pending'" },
  { table: "command_acks", timeColumn: "acked_at", ttlDays: 30 },
  { table: "invites", timeColumn: "expires_at", ttlDays: 1 },
  { table: "invites", timeColumn: "used_at", ttlDays: 1 },
  { table: "share_links", timeColumn: "expires_at", ttlDays: 30 },
  { table: "share_links", timeColumn: "revoked_at", ttlDays: 30 },
  { table: "app_data_snapshots", timeColumn: "expires_at", ttlDays: 1 },
  { table: "browser_sessions", timeColumn: "updated_at", ttlDays: 30, where: "status IN ('expired','revoked')" },
  { table: "browser_sessions", timeColumn: "expires_at", ttlDays: 30, where: "status IN ('expired','revoked') AND expires_at IS NOT NULL" },
  { table: "browser_sessions", timeColumn: "expires_at", ttlDays: 30, where: "status = 'active' AND expires_at IS NOT NULL" },
  { table: "browser_input_grants", timeColumn: "expires_at", ttlDays: 1 },
  { table: "vault_fill_grants", timeColumn: "expires_at", ttlDays: 1 },
  { table: "oauth_states", timeColumn: "expires_at", ttlDays: 1 },
  { table: "library_shares", timeColumn: "updated_at", ttlDays: 365 },
  { table: "webhooks", timeColumn: "created_at", ttlDays: 730 },
  { table: "monitors", timeColumn: "created_at", ttlDays: 365 },
  { table: "vault_origin_consents", timeColumn: "consented_at", ttlDays: 730 },
  { table: "vault_issuer_consumed", timeColumn: "created_at", ttlDays: 730 },
  { table: "browser_profiles", timeColumn: "updated_at", ttlDays: 30 },
  { table: "schedule_runs", timeColumn: "created_at", ttlDays: 90 },
  { table: "mail_threads", timeColumn: "updated_at", ttlDays: 180 },
];

/**
 * Explicit dispositions for tables without a row TTL. The retention coverage test
 * enumerates sqlite_master and requires every table to appear either in RETENTION_RULES
 * or here with a documented reason.
 */
export const RETENTION_EXEMPTIONS: Record<string, string> = {
  users: "account identity; removed only through explicit account lifecycle",
  devices: "auth/device registry; revocation is tracked explicitly, not time-pruned",
  policies: "live per-user policy config overwritten in place",
  user_flags: "live kill-switch flags mutated by pause/resume",
  kv_state: "internal status/retention bookkeeping overwritten in place",
  schedules: "live scheduler config mirrored from routines",
  routines: "user routine definitions with explicit delete tombstone",
  files: "user file metadata; DELETE /v1/files removes row + blob",
  pages: "user-owned pages; explicit DELETE route",
  vault_items: "encrypted user vault entries; explicit DELETE route",
  mail_identities: "mail identity configuration",
  mail_owners: "verified owner allowlist configuration",
  mail_aliases: "mail alias configuration",
  library_items: "user library content; explicit delete/purge-by-origin cleans chunks/derivatives/shares",
  library_chunks: "derived rows cascade from library_items deletion",
  library_derivatives: "derived rows cascade from library_items deletion",
  library_chunks_fts: "FTS5 virtual index maintained with library_items deletion",
  library_chunks_fts_config: "FTS5 shadow table for library_chunks_fts",
  library_chunks_fts_content: "FTS5 shadow table for library_chunks_fts",
  library_chunks_fts_data: "FTS5 shadow table for library_chunks_fts",
  library_chunks_fts_docsize: "FTS5 shadow table for library_chunks_fts",
  library_chunks_fts_idx: "FTS5 shadow table for library_chunks_fts",
  connections: "OAuth provider connections; explicit revoke/delete route",
  mcp_clients: "MCP client config; explicit delete route",
  mcp_tokens: "MCP bearer tokens; explicit revoke route",
  watch_topics: "live sentinel topic config; explicit delete route",
  meetings: "meeting metadata; retention hook purges media/transcripts/chunks/suggestions per retention_days",
  meeting_media: "per-meeting retention_days (default 30); purged by purgeExpiredMeetingData hook",
  meeting_transcripts: "per-meeting retention_days (default 30); purged by purgeExpiredMeetingData hook",
  meeting_chunks: "per-meeting retention_days (default 30); purged by purgeExpiredMeetingData hook",
  meeting_suggestions: "per-meeting retention_days (default 30); purged by purgeExpiredMeetingData hook",
  rooms: "live room state; explicit close/delete lifecycle",
  room_agents: "room child rows cascade from rooms deletion",
  room_tasks: "room child rows cascade from rooms deletion",
  room_shared_files: "room child rows cascade from rooms deletion",
  room_agent_memory: "room child rows cascade from rooms deletion",
  schema_version: "migration ledger; never pruned",
};

const IDENT_RE = /^[A-Za-z_][A-Za-z0-9_]*$/;

export function retentionCutoffIso(rule: RetentionRule, now: Date): string {
  return new Date(now.getTime() - rule.ttlDays * 24 * 60 * 60 * 1000).toISOString();
}

function tableColumns(db: Database, table: string): string[] | null {
  if (!IDENT_RE.test(table)) return null;
  const exists = db
    .query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = ?")
    .get(table) as { name: string } | null;
  if (!exists) return null;
  const rows = db.query(`PRAGMA table_info(${table})`).all() as { name: string }[];
  return rows.map((r) => r.name);
}

export function purgeRule(
  db: Database,
  rule: RetentionRule,
  now: Date = new Date(),
  batchSize = 500,
): number {
  if (!IDENT_RE.test(rule.table) || !IDENT_RE.test(rule.timeColumn)) {
    throw new Error("invalid retention rule identifiers");
  }
  if (rule.where !== undefined && (!rule.where.trim() || /[;\0]|--|\/\*/.test(rule.where))) {
    throw new Error("invalid retention rule filter");
  }
  const columns = tableColumns(db, rule.table);
  if (!columns || !columns.includes(rule.timeColumn)) return 0;
  const cutoff = retentionCutoffIso(rule, now);
  const whereSql = rule.where ? ` AND (${rule.where})` : "";
  const limit = Math.max(1, Math.min(Math.trunc(batchSize), 5000));
  let total = 0;
  while (true) {
    const deleted = withTransaction(db, () => {
      const res = db
        .query(
          `DELETE FROM ${rule.table} WHERE rowid IN (
             SELECT rowid FROM ${rule.table} WHERE ${rule.timeColumn} < ?${whereSql} ORDER BY rowid ASC LIMIT ?
           )`,
        )
        .run(cutoff, limit);
      return res.changes;
    });
    total += deleted;
    if (deleted < limit) break;
  }
  return total;
}

export interface RetentionResult {
  at: string;
  counts: Record<string, number>;
  total: number;
  failures: { table: string; error: string }[];
}

function resolveDataDir(db: Database, config?: any): string | undefined {
  if (typeof config?.dataDir === "string" && config.dataDir) return config.dataDir;
  const filename = (db as any).filename;
  if (typeof filename === "string" && filename !== ":memory:") return filename.replace(/[\\/][^\\/]*$/, "");
  return undefined;
}

function safeRemoveFile(dataDir: string | undefined, relPath: string | null | undefined): boolean {
  if (!dataDir || !relPath) return false;
  try {
    const { resolveConfined } = require("../security/paths");
    const { unlinkSync, existsSync } = require("node:fs");
    const abs = resolveConfined(dataDir, relPath);
    if (!existsSync(abs)) return false;
    unlinkSync(abs);
    return true;
  } catch {
    return false;
  }
}

function safeRemoveDir(dataDir: string | undefined, relPath: string): boolean {
  if (!dataDir) return false;
  try {
    const { resolveConfined } = require("../security/paths");
    const { rmSync, existsSync } = require("node:fs");
    const abs = resolveConfined(dataDir, relPath);
    if (!existsSync(abs)) return false;
    rmSync(abs, { recursive: true, force: true });
    return true;
  } catch {
    return false;
  }
}

/** Removes large webhook body directories for deleted deliveries of one user. */
export function cleanupWebhookPayloadFiles(dataDir: string | undefined, userId: string, deliveryIds: string[]): number {
  if (!dataDir || deliveryIds.length === 0) return 0;
  const userKey = /^[A-Za-z0-9_-]{1,128}$/.test(userId) ? userId : sha256Hex(userId).slice(0, 32);
  let removed = 0;
  for (const deliveryId of deliveryIds) {
    const deliveryKey = sha256Hex(deliveryId).slice(0, 32);
    if (safeRemoveDir(dataDir, `files/${userKey}/webhook-${deliveryKey}`)) removed += 1;
  }
  return removed;
}

/** Removes a monitor's persistent workspace directory (${DATA_DIR}/monitors/<safeId>). */
export function cleanupMonitorWorkspace(dataDir: string | undefined, monitorId: string): boolean {
  if (!dataDir || !monitorId) return false;
  const safeId = monitorId.replace(/[^A-Za-z0-9_-]/g, "_");
  return safeRemoveDir(dataDir, `monitors/${safeId}`);
}

/** Removes files/blobs/derivatives associated with rows about to be purged by a rule. */
function cleanupDerivativesForRule(
  db: Database,
  rule: RetentionRule,
  now: Date,
  opts: { dataDir?: string; config?: any; metrics?: Metrics },
): { files: number; derivatives: number } {
  let files = 0;
  let derivatives = 0;
  const cutoff = retentionCutoffIso(rule, now);
  const dataDir = opts.dataDir;
  try {
    if (rule.table === "jobs") {
      const rows = db.query("SELECT id FROM jobs WHERE created_at < ?").all(cutoff) as { id: string }[];
      for (const row of rows) {
        if (safeRemoveDir(dataDir, `workspaces/${row.id}`)) files += 1;
      }
    } else if (rule.table === "mail_messages") {
      const rows = db.query("SELECT * FROM mail_messages WHERE created_at < ?").all(cutoff) as any[];
      const { deleteFile } = require("../files/store");
      const { deleteLibraryItem } = require("../library/retention");
      const { forgetGuardianBySource } = require("../guardian/confirm");
      const stubConfig = opts.config ?? (dataDir ? { dataDir } : null);
      for (const msg of rows) {
        let attachments: any[] = [];
        try {
          attachments = JSON.parse(msg.attachments_json ?? "[]");
        } catch {
          attachments = [];
        }
        if (Array.isArray(attachments)) {
          for (const att of attachments) {
            if (!att || typeof att !== "object") continue;
            if (typeof att.fileId === "string" && att.fileId) {
              try {
                if (deleteFile(db, msg.user_id, att.fileId, dataDir, { now })) files += 1;
              } catch {
                // ignore
              }
            }
            if (typeof att.libraryItemId === "string" && att.libraryItemId && stubConfig) {
              try {
                const res = deleteLibraryItem(db, stubConfig, msg.user_id, att.libraryItemId, { now });
                if (res.deleted) derivatives += 1;
              } catch {
                // ignore
              }
            }
          }
        }
        try {
          forgetGuardianBySource(db, msg.user_id, "mail", msg.id, now);
        } catch {
          // ignore
        }
        try {
          const inbound = db.query("SELECT * FROM mail_inbound_messages WHERE user_id = ? AND message_id = ?").all(msg.user_id, msg.message_id) as any[];
          for (const inb of inbound) {
            if (inb.body_file && safeRemoveFile(dataDir, inb.body_file)) files += 1;
            db.query("DELETE FROM mail_inbound_messages WHERE id = ?").run(inb.id);
          }
        } catch {
          // ignore
        }
      }
    } else if (rule.table === "mail_inbound_messages") {
      const rows = db.query("SELECT body_file FROM mail_inbound_messages WHERE created_at < ?").all(cutoff) as any[];
      for (const row of rows) {
        if (row.body_file && safeRemoveFile(dataDir, row.body_file)) files += 1;
      }
    } else if (rule.table === "watch_evidence") {
      const rows = db.query("SELECT snapshot_path FROM watch_evidence WHERE captured_at < ?").all(cutoff) as any[];
      for (const row of rows) {
        if (row.snapshot_path && safeRemoveFile(dataDir, row.snapshot_path)) files += 1;
      }
    } else if (rule.table === "receipts") {
      const rows = db.query("SELECT id FROM receipts WHERE issued_at < ?").all(cutoff) as { id: string }[];
      for (const row of rows) {
        derivatives += db.query("DELETE FROM subscriptions WHERE receipt_id = ?").run(row.id).changes;
        derivatives += db.query("DELETE FROM obligations WHERE receipt_id = ?").run(row.id).changes;
      }
    } else if (rule.table === "subscriptions") {
      const rows = db.query("SELECT id FROM subscriptions WHERE renewal_at < ?").all(cutoff) as { id: string }[];
      for (const row of rows) {
        derivatives += db.query("DELETE FROM obligations WHERE subscription_id = ?").run(row.id).changes;
      }
    } else if (rule.table === "obligations") {
      const rows = db.query("SELECT id FROM obligations WHERE due_at < ?").all(cutoff) as { id: string }[];
      for (const row of rows) {
        derivatives += db.query("DELETE FROM sync_changes WHERE entity = 'obligation' AND id = ?").run(row.id).changes;
      }
    } else if (rule.table === "mail_drafts") {
      // draft rows carry ciphertext only; nothing external to remove
    } else if (rule.table === "webhook_receipts") {
      const rows = db
        .query(
          `SELECT r.delivery_id, w.user_id FROM webhook_receipts r JOIN webhooks w ON w.id = r.webhook_id
           WHERE r.received_at < ?`,
        )
        .all(cutoff) as any[];
      for (const row of rows) {
        if (!row?.user_id || !row?.delivery_id) continue;
        const userKey = /^[A-Za-z0-9_-]{1,128}$/.test(row.user_id) ? row.user_id : sha256Hex(row.user_id).slice(0, 32);
        const deliveryKey = sha256Hex(row.delivery_id).slice(0, 32);
        if (safeRemoveDir(dataDir, `files/${userKey}/webhook-${deliveryKey}`)) files += 1;
      }
    } else if (rule.table === "webhooks") {
      const webhooks = db.query("SELECT id, user_id FROM webhooks WHERE created_at < ?").all(cutoff) as { id: string; user_id: string }[];
      for (const wh of webhooks) {
        const receipts = db.query("SELECT delivery_id FROM webhook_receipts WHERE webhook_id = ?").all(wh.id) as { delivery_id: string }[];
        const userKey = /^[A-Za-z0-9_-]{1,128}$/.test(wh.user_id) ? wh.user_id : sha256Hex(wh.user_id).slice(0, 32);
        for (const receipt of receipts) {
          const deliveryKey = sha256Hex(receipt.delivery_id).slice(0, 32);
          if (safeRemoveDir(dataDir, `files/${userKey}/webhook-${deliveryKey}`)) files += 1;
        }
        derivatives += db.query("DELETE FROM webhook_receipts WHERE webhook_id = ?").run(wh.id).changes;
      }
    } else if (rule.table === "monitors") {
      const rows = db.query("SELECT id FROM monitors WHERE created_at < ?").all(cutoff) as { id: string }[];
      for (const row of rows) cleanupMonitorWorkspace(dataDir, row.id);
    } else if (rule.table === "browser_sessions") {
      const whereSql = rule.where ? ` AND (${rule.where})` : "";
      const rows = db
        .query(`SELECT id, user_id FROM browser_sessions WHERE ${rule.timeColumn} < ?${whereSql}`)
        .all(cutoff) as { id: string; user_id: string }[];
      for (const row of rows) {
        const safeUser = /^[A-Za-z0-9_-]{1,128}$/.test(row.user_id)
          ? row.user_id
          : require("../shared/ids").sha256Hex(row.user_id).slice(0, 32);
        if (safeRemoveDir(dataDir, `browser-profiles/${safeUser}/${row.id}`)) files += 1;
      }
    } else if (rule.table === "browser_profiles") {
      const rows = db.query("SELECT session_id, user_id FROM browser_profiles WHERE updated_at < ?").all(cutoff) as {
        session_id: string;
        user_id: string;
      }[];
      for (const row of rows) {
        const safeUser = /^[A-Za-z0-9_-]{1,128}$/.test(row.user_id)
          ? row.user_id
          : sha256Hex(row.user_id).slice(0, 32);
        if (safeRemoveDir(dataDir, `browser-profiles/${safeUser}/${row.session_id}`)) files += 1;
      }
    }
  } catch {
    // derivative cleanup must not block primary row purge
  }
  return { files, derivatives };
}

export function runRetention(
  db: Database,
  opts: {
    now?: Date;
    rules?: RetentionRule[];
    batchSize?: number;
    metrics?: Metrics;
    logger?: Logger;
    config?: any;
  } = {},
): RetentionResult {
  const now = opts.now ?? new Date();
  const rules = opts.rules ?? RETENTION_RULES;
  const counts: Record<string, number> = {};
  const failures: { table: string; error: string }[] = [];
  let total = 0;
  const dataDir = resolveDataDir(db, opts.config);
  // Meeting retention is per-meeting (`meetings.retention_days`, default 30): the hook purges
  // media/transcript/chunk/suggestion rows/files and clears stale summaries. There is no
  // global 30-day rule for meeting tables, so a meeting requesting >30 days keeps its data.
  try {
    const meetingsTable = db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='meetings'").get();
    if (meetingsTable) {
      const { purgeExpiredMeetingData } = require("../meetings/notes");
      const extra = purgeExpiredMeetingData(db, { dataDir, now, config: opts.config, metrics: opts.metrics });
      if (extra.rows > 0) {
        counts.meeting_media = (counts.meeting_media ?? 0) + extra.rows;
        total += extra.rows;
      }
      if (extra.files > 0) opts.metrics?.inc("retention_purged_files_total", {}, extra.files);
    }
  } catch (err) {
    failures.push({ table: "meetings", error: err instanceof Error ? err.message : String(err) });
  }
  // Orphaned room workspaces and closed-room workspaces past 90 days.
  try {
    const { existsSync, readdirSync } = require("node:fs");
    const { join } = require("node:path");
    if (dataDir) {
      const roomsDir = join(dataDir, "rooms");
      if (existsSync(roomsDir)) {
        const live = new Set(
          (db.query("SELECT id FROM rooms").all() as { id: string }[]).map((r) => r.id),
        );
        const cutoff90 = new Date(now.getTime() - 90 * 24 * 60 * 60 * 1000).toISOString();
        const closedRows = db.query("SELECT id FROM rooms WHERE status IN ('closed','cancelled') AND updated_at < ?").all(cutoff90) as { id: string }[];
        for (const row of closedRows) live.delete(row.id);
        for (const name of readdirSync(roomsDir)) {
          if (!live.has(name)) {
            if (safeRemoveDir(dataDir, `rooms/${name}`)) opts.metrics?.inc("retention_purged_files_total", { kind: "room_workspace" });
          }
        }
      }
    }
  } catch {
    // orphan cleanup best-effort
  }
  try {
    const { existsSync, readdirSync } = require("node:fs");
    const { join } = require("node:path");
    if (dataDir) {
      const monitorsDir = join(dataDir, "monitors");
      if (existsSync(monitorsDir)) {
        const liveMonitors = new Set(
          (db.query("SELECT id FROM monitors").all() as { id: string }[]).map((r) => r.id.replace(/[^A-Za-z0-9_-]/g, "_")),
        );
        for (const name of readdirSync(monitorsDir)) {
          if (!liveMonitors.has(name)) {
            if (safeRemoveDir(dataDir, `monitors/${name}`)) opts.metrics?.inc("retention_purged_files_total", { kind: "monitor_workspace" });
          }
        }
      }
    }
  } catch {
    // orphan monitor cleanup best-effort
  }
  for (const rule of rules) {
    try {
      const extra = cleanupDerivativesForRule(db, rule, now, { dataDir, config: opts.config, metrics: opts.metrics });
      if (extra.files > 0) opts.metrics?.inc("retention_purged_files_total", { table: rule.table }, extra.files);
      const n = purgeRule(db, rule, now, opts.batchSize ?? 500);
      counts[rule.table] = (counts[rule.table] ?? 0) + n;
      total += n;
      if (n > 0) opts.metrics?.inc("retention_purged_rows_total", { table: rule.table }, n);
    } catch (err) {
      const message = err instanceof Error ? err.message : String(err);
      failures.push({ table: rule.table, error: message });
      opts.metrics?.inc("retention_failures_total", { table: rule.table });
      opts.logger?.error("retention purge failed", { table: rule.table, error: message });
    }
  }
  opts.metrics?.inc("retention_runs_total");
  if (failures.length > 0) opts.metrics?.inc("retention_failures_total");
  try {
    const state = JSON.stringify({ at: now.toISOString(), total, counts });
    db.query(
      "INSERT INTO kv_state (key, value, updated_at) VALUES ('retention.last_purge', ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
    ).run(state, now.toISOString());
  } catch {
    // kv_state may not exist on a DB opened before migrations
  }
  try {
    Audit.record(
      db,
      {
        userId: null,
        event: "retention.purge",
        target: "retention",
        meta: { total, counts, failures: failures.map((f) => f.table) },
      },
      now,
    );
  } catch {
    // ignore audit failures after purge
  }
  opts.logger?.info("retention purge completed", { total, counts, failures: failures.length });
  return { at: now.toISOString(), counts, total, failures };
}

export function startRetentionLoop(
  db: Database,
  opts: {
    intervalMs?: number;
    now?: () => Date;
    metrics?: Metrics;
    logger?: Logger;
    rules?: RetentionRule[];
    config?: any;
  } = {},
): { stop: () => void; runNow: () => RetentionResult } {
  const intervalMs = Math.max(1000, opts.intervalMs ?? 24 * 60 * 60 * 1000);
  let running = false;
  let stopped = false;
  const runNow = () => {
    running = true;
    try {
      return runRetention(db, {
        now: opts.now ? opts.now() : new Date(),
        metrics: opts.metrics,
        logger: opts.logger,
        rules: opts.rules,
        config: opts.config,
      });
    } finally {
      running = false;
    }
  };
  const timer = setInterval(() => {
    if (stopped || running) return;
    try {
      runNow();
    } catch (err) {
      opts.logger?.error("retention loop error", { error: err instanceof Error ? err.message : String(err) });
    }
  }, intervalMs);
  (timer as any).unref?.();
  return {
    stop: () => {
      stopped = true;
      clearInterval(timer);
    },
    runNow,
  };
}
