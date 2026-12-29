import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { consumeFillGrant, markFillResult, type FillGrantView } from "./grants";
import { clearEphemeralPayload, putEphemeralPayload, takeEphemeralPayload } from "./relay";
import { getBrowserSession } from "../browser/sessions";

export interface FillHostResult {
  filled: boolean;
  error?: string;
}

export interface ExecuteFillOptions {
  now?: Date;
  metrics?: Metrics;
  /** Internal host caller (HMAC-signed InternalClient or fake): receives grant + secret buffer. */
  hostCall?: (input: {
    grant: FillGrantView;
    payloadBase64: string;
  }) => Promise<FillHostResult>;
  /** Direct worker hook for tests: receives the secret buffer; must not persist it. */
  browserEngine?: {
    goto?(url: string): Promise<void>;
    type(selector: string, text: string): Promise<void>;
    close?(): Promise<void>;
  };
  origin?: string;
  selector?: string;
  browserSessionId?: string;
  deviceId?: string;
}

function extractSecretValue(input: any): { value: string; kind?: string } | null {
  if (input === null || input === undefined) return null;
  if (typeof input === "string" || Buffer.isBuffer(input) || input instanceof Uint8Array) {
    const v = typeof input === "string" ? input : Buffer.from(input as Uint8Array).toString("utf8");
    return v.length > 0 ? { value: v } : null;
  }
  if (typeof input !== "object") return null;
  const kind = typeof input.kind === "string" ? input.kind : undefined;
  for (const key of ["secret", "value", "code", "totpCode", "totp_code", "passkey", "otp"]) {
    const raw = input[key];
    if (typeof raw === "string" && raw.length > 0) return { value: raw, kind };
    if (raw instanceof Uint8Array || Buffer.isBuffer(raw)) return { value: Buffer.from(raw as Uint8Array).toString("utf8"), kind };
  }
  return null;
}

/** Returns only truthy when payload fields are present without exposing their values. */
export function hasEphemeralSecret(input: any): boolean {
  return extractSecretValue(input) !== null;
}

export function createFillGrantFromRequestBody(
  db: Database,
  config: Config,
  userId: string,
  deviceId: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics } = {},
): FillGrantView {
  const { createFillGrant } = require("./grants");
  return createFillGrant(db, config, userId, deviceId, input, opts);
}

/**
 * Executes an already-approved single-use fill grant. Secret bytes exist only in memory,
 * are relayed to the internal host/browser engine, and are zeroed in finally. Responses
 * contain only {filled:boolean} plus an error code — never the value.
 */
