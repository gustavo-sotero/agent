import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { gateEffect, requireGrant, type GateDeps, type GateInput, type GateResult } from "../policy/gate";
import { computeActionHash } from "../policy/approvals";
import { PartnerNotConfiguredError, createIssuerAdapter, type IssuerAdapter, type PartnerConfig } from "./issuerAdapter";

export const CARD_FIELD_RE =
  /^(pan|card|card_?number|cardnumber|cvv|cvc|cvv2|security_?code|expiry|exp_?month|exp_?year|expiration|cardholder|cc_?number|credit_?card|pin)$/i;

const PAN_VALUE_RE = /^\d{13,19}$/;

export function assertNoCardFields(value: unknown, path = ""): void {
  if (value === null || value === undefined) return;
  if (Array.isArray(value)) {
    value.forEach((v, i) => assertNoCardFields(v, `${path}[${i}]`));
    return;
  }
  if (typeof value === "object") {
    for (const [key, v] of Object.entries(value as Record<string, unknown>)) {
      if (CARD_FIELD_RE.test(key)) {
        throw new HttpError(422, "card_data_forbidden", `Card data field "${key}" is not accepted or stored`);
      }
      if (typeof v === "string" && /^\d{13,19}$/.test(v.replace(/[\s-]/g, "")) && (key.toLowerCase().includes("card") || key.toLowerCase().includes("pan") || key.toLowerCase().includes("account"))) {
        throw new HttpError(422, "card_data_forbidden", "PAN-like card data is not accepted or stored");
      }
      assertNoCardFields(v, path ? `${path}.${key}` : key);
    }
    return;
  }
  if (typeof value === "string" && PAN_VALUE_RE.test(value.replace(/[\s-]/g, ""))) {
    // Reject bare PAN-like values when submitted as a payment field value.
    throw new HttpError(422, "card_data_forbidden", "PAN-like card data is not accepted or stored");
  }
}

function parseCents(input: any): number {
  const raw = input.amountCents ?? input.amount_cents ?? input.valueCents;
  if (raw !== undefined) {
    const n = Number(raw);
    if (!Number.isFinite(n) || n <= 0) throw new HttpError(422, "validation_error", "amountCents must be positive");
    return Math.round(n);
  }
  const val = input.value ?? input.amount ?? input.total;
  if (val !== undefined) {
    const n = Number(val);
    if (!Number.isFinite(n) || n <= 0) throw new HttpError(422, "validation_error", "value must be positive");
    return Math.round(n * 100);
  }
  throw new HttpError(422, "validation_error", "value or amountCents is required");
}

export interface PaymentRequestOptions {
  now?: Date;
  metrics?: Metrics;
  gateDeps?: GateDeps;
  gate?: (input: GateInput) => Promise<GateResult> | GateResult;
  issuerAdapter?: IssuerAdapter;
  partnerConfig?: PartnerConfig;
  biometric?: boolean;
}

export interface PaymentRequestResult {
  ok: boolean;
  status: string;
  approvalRequired: boolean;
  approvalId?: string;
  url?: string;
  actionHash?: string;
  reason?: string;
  invoice?: {
    mode: "manual" | "partner";
    flow: "private_form_manual" | "card_issuer_partner";
    privateForm: boolean;
    manualPurchase: boolean;
    approvalRequired: true;
    issuerConfigured: boolean;
    partner?: string;
    merchant: string;
    value: number;
    amountCents: number;
    currency: string;
    total: string;
    authorization?: { id: string; status: string; partner: string };
  };
}

