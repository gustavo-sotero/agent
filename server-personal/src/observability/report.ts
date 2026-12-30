import type { Database } from "bun:sqlite";
import { statSync } from "node:fs";
import type { Metrics } from "./metrics";
import { queueStats } from "../jobs/queue";

export const REQUIRED_COUNTERS = [
  "http_requests_total",
  "http_errors_total",
  "sync_pull_requests_total",
  "sync_push_requests_total",
  "sync_changes_pulled_total",
  "sync_changes_pushed_total",
  "auth_register_total",
  "auth_login_total",
  "auth_login_failed_total",
  "devices_created_total",
  "devices_revoked_total",
  "notify_requests_total",
  "jobs_enqueued_total",
  "jobs_completed_total",
  "jobs_failed_total",
  "jobs_cancelled_total",
  "jobs_retried_total",
  "jobs_reclaimed_total",
  "jobs_dead_letter_total",
  "dispatcher_runs_total",
  "scheduler_ticks_total",
  "scheduler_runs_claimed_total",
  "scheduler_missed_runs_total",
  "scheduler_runs_phone_total",
  "scheduler_runs_server_total",
  "scheduler_duplicate_prevented_total",
  "scheduler_overlap_skipped_total",
  "model_calls_total",
  "model_tokens_total",
  "model_refused_total",
  "model_failed_total",
  "handoff_results_total",
  "command_results_total",
  "policy_denials_total",
  "backup_runs_total",
  "backup_failures_total",
  "backup_restore_test_failures_total",
  "backup_restore_tests_total",
  "retention_runs_total",
  "retention_purged_rows_total",
  "retention_failures_total",
  "host_jobs_total",
  "mail_ingested_total",
  "mail_sent_total",
  "library_items_created_total",
  "library_items_deleted_total",
  "guardian_receipts_total",
  "browser_sessions_created_total",
  "oauth_starts_total",
  "mcp_requests_total",
  "watch_topic_collect_total",
  "sentinel_fires_total",
  "meetings_created_total",
  "room_model_calls_total",
  "rooms_created_total",
  "vault_fill_executed_total",
  "host_sandbox_failures_total",
  "sync_replays_total",
  "command_uncertain_total",
  "library_queue_failed_total",
  "browser_stream_profile_export_failures_total",
] as const;

export function ensureStandardMetrics(metrics: Metrics): void {
  for (const name of REQUIRED_COUNTERS) {
    metrics.inc(name, {}, 0);
  }
}

function readKv(db: Database, key: string): any {
  try {
    const row = db.query("SELECT value FROM kv_state WHERE key = ?").get(key) as { value: string } | null;
    if (!row) return null;
    try {
      return JSON.parse(row.value);
    } catch {
      return row.value;
    }
  } catch {
    return null;
  }
}

export interface CollectOptions {
  dbPath?: string;
  dataDir?: string;
  now?: Date;
}

export function collectGauges(db: Database, metrics: Metrics, opts: CollectOptions = {}): void {
  const now = opts.now ?? new Date();
  try {
    const stats = queueStats(db, now);
    metrics.setGauge("job_queue_depth", stats.queued);
    metrics.setGauge("jobs_running", stats.running);
    metrics.setGauge("jobs_failed", stats.failed);
    metrics.setGauge("jobs_cancelled", stats.cancelled);
    metrics.setGauge("jobs_done", stats.done);
    metrics.setGauge("jobs_dead_letter", stats.deadLetter);
    metrics.setGauge("job_queue_oldest_age_seconds", stats.oldestQueuedAgeSec);
  } catch {
    // DB may be unhealthy; gauge collector must never break /metrics
  }
  try {
    const last = db
      .query("SELECT MAX(COALESCE(ended_at, updated_at, created_at)) AS ts FROM jobs")
      .get() as { ts: string | null };
    if (last?.ts) {
      const sec = Math.floor(Date.parse(last.ts) / 1000);
      if (Number.isFinite(sec)) metrics.setGauge("last_job_timestamp_seconds", sec);
    }
  } catch {
    // ignore
  }
  try {
    const sync = db
      .query("SELECT COUNT(*) AS n, COALESCE(MAX(seq), 0) AS seq FROM sync_changes")
      .get() as { n: number; seq: number };
    metrics.setGauge("sync_changes_rows", Number(sync?.n ?? 0));
    metrics.setGauge("sync_last_seq", Number(sync?.seq ?? 0));
  } catch {
    // ignore
  }
  try {
    const row = db
      .query("SELECT COUNT(*) AS n FROM schedules WHERE enabled = 1")
      .get() as { n: number };
    metrics.setGauge("scheduler_enabled_schedules", Number(row?.n ?? 0));
  } catch {
    // ignore
  }
  try {
    const backup = readKv(db, "backup.last_success");
    if (backup?.createdAt) {
      const sec = Math.floor(Date.parse(backup.createdAt) / 1000);
      if (Number.isFinite(sec)) metrics.setGauge("backup_last_success_timestamp_seconds", sec);
    }
    const restore = readKv(db, "backup.last_restore_test");
    if (restore?.checkedAt) {
      const sec = Math.floor(Date.parse(restore.checkedAt) / 1000);
      if (Number.isFinite(sec)) metrics.setGauge("backup_last_restore_test_timestamp_seconds", sec);
    }
    const retention = readKv(db, "retention.last_purge");
    if (retention?.at) {
      const sec = Math.floor(Date.parse(retention.at) / 1000);
      if (Number.isFinite(sec)) metrics.setGauge("retention_last_purge_timestamp_seconds", sec);
    }
  } catch {
    // ignore
  }
  const dataDir = opts.dataDir;
  if (dataDir) {
    const dbPath = opts.dbPath ?? `${dataDir}/data.db`;
    try {
      const st = statSync(dbPath);
      metrics.setGauge("db_size_bytes", st.size);
    } catch {
      // ignore
    }
    try {
      const st = statSync(`${dbPath}-wal`);
      metrics.setGauge("wal_size_bytes", st.size);
    } catch {
      metrics.setGauge("wal_size_bytes", 0);
    }
  }
}

export function renderReport(db: Database, metrics: Metrics, opts: CollectOptions = {}): string {
  ensureStandardMetrics(metrics);
  collectGauges(db, metrics, opts);
  return metrics.render();
}
