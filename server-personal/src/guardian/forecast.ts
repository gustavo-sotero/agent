import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { subscriptionView } from "./subscriptions";

export interface GuardianForecast {
  month: string;
  asOf: string;
  subscriptionsCount: number;
  totalByCurrency: Record<string, { cents: number; amount: number }>;
  currencies: Record<string, { cents: number; amount: number; subscriptions: number }>;
  openObligations: number;
  readOnly: true;
}

/**
 * Deterministic monthly forecast computed by SQL aggregation over active subscriptions:
 * daily*30, weekly*52/12, monthly*1, quarterly/3, yearly/12 (rounded per subscription).
 */
export function computeMonthlyForecast(
  db: Database,
  configOrUserId: Config | string,
  userIdOrNow?: string | Date,
  maybeNow: Date = new Date(),
): GuardianForecast {
  const hasConfig = typeof configOrUserId === "object" && configOrUserId !== null;
  const config = hasConfig ? (configOrUserId as Config) : undefined;
  const userId = hasConfig ? String(userIdOrNow ?? "") : String(configOrUserId);
  const now = hasConfig ? (userIdOrNow instanceof Date ? userIdOrNow : maybeNow) : userIdOrNow instanceof Date ? userIdOrNow : maybeNow;
  const month = now.toISOString().slice(0, 7);
  const currencies: GuardianForecast["currencies"] = {};
  const totalByCurrency: GuardianForecast["totalByCurrency"] = {};
  let subscriptionsCount = 0;
  if (config) {
    const rows = db.query("SELECT * FROM subscriptions WHERE user_id = ? AND status = 'active' ORDER BY id ASC").all(userId) as any[];
    for (const row of rows) {
      const view = subscriptionView(config, row);
      const amount = view.amountCents;
      const cents =
        row.billing_cycle === "daily"
          ? amount * 30
          : row.billing_cycle === "weekly"
            ? Math.round((amount * 52) / 12)
            : row.billing_cycle === "quarterly"
              ? Math.round(amount / 3)
              : row.billing_cycle === "yearly"
                ? Math.round(amount / 12)
                : amount;
      subscriptionsCount += 1;
      const cur = currencies[view.currency] ?? { cents: 0, amount: 0, subscriptions: 0 };
      cur.cents += cents;
      cur.amount = Number((cur.cents / 100).toFixed(2));
      cur.subscriptions += 1;
      currencies[view.currency] = cur;
    }
    for (const [cur, entry] of Object.entries(currencies)) {
      totalByCurrency[cur] = { cents: entry.cents, amount: entry.amount };
    }
  } else {
    const rows = db
      .query(
        `SELECT currency,
                COUNT(*) AS n,
                COALESCE(SUM(
                  CASE billing_cycle
                    WHEN 'daily' THEN amount_cents * 30
                    WHEN 'weekly' THEN CAST(ROUND(amount_cents * 52.0 / 12.0) AS INTEGER)
                    WHEN 'quarterly' THEN CAST(ROUND(amount_cents / 3.0) AS INTEGER)
                    WHEN 'yearly' THEN CAST(ROUND(amount_cents / 12.0) AS INTEGER)
                    ELSE amount_cents
                  END
                ), 0) AS cents
         FROM subscriptions
         WHERE user_id = ? AND status = 'active'
         GROUP BY currency
         ORDER BY currency ASC`,
      )
      .all(userId) as { currency: string; n: number; cents: number }[];
    for (const row of rows) {
      const cents = Number(row.cents ?? 0);
      const n = Number(row.n ?? 0);
      subscriptionsCount += n;
      currencies[row.currency] = { cents, amount: Number((cents / 100).toFixed(2)), subscriptions: n };
      totalByCurrency[row.currency] = { cents, amount: Number((cents / 100).toFixed(2)) };
    }
  }
  const openRow = db
    .query("SELECT COUNT(*) AS n FROM obligations WHERE user_id = ? AND status IN ('open','snoozed')")
    .get(userId) as { n: number };
  return {
    month,
    asOf: now.toISOString(),
    subscriptionsCount,
    totalByCurrency,
    currencies,
    openObligations: Number(openRow?.n ?? 0),
    readOnly: true,
  };
}
