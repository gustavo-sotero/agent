import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { ChangeNotifier } from "../shared/http";
import type { Logger } from "../shared/log";
import type { Metrics } from "../observability/metrics";
import { collectTopic, type CollectOptions } from "./collect";
import { fireSentinelEvidence, type FireOptions } from "./fire";
import { computeNextRun, mapTopic } from "./topics";
import { listEvidence } from "./evidence";
import { isPaused } from "../policy/killswitch";

export interface WatchRuntimeOptions {
  db: Database;
  config: Config;
  logger?: Logger;
  metrics?: Metrics;
  notifier?: ChangeNotifier;
  now?: () => Date;
  fetchImpl?: typeof fetch;
  lookup?: CollectOptions["lookup"];
  allowLoopback?: boolean;
  costPerSource?: number;
  embed?: CollectOptions["embed"];
  hostClient?: CollectOptions["hostClient"];
  gateDeps?: any;
  model?: FireOptions["model"];
  sendEmail?: FireOptions["sendEmail"];
  wakeCostCents?: number;
  grantId?: string;
}

export interface WatchTopicRunResult {
  topicId: string;
  name: string;
  status: "ok" | "skipped" | "error";
  reason?: string;
  collected?: number;
  fired?: number;
  deferred?: number;
  sources?: any[];
}

export class WatchScheduler {
  private readonly opts: WatchRuntimeOptions;
  private readonly now: () => Date;

  constructor(opts: WatchRuntimeOptions) {
    this.opts = opts;
    this.now = opts.now ?? (() => new Date());
  }

