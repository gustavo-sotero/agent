import type { Database } from "bun:sqlite";
import { withTransaction } from "../db/Db";

export const RECEIPT_DEDUPE_WINDOW_MS = 7 * 24 * 60 * 60 * 1000;

export interface ReceiptRecordResult {
  duplicate: boolean;
  status: string;
  firstReceivedAt?: string;
}

/**
 * Records a delivery receipt keyed by (webhook_id, delivery_id). Duplicate deliveries
 * inside the 7-day window are flagged as duplicates and never dispatched again; after
 * the window the existing row is refreshed and treated as a new delivery.
 */
export function recordReceipt(
  db: Database,
  webhookId: string,
  deliveryId: string,
  status: string,
  now: Date = new Date(),
): ReceiptRecordResult {
  const ts = now.toISOString();
  return withTransaction(db, () => {
    const existing = db
      .query("SELECT id, status, received_at FROM webhook_receipts WHERE webhook_id = ? AND delivery_id = ?")
      .get(webhookId, deliveryId) as { id: number; status: string; received_at: string } | null;
    if (existing) {
      const receivedMs = Date.parse(existing.received_at);
      const withinWindow = Number.isFinite(receivedMs) && now.getTime() - receivedMs < RECEIPT_DEDUPE_WINDOW_MS;
      if (withinWindow) {
        return { duplicate: true, status: existing.status, firstReceivedAt: existing.received_at };
      }
      db.query("UPDATE webhook_receipts SET status = ?, received_at = ? WHERE id = ?").run(status, ts, existing.id);
      return { duplicate: false, status };
    }
    db.query("INSERT INTO webhook_receipts (webhook_id, delivery_id, status, received_at) VALUES (?, ?, ?, ?)").run(
      webhookId,
      deliveryId,
      status,
      ts,
    );
    return { duplicate: false, status };
  });
}

export function updateReceiptStatus(db: Database, webhookId: string, deliveryId: string, status: string): void {
  db.query("UPDATE webhook_receipts SET status = ? WHERE webhook_id = ? AND delivery_id = ?").run(status, webhookId, deliveryId);
}

export function listReceipts(db: Database, webhookId: string, limit = 50): any[] {
  return db
    .query("SELECT id, webhook_id, delivery_id, status, received_at FROM webhook_receipts WHERE webhook_id = ? ORDER BY id DESC LIMIT ?")
    .all(webhookId, Math.max(1, Math.min(limit, 200))) as any[];
}
