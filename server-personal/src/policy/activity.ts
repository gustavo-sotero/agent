import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { redactSecretValue } from "./approvals";

export interface ActivityQuery {
  from: Date;
  to: Date;
}

export function parseActivityQuery(url: URL, now: Date = new Date()): ActivityQuery {
  const rawTo = url.searchParams.get("to")?.trim();
  const rawFrom = url.searchParams.get("from")?.trim();
  const to = rawTo ? new Date(rawTo) : now;
  if (Number.isNaN(to.getTime())) throw new Error("from/to must be valid ISO timestamps");
  const from = rawFrom ? new Date(rawFrom) : new Date(to.getTime() - 7 * 24 * 60 * 60 * 1000);
  if (Number.isNaN(from.getTime())) throw new Error("from/to must be valid ISO timestamps");
  if (from.getTime() > to.getTime()) throw new Error("from must be before to");
  return { from, to };
}

function safeParse(text: string | null): any {
  if (!text) return null;
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

function redactDeep(value: unknown, canaries: string[]): unknown {
  if (typeof value === "string") return redactSecretValue(value, canaries);
  if (Array.isArray(value)) return value.map((v) => redactDeep(v, canaries));
  if (value && typeof value === "object") {
    const out: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
      if (
        /^(password|passwd|secret|token|api[_-]?key|apikey|cookie|authorization|credential|access_token|refresh_token|private[_-]?key)$/i.test(k) &&
        (v === null || typeof v !== "object")
      ) {
        out[k] = "[REDACTED]";
      } else {
        out[k] = redactDeep(v, canaries);
      }
    }
    return out;
  }
  return value;
}

export interface ActivityReport {
  from: string;
  to: string;
  actions: { id: number; event: string; target: string | null; createdAt: string }[];
  costs: { tokens: number; cents: number };
  denials: { id: number; event: string; target: string | null; reason: string | null; createdAt: string }[];
  outputs: { jobId: string; kind: string; state: string; endedAt: string | null }[];
  summary: {
    actionsCount: number;
    denialsCount: number;
    outputsCount: number;
    events: Record<string, number>;
    costs: { tokens: number; cents: number };
  };
  weekly: {
    from: string;
    to: string;
    actions: number;
    denials: number;
    outputs: number;
    costs: { tokens: number; cents: number };
  };
}

function isDenialRow(event: unknown, meta: any): boolean {
  const decision = meta && typeof meta === "object" ? meta.decision : undefined;
  return /denied|deny|rejected|rejected_|consume_rejected|refused/.test(String(event)) || decision === "deny";
}

function aggregateCosts(db: Database, userId: string, fromIso: string, toIso: string): { tokens: number; cents: number } {
  const usageRows = db
    .query("SELECT kind, quantity, meta FROM usage WHERE user_id = ? AND created_at >= ? AND created_at <= ?")
    .all(userId, fromIso, toIso) as { kind: string; quantity: number; meta: string | null }[];
  let tokens = 0;
  let cents = 0;
  for (const row of usageRows) {
    const qty = Number(row.quantity ?? 0);
    if (!Number.isFinite(qty)) continue;
    if (row.kind === "money_cents" || row.kind === "cost_cents") cents += qty;
    if (row.kind === "tokens" || row.kind === "model_tokens" || row.kind === "auto_review_tokens") tokens += qty;
    const meta = safeParse(row.meta);
    if (meta && typeof meta === "object") {
      if (typeof meta.tokens === "number" && Number.isFinite(meta.tokens)) tokens += meta.tokens;
      if (typeof meta.cents === "number" && Number.isFinite(meta.cents)) cents += meta.cents;
      if (typeof meta.money_cents === "number" && Number.isFinite(meta.money_cents)) cents += meta.money_cents;
    }
  }
  return { tokens, cents };
}

