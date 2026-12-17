import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { constantTimeEqual, newId, sha256Hex } from "../shared/ids";
import { withTransaction } from "../db/Db";

export class PartnerNotConfiguredError extends Error {
  code = "partner_not_configured";
  constructor(message = "Card issuer partner is not configured") {
    super(message);
    this.name = "PartnerNotConfiguredError";
  }
}

export interface IssuerAuthorizationInput {
  userId: string;
  approvalId?: string | null;
  merchant: string;
  amountCents: number;
  currency: string;
  paymentToken?: string | null;
  expectedActionHash?: string;
  now?: Date;
}

export interface IssuerAuthorizationResult {
  ok: true;
  authorizationId: string;
  partner: string;
  status: "authorized";
}

export interface IssuerAdapter {
  readonly partner: string;
  isConfigured(): boolean;
  authorize(db: Database, input: IssuerAuthorizationInput): Promise<IssuerAuthorizationResult>;
}

export class DisabledIssuerAdapter implements IssuerAdapter {
  readonly partner: string;
  constructor(partner = "unset") {
    this.partner = partner;
  }
  isConfigured(): boolean {
    return false;
  }
  async authorize(): Promise<IssuerAuthorizationResult> {
    throw new PartnerNotConfiguredError();
  }
}

export interface PartnerConfig {
  partner: string;
  ceilingCents: number;
  merchant?: string;
  currency?: string;
}

/**
 * Optional partner-only adapter for tests/contracts. Never enabled by default and never
 * touches the network here. Enforces single-use payment token hash, value ceiling,
 * merchant allow-match and an approved single-use approval record.
 */
export class PartnerIssuerAdapter implements IssuerAdapter {
  readonly partner: string;
  private readonly ceilingCents: number;
  private readonly merchant?: string;
  private readonly expectedCurrency?: string;

  constructor(private readonly cfg: PartnerConfig) {
    this.partner = cfg.partner;
    this.ceilingCents = cfg.ceilingCents;
    this.merchant = cfg.merchant?.toLowerCase();
    this.expectedCurrency = cfg.currency?.toUpperCase();
  }

  isConfigured(): boolean {
    return true;
  }

  async authorize(db: Database, input: IssuerAuthorizationInput): Promise<IssuerAuthorizationResult> {
    const now = input.now ?? new Date();
    if (!input.approvalId) throw Object.assign(new Error("approval_required"), { code: "approval_required" });
    const approval = db.query("SELECT * FROM approvals WHERE id = ? AND user_id = ?").get(input.approvalId, input.userId) as any;
    if (!approval) throw Object.assign(new Error("approval_not_found"), { code: "approval_not_found" });
    if (approval.state !== "approved" || approval.consumed_at) {
      throw Object.assign(new Error("approval_not_approved"), { code: "approval_not_approved" });
    }
    if (now.getTime() > Date.parse(approval.expires_at)) {
      throw Object.assign(new Error("approval_expired"), { code: "approval_expired" });
    }
    if (input.expectedActionHash && !constantTimeEqual(String(approval.action_hash ?? ""), input.expectedActionHash)) {
      throw Object.assign(new Error("action_hash_mismatch"), { code: "action_hash_mismatch" });
    }
    if (this.merchant && input.merchant.trim().toLowerCase() !== this.merchant) {
      throw Object.assign(new Error("merchant_mismatch"), { code: "merchant_mismatch" });
    }
    if (this.expectedCurrency && input.currency.toUpperCase() !== this.expectedCurrency) {
      throw Object.assign(new Error("currency_mismatch"), { code: "currency_mismatch" });
    }
    if (!Number.isFinite(input.amountCents) || input.amountCents <= 0 || input.amountCents > this.ceilingCents) {
      throw Object.assign(new Error("ceiling_exceeded"), { code: "ceiling_exceeded" });
    }
    if (typeof input.paymentToken !== "string" || input.paymentToken.trim().length < 8) {
      throw Object.assign(new Error("payment_token_required"), { code: "payment_token_required" });
    }
    const tokenHash = sha256Hex(`issuer:${this.partner}:${input.paymentToken.trim()}`);
    // Token consumption and approval consumption are atomic: a failed approval update
    // rolls back the token insert, and vice versa.
    withTransaction(db, () => {
      try {
        db.query("INSERT INTO vault_issuer_consumed (user_id, token_hash, created_at) VALUES (?, ?, ?)").run(
          input.userId,
          tokenHash,
          now.toISOString(),
        );
      } catch {
        throw Object.assign(new Error("token_reused"), { code: "token_reused" });
      }
      const consumed = db
        .query(
          "UPDATE approvals SET consumed_at = ?, updated_at = ? WHERE id = ? AND user_id = ? AND state = 'approved' AND consumed_at IS NULL AND action_hash = ?",
        )
        .run(now.toISOString(), now.toISOString(), input.approvalId, input.userId, String(approval.action_hash ?? ""));
      if (consumed.changes !== 1) throw Object.assign(new Error("approval_not_approved"), { code: "approval_not_approved" });
    });
    return { ok: true, authorizationId: newId("pay"), partner: this.partner, status: "authorized" };
  }
}

export function createIssuerAdapter(
  config: Config,
  opts: { partnerConfig?: PartnerConfig } = {},
): IssuerAdapter {
  const partner = config.cardIssuerPartner?.trim();
  if (!partner) return new DisabledIssuerAdapter("unset");
  if (opts.partnerConfig && opts.partnerConfig.partner === partner) {
    return new PartnerIssuerAdapter(opts.partnerConfig);
  }
  // Configured partner without an implemented/registered adapter remains disabled.
  return new DisabledIssuerAdapter(partner);
}
