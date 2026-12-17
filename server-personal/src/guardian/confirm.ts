import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { cryptoSecretFor, decryptJson } from "../security/crypto";
import { receiptViewFromRow } from "./extract";

export interface ConfirmReceiptResult {
  ok: true;
  duplicate: boolean;
  receipt: ReturnType<typeof receiptViewFromRow>;
  subscriptionId: string | null;
  obligationIds: string[];
}

export function applyConfirmedReceipt(
  db: Database,
  config: Config,
  userId: string,
  receiptId: string,
  payload: any,
  now: Date,
  metrics?: Metrics,
): { subscriptionId: string | null; obligationIds: string[] } {
  let subscriptionId: string | null = null;
  const obligationIds: string[] = [];
  if (payload?.subscription) {
    const sub = payload.subscription;
    const existing = db.query("SELECT * FROM subscriptions WHERE user_id = ? AND receipt_id = ?").get(userId, receiptId) as any;
    if (existing) {
      subscriptionId = existing.id;
    } else {
      const { createOrUpdateSubscription } = require("./subscriptions");
      const created = createOrUpdateSubscription(
        db,
        config,
        userId,
        {
          receiptId,
          merchant: sub.name ?? payload.merchant,
          name: sub.name ?? payload.merchant,
          amountCents: sub.amountCents ?? payload.totalCents,
          currency: sub.currency ?? payload.currency,
          billingCycle: sub.billingCycle ?? "monthly",
          renewalAt: sub.renewalAt ?? null,
        },
        { now, metrics },
      );
      subscriptionId = created.subscription.id;
    }
  }
  const obligations = Array.isArray(payload?.obligations) ? payload.obligations : [];
  for (const ob of obligations) {
    if (!ob?.kind || !ob?.dueAt) continue;
    const existing = db
      .query("SELECT id FROM obligations WHERE user_id = ? AND receipt_id = ? AND kind = ? AND due_at = ?")
      .get(userId, receiptId, ob.kind, ob.dueAt) as { id: string } | null;
    if (existing) {
      obligationIds.push(existing.id);
      continue;
    }
    const { createObligation } = require("./obligations");
    const created = createObligation(
      db,
      userId,
      {
        receiptId,
        subscriptionId,
        kind: ob.kind,
        title: ob.title ?? payload.merchant ?? "Obligation",
        dueAt: ob.dueAt,
        sourceKind: "receipt",
        sourceId: receiptId,
      },
      now,
    );
    obligationIds.push(created.id);
  }
  return { subscriptionId, obligationIds };
}

export async function confirmReceipt(
  db: Database,
  config: Config,
  userId: string,
  receiptId: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): Promise<ConfirmReceiptResult> {
  const now = opts.now ?? new Date();
  const row = db.query("SELECT * FROM receipts WHERE id = ? AND user_id = ?").get(receiptId, userId) as any;
  if (!row) throw new HttpError(404, "receipt_not_found", "Receipt not found");
  if (row.status === "confirmed") {
    const view = receiptViewFromRow(db, config, row);
    const sub = db.query("SELECT id FROM subscriptions WHERE user_id = ? AND receipt_id = ?").get(userId, receiptId) as { id: string } | null;
    const obs = db.query("SELECT id FROM obligations WHERE user_id = ? AND receipt_id = ?").all(userId, receiptId) as { id: string }[];
    return {
      ok: true,
      duplicate: true,
      receipt: view,
      subscriptionId: sub?.id ?? null,
      obligationIds: obs.map((o) => o.id),
    };
  }
  if (row.status !== "pending_confirmation") {
    throw new HttpError(409, "receipt_not_pending", `Receipt is ${row.status}`);
  }
  const secret = cryptoSecretFor(config, "guardian-financial");
  let payload: any = {};
  try {
    payload = decryptJson(row.payload_ciphertext, secret, "guardian-financial");
  } catch {
    payload = {};
  }
  const ts = now.toISOString();
  db.query("UPDATE receipts SET status = 'confirmed', updated_at = ? WHERE id = ? AND user_id = ?").run(ts, receiptId, userId);
  const applied = applyConfirmedReceipt(db, config, userId, receiptId, payload, now, opts.metrics);
  const fresh = db.query("SELECT * FROM receipts WHERE id = ?").get(receiptId) as any;
  Audit.record(
    db,
    { userId, event: "guardian.receipt_confirmed", target: receiptId, meta: { subscriptionId: applied.subscriptionId, obligations: applied.obligationIds.length } },
    now,
  );
  opts.metrics?.inc("guardian_receipts_confirmed_total");
  try {
    const { insertChange } = await import("../sync/changes");
    const view = receiptViewFromRow(db, config, fresh);
    insertChange(
      db,
      userId,
      {
        entity: "receipt",
        id: receiptId,
        deleted: false,
        stamp: ts,
        payload: {
          id: receiptId,
          merchant: view.merchant,
          totalCents: view.totalCents,
          currency: view.currency,
          confidence: view.confidence,
          source: view.source,
          status: view.status,
          updatedAt: ts,
        },
      },
      now,
    );
  } catch {
    // ignore sync summary failure
  }
  return {
    ok: true,
    duplicate: false,
    receipt: receiptViewFromRow(db, config, fresh),
    subscriptionId: applied.subscriptionId,
    obligationIds: applied.obligationIds,
  };
}

