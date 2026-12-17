import { createHmac } from "node:crypto";
import { constantTimeEqual } from "../shared/ids";

export const WEBHOOK_TIMESTAMP_WINDOW_MS = 5 * 60 * 1000;

export function webhookSigningString(timestamp: string | number, deliveryId: string, rawBody: string): string {
  return `${timestamp}.${deliveryId}.${rawBody}`;
}

export function signWebhook(
  secret: string,
  timestamp: string | number,
  deliveryId: string,
  rawBody: string,
): string {
  const digest = createHmac("sha256", secret)
    .update(webhookSigningString(timestamp, deliveryId, rawBody), "utf8")
    .digest("base64");
  return `sha256=${digest}`;
}

export interface VerifyWebhookInput {
  secret: string;
  timestamp: string | null | undefined;
  deliveryId: string | null | undefined;
  signature: string | null | undefined;
  rawBody: string;
  nowMs?: number;
  windowMs?: number;
}

export interface VerifyWebhookResult {
  ok: boolean;
  reason?: string;
}

export function verifyWebhookSignature(input: VerifyWebhookInput): VerifyWebhookResult {
  if (!input.deliveryId || !input.timestamp || !input.signature) {
    return { ok: false, reason: "missing_headers" };
  }
  if (!/^\d+$/.test(input.timestamp)) return { ok: false, reason: "invalid_timestamp" };
  const ts = Number(input.timestamp);
  const nowMs = input.nowMs ?? Date.now();
  const windowMs = input.windowMs ?? WEBHOOK_TIMESTAMP_WINDOW_MS;
  // Timestamp is in seconds (allow millisecond timestamps only if clearly 13 digits).
  const tsMs = input.timestamp.length >= 13 ? ts : ts * 1000;
  if (!Number.isFinite(tsMs) || Math.abs(nowMs - tsMs) > windowMs) {
    return { ok: false, reason: "timestamp_out_of_range" };
  }
  const expected = signWebhook(input.secret, input.timestamp, input.deliveryId, input.rawBody);
  const candidates = input.signature
    .trim()
    .split(/\s+/)
    .filter(Boolean);
  for (const candidate of candidates) {
    if (candidate.startsWith("sha256=") && constantTimeEqual(expected, candidate)) {
      return { ok: true };
    }
  }
  return { ok: false, reason: "invalid_signature" };
}
