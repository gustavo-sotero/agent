import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { ChangeNotifier } from "../shared/http";
import type { Logger } from "../shared/log";
import type { Metrics } from "../observability/metrics";
import { Audit } from "../observability/audit";
import { insertChange } from "../sync/changes";
import { writeHandoffResult } from "../jobs/handoffResult";
import { gateEffect, requireGrant, type GateDeps } from "../policy/gate";
import { isPaused } from "../policy/killswitch";
import type { BrowserAction, BrowserEngineFactory } from "../host/workers/browser";
import { recordMonitorRun, listDueMonitors, mapMonitor, getMonitorRow, type MonitorRow } from "./state";
import type { runWatcherScript } from "./watchers";
import { hostClientForConfig, type HostJobClient } from "../jobs/internalClient";

export interface MonitorRuntimeOptions {
  db: Database;
  config: Config;
  logger?: Logger;
  metrics?: Metrics;
  notifier?: ChangeNotifier;
  now?: () => Date;
  gateDeps?: GateDeps;
  /** Host client used for monitor.run/pageMonitor.run; defaults to AGENT_HOST_URL. */
  hostClient?: HostJobClient;
  /** Deprecated test-only seam retained for type compatibility; ignored by production paths. */
  engineFactory?: BrowserEngineFactory;
  lookup?: (hostname: string) => Promise<{ address: string; family?: number }[]>;
  allowLoopback?: boolean;
  /** Deprecated test-only seam retained for type compatibility; ignored by production paths. */
  scriptRunner?: typeof runWatcherScript;
  grantId?: string;
}

export interface MonitorRunResult {
  monitorId: string;
  name: string;
  kind: string;
  status: "ok" | "error" | "paused";
  error?: string;
  fire?: boolean;
  decision?: "allow" | "ask" | "deny";
  approvalId?: string;
  url?: string;
  actionHash?: string;
  handoffSeq?: number;
  notificationSeq?: number;
}

export interface MonitorTickResult {
  now: string;
  checked: number;
  results: MonitorRunResult[];
}

export class MonitorScheduler {
  private readonly opts: MonitorRuntimeOptions;
  private readonly now: () => Date;

  constructor(opts: MonitorRuntimeOptions) {
    this.opts = opts;
    this.now = opts.now ?? (() => new Date());
  }

  private hostClient(): HostJobClient {
    return this.opts.hostClient ?? hostClientForConfig(this.opts.config);
  }

  private async fire(monitor: MonitorRow, message: string, now: Date): Promise<Pick<MonitorRunResult, "decision" | "approvalId" | "url" | "actionHash" | "handoffSeq" | "notificationSeq">> {
    const db = this.opts.db;
    let monitorConfig: any = {};
    try {
      monitorConfig = JSON.parse((monitor as any).config_json ?? "{}");
    } catch {
      monitorConfig = {};
    }
    const grantId =
      typeof this.opts.grantId === "string" && this.opts.grantId.trim()
        ? this.opts.grantId.trim()
        : typeof monitorConfig.grantId === "string" && monitorConfig.grantId.trim()
          ? monitorConfig.grantId.trim()
          : undefined;
    const actionData = {
      monitorId: monitor.id,
      name: monitor.name,
      kind: monitor.kind,
      message: message.slice(0, 2000),
      untrusted: true,
    };
    const gate = await gateEffect(
      db,
      this.opts.config,
      {
        userId: monitor.user_id,
        tool: "monitor",
        action: "fire",
        actionData,
        scope: "routine",
        target: monitor.id,
        context: { externalOutput: false, grantId },
        now,
        metrics: this.opts.metrics,
      },
      this.opts.gateDeps ?? {},
    );
    if (gate.decision !== "allow") {
      Audit.record(
        db,
        {
          userId: monitor.user_id,
          event: gate.decision === "ask" ? "monitor.awaiting_approval" : "monitor.denied",
          target: monitor.id,
          meta: { reason: gate.reason, approvalId: gate.approvalId ?? null },
        },
        now,
      );
      return { decision: gate.decision, approvalId: gate.approvalId, url: gate.url, actionHash: gate.actionHash };
    }
    if (grantId) {
      const consumed = requireGrant(db, {
        grantId,
        actionHash: gate.actionHash ?? "",
        userId: monitor.user_id,
        now,
        metrics: this.opts.metrics,
      });
      if (!consumed.ok) {
        Audit.record(
          db,
          { userId: monitor.user_id, event: "monitor.denied", target: monitor.id, meta: { reason: `grant_${consumed.reason ?? "invalid"}` } },
          now,
        );
        return { decision: "deny" };
      }
    }
    const body = message.slice(0, 1000);
    const stamp = now.getTime();
    const handoff = writeHandoffResult(
      db,
      monitor.user_id,
      {
        jobId: `monitor_${monitor.id}_${stamp}`,
        ref: monitor.id,
        title: monitor.name,
        state: "done",
        result: body,
        host: "server",
        endedAt: now,
      },
      { notifier: this.opts.notifier, metrics: this.opts.metrics, now },
    );
    const notificationId = `notification_${monitor.id}_${stamp}`;
    const notificationSeq = insertChange(
      db,
      monitor.user_id,
      {
        entity: "notification",
        id: notificationId,
        deleted: false,
        stamp: now.toISOString(),
        payload: {
          id: notificationId,
          title: monitor.name,
          body,
          source: "monitor",
          monitorId: monitor.id,
          untrusted: true,
          createdAt: now.toISOString(),
        },
      },
      now,
    );
    Audit.record(
      db,
      {
        userId: monitor.user_id,
        event: "monitor.fired",
        target: monitor.id,
        meta: { monitorId: monitor.id, handoffSeq: handoff.seq, notificationSeq, untrusted: true },
      },
      now,
    );
    this.opts.metrics?.inc("monitor_fires_total", { kind: monitor.kind });
    // writeHandoffResult above already notifies once; do not send a duplicate wake.
    return { decision: "allow", handoffSeq: handoff.seq, notificationSeq };
  }

