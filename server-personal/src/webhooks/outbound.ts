import type { Database } from "bun:sqlite";
import type { Metrics } from "../observability/metrics";
import { Audit } from "../observability/audit";
import { sha256Hex } from "../shared/ids";
import { enqueueJobTx, type JobRecord } from "../jobs/queue";
import { matchesFilter, normalizeFilter, type WebhookFilter } from "./filters";
import type { WebhookRow } from "./store";

export const OUTBOUND_WEBHOOK_JOB_KIND = "webhook_outbound";
export const OUTBOUND_WEBHOOK_DEFAULT_MAX_ATTEMPTS = 4;

export interface EmitOutboundEventOptions {
  now?: Date;
  metrics?: Metrics;
  /** Stable idempotency id for this event; callers with retried events should pass one. */
  deliveryId?: string;
  maxAttempts?: number;
}

export interface EmitOutboundEventResult {
  jobs: JobRecord[];
  existing: number;
  matched: number;
}

function parseFilterJson(text: string | null): WebhookFilter | null {
  if (!text) return null;
  try {
    return normalizeFilter(JSON.parse(text));
  } catch {
    return null;
  }
}

/**
 * Enqueues production outbound webhook deliveries for every enabled webhook with a
 * validated `destination_url` whose filter matches the event. Delivery uses the durable
 * jobs queue (persisted attempts/backoff) and the dispatcher's `webhook_outbound` worker.
 */
export function emitOutboundWebhookEvent(
  db: Database,
  userId: string,
  eventType: string,
  payload: unknown,
  opts: EmitOutboundEventOptions = {},
): EmitOutboundEventResult {
  const now = opts.now ?? new Date();
  const rows = db
    .query(
      `SELECT * FROM webhooks
       WHERE user_id = ? AND enabled = 1 AND destination_url IS NOT NULL AND destination_url <> ''
       ORDER BY created_at ASC, id ASC`,
    )
    .all(userId) as WebhookRow[];
  const eventPayload: Record<string, unknown> = {
    ...(payload && typeof payload === "object" && !Array.isArray(payload) ? (payload as Record<string, unknown>) : { data: payload }),
    event_type: eventType,
    occurredAt: now.toISOString(),
  };
  const deliveryId = opts.deliveryId ?? `evt_${sha256Hex(JSON.stringify({ eventType, payload })).slice(0, 24)}`;
  const jobs: JobRecord[] = [];
  let existing = 0;
  let matched = 0;
  for (const row of rows) {
    const filter = parseFilterJson(row.filter_json);
    if (!matchesFilter(filter, eventPayload)) continue;
    matched += 1;
    try {
      const result = enqueueJobTx(db, {
        userId,
        kind: OUTBOUND_WEBHOOK_JOB_KIND,
        idempotencyKey: `webhook_outbound:${row.id}:${deliveryId}`,
        payload: {
          webhookId: row.id,
          eventType,
          deliveryId,
          payload: eventPayload,
        },
        maxAttempts: opts.maxAttempts ?? OUTBOUND_WEBHOOK_DEFAULT_MAX_ATTEMPTS,
        now,
        metrics: opts.metrics,
      });
      if (result.existing) {
        existing += 1;
      } else {
        jobs.push(result.job);
        Audit.record(
          db,
          {
            userId,
            event: "webhook.outbound_enqueued",
            target: row.id,
            meta: { jobId: result.job.id, eventType, hasDeliveryId: Boolean(deliveryId) },
          },
          now,
        );
        opts.metrics?.inc("webhook_outbound_enqueued_total", { event: eventType });
      }
    } catch {
      // Outbound attempts must never fail the primary production event.
    }
  }
  return { jobs, existing, matched };
}

export const enqueueOutboundWebhookEvent = emitOutboundWebhookEvent;