export function listReceipts(db: Database, config: Config, userId: string): ReturnType<typeof receiptViewFromRow>[] {
  return (db.query("SELECT * FROM receipts WHERE user_id = ? ORDER BY created_at DESC, id DESC").all(userId) as any[]).map((row) =>
    receiptViewFromRow(db, config, row),
  );
}

export function getReceipt(db: Database, config: Config, userId: string, id: string): ReturnType<typeof receiptViewFromRow> | null {
  const row = db.query("SELECT * FROM receipts WHERE id = ? AND user_id = ?").get(id, userId) as any;
  return row ? receiptViewFromRow(db, config, row) : null;
}

export function forgetGuardianBySource(
  db: Database,
  userId: string,
  sourceKind: string,
  sourceId: string,
  now: Date = new Date(),
): { receipts: number; subscriptions: number; obligations: number } {
  const receipts = db.query("SELECT id FROM receipts WHERE user_id = ? AND source_kind = ? AND source_id = ?").all(userId, sourceKind, sourceId) as { id: string }[];
  const ids = receipts.map((r) => r.id);
  const receiptIds = new Set<string>([...ids, sourceId]);
  const subIds = new Set<string>();
  const obIds = new Set<string>();
  for (const id of receiptIds) {
    for (const row of db.query("SELECT id FROM subscriptions WHERE user_id = ? AND receipt_id = ?").all(userId, id) as { id: string }[]) subIds.add(row.id);
    for (const row of db.query("SELECT id FROM obligations WHERE user_id = ? AND receipt_id = ?").all(userId, id) as { id: string }[]) obIds.add(row.id);
  }
  let obligations = 0;
  let subscriptions = 0;
  for (const id of receiptIds) {
    obligations += db.query("DELETE FROM obligations WHERE user_id = ? AND (receipt_id = ? OR source_id = ?)").run(userId, id, id).changes;
    subscriptions += db.query("DELETE FROM subscriptions WHERE user_id = ? AND receipt_id = ?").run(userId, id).changes;
  }
  obligations += db.query("DELETE FROM obligations WHERE user_id = ? AND source_kind = ? AND source_id = ?").run(userId, sourceKind, sourceId).changes;
  const deletedReceipts = db.query("DELETE FROM receipts WHERE user_id = ? AND source_kind = ? AND source_id = ?").run(userId, sourceKind, sourceId).changes;
  const purgeTargets: { entity: string; id: string }[] = [
    ...[...receiptIds].map((id) => ({ entity: "receipt", id })),
    ...[...subIds].map((id) => ({ entity: "subscription", id })),
    ...[...obIds].map((id) => ({ entity: "obligation", id })),
    { entity: "receipt", id: sourceId },
  ];
  try {
    const { purgeDerivativesForTargets } = require("../sync/derivatives");
    purgeDerivativesForTargets(db, userId, purgeTargets);
  } catch {
    // derivative cleanup best-effort
  }
  Audit.record(db, { userId, event: "guardian.forgotten", target: `${sourceKind}:${sourceId}`, meta: { receipts: deletedReceipts, subscriptions, obligations } }, now);
  return { receipts: deletedReceipts, subscriptions, obligations };
}

export function forgetAllGuardianDerived(db: Database, config: Config, userId: string, now: Date = new Date()): { receipts: number; subscriptions: number; obligations: number } {
  const receipts = db.query("DELETE FROM receipts WHERE user_id = ?").run(userId).changes;
  const subscriptions = db.query("DELETE FROM subscriptions WHERE user_id = ?").run(userId).changes;
  const obligations = db.query("DELETE FROM obligations WHERE user_id = ?").run(userId).changes;
  try {
    const { purgeGuardianDerivatives } = require("../sync/derivatives");
    purgeGuardianDerivatives(db, userId, { all: true });
  } catch {
    // derivative cleanup best-effort
  }
  Audit.record(db, { userId, event: "guardian.forgotten_all", target: "guardian", meta: { receipts, subscriptions, obligations } }, now);
  return { receipts, subscriptions, obligations };
}
