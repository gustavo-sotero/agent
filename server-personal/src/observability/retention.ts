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
  { table: "meeting_media", timeColumn: "created_at", ttlDays: 30 },
  { table: "mail_drafts", timeColumn: "created_at", ttlDays: 180 },
  { table: "meeting_transcripts", timeColumn: "created_at", ttlDays: 30 },
  { table: "meeting_chunks", timeColumn: "created_at", ttlDays: 30 },
  { table: "meeting_suggestions", timeColumn: "created_at", ttlDays: 30 },
  { table: "oauth_states", timeColumn: "created_at", ttlDays: 1 },
  { table: "vault_fill_grants", timeColumn: "created_at", ttlDays: 1 },
  { table: "library_shares", timeColumn: "updated_at", ttlDays: 365 },
  // Phase 2/Capability tables that previously had no retention disposition.
  { table: "commands", timeColumn: "created_at", ttlDays: 30 },
  { table: "command_acks", timeColumn: "acked_at", ttlDays: 30 },
  { table: "monitors", timeColumn: "created_at", ttlDays: 365 },
  { table: "share_links", timeColumn: "updated_at", ttlDays: 365 },
  { table: "invites", timeColumn: "created_at", ttlDays: 30 },
  { table: "webhooks", timeColumn: "created_at", ttlDays: 730 },
  { table: "vault_origin_consents", timeColumn: "consented_at", ttlDays: 730 },
  { table: "vault_issuer_consumed", timeColumn: "created_at", ttlDays: 730 },
  { table: "browser_sessions", timeColumn: "created_at", ttlDays: 30 },
  { table: "browser_profiles", timeColumn: "updated_at", ttlDays: 30 },
  { table: "browser_input_grants", timeColumn: "created_at", ttlDays: 7 },
  { table: "app_data_snapshots", timeColumn: "created_at", ttlDays: 7 },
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
  mcp_clients: "MCP client config; explicit delete/revoke route",
  mcp_tokens: "MCP bearer tokens; explicit revoke route",
  watch_topics: "live sentinel topic config; explicit delete route",
  meetings: "meeting metadata; retention hook purges media/transcripts/chunks/suggestions per retention_days",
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
  const columns = tableColumns(db, rule.table);
  if (!columns || !columns.includes(rule.timeColumn)) return 0;
  const cutoff = retentionCutoffIso(rule, now);
  const limit = Math.max(1, Math.min(Math.trunc(batchSize), 5000));
  let total = 0;
  while (true) {
    const deleted = withTransaction(db, () => {
      const res = db
        .query(
          `DELETE FROM ${rule.table} WHERE rowid IN (
             SELECT rowid FROM ${rule.table} WHERE ${rule.timeColumn} < ? ORDER BY rowid ASC LIMIT ?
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
      const { remainingMailAttachmentRefs, isFileReferencedElsewhere } = require("../files/refs");
      const stubConfig = opts.config ?? (dataDir ? { dataDir } : null);
      const oldMessageIds = new Set<string>(rows.map((r) => String(r.id)));
      const byUser = new Map<string, any[]>();
      for (const msg of rows) {
        const list = byUser.get(msg.user_id) ?? [];
        list.push(msg);
        byUser.set(msg.user_id, list);
      }
      for (const [userId, userRows] of byUser) {
        const remaining = remainingMailAttachmentRefs(db, userId, { messageIds: oldMessageIds }) as {
          libraryItemIds: Set<string>;
          fileIds: Set<string>;
        };
        const seenLibraryItems = new Set<string>();
        const seenFiles = new Set<string>();
        for (const msg of userRows) {
          let attachments: any[] = [];
          try {
            attachments = JSON.parse(msg.attachments_json ?? "[]");
          } catch {
            attachments = [];
          }
          if (!Array.isArray(attachments)) continue;
          for (const att of attachments) {
            if (!att || typeof att !== "object") continue;
            if (typeof att.libraryItemId === "string" && att.libraryItemId && !seenLibraryItems.has(att.libraryItemId)) {
              seenLibraryItems.add(att.libraryItemId);
              if (remaining.libraryItemIds.has(att.libraryItemId)) continue;
              const libRow = db
                .query("SELECT origin, file_id FROM library_items WHERE id = ? AND user_id = ? AND deleted_at IS NULL")
                .get(att.libraryItemId, userId) as { origin: string; file_id: string | null } | null;
              if (libRow && libRow.origin !== "email" && typeof att.fileId === "string" && att.fileId === libRow.file_id) continue;
              if (stubConfig) {
                try {
                  const res = deleteLibraryItem(db, stubConfig, userId, att.libraryItemId, {
                    now,
                    fileReferenceExclusions: { mailMessageIds: oldMessageIds },
                  });
                  if (res.deleted) derivatives += 1;
                } catch {
                  // ignore
                }
              }
            }
          }
        }
        for (const msg of userRows) {
          let attachments: any[] = [];
          try {
            attachments = JSON.parse(msg.attachments_json ?? "[]");
          } catch {
            attachments = [];
          }
          if (Array.isArray(attachments)) {
            for (const att of attachments) {
              if (!att || typeof att !== "object") continue;
              if (typeof att.fileId !== "string" || !att.fileId || seenFiles.has(att.fileId)) continue;
              seenFiles.add(att.fileId);
              if (remaining.fileIds.has(att.fileId)) continue;
              try {
                if (isFileReferencedElsewhere(db, userId, att.fileId, { excludeMailMessageIds: oldMessageIds })) continue;
                if (deleteFile(db, userId, att.fileId, dataDir, { now })) files += 1;
              } catch {
                // ignore shared/missing blobs
              }
            }
          }
          try {
            forgetGuardianBySource(db, userId, "mail", msg.id, now);
          } catch {
            // ignore
          }
          try {
            const inbound = db.query("SELECT * FROM mail_inbound_messages WHERE user_id = ? AND message_id = ?").all(userId, msg.message_id) as any[];
            for (const inb of inbound) {
              if (inb.body_file && safeRemoveFile(dataDir, inb.body_file)) files += 1;
              db.query("DELETE FROM mail_inbound_messages WHERE id = ?").run(inb.id);
            }
          } catch {
            // ignore
          }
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
      // Align cleanup with the retention rule's timeColumn/cutoff (created_at), not issued_at.
      const rows = db.query("SELECT id, user_id FROM receipts WHERE created_at < ?").all(cutoff) as { id: string; user_id: string }[];
      for (const row of rows) {
        derivatives += db.query("DELETE FROM subscriptions WHERE user_id = ? AND receipt_id = ?").run(row.user_id, row.id).changes;
        derivatives += db.query("DELETE FROM obligations WHERE user_id = ? AND receipt_id = ?").run(row.user_id, row.id).changes;
        derivatives += db
          .query("DELETE FROM sync_changes WHERE user_id = ? AND entity IN ('receipt','subscription','obligation') AND (id = ? OR payload LIKE ?)")
          .run(row.user_id, row.id, `%${row.id}%`).changes;
      }
    } else if (rule.table === "subscriptions") {
      const rows = db.query("SELECT id, user_id FROM subscriptions WHERE created_at < ?").all(cutoff) as { id: string; user_id: string }[];
      for (const row of rows) {
        derivatives += db.query("DELETE FROM obligations WHERE user_id = ? AND subscription_id = ?").run(row.user_id, row.id).changes;
        derivatives += db.query("DELETE FROM sync_changes WHERE user_id = ? AND entity = 'subscription' AND id = ?").run(row.user_id, row.id).changes;
      }
    } else if (rule.table === "obligations") {
      const rows = db.query("SELECT id, user_id FROM obligations WHERE created_at < ?").all(cutoff) as { id: string; user_id: string }[];
      for (const row of rows) {
        derivatives += db.query("DELETE FROM sync_changes WHERE user_id = ? AND entity = 'obligation' AND id = ?").run(row.user_id, row.id).changes;
      }
    } else if (rule.table === "mail_drafts") {
      // draft rows carry ciphertext only; nothing external to remove
    } else if (rule.table === "app_data_snapshots") {
      // Short-TTL snapshots expire by expires_at even if no read touched them.
      derivatives += db.query("DELETE FROM app_data_snapshots WHERE expires_at <= ?").run(now.toISOString()).changes;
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
      // Clean large-body dirs attached to expiring webhooks before their receipts cascade.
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
      for (const row of rows) {
        const safeId = row.id.replace(/[^A-Za-z0-9_-]/g, "_");
        if (safeRemoveDir(dataDir, `monitors/${safeId}`)) files += 1;
      }
    } else if (rule.table === "commands") {
      const rows = db.query("SELECT command_id, user_id FROM commands WHERE created_at < ?").all(cutoff) as { command_id: string; user_id: string }[];
      for (const row of rows) {
        derivatives += db.query("DELETE FROM command_acks WHERE user_id = ? AND command_id = ?").run(row.user_id, row.command_id).changes;
        derivatives += db
          .query("DELETE FROM sync_changes WHERE user_id = ? AND entity = 'command' AND id = ?")
          .run(row.user_id, row.command_id).changes;
        derivatives += db
          .query("DELETE FROM sync_changes WHERE user_id = ? AND entity = 'command_result' AND id = ?")
          .run(row.user_id, `command_result_${row.command_id}`).changes;
      }
    } else if (rule.table === "browser_sessions") {
      const rows = db.query("SELECT id FROM browser_sessions WHERE created_at < ?").all(cutoff) as { id: string }[];
      for (const row of rows) {
        derivatives += db.query("DELETE FROM browser_profiles WHERE session_id = ?").run(row.id).changes;
        derivatives += db.query("DELETE FROM browser_input_grants WHERE session_id = ?").run(row.id).changes;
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
  // Meeting retention also purges derivative rows/files and clears stale summaries.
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
      // Orphaned monitor working dirs (deleted or never-created monitor ids).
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
    // orphan cleanup best-effort
  }
  for (const rule of rules) {
    // Meeting media/transcripts/chunks/suggestions are pruned by purgeExpiredMeetingData
    // using each meeting's retention_days; generic 30d row deletion would ignore that
    // and drop rows without their blobs/derivatives.
    if (rule.table.startsWith("meeting_")) {
      counts[rule.table] = counts[rule.table] ?? 0;
      continue;
    }
    try {
      const extra = cleanupDerivativesForRule(db, rule, now, { dataDir, config: opts.config, metrics: opts.metrics });
      if (extra.files > 0) opts.metrics?.inc("retention_purged_files_total", { table: rule.table }, extra.files);
      const n = purgeRule(db, rule, now, opts.batchSize ?? 500);
      counts[rule.table] = n;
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
    /** Async hook (e.g. agent-host workspace sweep on its separate volume) after local purge. */
    onAfterRun?: (result: RetentionResult) => void | Promise<void>;
  } = {},
): { stop: () => void; runNow: () => RetentionResult } {
  const intervalMs = Math.max(1000, opts.intervalMs ?? 24 * 60 * 60 * 1000);
  let running = false;
  let stopped = false;
  const runNow = () => {
    running = true;
    try {
      const result = runRetention(db, {
        now: opts.now ? opts.now() : new Date(),
        metrics: opts.metrics,
        logger: opts.logger,
        rules: opts.rules,
        config: opts.config,
      });
      if (opts.onAfterRun) {
        Promise.resolve()
          .then(() => opts.onAfterRun!(result))
          .catch((err) => {
            opts.logger?.warn("retention post-run hook failed", { error: err instanceof Error ? err.message : String(err) });
          });
      }
      return result;
    } finally {
      running = false;
    }
  };
  const runCycle = () => {
    if (stopped || running) return;
    try {
      runNow();
    } catch (err) {
      opts.logger?.error("retention loop error", { error: err instanceof Error ? err.message : String(err) });
    }
  };
  const timer = setInterval(runCycle, intervalMs);
  (timer as any).unref?.();
  return {
    stop: () => {
      stopped = true;
      clearInterval(timer);
    },
    runNow,
  };
}