export async function executeEphemeralFill(
  db: Database,
  config: Config,
  userId: string,
  deviceId: string,
  grantId: string,
  secretInput: any,
  opts: ExecuteFillOptions = {},
): Promise<{ filled: boolean; error?: string }> {
  const now = opts.now ?? new Date();
  const grantRow = db.query("SELECT * FROM vault_fill_grants WHERE id = ? AND user_id = ?").get(grantId, userId) as any;
  if (!grantRow) throw new HttpError(404, "fill_grant_not_found", "Fill grant not found");
  const grant: FillGrantView = {
    id: grantRow.id,
    grantId: grantRow.id,
    userId: grantRow.user_id,
    deviceId: grantRow.device_id,
    browserSessionId: grantRow.browser_session_id,
    origin: grantRow.origin,
    selector: grantRow.selector,
    ttlSeconds: grantRow.ttl_seconds,
    kind: grantRow.kind,
    state: grantRow.state,
    expiresAt: grantRow.expires_at,
    consentAt: grantRow.consent_at,
    biometricAt: grantRow.biometric_at,
    consumedAt: grantRow.consumed_at,
    revokedAt: grantRow.revoked_at,
    createdAt: grantRow.created_at,
    updatedAt: grantRow.updated_at,
  };
  const secret = extractSecretValue(secretInput);
  if (!secret) throw new HttpError(422, "ephemeral_secret_required", "An ephemeral secret/code is required");
  if (secret.value.length > 4096) throw new HttpError(413, "payload_too_large", "Ephemeral payload is too large");
  if (deviceId && grant.deviceId !== deviceId) throw new HttpError(403, "binding_mismatch", "Fill grant device binding mismatch");
  if (opts.origin && opts.origin !== grant.origin) throw new HttpError(403, "binding_mismatch", "Fill grant origin binding mismatch");
  if (opts.selector && opts.selector !== grant.selector) throw new HttpError(403, "binding_mismatch", "Fill grant selector binding mismatch");
  if (opts.browserSessionId && opts.browserSessionId !== grant.browserSessionId) throw new HttpError(403, "binding_mismatch", "Fill grant session binding mismatch");

  if (grant.browserSessionId) {
    const session = getBrowserSession(db, config, userId, grant.browserSessionId, { now, metrics: opts.metrics });
    if (!session || session.status !== "active") {
      throw new HttpError(410, "browser_session_inactive", "Browser session is not active");
    }
  }
  const consumed = consumeFillGrant(db, userId, grantId, {
    deviceId,
    browserSessionId: opts.browserSessionId ?? grant.browserSessionId,
    origin: opts.origin ?? grant.origin,
    selector: opts.selector ?? grant.selector,
  }, now);
  if (!consumed.ok) {
    Audit.record(db, { userId, event: "vault.fill_rejected", target: grantId, meta: { reason: consumed.code ?? "invalid" } }, now);
    opts.metrics?.inc("vault_fill_rejected_total", { reason: consumed.code ?? "invalid" });
    const status = consumed.code === "expired" ? 410 : consumed.code === "revoked" ? 410 : consumed.code === "not_found" ? 404 : 409;
    throw new HttpError(status, consumed.code ?? "fill_rejected", `Fill grant rejected: ${consumed.code ?? "invalid"}`);
  }

  const payload = Buffer.from(secret.value, "utf8");
  putEphemeralPayload(grantId, userId, payload);
  let filled = false;
  let errorCode: string | undefined;
  try {
    if (opts.browserEngine) {
      const engine = opts.browserEngine;
      const buf = takeEphemeralPayload(grantId, userId) ?? payload;
      try {
        if (grant.origin && engine.goto) await engine.goto(grant.origin);
        await engine.type(grant.selector, buf.toString("utf8"));
        filled = true;
      } finally {
        buf.fill(0);
        try {
          await engine.close?.();
        } catch {
          // ignore close failure
        }
      }
    } else if (opts.hostCall) {
      const buf = takeEphemeralPayload(grantId, userId) ?? payload;
      try {
        const result = await opts.hostCall({ grant, payloadBase64: buf.toString("base64") });
        filled = Boolean(result?.filled);
        errorCode = result?.error ? String(result.error).slice(0, 64) : undefined;
      } finally {
        buf.fill(0);
      }
    } else {
      errorCode = "host_unavailable";
      filled = false;
    }
    markFillResult(db, userId, grantId, filled, errorCode ?? null, now);
    Audit.record(
      db,
      { userId, event: "vault.fill_executed", target: grantId, meta: { filled, error: errorCode ?? null, kind: secret.kind ?? grant.kind } },
      now,
    );
    opts.metrics?.inc("vault_fill_executed_total", { outcome: filled ? "filled" : "failed" });
    return filled ? { filled: true } : { filled: false, ...(errorCode ? { error: errorCode } : {}) };
  } catch (err) {
    const code = err instanceof HttpError ? err.code : err instanceof Error && /^[a-z0-9_]+$/i.test(err.message) ? err.message.slice(0, 64) : "fill_failed";
    markFillResult(db, userId, grantId, false, code, now);
    Audit.record(db, { userId, event: "vault.fill_failed", target: grantId, meta: { error: code } }, now);
    opts.metrics?.inc("vault_fill_executed_total", { outcome: "failed" });
    // Never include err.message when it might echo payload/secret; code only.
    return { filled: false, error: code };
  } finally {
    payload.fill(0);
    clearEphemeralPayload(grantId, userId);
  }
}