  async runMonitor(monitor: MonitorRow, now: Date): Promise<MonitorRunResult> {
    const db = this.opts.db;
    const view = mapMonitor(monitor);
    const paused = isPaused(db, monitor.user_id, { routineId: monitor.id, agentId: monitor.id }).paused;
    if (paused) {
      return { monitorId: monitor.id, name: monitor.name, kind: monitor.kind, status: "paused" };
    }
    this.opts.metrics?.inc("monitor_runs_total", { kind: monitor.kind });
    if (monitor.kind === "script") {
      const jobId = `monitor_${monitor.id.replace(/[^A-Za-z0-9_-]/g, "_").slice(0, 80)}_${now.getTime()}`;
      let res: { ok: boolean; fire: boolean; message: string; state: Record<string, unknown>; error?: string };
      try {
        const hostRes = await this.hostClient().runJob({
          id: jobId,
          jobId,
          workspaceId: jobId,
          userId: monitor.user_id,
          kind: "monitor.run",
          network: { mode: "none" },
          payload: {
            script: String(view.config.script ?? ""),
            state: view.state,
            timeoutMs: view.config.timeoutMs,
          },
        });
        if (hostRes.state !== "done") {
          const hostResult = (hostRes.result ?? {}) as any;
          res = {
            ok: false,
            fire: false,
            message: "",
            state: view.state,
            error: String(hostResult.error ?? hostRes.error ?? "script_failed"),
          };
        } else {
          const hostResult = (hostRes.result ?? {}) as any;
          if (!hostResult || typeof hostResult !== "object" || typeof hostResult.fire !== "boolean" || typeof hostResult.state !== "object") {
            res = { ok: false, fire: false, message: "", state: view.state, error: "invalid_output: host returned invalid monitor result" };
          } else {
            res = {
              ok: hostResult.ok !== false,
              fire: Boolean(hostResult.fire),
              message: typeof hostResult.message === "string" ? hostResult.message : "",
              state: hostResult.state && typeof hostResult.state === "object" && !Array.isArray(hostResult.state) ? hostResult.state : view.state,
              error: typeof hostResult.error === "string" ? hostResult.error : undefined,
            };
          }
        }
      } catch (err) {
        res = {
          ok: false,
          fire: false,
          message: "",
          state: view.state,
          error: err instanceof Error ? err.message : String(err),
        };
      }
      if (!res.ok) {
        recordMonitorRun(db, monitor, { status: "error", error: res.error ?? "invalid_output", now });
        Audit.record(
          db,
          { userId: monitor.user_id, event: "monitor.error", target: monitor.id, meta: { error: res.error ?? "invalid_output", kind: monitor.kind } },
          now,
        );
        this.opts.metrics?.inc("monitor_runs_total", { kind: monitor.kind, outcome: "error" });
        return { monitorId: monitor.id, name: monitor.name, kind: monitor.kind, status: "error", error: res.error };
      }
      recordMonitorRun(db, monitor, { state: res.state, status: "ok", error: null, now });
      Audit.record(
        db,
        { userId: monitor.user_id, event: "monitor.checked", target: monitor.id, meta: { kind: monitor.kind, fire: res.fire } },
        now,
      );
      if (!res.fire) {
        return { monitorId: monitor.id, name: monitor.name, kind: monitor.kind, status: "ok", fire: false };
      }
      const fired = await this.fire(monitor, res.message || `${monitor.name} triggered`, now);
      return { monitorId: monitor.id, name: monitor.name, kind: monitor.kind, status: "ok", fire: true, ...fired };
    }

    // Page monitor: executes on the sandboxed host (pageMonitor.run).
    const actions = Array.isArray(view.config.actions) ? (view.config.actions as BrowserAction[]) : [];
    const jobId = `page_monitor_${monitor.id.replace(/[^A-Za-z0-9_-]/g, "_").slice(0, 80)}_${now.getTime()}`;
    let res: { ok: boolean; texts: string[]; lastText: string | null; steps: number; error?: string };
    try {
      const hostRes = await this.hostClient().runJob({
        id: jobId,
        jobId,
        workspaceId: jobId,
        userId: monitor.user_id,
        kind: "pageMonitor.run",
        network: { mode: "proxy", allowHosts: [] },
        payload: {
          actions,
          timeoutMs: view.config.timeoutMs ?? 60_000,
        },
      });
      const hostResult = (hostRes.result ?? {}) as any;
      if (hostRes.state !== "done" || !hostResult || typeof hostResult !== "object") {
        res = {
          ok: false,
          texts: [],
          lastText: null,
          steps: 0,
          error: String(hostResult?.error ?? hostRes.error ?? "page_error"),
        };
      } else {
        res = {
          ok: hostResult.ok !== false,
          texts: Array.isArray(hostResult.texts) ? hostResult.texts.map(String) : [],
          lastText: typeof hostResult.lastText === "string" ? hostResult.lastText : hostResult.lastText === null ? null : null,
          steps: Number(hostResult.steps ?? 0),
          error: typeof hostResult.error === "string" ? hostResult.error : undefined,
        };
      }
    } catch (err) {
      res = { ok: false, texts: [], lastText: null, steps: 0, error: err instanceof Error ? err.message : String(err) };
    }
    if (!res.ok) {
      recordMonitorRun(db, monitor, { status: "error", error: res.error ?? "page_error", now });
      Audit.record(
        db,
        { userId: monitor.user_id, event: "monitor.error", target: monitor.id, meta: { error: res.error ?? "page_error", kind: "page" } },
        now,
      );
      this.opts.metrics?.inc("monitor_runs_total", { kind: "page", outcome: "error" });
      return { monitorId: monitor.id, name: monitor.name, kind: monitor.kind, status: "error", error: res.error };
    }
    const lastText = res.lastText ?? "";
    const state = { lastText: lastText.slice(0, 4000), texts: res.texts.length };
    recordMonitorRun(db, monitor, { state, status: "ok", error: null, now });
    Audit.record(db, { userId: monitor.user_id, event: "monitor.checked", target: monitor.id, meta: { kind: "page", fire: false } }, now);
    const fireOnText = typeof view.config.fireOnText === "string" ? view.config.fireOnText : null;
    const shouldFire = fireOnText !== null && lastText.includes(fireOnText);
    if (!shouldFire) {
      return { monitorId: monitor.id, name: monitor.name, kind: monitor.kind, status: "ok", fire: false };
    }
    const fired = await this.fire(monitor, view.config.message ? String(view.config.message) : lastText.slice(0, 500), now);
    return { monitorId: monitor.id, name: monitor.name, kind: monitor.kind, status: "ok", fire: true, ...fired };
  }

