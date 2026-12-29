import type { Database } from "bun:sqlite";
import { existsSync, readFileSync } from "node:fs";
import type { Config } from "../shared/config";
import type { Logger } from "../shared/log";
import type { JobRecord } from "../jobs/queue";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { resolveConfined } from "../security/paths";
import type { SsrfOptions } from "../security/ssrf";
import { decryptSecret, getWebhook } from "./store";
import { deliverWebhookWithRetry } from "./retry";

export const WEBHOOK_OUTBOUND_KIND = "webhook_outbound";
export const WEBHOOK_OUTBOUND_MAX_ATTEMPTS = 4;
export const WEBHOOK_OUTBOUND_BASE_DELAY_MS = 1000;
export const WEBHOOK_OUTBOUND_MAX_DELAY_MS = 60_000;
export const WEBHOOK_OUTBOUND_TIMEOUT_MS = 15_000;
/** Hard cap for a forwarded outbound body (matches the inbound 512 KiB body cap). */
export const WEBHOOK_OUTBOUND_MAX_BODY_BYTES = 512 * 1024;

export interface WebhookOutboundJobPayload {
  webhookId?: unknown;
  deliveryId?: unknown;
  eventType?: unknown;
  /** Full raw webhook body when <=60k chars. Never contains the endpoint secret. */
  body?: unknown;
  /** File reference for >60k bodies stored under DATA_DIR/files. */
  bodyFile?: unknown;
  truncated?: unknown;
  bytes?: unknown;
}

export interface WebhookOutboundDeps {
  fetchImpl?: typeof fetch;
  sleep?: (ms: number) => Promise<void>;
  ssrf?: SsrfOptions;
  maxAttempts?: number;
  baseDelayMs?: number;
  maxDelayMs?: number;
  timeoutMs?: number;
  metrics?: Metrics;
  logger?: Logger;
  now?: () => Date;
}

export interface OutboundJobOutcome {
  state: "done" | "failed" | "cancelled";
  result?: unknown;
  error?: string;
  retryable?: boolean;
}

function readBoundedTextFile(config: Config, relPath: string): string | null {
  try {
    const abs = resolveConfined(config.dataDir, relPath);
    if (!existsSync(abs)) return null;
    const buf = readFileSync(abs);
    if (buf.byteLength <= WEBHOOK_OUTBOUND_MAX_BODY_BYTES) return buf.toString("utf8");
    return buf.subarray(0, WEBHOOK_OUTBOUND_MAX_BODY_BYTES).toString("utf8");
  } catch {
    return null;
  }
}

/**
 * Resolves the body to forward. Small accepted bodies travel in the job payload;
 * large bodies (>60k chars) are read from the stored file with a hard 512 KiB cap.
 */
export function resolveOutboundWebhookBody(config: Config, payload: WebhookOutboundJobPayload): string {
  if (typeof payload.body === "string") {
    const buf = Buffer.from(payload.body, "utf8");
    if (buf.byteLength <= WEBHOOK_OUTBOUND_MAX_BODY_BYTES) return payload.body;
    return buf.subarray(0, WEBHOOK_OUTBOUND_MAX_BODY_BYTES).toString("utf8");
  }
  if (typeof payload.bodyFile === "string" && payload.bodyFile) {
    const text = readBoundedTextFile(config, payload.bodyFile);
    if (text !== null) return text;
  }
  // Minimal fallback: never forward a secret; synthesize a bounded metadata body.
  return JSON.stringify({
    event_type: typeof payload.eventType === "string" ? payload.eventType : "unknown",
    delivery_id: typeof payload.deliveryId === "string" ? payload.deliveryId : "unknown",
  });
}

/**
 * Executes a durable `webhook_outbound` job. Reads the current webhook row before every
 * attempt: disabled/deleted webhooks are skipped, rotated secrets are used immediately and
 * the destination URL is re-validated by the SSRF-pinned fetch helper. Secrets are decrypted
 * in memory only for signing and never enter job payloads, results, audit or logs.
 */
