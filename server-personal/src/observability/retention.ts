import type { Database } from "bun:sqlite";
import type { Logger } from "../shared/log";
import type { Metrics } from "./metrics";
import { Audit } from "./audit";
import { withTransaction } from "../db/Db";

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
  { table: "watch_evidence", timeColumn: "captured_at", ttlDays: 90 },
  { table: "receipts", timeColumn: "issued_at", ttlDays: 730 },
  { table: "subscriptions", timeColumn: "renewal_at", ttlDays: 730 },
  { table: "obligations", timeColumn: "due_at", ttlDays: 730 },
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
];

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
  // Meeting retention also purges derivative rows/files and clears stale summaries.
  try {
    const meetingsTable = db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='meetings'").get();
    if (meetingsTable) {
      const filename = (db as any).filename;
      const dataDir = typeof filename === "string" && filename !== ":memory:" ? filename.replace(/[\\/][^\\/]*$/, "") : undefined;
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
  for (const rule of rules) {
    try {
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