  async tick(nowArg?: Date): Promise<MonitorTickResult> {
    const now = nowArg ?? this.now();
    const due = listDueMonitors(this.opts.db, now);
    const results: MonitorRunResult[] = [];
    for (const row of due) {
      try {
        results.push(await this.runMonitor(row, now));
      } catch (err) {
        const error = err instanceof Error ? err.message : String(err);
        recordMonitorRun(this.opts.db, row, { status: "error", error, now });
        Audit.record(this.opts.db, { userId: row.user_id, event: "monitor.error", target: row.id, meta: { error } }, now);
        results.push({ monitorId: row.id, name: row.name, kind: row.kind, status: "error", error });
      }
    }
    this.opts.metrics?.inc("monitor_ticks_total");
    return { now: now.toISOString(), checked: results.length, results };
  }
}

export function startMonitorLoop(opts: MonitorRuntimeOptions, intervalMs = 60_000): { stop: () => void } {
  const scheduler = new MonitorScheduler(opts);
  const timer = setInterval(() => {
    void scheduler.tick().catch((err) => {
      opts.logger?.error("monitor tick failed", { error: err instanceof Error ? err.message : String(err) });
    });
  }, Math.max(1000, intervalMs));
  (timer as any).unref?.();
  return { stop: () => clearInterval(timer) };
}

export function getMonitorForScheduler(db: Database, id: string): MonitorRow | null {
  return getMonitorRow(db, id);
}