export async function runWebhookOutboundJob(
  db: Database,
  config: Config,
  job: JobRecord,
  deps: WebhookOutboundDeps = {},
): Promise<OutboundJobOutcome> {
  const payload = (job.payload && typeof job.payload === "object" ? job.payload : {}) as WebhookOutboundJobPayload;
  const webhookId = typeof payload.webhookId === "string" ? payload.webhookId : "";
  const deliveryId = typeof payload.deliveryId === "string" ? payload.deliveryId : job.id;
  const eventType = typeof payload.eventType === "string" ? payload.eventType : "unknown";
  const now = deps.now ?? (() => new Date());
  if (!webhookId) {
    return { state: "failed", error: "invalid_webhook_outbound_payload", retryable: false };
  }
  const rawBody = resolveOutboundWebhookBody(config, payload);

  const result = await deliverWebhookWithRetry(
    {
      // The current destination URL and secret are injected per attempt by beforeAttempt.
      url: "",
      payload: null,
      rawBody,
      deliveryId,
      maxAttempts: deps.maxAttempts ?? WEBHOOK_OUTBOUND_MAX_ATTEMPTS,
      baseDelayMs: deps.baseDelayMs ?? WEBHOOK_OUTBOUND_BASE_DELAY_MS,
      maxDelayMs: deps.maxDelayMs ?? WEBHOOK_OUTBOUND_MAX_DELAY_MS,
      timeoutMs: deps.timeoutMs ?? WEBHOOK_OUTBOUND_TIMEOUT_MS,
      ssrf: deps.ssrf,
      fetchImpl: deps.fetchImpl,
      nowMs: now().getTime(),
    },
    {
      sleep: deps.sleep,
      beforeAttempt: async (attempt) => {
        // Cancellation between attempts (job cancelled while a retry sleep was pending).
        const currentJob = db.query("SELECT state FROM jobs WHERE id = ?").get(job.id) as { state?: string } | null;
        if (!currentJob || currentJob.state !== "running") {
          return { stop: true, code: "cancelled", error: "cancelled" };
        }
        const row = getWebhook(db, job.userId, webhookId);
        if (!row) return { stop: true, code: "webhook_not_found", error: "webhook_not_found" };
        if (!row.enabled) return { stop: true, code: "webhook_disabled", error: "webhook_disabled" };
        if (!row.destination_url) {
          return { stop: true, code: "webhook_destination_missing", error: "webhook_destination_missing" };
        }
        let secret: string;
        try {
          secret = decryptSecret(row, config);
        } catch (err) {
          return {
            stop: true,
            code: "webhook_secret_unavailable",
            error: err instanceof Error ? err.message : "webhook_secret_unavailable",
          };
        }
        void attempt;
        return { url: row.destination_url, secret };
      },
    },
  );

  const at = now();
  if (result.ok) {
    Audit.record(
      db,
      {
        userId: job.userId,
        event: "webhook.outbound_delivered",
        target: webhookId,
        meta: { jobId: job.id, deliveryId, eventType, attempts: result.attempts, status: result.status ?? null },
      },
      at,
    );
    deps.metrics?.inc("webhook_outbound_delivery_total", { outcome: "delivered" });
    return {
      state: "done",
      result: { delivered: true, status: result.status ?? null, attempts: result.attempts },
    };
  }

  if (result.stopped) {
    const reason = result.code ?? "stopped";
    Audit.record(
      db,
      {
        userId: job.userId,
        event: "webhook.outbound_skipped",
        target: webhookId,
        meta: { jobId: job.id, deliveryId, reason, attempts: result.attempts },
      },
      at,
    );
    deps.metrics?.inc("webhook_outbound_delivery_total", { outcome: `skipped_${reason}`.slice(0, 64) });
    return {
      state: "cancelled",
      result: { skipped: true, reason, attempts: result.attempts },
      error: reason,
    };
  }

  const code = result.code ?? "webhook_outbound_failed";
  // Bounded error text only; helpers never include the signing secret.
  const errorText = `${code}${result.status ? `:${result.status}` : ""}`;
  Audit.record(
    db,
    {
      userId: job.userId,
      event: "webhook.outbound_failed",
      target: webhookId,
      meta: {
        jobId: job.id,
        deliveryId,
        attempts: result.attempts,
        status: result.status ?? null,
        code,
        error: typeof result.error === "string" ? result.error.slice(0, 200) : null,
      },
    },
    at,
  );
  deps.metrics?.inc("webhook_outbound_delivery_total", {
    outcome: result.ssrfBlocked ? "blocked" : result.retryable ? "failed_retryable" : "failed_permanent",
  });
  if (typeof result.error === "string" && result.error) {
    deps.logger?.warn("outbound webhook delivery failed", {
      jobId: job.id,
      webhookId,
      deliveryId,
      attempts: result.attempts,
      code,
      status: result.status ?? null,
    });
  }
  return {
    state: "failed",
    result: { delivered: false, attempts: result.attempts, status: result.status ?? null, code },
    error: errorText,
    retryable: Boolean(result.retryable),
  };
}