function weeklySummary(
  db: Database,
  userId: string,
  fromIso: string,
  toIso: string,
): { from: string; to: string; actions: number; denials: number; outputs: number; costs: { tokens: number; cents: number } } {
  const auditRows = db
    .query(
      `SELECT event, meta FROM audit
       WHERE user_id = ? AND created_at >= ? AND created_at <= ? ORDER BY id ASC LIMIT 5000`,
    )
    .all(userId, fromIso, toIso) as any[];
  let actions = 0;
  let denials = 0;
  for (const row of auditRows) {
    const meta = safeParse(row.meta);
    if (isDenialRow(row.event, meta)) denials += 1;
    else actions += 1;
  }
  const jobRow = db
    .query(
      `SELECT COUNT(*) AS n FROM jobs
       WHERE user_id = ? AND state IN ('done','failed','cancelled')
         AND COALESCE(ended_at, updated_at) >= ? AND COALESCE(ended_at, updated_at) <= ?`,
    )
    .get(userId, fromIso, toIso) as { n: number } | null;
  return {
    from: fromIso,
    to: toIso,
    actions,
    denials,
    outputs: Number(jobRow?.n ?? 0),
    costs: aggregateCosts(db, userId, fromIso, toIso),
  };
}

export function buildActivityReport(
  db: Database,
  userId: string,
  query: ActivityQuery,
  config?: Config,
): ActivityReport {
  const fromIso = query.from.toISOString();
  const toIso = query.to.toISOString();
  const canaries = config?.redactValues ?? [];
  const auditRows = db
    .query(
      `SELECT id, event, target, meta, created_at FROM audit
       WHERE user_id = ? AND created_at >= ? AND created_at <= ? ORDER BY id ASC LIMIT 5000`,
    )
    .all(userId, fromIso, toIso) as any[];

  const events: Record<string, number> = {};
  const actions: ActivityReport["actions"] = [];
  const denials: ActivityReport["denials"] = [];
  for (const row of auditRows) {
    events[row.event] = (events[row.event] ?? 0) + 1;
    const entry = {
      id: Number(row.id),
      event: String(row.event),
      target: row.target === null || row.target === undefined ? null : redactSecretValue(String(row.target), canaries),
      createdAt: String(row.created_at),
    };
    const meta = safeParse(row.meta);
    if (isDenialRow(row.event, meta)) {
      const reason =
        meta && typeof meta === "object"
          ? typeof (meta as any).reason === "string"
            ? redactSecretValue((meta as any).reason, canaries)
            : null
          : null;
      denials.push({ ...entry, reason });
    } else {
      actions.push(entry);
    }
  }

  // Costs from usage rows in the window (never includes content).
  const costs = aggregateCosts(db, userId, fromIso, toIso);

  // Outputs are job summaries only (never result/prompt bodies).
  const jobRows = db
    .query(
      `SELECT id, kind, state, ended_at FROM jobs
       WHERE user_id = ? AND state IN ('done','failed','cancelled')
         AND COALESCE(ended_at, updated_at) >= ? AND COALESCE(ended_at, updated_at) <= ?
       ORDER BY COALESCE(ended_at, updated_at) DESC LIMIT 200`,
    )
    .all(userId, fromIso, toIso) as any[];
  const outputs = jobRows.map((r) => ({
    jobId: String(r.id),
    kind: String(r.kind),
    state: String(r.state),
    endedAt: r.ended_at ?? null,
  }));

  const weeklyFromIso = new Date(query.to.getTime() - 7 * 24 * 60 * 60 * 1000).toISOString();
  const report: ActivityReport = {
    from: fromIso,
    to: toIso,
    actions,
    costs,
    denials,
    outputs,
    summary: {
      actionsCount: actions.length,
      denialsCount: denials.length,
      outputsCount: outputs.length,
      events,
      costs,
    },
    weekly: weeklySummary(db, userId, weeklyFromIso, toIso),
  };
  return redactDeep(report, canaries) as ActivityReport;
}
