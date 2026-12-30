import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { assertAllowedSiteSync, type SiteAllowOptions } from "../browser/allowlist";

export interface WatchSource {
  url: string;
  rss?: boolean;
  browser?: boolean;
  kind?: "http" | "browser";
}

export interface WatchTopicView {
  id: string;
  name: string;
  objective: string;
  sources: WatchSource[];
  schedule: string;
  filters: Record<string, any>;
  budgetCents: number;
  costCents: number;
  maxPerDay: number;
  quietHours: { start: string; end: string; timezone: string } | null;
  enabled: boolean;
  paused: boolean;
  state: Record<string, any>;
  runsToday: number;
  nextRunAt: string | null;
  lastRunAt: string | null;
  lastStatus: string | null;
  lastError: string | null;
  createdAt: string;
  updatedAt: string;
}

export function computeNextRun(schedule: string, from: Date): Date {
  const raw = String(schedule ?? "").trim().toLowerCase();
  let seconds = 1800;
  if (/^\d+$/.test(raw)) seconds = Math.max(5, Number(raw));
  else {
    const every = /^every\s+(\d+)\s*(s|sec|seconds|m|min|minutes|h|hours)?$/.exec(raw);
    if (every) {
      const n = Number(every[1]);
      const unit = (every[2] ?? "s")[0];
      seconds = n * (unit === "h" ? 3600 : unit === "m" ? 60 : 1);
    } else if (raw.startsWith("*/")) {
      const parts = raw.split(/\s+/);
      const n = Number(parts[0].slice(2));
      const isHours = parts.length >= 2 && parts[1] === "*";
      seconds = (Number.isFinite(n) && n > 0 ? n : 30) * (parts.length >= 2 && parts[1] !== "*" ? 60 : parts[0].startsWith("*/") && parts.length <= 5 && parts[1] === "*" ? 60 : 60);
      if (isHours) seconds = (Number.isFinite(n) && n > 0 ? n : 1) * 3600;
    } else if (raw === "hourly") seconds = 3600;
    else if (raw === "daily") seconds = 86400;
    else if (raw === "weekly") seconds = 7 * 86400;
  }
  return new Date(from.getTime() + Math.max(5, seconds) * 1000);
}

function parseJson<T>(text: string | null | undefined, fallback: T): T {
  if (!text) return fallback;
  try {
    return JSON.parse(text) as T;
  } catch {
    return fallback;
  }
}

