import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { cryptoSecretFor, encryptString, decryptString } from "../security/crypto";

export interface SubscriptionView {
  id: string;
  merchant: string;
  name: string;
  amountCents: number;
  currency: string;
  billingCycle: string;
  renewalAt: string | null;
  status: string;
  priceHistory: { at: string; amountCents: number; currency: string }[];
  receiptId: string | null;
  createdAt: string;
  updatedAt: string;
}

function decryptField(config: Config, value: string | null): string {
  if (!value) return "";
  try {
    return decryptString(value, cryptoSecretFor(config, "guardian-financial"), "guardian-financial");
  } catch {
    return "";
  }
}

function decryptNumber(config: Config, value: string | null, fallback: number): number {
  if (!value) return fallback;
  try {
    const n = Number(decryptString(value, cryptoSecretFor(config, "guardian-financial"), "guardian-financial"));
    return Number.isFinite(n) ? n : fallback;
  } catch {
    return fallback;
  }
}

function encryptField(config: Config, value: string): string {
  return encryptString(value, cryptoSecretFor(config, "guardian-financial"), "guardian-financial");
}

function parseHistory(text: string | null): { at: string; amountCents: number; currency: string }[] {
  if (!text) return [];
  try {
    const parsed = JSON.parse(text);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

function historyForRow(config: Config, row: any): { at: string; amountCents: number; currency: string }[] {
  if (row.price_history_ciphertext) {
    try {
      const parsed = JSON.parse(decryptString(row.price_history_ciphertext, cryptoSecretFor(config, "guardian-financial"), "guardian-financial"));
      return Array.isArray(parsed) ? parsed : [];
    } catch {
      return [];
    }
  }
  return parseHistory(row.price_history_json);
}

export function subscriptionView(config: Config, row: any): SubscriptionView {
  return {
    id: row.id,
    merchant: decryptField(config, row.merchant_ciphertext),
    name: decryptField(config, row.name_ciphertext),
    amountCents: row.amount_ciphertext ? decryptNumber(config, row.amount_ciphertext, 0) : Number(row.amount_cents ?? 0),
    currency: row.currency_ciphertext ? decryptField(config, row.currency_ciphertext) || "USD" : row.currency,
    billingCycle: row.billing_cycle,
    renewalAt: row.renewal_at ?? null,
    status: row.status,
    priceHistory: historyForRow(config, row),
    receiptId: row.receipt_id ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function listSubscriptions(db: Database, config: Config, userId: string): SubscriptionView[] {
  return (db.query("SELECT * FROM subscriptions WHERE user_id = ? ORDER BY created_at DESC, id DESC").all(userId) as any[]).map((r) =>
    subscriptionView(config, r),
  );
}

export function getSubscription(db: Database, config: Config, userId: string, id: string): SubscriptionView | null {
  const row = db.query("SELECT * FROM subscriptions WHERE id = ? AND user_id = ?").get(id, userId) as any;
  return row ? subscriptionView(config, row) : null;
}

export function createOrUpdateSubscription(
  db: Database,
  config: Config,
  userId: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics } = {},
): { subscription: SubscriptionView; created: boolean } {
  const now = opts.now ?? new Date();
  const ts = now.toISOString();
  const secret = cryptoSecretFor(config, "guardian-financial");
  const merchant = typeof input.merchant === "string" && input.merchant.trim() ? input.merchant.trim().slice(0, 128) : typeof input.name === "string" ? input.name.trim().slice(0, 128) : "";
  if (!merchant) throw new HttpError(422, "validation_error", "merchant is required");
  const amountRaw = input.amountCents ?? input.amount_cents ?? input.totalCents ?? 0;
  if (typeof amountRaw !== "number" || !Number.isFinite(amountRaw) || amountRaw < 0) {
    throw new HttpError(422, "validation_error", "amountCents must be a non-negative number");
  }
  const amountCents = Math.round(amountRaw);
  const currency = (typeof input.currency === "string" ? input.currency.trim().toUpperCase() : "USD").slice(0, 3);
  if (!/^[A-Z]{3}$/.test(currency)) throw new HttpError(422, "validation_error", "currency must be a 3-letter code");
  const cycle = typeof input.billingCycle === "string" && input.billingCycle.trim() ? input.billingCycle.trim().toLowerCase() : "monthly";
  if (!["daily", "weekly", "monthly", "quarterly", "yearly", "annual"].includes(cycle)) {
    throw new HttpError(422, "validation_error", "billingCycle is invalid");
  }
  const billingCycle = cycle === "annual" ? "yearly" : cycle;
  const renewalAt = input.renewalAt !== undefined ? input.renewalAt : null;
  if (renewalAt !== null && (typeof renewalAt !== "string" || Number.isNaN(Date.parse(renewalAt)))) {
    throw new HttpError(422, "validation_error", "renewalAt must be an ISO timestamp");
  }
  const status = typeof input.status === "string" ? input.status : "active";
  if (!["active", "cancelled", "paused", "trial"].includes(status)) throw new HttpError(422, "validation_error", "status is invalid");

  let existing: any = null;
  if (typeof input.id === "string" && input.id) {
    existing = db.query("SELECT * FROM subscriptions WHERE id = ? AND user_id = ?").get(input.id, userId);
    if (!existing) throw new HttpError(404, "subscription_not_found", "Subscription not found");
  } else if (!input.receiptId) {
    // Match by decrypted merchant for updates (financial fields stay encrypted at rest).
    const rows = db.query("SELECT * FROM subscriptions WHERE user_id = ?").all(userId) as any[];
    existing = rows.find((r) => decryptField(config, r.merchant_ciphertext).toLowerCase() === merchant.toLowerCase()) ?? null;
  } else {
    existing = db.query("SELECT * FROM subscriptions WHERE user_id = ? AND receipt_id = ?").get(userId, input.receiptId) ?? null;
  }

  if (existing) {
    const history = historyForRow(config, existing);
    const prevAmount = existing.amount_ciphertext ? decryptNumber(config, existing.amount_ciphertext, 0) : Number(existing.amount_cents ?? 0);
    const prevCurrency = existing.currency_ciphertext ? decryptField(config, existing.currency_ciphertext) || "USD" : existing.currency;
    const newMerchant = merchant || decryptField(config, existing.merchant_ciphertext);
    const newName = typeof input.name === "string" && input.name.trim() ? input.name.trim().slice(0, 128) : decryptField(config, existing.name_ciphertext) || newMerchant;
    if (amountCents !== prevAmount || currency !== prevCurrency) {
      history.push({ at: ts, amountCents, currency });
    }
    db.query(
      `UPDATE subscriptions SET merchant_ciphertext = ?, name_ciphertext = ?, amount_cents = 0, currency = 'USD', amount_ciphertext = ?,
         currency_ciphertext = ?, billing_cycle = ?, renewal_at = ?, status = ?, price_history_json = '[]', price_history_ciphertext = ?,
         receipt_id = COALESCE(?, receipt_id), updated_at = ?
       WHERE id = ? AND user_id = ?`,
    ).run(
      encryptField(config, newMerchant),
      encryptField(config, newName),
      encryptField(config, String(amountCents)),
      encryptField(config, currency),
      billingCycle,
      renewalAt ?? existing.renewal_at ?? null,
      status,
      encryptField(config, JSON.stringify(history)),
      input.receiptId ?? null,
      ts,
      existing.id,
      userId,
    );
    const updated = db.query("SELECT * FROM subscriptions WHERE id = ?").get(existing.id) as any;
    Audit.record(db, { userId, event: "guardian.subscription_updated", target: existing.id, meta: { billingCycle, historyCount: history.length, status } }, now);
    opts.metrics?.inc("guardian_subscriptions_updated_total");
    return { subscription: subscriptionView(config, updated), created: false };
  }

  const id = newId("sub");
  const history = [{ at: ts, amountCents, currency }];
  db.query(
    `INSERT INTO subscriptions (id, user_id, receipt_id, merchant_ciphertext, name_ciphertext, amount_cents, currency,
       amount_ciphertext, currency_ciphertext, billing_cycle, renewal_at, status, price_history_json, price_history_ciphertext, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, 0, 'USD', ?, ?, ?, ?, ?, '[]', ?, ?, ?)`,
  ).run(
    id,
    userId,
    input.receiptId ?? null,
    encryptField(config, merchant),
    encryptField(config, typeof input.name === "string" && input.name.trim() ? input.name.trim().slice(0, 128) : merchant),
    encryptField(config, String(amountCents)),
    encryptField(config, currency),
    billingCycle,
    renewalAt ?? null,
    status,
    encryptField(config, JSON.stringify(history)),
    ts,
    ts,
  );
  const row = db.query("SELECT * FROM subscriptions WHERE id = ?").get(id) as any;
  // Create renewal obligation when a renewal date is known.
  if (renewalAt) {
    try {
      const { createObligation } = require("./obligations");
      createObligation(db, userId, {
        subscriptionId: id,
        receiptId: input.receiptId ?? null,
        kind: "renewal",
        title: "Renewal",
        dueAt: renewalAt,
        sourceKind: "subscription",
        sourceId: id,
      }, now);
    } catch {
      // obligation generation is additive
    }
  }
  Audit.record(db, { userId, event: "guardian.subscription_created", target: id, meta: { billingCycle, status, hasRenewal: Boolean(renewalAt) } }, now);
  opts.metrics?.inc("guardian_subscriptions_created_total");
  try {
    const { insertChange } = require("../sync/changes");
    insertChange(
      db,
      userId,
      {
        entity: "subscription",
        id,
        deleted: false,
        stamp: ts,
        payload: { id, billingCycle, status, hasRenewal: Boolean(renewalAt), updatedAt: ts },
      },
      now,
    );
  } catch {
    // ignore
  }
  return { subscription: subscriptionView(config, row), created: true };
}

export function updateSubscription(
  db: Database,
  config: Config,
  userId: string,
  id: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics } = {},
): SubscriptionView {
  const existing = db.query("SELECT * FROM subscriptions WHERE id = ? AND user_id = ?").get(id, userId) as any;
  if (!existing) throw new HttpError(404, "subscription_not_found", "Subscription not found");
  const view = subscriptionView(config, existing);
  const merged = {
    ...input,
    id,
    merchant: input.merchant ?? view.merchant,
    name: input.name ?? view.name,
    amountCents: input.amountCents ?? input.amount_cents ?? view.amountCents,
    currency: input.currency ?? view.currency,
    billingCycle: input.billingCycle ?? view.billingCycle,
    renewalAt: input.renewalAt !== undefined ? input.renewalAt : view.renewalAt,
    status: input.status ?? view.status,
  };
  return createOrUpdateSubscription(db, config, userId, merged, opts).subscription;
}