  async runTopic(topicId: string, nowArg?: Date): Promise<WatchTopicRunResult> {
    const db = this.opts.db;
    const now = nowArg ?? this.now();
    const row = db.query("SELECT * FROM watch_topics WHERE id = ?").get(topicId) as any;
    if (!row) return { topicId, name: "", status: "skipped", reason: "not_found" };
    const topic = mapTopic(row);
    if (!topic.enabled) return { topicId, name: topic.name, status: "skipped", reason: "disabled" };
    if (topic.paused) return { topicId, name: topic.name, status: "skipped", reason: "paused" };
    if (isPaused(db, row.user_id, { routineId: topicId, agentId: topicId }).paused) {
      return { topicId, name: topic.name, status: "skipped", reason: "killswitch_paused" };
    }
    const day = now.toISOString().slice(0, 10);
    let runsToday = topic.runsToday;
    if (row.runs_day !== day) runsToday = 0;
    // maxPerDay caps fired alerts (enforced in fireSentinelEvidence), not collection runs:
    // the topic keeps watching on schedule so a later change can still fire within the cap.
    if (topic.budgetCents > 0 && topic.costCents >= topic.budgetCents) {
      return { topicId, name: topic.name, status: "skipped", reason: "budget_exhausted" };
    }
    let collected;
    try {
      collected = await collectTopic(db, this.opts.config, row.user_id, topicId, {
        now,
        metrics: this.opts.metrics,
        fetchImpl: this.opts.fetchImpl,
        lookup: this.opts.lookup,
        allowLoopback: this.opts.allowLoopback,
        embed: this.opts.embed,
        hostClient: this.opts.hostClient,
        costPerSource: this.opts.costPerSource,
      });
    } catch (err) {
      const error = err instanceof Error ? err.message : String(err);
      db.query("UPDATE watch_topics SET last_run_at = ?, next_run_at = ?, last_status = 'error', last_error = ?, runs_today = ?, runs_day = ?, updated_at = ? WHERE id = ?").run(
        now.toISOString(),
        computeNextRun(topic.schedule, now).toISOString(),
        error.slice(0, 200),
        runsToday + 1,
        day,
        now.toISOString(),
        topicId,
      );
      return { topicId, name: topic.name, status: "error", reason: error.slice(0, 120) };
    }
    let fired = 0;
    let deferred = 0;
    const processed = new Set<string>();
    const fireEvidence = async (evId: string) => {
      const res = await fireSentinelEvidence(db, this.opts.config, row.user_id, topicId, evId, {
        now,
        metrics: this.opts.metrics,
        notifier: this.opts.notifier,
        gateDeps: this.opts.gateDeps,
        model: this.opts.model,
        sendEmail: this.opts.sendEmail,
        wakeCostCents: this.opts.wakeCostCents,
        grantId: this.opts.grantId,
      });
      if (res.fired) fired += 1;
      else if (res.deferred) deferred += 1;
      return res;
    };
    for (const evId of collected.evidenceIds) {
      processed.add(evId);
      const evRow = db.query("SELECT * FROM watch_evidence WHERE id = ?").get(evId) as any;
      if (!evRow || evRow.fired) continue;
      await fireEvidence(evId);
    }
    // Quiet hours can defer an evidence item until after collection; retry only that deferred item.
    const deferredRow = db.query("SELECT state_json FROM watch_topics WHERE id = ? AND user_id = ?").get(topicId, row.user_id) as
      | { state_json?: string | null }
      | null;
    let stateObj: Record<string, any> = {};
    try {
      stateObj = JSON.parse(deferredRow?.state_json ?? "{}");
    } catch {
      stateObj = {};
    }
    const deferredId = typeof stateObj.deferredEvidenceId === "string" ? stateObj.deferredEvidenceId : null;
    if (deferredId && !processed.has(deferredId)) {
      const evRow = db
        .query("SELECT * FROM watch_evidence WHERE id = ? AND topic_id = ? AND user_id = ?")
        .get(deferredId, topicId, row.user_id) as any;
      let clearDeferred = false;
      if (evRow && !evRow.fired) {
        const res = await fireEvidence(deferredId);
        if (res.fired || !res.deferred) clearDeferred = true;
      } else if (evRow?.fired) {
        clearDeferred = true;
      }
      if (clearDeferred) {
        db.query("UPDATE watch_topics SET state_json = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(
          JSON.stringify({ ...stateObj, deferredEvidenceId: null, deferredAt: null }),
          now.toISOString(),
          topicId,
          row.user_id,
        );
      }
    }
    const status = collected.status === "error" ? "error" : collected.status === "partial" ? "ok" : "ok";
    db.query(
      `UPDATE watch_topics SET last_run_at = ?, next_run_at = ?, last_status = ?, last_error = ?, runs_today = ?, runs_day = ?, updated_at = ?
       WHERE id = ?`,
    ).run(
      now.toISOString(),
      computeNextRun(topic.schedule, now).toISOString(),
      status === "error" ? "error" : "ok",
      status === "error" ? "all_sources_failed" : null,
      runsToday + 1,
      day,
      now.toISOString(),
      topicId,
    );
    this.opts.metrics?.inc("watch_topic_runs_total", { status });
    this.opts.metrics?.inc("watch_topic_fires_total", {}, fired);
    return { topicId, name: topic.name, status, collected: collected.newEvidence, fired, deferred, sources: collected.sources };
  }

  async tick(nowArg?: Date): Promise<{ now: string; checked: number; results: WatchTopicRunResult[] }> {
    const now = nowArg ?? this.now();
    const cutoff = now.toISOString();
    const rows = this.opts.db
      .query(
        `SELECT id FROM watch_topics WHERE enabled = 1 AND paused = 0
           AND (next_run_at IS NULL OR next_run_at <= ?) ORDER BY created_at ASC LIMIT 100`,
      )
      .all(cutoff) as { id: string }[];
    const results: WatchTopicRunResult[] = [];
    for (const row of rows) {
      try {
        results.push(await this.runTopic(row.id, now));
      } catch (err) {
        const error = err instanceof Error ? err.message : String(err);
        results.push({ topicId: row.id, name: "", status: "error", reason: error.slice(0, 120) });
      }
    }
    this.opts.metrics?.inc("watch_ticks_total");
    return { now: now.toISOString(), checked: results.length, results };
  }
}

export function startWatchLoop(opts: WatchRuntimeOptions, intervalMs = 60_000): { stop: () => void } {
  const scheduler = new WatchScheduler(opts);
  const timer = setInterval(() => {
    void scheduler.tick().catch((err) => {
      opts.logger?.error("watch tick failed", { error: err instanceof Error ? err.message : String(err) });
    });
  }, Math.max(1000, intervalMs));
  (timer as any).unref?.();
  return { stop: () => clearInterval(timer) };
}

export { listEvidence };
