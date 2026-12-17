import type { Database } from "bun:sqlite";
import { withTransaction } from "../db/Db";
import type { PolicyCost, PolicyLimits, UsageSnapshot } from "./schema";

function parseMeta(text: string | null): any {
  if (!text) return null;
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

export function usageSnapshot(db: Database, userId: string, now: Date = new Date()): UsageSnapshot {
  const day = now.toISOString().slice(0, 10);
  const rows = db
    .query("SELECT kind, quantity, meta FROM usage WHERE user_id = ? AND day = ?")
    .all(userId, day) as { kind: string; quantity: number; meta: string | null }[];
  const snap: UsageSnapshot = { money_cents: 0, tokens: 0, messages: 0, jobs_per_day: 0 };
  for (const row of rows) {
    const qty = Number(row.quantity ?? 0);
    if (!Number.isFinite(qty)) continue;
    if (row.kind === "money_cents" || row.kind === "cost_cents") snap.money_cents += qty;
    else if (row.kind === "tokens" || row.kind === "model_tokens" || row.kind === "auto_review_tokens") snap.tokens += qty;
    else if (row.kind === "messages") snap.messages += qty;
    else if (row.kind === "jobs_per_day") snap.jobs_per_day += qty;
    const meta = parseMeta(row.meta);
    if (meta && typeof meta === "object") {
      if (typeof meta.money_cents === "number") snap.money_cents += meta.money_cents;
      if (typeof meta.cents === "number") snap.money_cents += meta.cents;
      if (typeof meta.tokens === "number") snap.tokens += meta.tokens;
    }
  }
  try {
    const jobs = db
      .query("SELECT COUNT(*) AS n FROM jobs WHERE user_id = ? AND substr(created_at, 1, 10) = ?")
      .get(userId, day) as { n: number };
    snap.jobs_per_day = Math.max(snap.jobs_per_day, Number(jobs?.n ?? 0));
  } catch {
    // jobs table may not exist in isolated tests
  }
  return snap;
}

export function checkLimits(
  limits: PolicyLimits | undefined,
  usage: UsageSnapshot,
  cost: PolicyCost = {},
): { allowed: boolean; exceeded?: keyof PolicyLimits; limit?: number; used?: number; requested?: number } {
  if (!limits) return { allowed: true };
  const keys: (keyof PolicyLimits)[] = ["money_cents", "tokens", "messages", "jobs_per_day"];
  for (const key of keys) {
    const limit = limits[key];
    if (limit === undefined) continue;
    const used = usage[key] ?? 0;
    const defaultRequested = key === "money_cents" || key === "tokens" ? 0 : 1;
    const requested = Math.max(0, cost[key] ?? defaultRequested);
    if (used + requested > limit) {
      return { allowed: false, exceeded: key, limit, used, requested };
    }
  }
  return { allowed: true };
}

export interface ReserveResult {
  allowed: boolean;
  used: number;
  limit: number;
  usageId?: number;
}

/**
 * Atomic daily usage/limit check: reserves `delta` for (user, kind, day) only if the
 * running total stays within `limit`. Runs in a single write transaction.
 */
export function reserveUsage(
  db: Database,
  input: {
    userId: string;
    kind: string;
    limit: number;
    day: string;
    delta?: number;
    meta?: Record<string, unknown>;
    now?: Date;
  },
): ReserveResult {
  const delta = Math.max(1, Math.trunc(input.delta ?? 1));
  const now = input.now ?? new Date();
  return withTransaction(db, () => {
    const row = db
      .query("SELECT COALESCE(SUM(quantity), 0) AS total FROM usage WHERE user_id = ? AND kind = ? AND day = ?")
      .get(input.userId, input.kind, input.day) as { total: number };
    const used = Number(row?.total ?? 0);
    if (used + delta > input.limit) return { allowed: false, used, limit: input.limit };
    const meta = input.meta ? JSON.stringify(input.meta) : null;
    const res = db
      .query("INSERT INTO usage (user_id, kind, quantity, day, meta, created_at) VALUES (?, ?, ?, ?, ?, ?)")
      .run(input.userId, input.kind, delta, input.day, meta, now.toISOString());
    return { allowed: true, used, limit: input.limit, usageId: Number(res.lastInsertRowid) };
  });
}
