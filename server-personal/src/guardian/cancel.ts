import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { gateEffect, requireGrant, type GateDeps, type GateInput, type GateResult } from "../policy/gate";
import { enqueueJob } from "../jobs/queue";

export interface CancelRequestInput {
  subscriptionId?: string;
  kind?: "cancel" | "dispute";
  idempotencyKey?: string;
  grantId?: string;
  approvalId?: string;
  approvedActionHash?: string;
  merchantUrl?: string;
  actions?: unknown[];
}

export interface CancelRequestResult {
  ok: boolean;
  approvalRequired: boolean;
  status: string;
  reason: string;
  gate: GateResult;
  approvalId?: string;
  url?: string;
  actionHash?: string;
  job?: any;
  duplicate?: boolean;
}

/**
 * Cancel/dispute never performs a direct action. It only creates a browser job request
 * after policy allow + single-use approval grant consumption; otherwise it returns the
 * pending approval.
 */
export async function requestCancelOrDispute(
  db: Database,
  config: Config,
  userId: string,
  input: CancelRequestInput,
  opts: { now?: Date; metrics?: Metrics; gateDeps?: GateDeps; gate?: (input: GateInput) => Promise<GateResult> | GateResult } = {},
): Promise<CancelRequestResult> {
  const now = opts.now ?? new Date();
  if (typeof input.subscriptionId !== "string" || !input.subscriptionId.trim()) {
    throw new HttpError(422, "validation_error", "subscriptionId is required");
  }
  const kind = input.kind === "dispute" ? "dispute" : "cancel";
  const sub = db.query("SELECT * FROM subscriptions WHERE id = ? AND user_id = ?").get(input.subscriptionId.trim(), userId) as any;
  if (!sub) throw new HttpError(404, "subscription_not_found", "Subscription not found");
  const { decryptString } = require("../security/crypto");
  const { cryptoSecretFor } = require("../security/crypto");
  let merchant = "";
  try {
    merchant = decryptString(sub.merchant_ciphertext, cryptoSecretFor(config, "guardian-financial"), "guardian-financial");
  } catch {
    merchant = "";
  }
  const merchantUrl = typeof input.merchantUrl === "string" ? input.merchantUrl : null;
  const actions = Array.isArray(input.actions)
    ? input.actions
    : [
        { type: "goto", url: merchantUrl ?? "https://example.test/account" },
        { type: "text", selector: "body" },
      ];
  const actionData = {
    kind,
    subscriptionId: sub.id,
    merchant,
    merchantUrl,
    actions,
  };
  const grantId = typeof input.grantId === "string" ? input.grantId : typeof input.approvalId === "string" ? input.approvalId : undefined;
  const gateInput: GateInput = {
    userId,
    tool: "guardian",
    action: kind,
    actionData,
    scope: "subscription",
    target: sub.id,
    context: { externalOutput: false, grantId, approvedActionHash: input.approvedActionHash },
    forceApproval: true,
    now,
    metrics: opts.metrics,
  };
  const gate = opts.gate ? await opts.gate(gateInput) : await gateEffect(db, config, gateInput, opts.gateDeps ?? {});
  if (gate.decision !== "allow") {
    Audit.record(
      db,
      { userId, event: "guardian.cancel_blocked", target: sub.id, meta: { kind, decision: gate.decision, reason: gate.reason, approvalId: gate.approvalId ?? null } },
      now,
    );
    return {
      ok: false,
      approvalRequired: gate.decision === "ask",
      status: gate.status,
      reason: gate.reason,
      gate,
      approvalId: gate.approvalId,
      url: gate.url,
      actionHash: gate.actionHash,
    };
  }
  if (grantId) {
    const consumed = requireGrant(db, {
      grantId,
      actionHash: gate.actionHash ?? "",
      userId,
      now,
      metrics: opts.metrics,
    });
    if (!consumed.ok) {
      return {
        ok: false,
        approvalRequired: false,
        status: "denied",
        reason: `grant_${consumed.reason ?? "invalid"}`,
        gate: { ...gate, decision: "deny", status: "denied", reason: `grant_${consumed.reason ?? "invalid"}` },
      };
    }
  }
  const idempotencyKey = (typeof input.idempotencyKey === "string" && input.idempotencyKey.trim()) || `guardian_${kind}_${sub.id}`;
  const enqueued = enqueueJob(db, {
    userId,
    kind: "browser",
    idempotencyKey,
    payload: {
      actions,
      guardian: { kind, subscriptionId: sub.id, merchant },
      approvalId: grantId ?? null,
      requestOnly: true,
    },
    now,
    metrics: opts.metrics,
  });
  if (!enqueued.existing) {
    Audit.record(
      db,
      { userId, event: "guardian.cancel_job_requested", target: sub.id, meta: { kind, jobId: enqueued.job.id, approvalId: grantId ?? null } },
      now,
    );
    opts.metrics?.inc("guardian_cancel_requests_total", { kind });
  }
  return {
    ok: true,
    approvalRequired: false,
    status: "allowed",
    reason: gate.reason,
    gate,
    job: enqueued.job,
    duplicate: enqueued.existing,
  };
}

export function createCancelRequest(db: Database, config: Config, userId: string, input: CancelRequestInput, opts: any = {}): Promise<CancelRequestResult> {
  return requestCancelOrDispute(db, config, userId, input, opts);
}
