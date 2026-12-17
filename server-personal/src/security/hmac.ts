import { createHmac } from "node:crypto";
import { constantTimeEqual, sha256Hex } from "../shared/ids";

export interface InternalSignInput {
  method: string;
  path: string;
  body?: string | Uint8Array;
  timestampMs?: number;
}

export interface InternalSignatureHeaders {
  timestamp: string;
  signature: string;
}

function bodyText(body: string | Uint8Array | undefined): string {
  if (body === undefined) return "";
  if (typeof body === "string") return body;
  return Buffer.from(body).toString("utf8");
}

export function internalSigningString(input: { method: string; path: string; body?: string | Uint8Array; timestamp: string | number }): string {
  const body = bodyText(input.body);
  return `${String(input.timestamp)}\n${input.method.toUpperCase()}\n${input.path}\n${sha256Hex(body)}`;
}

export function hmacSha256Hex(secret: string, data: string): string {
  return createHmac("sha256", secret).update(data, "utf8").digest("hex");
}

export function signInternalRequest(secret: string, input: InternalSignInput): InternalSignatureHeaders {
  const timestamp = String(input.timestampMs ?? Date.now());
  const signingString = internalSigningString({ ...input, timestamp });
  return { timestamp, signature: hmacSha256Hex(secret, signingString) };
}

export interface VerifyInternalInput {
  secret: string;
  method: string;
  path: string;
  body?: string | Uint8Array;
  timestamp: string | null | undefined;
  signature: string | null | undefined;
  nowMs?: number;
  maxSkewMs?: number;
}

export function verifyInternalRequest(input: VerifyInternalInput): { ok: boolean; reason?: string } {
  if (!input.timestamp || !input.signature) return { ok: false, reason: "missing_signature" };
  if (!/^\d+$/.test(input.timestamp)) return { ok: false, reason: "invalid_timestamp" };
  const ts = Number(input.timestamp);
  const now = input.nowMs ?? Date.now();
  const maxSkew = input.maxSkewMs ?? 5 * 60 * 1000;
  if (!Number.isFinite(ts) || Math.abs(now - ts) > maxSkew) return { ok: false, reason: "timestamp_out_of_range" };
  const expected = hmacSha256Hex(
    input.secret,
    internalSigningString({
      method: input.method,
      path: input.path,
      body: input.body,
      timestamp: input.timestamp,
    }),
  );
  if (!constantTimeEqual(expected, input.signature.trim().toLowerCase())) {
    return { ok: false, reason: "invalid_signature" };
  }
  return { ok: true };
}