export async function createPaymentRequest(
  db: Database,
  config: Config,
  userId: string,
  input: any,
  opts: PaymentRequestOptions = {},
): Promise<PaymentRequestResult> {
  const now = opts.now ?? new Date();
  if (!input || typeof input !== "object" || Array.isArray(input)) throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  assertNoCardFields(input);
  const merchant = typeof input.merchant === "string" ? input.merchant.trim().slice(0, 200) : "";
  if (!merchant) throw new HttpError(422, "validation_error", "merchant is required");
  const amountCents = parseCents(input);
  const currency = (typeof input.currency === "string" && input.currency.trim() ? input.currency.trim().toUpperCase() : "USD").slice(0, 3);
  if (!/^[A-Z]{3}$/.test(currency)) throw new HttpError(422, "validation_error", "currency must be a 3-letter code");
  const partner = config.cardIssuerPartner?.trim() || null;
  const mode: "manual" | "partner" = partner ? "partner" : "manual";
  const actionData = { mode, merchant, amountCents, currency, privateForm: mode === "manual", manualPurchase: mode === "manual" };
  const grantId = typeof input.grantId === "string" ? input.grantId : typeof input.approvalId === "string" ? input.approvalId : undefined;
  // Partner mode validates biometric + a registered/configured adapter BEFORE the gate so an
  // unimplemented partner fails closed with 503 and never creates an approval prompt.
  let partnerAdapter: IssuerAdapter | undefined;
  if (mode === "partner") {
    const biometric = opts.biometric === true || input.biometric === true || input.biometrics === true;
    if (!biometric) throw new HttpError(422, "biometric_required", "Biometric confirmation is required for partner payments");
    partnerAdapter = opts.issuerAdapter ?? createIssuerAdapter(config, { partnerConfig: opts.partnerConfig });
    if (!partnerAdapter.isConfigured()) {
      Audit.record(db, { userId, event: "vault.payment_partner_not_configured", target: merchant, meta: { partner } }, now);
      opts.metrics?.inc("vault_payment_partner_not_configured_total");
      throw new HttpError(503, "partner_not_configured", "Card issuer partner is not configured; use the manual private form");
    }
  }
  const gateInput: GateInput = {
    userId,
    tool: "vault",
    action: "payment_request",
    actionData,
    scope: "vault",
    target: merchant,
    context: { externalOutput: false, grantId, approvedActionHash: input.approvedActionHash },
    forceApproval: true,
    now,
    metrics: opts.metrics,
  };
  const gate = opts.gate ? await opts.gate(gateInput) : await gateEffect(db, config, gateInput, opts.gateDeps ?? {});
  if (gate.decision === "deny") {
    Audit.record(db, { userId, event: "vault.payment_request_denied", target: merchant, meta: { reason: gate.reason, mode } }, now);
    return { ok: false, status: "denied", approvalRequired: false, reason: gate.reason, approvalId: gate.approvalId, url: gate.url };
  }
  if (grantId && mode === "manual") {
    // Manual payments require the approved grant to be consumed atomically against the
    // exact action hash computed by the gate (partner path consumes in issuerAdapter with token).
    const consumed = requireGrant(db, {
      grantId,
      actionHash: gate.actionHash ?? computeActionHash(actionData, "vault", config.redactValues),
      userId,
      now,
      metrics: opts.metrics,
    });
    if (!consumed.ok) {
      Audit.record(
        db,
        { userId, event: "vault.payment_request_denied", target: merchant, meta: { reason: `grant_${consumed.reason ?? "invalid"}`, mode } },
        now,
      );
      return {
        ok: false,
        status: "denied",
        approvalRequired: false,
        reason: `grant_${consumed.reason ?? "invalid"}`,
        approvalId: grantId,
        url: gate.url,
        actionHash: gate.actionHash,
      };
    }
  }
  if (mode === "manual") {
    const invoice = {
      mode: "manual" as const,
      flow: "private_form_manual" as const,
      privateForm: true,
      manualPurchase: true,
      approvalRequired: true as const,
      issuerConfigured: false,
      merchant,
      value: Number((amountCents / 100).toFixed(2)),
      amountCents,
      currency,
      total: `${(amountCents / 100).toFixed(2)} ${currency}`,
    };
    Audit.record(
      db,
      {
        userId,
        event: "vault.payment_request_manual",
        target: merchant,
        meta: { amountCents, currency, approvalId: gate.approvalId ?? null, approvalRequired: true },
      },
      now,
    );
    opts.metrics?.inc("vault_payment_requests_total", { mode: "manual" });
    return {
      ok: true,
      status: gate.decision === "ask" ? "approval_required" : "manual_required",
      approvalRequired: true,
      approvalId: gate.approvalId,
      url: gate.url,
      actionHash: gate.actionHash,
      reason: "manual_private_form_no_card_storage",
      invoice,
    };
  }

  // Configured partner path: biometric + adapter were validated before the gate; execution
  // still requires an approved single-use grant and token.
  const adapter = partnerAdapter!;
  if (gate.decision !== "allow") {
    // Partner payments require an approved grant; return pending approval rather than charging.
    return {
      ok: false,
      status: "approval_required",
      approvalRequired: true,
      approvalId: gate.approvalId,
      url: gate.url,
      actionHash: gate.actionHash,
      reason: gate.reason,
      invoice: {
        mode: "partner",
        flow: "card_issuer_partner",
        privateForm: false,
        manualPurchase: false,
        approvalRequired: true,
        issuerConfigured: true,
        partner,
        merchant,
        value: Number((amountCents / 100).toFixed(2)),
        amountCents,
        currency,
        total: `${(amountCents / 100).toFixed(2)} ${currency}`,
      },
    };
  }
  const approvalId = grantId ?? (gate.approvalId as string | undefined);
  if (!approvalId) throw new HttpError(422, "approval_required", "An approvalId is required for partner payments");
  try {
    const expectedActionHash = computeActionHash(actionData, "vault", config.redactValues);
    const authResult = await adapter.authorize(db, {
      userId,
      approvalId,
      merchant,
      amountCents,
      currency,
      paymentToken: typeof input.paymentToken === "string" ? input.paymentToken : typeof input.cardToken === "string" ? input.cardToken : null,
      expectedActionHash,
      now,
    });
    Audit.record(
      db,
      {
        userId,
        event: "vault.payment_partner_authorized",
        target: merchant,
        meta: { partner, amountCents, currency, authorizationId: authResult.authorizationId },
      },
      now,
    );
    opts.metrics?.inc("vault_payment_requests_total", { mode: "partner" });
    return {
      ok: true,
      status: "authorized",
      approvalRequired: true,
      approvalId,
      invoice: {
        mode: "partner",
        flow: "card_issuer_partner",
        privateForm: false,
        manualPurchase: false,
        approvalRequired: true,
        issuerConfigured: true,
        partner,
        merchant,
        value: Number((amountCents / 100).toFixed(2)),
        amountCents,
        currency,
        total: `${(amountCents / 100).toFixed(2)} ${currency}`,
        authorization: { id: authResult.authorizationId, status: authResult.status, partner: authResult.partner },
      },
    };
  } catch (err: any) {
    if (err instanceof PartnerNotConfiguredError || err?.code === "partner_not_configured") {
      opts.metrics?.inc("vault_payment_partner_not_configured_total");
      throw new HttpError(503, "partner_not_configured", "Card issuer partner is not configured; use the manual private form");
    }
    const code = typeof err?.code === "string" ? err.code : "payment_failed";
    Audit.record(db, { userId, event: "vault.payment_partner_failed", target: merchant, meta: { partner, code } }, now);
    opts.metrics?.inc("vault_payment_partner_failed_total", { code });
    throw new HttpError(code === "approval_not_found" ? 404 : 403, code, `Partner payment refused: ${code}`);
  }
}