export function mapTopic(row: any): WatchTopicView {
  return {
    id: row.id,
    name: row.name,
    objective: row.objective ?? "",
    sources: parseJson<WatchSource[]>(row.sources_json, []),
    schedule: row.schedule,
    filters: parseJson<Record<string, any>>(row.filters_json, {}),
    budgetCents: Number(row.budget_cents ?? 0),
    costCents: Number(row.cost_cents ?? 0),
    maxPerDay: Number(row.max_per_day ?? 24),
    quietHours: parseJson(row.quiet_hours_json, null),
    enabled: Boolean(row.enabled),
    paused: Boolean(row.paused),
    state: parseJson<Record<string, any>>(row.state_json, {}),
    runsToday: Number(row.runs_today ?? 0),
    nextRunAt: row.next_run_at ?? null,
    lastRunAt: row.last_run_at ?? null,
    lastStatus: row.last_status ?? null,
    lastError: row.last_error ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

function validateSources(sourcesRaw: unknown, config: Config, opts: SiteAllowOptions): WatchSource[] {
  if (!Array.isArray(sourcesRaw) || sourcesRaw.length === 0) throw new HttpError(422, "validation_error", "sources must be a non-empty array");
  if (sourcesRaw.length > 50) throw new HttpError(422, "validation_error", "too many sources");
  const out: WatchSource[] = [];
  for (const item of sourcesRaw) {
    const rawUrl = typeof item === "string" ? item : item && typeof item === "object" ? (item as any).url : null;
    if (typeof rawUrl !== "string" || !rawUrl.trim()) throw new HttpError(422, "validation_error", "source url is required");
    assertAllowedSiteSync(rawUrl.trim(), config, opts);
    const rawKind = item && typeof item === "object" ? (item as any).kind ?? (item as any).mode : undefined;
    const browser = item && typeof item === "object" && ((item as any).browser === true || rawKind === "browser");
    if (rawKind !== undefined && rawKind !== "browser" && rawKind !== "http") {
      throw new HttpError(422, "validation_error", "source kind must be http or browser");
    }
    out.push({
      url: rawUrl.trim(),
      rss: Boolean(item && typeof item === "object" && (item as any).rss),
      ...(browser ? { browser: true, kind: "browser" as const } : {}),
    });
  }
  return out;
}

function validateQuietHours(raw: unknown): { start: string; end: string; timezone: string } | null {
  if (raw === undefined || raw === null) return null;
  if (typeof raw !== "object" || Array.isArray(raw)) throw new HttpError(422, "validation_error", "quietHours must be an object");
  const q = raw as any;
  const hhmm = /^([01]\d|2[0-3]):[0-5]\d$/;
  if (typeof q.start !== "string" || !hhmm.test(q.start) || typeof q.end !== "string" || !hhmm.test(q.end)) {
    throw new HttpError(422, "validation_error", "quietHours start/end must be HH:MM");
  }
  const timezone = typeof q.timezone === "string" && q.timezone.trim() ? q.timezone.trim() : "UTC";
  try {
    new Intl.DateTimeFormat("en-GB", { timeZone: timezone }).format(new Date());
  } catch {
    throw new HttpError(422, "validation_error", "quietHours timezone is invalid");
  }
  return { start: q.start, end: q.end, timezone };
}

export interface CreateWatchTopicOptions {
  now?: Date;
  metrics?: Metrics;
  allowLoopback?: boolean;
  allowPorts?: number[];
  lookup?: SiteAllowOptions["lookup"];
  allowlist?: string[];
}

function parseBudgetCents(value: unknown, fallback: number): number {
  if (value === undefined || value === null) return fallback;
  const n = Number(value);
  if (!Number.isFinite(n) || !Number.isInteger(n) || n < 0) {
    throw new HttpError(422, "validation_error", "budget must be a non-negative integer");
  }
  return n;
}

function parseMaxPerDay(value: unknown, fallback: number): number {
  if (value === undefined || value === null) return fallback;
  const n = Number(value);
  if (!Number.isFinite(n) || !Number.isInteger(n) || n < 1 || n > 1000) {
    throw new HttpError(422, "validation_error", "maxPerDay must be a positive integer");
  }
  return n;
}

export function createWatchTopic(
  db: Database,
  config: Config,
  userId: string,
  input: any,
  opts: CreateWatchTopicOptions = {},
): WatchTopicView {
  if (!input || typeof input !== "object" || Array.isArray(input)) throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  const now = opts.now ?? new Date();
  const name = typeof input.name === "string" ? input.name.trim() : "";
  if (!name || name.length > 256) throw new HttpError(422, "validation_error", "name is required");
  const objective = typeof input.objective === "string" ? input.objective.trim().slice(0, 4000) : "";
  if (!objective) throw new HttpError(422, "validation_error", "objective is required");
  const sources = validateSources(input.sources, config, {
    allowLoopback: opts.allowLoopback,
    allowPorts: opts.allowPorts,
    lookup: opts.lookup,
    allowlist: opts.allowlist,
  });
  const schedule = typeof input.schedule === "string" ? input.schedule.trim().slice(0, 128) : "";
  if (!schedule) throw new HttpError(422, "validation_error", "schedule is required");
  const filters = input.filters && typeof input.filters === "object" && !Array.isArray(input.filters) ? input.filters : {};
  const budgetRaw = input.budget ?? input.budgetCents ?? input.budget_cents;
  if (budgetRaw === undefined || budgetRaw === null) throw new HttpError(422, "validation_error", "budget is required");
  const budgetCents = parseBudgetCents(budgetRaw, 0);
  if (budgetCents <= 0) throw new HttpError(422, "validation_error", "budget must be a positive integer");
  const maxRaw = input.maxPerDay ?? input.max_per_day ?? input.frequency;
  if (maxRaw === undefined || maxRaw === null) throw new HttpError(422, "validation_error", "maxPerDay is required");
  const maxPerDay = parseMaxPerDay(maxRaw, 0);
  const quietRaw = input.quietHours ?? input.quiet_hours;
  if (quietRaw === undefined || quietRaw === null) throw new HttpError(422, "validation_error", "quietHours is required");
  const quietHours = validateQuietHours(quietRaw);
  if (!quietHours) throw new HttpError(422, "validation_error", "quietHours is required");
  const enabled = input.enabled === undefined ? true : Boolean(input.enabled);
  const id = newId("wt");
  const ts = now.toISOString();
  const nextRunAt = new Date(now.getTime() + 1).toISOString();
  db.query(
    `INSERT INTO watch_topics (id, user_id, name, objective, sources_json, schedule, filters_json, budget_cents, cost_cents, max_per_day,
       quiet_hours_json, enabled, paused, state_json, runs_today, runs_day, next_run_at, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, 0, '{}', 0, NULL, ?, ?, ?)`,
  ).run(
    id,
    userId,
    name,
    objective,
    JSON.stringify(sources),
    schedule,
    JSON.stringify(filters),
    budgetCents,
    maxPerDay,
    quietHours ? JSON.stringify(quietHours) : null,
    enabled ? 1 : 0,
    nextRunAt,
    ts,
    ts,
  );
  Audit.record(db, { userId, event: "watch_topic.created", target: id, meta: { sources: sources.length, budgetCents, maxPerDay } }, now);
  opts.metrics?.inc("watch_topics_created_total");
  return mapTopic(db.query("SELECT * FROM watch_topics WHERE id = ?").get(id));
}

export function getWatchTopicRow(db: Database, userId: string, id: string): any | null {
  return (db.query("SELECT * FROM watch_topics WHERE id = ? AND user_id = ?").get(id, userId) as any) ?? null;
}

export function getWatchTopic(db: Database, userId: string, id: string): WatchTopicView | null {
  const row = getWatchTopicRow(db, userId, id);
  return row ? mapTopic(row) : null;
}

export function listWatchTopics(db: Database, userId: string): WatchTopicView[] {
  return (db.query("SELECT * FROM watch_topics WHERE user_id = ? ORDER BY created_at DESC, id DESC").all(userId) as any[]).map(mapTopic);
}

export function updateWatchTopic(
  db: Database,
  config: Config,
  userId: string,
  id: string,
  input: any,
  opts: CreateWatchTopicOptions = {},
): WatchTopicView {
  const row = getWatchTopicRow(db, userId, id);
  if (!row) throw new HttpError(404, "watch_topic_not_found", "Watch topic not found");
  if (!input || typeof input !== "object") throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  const now = opts.now ?? new Date();
  const current = mapTopic(row);
  const name = input.name !== undefined ? String(input.name).trim().slice(0, 256) : current.name;
  if (!name) throw new HttpError(422, "validation_error", "name is required");
  const objective = input.objective !== undefined ? String(input.objective).slice(0, 4000) : current.objective;
  const sources = input.sources !== undefined
    ? validateSources(input.sources, config, { allowLoopback: opts.allowLoopback, allowPorts: opts.allowPorts, lookup: opts.lookup, allowlist: opts.allowlist })
    : current.sources;
  const schedule = input.schedule !== undefined ? String(input.schedule).trim().slice(0, 128) : current.schedule;
  const filters = input.filters !== undefined && input.filters && typeof input.filters === "object" ? input.filters : current.filters;
  const budgetRaw = input.budget ?? input.budgetCents ?? input.budget_cents;
  const budgetCents = budgetRaw !== undefined ? parseBudgetCents(budgetRaw, current.budgetCents) : current.budgetCents;
  const maxPerDayRaw = input.maxPerDay ?? input.max_per_day ?? input.frequency;
  const maxPerDay = maxPerDayRaw !== undefined ? parseMaxPerDay(maxPerDayRaw, current.maxPerDay) : current.maxPerDay;
  const quietHoursRaw = input.quietHours ?? input.quiet_hours;
  const quietHours = quietHoursRaw !== undefined ? validateQuietHours(quietHoursRaw) : current.quietHours;
  const enabled = input.enabled !== undefined ? Boolean(input.enabled) : current.enabled;
  const paused = input.paused !== undefined ? Boolean(input.paused) : current.paused;
  const nextRunAt = schedule !== current.schedule ? computeNextRun(schedule, now).toISOString() : current.nextRunAt;
  db.query(
    `UPDATE watch_topics SET name = ?, objective = ?, sources_json = ?, schedule = ?, filters_json = ?, budget_cents = ?, max_per_day = ?,
       quiet_hours_json = ?, enabled = ?, paused = ?, next_run_at = ?, updated_at = ? WHERE id = ? AND user_id = ?`,
  ).run(
    name,
    objective,
    JSON.stringify(sources),
    schedule,
    JSON.stringify(filters),
    budgetCents,
    maxPerDay,
    quietHours ? JSON.stringify(quietHours) : null,
    enabled ? 1 : 0,
    paused ? 1 : 0,
    nextRunAt,
    now.toISOString(),
    id,
    userId,
  );
  Audit.record(db, { userId, event: "watch_topic.updated", target: id, meta: { enabled, paused, budgetCents, maxPerDay } }, now);
  return mapTopic(db.query("SELECT * FROM watch_topics WHERE id = ?").get(id));
}

export function pauseWatchTopic(db: Database, userId: string, id: string, now: Date = new Date(), metrics?: Metrics): WatchTopicView {
  const row = getWatchTopicRow(db, userId, id);
  if (!row) throw new HttpError(404, "watch_topic_not_found", "Watch topic not found");
  db.query("UPDATE watch_topics SET paused = 1, updated_at = ? WHERE id = ? AND user_id = ?").run(now.toISOString(), id, userId);
  Audit.record(db, { userId, event: "watch_topic.paused", target: id, meta: {} }, now);
  metrics?.inc("watch_topics_paused_total");
  return mapTopic(db.query("SELECT * FROM watch_topics WHERE id = ?").get(id));
}

export function resumeWatchTopic(db: Database, userId: string, id: string, now: Date = new Date(), metrics?: Metrics): WatchTopicView {
  const row = getWatchTopicRow(db, userId, id);
  if (!row) throw new HttpError(404, "watch_topic_not_found", "Watch topic not found");
  db.query("UPDATE watch_topics SET paused = 0, enabled = 1, next_run_at = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(
    new Date(now.getTime() + 1).toISOString(),
    now.toISOString(),
    id,
    userId,
  );
  Audit.record(db, { userId, event: "watch_topic.resumed", target: id, meta: {} }, now);
  metrics?.inc("watch_topics_resumed_total");
  return mapTopic(db.query("SELECT * FROM watch_topics WHERE id = ?").get(id));
}
