import type { Database } from "bun:sqlite";
import {
  DEFAULT_APPROVAL_TTL_S,
  PolicyValidationError,
  validatePolicy,
  type PolicyDocument,
  type PolicyEvaluation,
  type PolicyLimits,
  type PolicyRequest,
  type PolicyRule,
  type QuietHours,
  type UsageSnapshot,
} from "./schema";
import { checkLimits, usageSnapshot } from "./limits";
import { loadPolicy } from "./store";
import { isPaused } from "./killswitch";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { computeActionHash, consumeGrant, createApproval, getApprovalRow, type ApprovalView } from "./approvals";
import type { Config } from "../shared/config";

function minutesOf(hhmm: string): number {
  const [h, m] = hhmm.split(":").map(Number);
  return h * 60 + m;
}

export function inQuietHours(q: QuietHours, now: Date): boolean {
  let hhmm: string;
  try {
    const parts = new Intl.DateTimeFormat("en-GB", {
      timeZone: q.timezone,
      hour: "2-digit",
      minute: "2-digit",
      hour12: false,
    }).formatToParts(now);
    const hour = parts.find((p) => p.type === "hour")?.value ?? "00";
    const minute = parts.find((p) => p.type === "minute")?.value ?? "00";
    hhmm = `${hour === "24" ? "00" : hour}:${minute}`;
  } catch {
    // Unknown timezone: fail closed.
    return true;
  }
  const current = minutesOf(hhmm);
  const start = minutesOf(q.start);
  const end = minutesOf(q.end);
  if (start === end) return false;
  if (start < end) return current >= start && current < end;
  return current >= start || current < end;
}

function matchesScope(rule: PolicyRule, req: PolicyRequest): boolean {
  if (!rule.scope || rule.scope === "global" || rule.scope === "tool") {
    if (rule.target && rule.target !== req.target) return false;
    return true;
  }
  if (req.scope !== rule.scope) return false;
  if (rule.target !== undefined) return req.target === rule.target;
  return true;
}

function ruleMatches(rule: PolicyRule, req: PolicyRequest): boolean {
  if (rule.tool && rule.tool !== req.tool) return false;
  if (rule.action && rule.action !== req.action) return false;
  if (!matchesScope(rule, req)) return false;
  return true;
}

function specificity(rule: PolicyRule): number {
  const hasTool = Boolean(rule.tool);
  const hasAction = Boolean(rule.action);
  // Explicit scope outranks a global rule with the same tool/action filters.
  const scopeBonus = rule.scope && rule.scope !== "global" ? 1 : 0;
  if (hasTool && hasAction) return 5 + scopeBonus;
  if (hasTool) return 3 + scopeBonus;
  if (rule.target) return 2;
  if (rule.scope && rule.scope !== "global") return 2;
  return 1;
}

function decisionPriority(rule: PolicyRule): number {
  return rule.decision === "deny" ? 3 : rule.decision === "ask" ? 2 : 1;
}

export function selectRule(doc: PolicyDocument, req: PolicyRequest): PolicyRule | null {
  let best: PolicyRule | null = null;
  let bestScore = -1;
  let bestPriority = -1;
  for (const rule of doc.rules) {
    if (!ruleMatches(rule, req)) continue;
    const score = specificity(rule);
    const priority = decisionPriority(rule);
    if (score > bestScore || (score === bestScore && priority > bestPriority)) {
      best = rule;
      bestScore = score;
      bestPriority = priority;
    }
  }
  return best;
}

function evaluateValidated(
  doc: PolicyDocument,
  req: PolicyRequest,
  usage: UsageSnapshot,
  now: Date,
): PolicyEvaluation {
  const rule = selectRule(doc, req);
  if (!rule) {
    return {
      decision: "ask",
      ruleId: null,
      reason: "default_ask",
      ttl: DEFAULT_APPROVAL_TTL_S,
      onTimeout: "deny",
    };
  }
  const ttl = rule.approval_ttl_s ?? DEFAULT_APPROVAL_TTL_S;
  const onTimeout = rule.on_timeout ?? "deny";
  if (rule.quiet_hours && inQuietHours(rule.quiet_hours, now)) {
    return {
      decision: "deny",
      ruleId: rule.id,
      reason: "quiet_hours",
      limits: rule.limits,
      ttl,
      onTimeout,
    };
  }
  const limitCheck = checkLimits(rule.limits, usage, req.cost);
  if (!limitCheck.allowed) {
    return {
      decision: "deny",
      ruleId: rule.id,
      reason: `limit_exceeded:${limitCheck.exceeded}`,
      limits: rule.limits,
      ttl,
      onTimeout,
    };
  }
  const result: PolicyEvaluation = {
    decision: rule.decision,
    ruleId: rule.id,
    reason: "rule_match",
    ttl,
    onTimeout,
  };
  if (rule.limits) result.limits = rule.limits;
  return result;
}

/**
 * Evaluates a policy document against a request. Unknown tools/actions default to `ask`.
 * Any parse/validation failure fails closed with `deny`.
 */
export function evaluate(
  policy: PolicyDocument | unknown,
  request: PolicyRequest,
  usage: UsageSnapshot = { money_cents: 0, tokens: 0, messages: 0, jobs_per_day: 0 },
  now?: Date,
): PolicyEvaluation {
  let doc: PolicyDocument;
  try {
    // Version 0 is the implicit default document returned before any policy was saved.
    const normalized =
      policy && typeof policy === "object" && !Array.isArray(policy) && (policy as any).version === 0 &&
      Array.isArray((policy as any).rules) && (policy as any).rules.length === 0
        ? { version: 1, rules: [] }
        : policy;
    doc = validatePolicy(normalized);
  } catch (err) {
    return {
      decision: "deny",
      ruleId: null,
      reason: err instanceof PolicyValidationError ? `policy_invalid:${err.message}` : "policy_invalid",
      ttl: DEFAULT_APPROVAL_TTL_S,
      onTimeout: "deny",
    };
  }
  if (typeof request?.tool !== "string" || request.tool.trim() === "") {
    return {
      decision: "deny",
      ruleId: null,
      reason: "invalid_request",
      ttl: DEFAULT_APPROVAL_TTL_S,
      onTimeout: "deny",
    };
  }
  const at = request.now ?? now ?? new Date();
  return evaluateValidated(doc, request, usage, at);
}

export function evaluateLimitsOnly(
  limits: PolicyLimits | undefined,
  usage: UsageSnapshot,
  cost?: PolicyRequest["cost"],
): boolean {
  return checkLimits(limits, usage, cost).allowed;
}

export interface EvaluatePolicyInput {
  userId: string;
  tool: string;
  action: string;
  scope?: string;
  target?: string;
  payload?: unknown;
  interactive?: boolean;
  idempotencyKey?: string;
  /** Optional previously issued approval presented by the caller for hash-bound validation. */
  approvalId?: string;
  cost?: PolicyRequest["cost"];
  now?: Date;
}

export type PolicyGateConfig = Partial<Pick<Config, "approvalHmacKey" | "redactValues">>;

export interface EvaluatePolicyOptions {
  config?: PolicyGateConfig;
  now?: Date;
  metrics?: Metrics;
}

export interface PolicyEvaluateResult {
  decision: "allow" | "ask" | "deny";
  reason: string;
  ruleId: string | null;
  approvalId?: string;
  approvalToken?: string;
  actionHash?: string;
  expiresAt?: string;
}

export interface CheckPolicyApprovalInput {
  userId: string;
  approvalId: string;
  payload?: unknown;
  scope?: string | null;
  config?: PolicyGateConfig;
  now?: Date;
  metrics?: Metrics;
  consume?: boolean;
}

export interface CheckPolicyApprovalResult {
  ok: boolean;
  code?: string;
  actionHash: string;
  approval?: ApprovalView;
}

export function policyApprovalHash(payload: unknown, scope: string | null | undefined, config?: PolicyGateConfig): string {
  return computeActionHash(payload ?? {}, scope ?? "", config?.redactValues ?? []);
}

/**
 * Validates a hash-bound, single-use approval for a policy payload. Precedence:
 * missing/not approved -> approval_required; denied -> approval_denied; expired -> approval_expired;
 * consumed -> approval_reused; wrong action hash -> approval_mismatch.
 */
export function checkPolicyApproval(db: Database, input: CheckPolicyApprovalInput): CheckPolicyApprovalResult {
  const now = input.now ?? new Date();
  const actionHash = policyApprovalHash(input.payload, input.scope, input.config);
  const row = getApprovalRow(db, input.approvalId);
  if (!row || row.user_id !== input.userId) return { ok: false, code: "approval_required", actionHash };
  if (row.state === "denied") return { ok: false, code: "approval_denied", actionHash, approval: approvalView(row) };
  if (row.state === "expired" || now.getTime() > Date.parse(row.expires_at)) {
    if (row.state === "pending" && row.consumed_at === null) {
      db.query("UPDATE approvals SET state = 'expired', decided_at = COALESCE(decided_at, ?), updated_at = ? WHERE id = ? AND state = 'pending'")
        .run(now.toISOString(), now.toISOString(), row.id);
    }
    return { ok: false, code: "approval_expired", actionHash, approval: approvalView(getApprovalRow(db, row.id) ?? row) };
  }
  if (row.consumed_at) return { ok: false, code: "approval_reused", actionHash, approval: approvalView(row) };
  if (row.state !== "approved") return { ok: false, code: "approval_required", actionHash, approval: approvalView(row) };
  if (row.action_hash !== actionHash) return { ok: false, code: "approval_mismatch", actionHash, approval: approvalView(row) };
  if (input.consume) {
    const consumed = consumeGrant(db, row.id, actionHash, { now, metrics: input.metrics });
    if (!consumed.ok) {
      const reason = consumed.reason === "not_approved" ? "approval_required" : `approval_${consumed.reason ?? "invalid"}`;
      return { ok: false, code: reason, actionHash, approval: consumed.approval };
    }
    return { ok: true, actionHash, approval: consumed.approval };
  }
  return { ok: true, actionHash, approval: approvalView(row) };
}

/**
 * DB-backed policy gate helper shared by room turns, vault fill and inbound attachment ingestion.
 * Loads the user's policy (invalid -> deny), evaluates with usage limits, and on `ask` either
 * validates the presented hash-bound approval (single-use consumption is left to the caller at
 * execution time) or creates a fresh approval record. Never returns a model-supplied bypass.
 */
export function evaluatePolicy(
  db: Database,
  input: EvaluatePolicyInput,
  opts: EvaluatePolicyOptions = {},
): PolicyEvaluateResult {
  const now = input.now ?? opts.now ?? new Date();
  const metrics = opts.metrics;
  const scope = input.scope ?? input.target ?? null;
  const payload = input.payload ?? {};
  const config = opts.config;
  try {
    const loaded = loadPolicy(db, input.userId);
    if (!loaded.valid) {
      const reason = `policy_invalid:${loaded.error ?? "parse_error"}`;
      Audit.record(db, { userId: input.userId, event: "policy.denied", target: input.tool, meta: { action: input.action, reason } }, now);
      metrics?.inc("policy_denials_total", { tool: input.tool, reason });
      return { decision: "deny", reason, ruleId: null };
    }
    const pausedScope = input.scope === "routine" || input.scope === "agent" ? input.scope : null;
    if (isPaused(db, input.userId, {
      routineId: pausedScope === "routine" ? input.target ?? null : null,
      agentId: pausedScope === "agent" ? input.target ?? null : null,
    }).paused) {
      const reason = "paused";
      Audit.record(db, { userId: input.userId, event: "policy.denied", target: input.tool, meta: { action: input.action, reason } }, now);
      metrics?.inc("policy_denials_total", { tool: input.tool, reason });
      return { decision: "deny", reason, ruleId: null };
    }
    const usage = usageSnapshot(db, input.userId, now);
    const evaluation = evaluate(
      { version: loaded.version, rules: loaded.rules },
      { tool: input.tool, action: input.action, scope: input.scope, target: input.target, now, cost: input.cost },
      usage,
      now,
    );
    const actionHash = policyApprovalHash(payload, scope, config);
    if (evaluation.decision === "deny") {
      Audit.record(
        db,
        {
          userId: input.userId,
          event: "policy.denied",
          target: input.tool,
          meta: { action: input.action, ruleId: evaluation.ruleId, reason: evaluation.reason, scope },
        },
        now,
      );
      metrics?.inc("policy_denials_total", { tool: input.tool, reason: evaluation.reason });
      return { decision: "deny", reason: evaluation.reason, ruleId: evaluation.ruleId };
    }
    if (evaluation.decision === "ask") {
      if (input.interactive === false) {
        // Background/non-interactive callers cannot answer a prompt: report ask without
        // creating an orphan approval row or exposing an approval token.
        Audit.record(
          db,
          {
            userId: input.userId,
            event: "policy.ask",
            target: input.tool,
            meta: { action: input.action, ruleId: evaluation.ruleId, scope, nonInteractive: true },
          },
          now,
        );
        metrics?.inc("policy_ask_total", { tool: input.tool });
        return { decision: "ask", reason: evaluation.reason, ruleId: evaluation.ruleId };
      }
      if (input.approvalId) {
        const approval = checkPolicyApproval(db, {
          userId: input.userId,
          approvalId: input.approvalId,
          payload,
          scope,
          config,
          now,
          metrics,
        });
        if (approval.ok) {
          Audit.record(
            db,
            {
              userId: input.userId,
              event: "policy.allowed",
              target: input.tool,
              meta: { action: input.action, ruleId: evaluation.ruleId, approvalId: input.approvalId, reason: "approval_approved" },
            },
            now,
          );
          metrics?.inc("policy_allowed_total", { tool: input.tool });
          return { decision: "allow", reason: "approval_approved", ruleId: evaluation.ruleId, approvalId: input.approvalId, actionHash };
        }
        const reason = approval.code ?? "approval_required";
        Audit.record(
          db,
          {
            userId: input.userId,
            event: "policy.denied",
            target: input.tool,
            meta: { action: input.action, ruleId: evaluation.ruleId, reason, approvalId: input.approvalId, scope },
          },
          now,
        );
        metrics?.inc("policy_denials_total", { tool: input.tool, reason });
        return { decision: "deny", reason, ruleId: evaluation.ruleId, approvalId: input.approvalId };
      }
      if (!config?.approvalHmacKey) {
        const reason = "approval_key_unavailable";
        Audit.record(db, { userId: input.userId, event: "policy.denied", target: input.tool, meta: { action: input.action, reason } }, now);
        metrics?.inc("policy_denials_total", { tool: input.tool, reason });
        return { decision: "deny", reason, ruleId: evaluation.ruleId };
      }
      const created = createApproval(db, {
        userId: input.userId,
        tool: input.tool,
        action: input.action,
        actionData: payload,
        scope,
        ttl: evaluation.ttl,
        onTimeout: evaluation.onTimeout,
        now,
        key: config.approvalHmacKey,
        canaries: config.redactValues ?? [],
        metrics,
      });
      Audit.record(
        db,
        {
          userId: input.userId,
          event: "policy.ask",
          target: input.tool,
          meta: { action: input.action, ruleId: evaluation.ruleId, approvalId: created.approval.id, scope },
        },
        now,
      );
      metrics?.inc("policy_ask_total", { tool: input.tool });
      return {
        decision: "ask",
        reason: evaluation.reason,
        ruleId: evaluation.ruleId,
        approvalId: created.approval.id,
        approvalToken: created.token,
        actionHash: created.action_hash,
        expiresAt: created.expiresAt,
      };
    }
    Audit.record(
      db,
      { userId: input.userId, event: "policy.allowed", target: input.tool, meta: { action: input.action, ruleId: evaluation.ruleId, scope } },
      now,
    );
    metrics?.inc("policy_allowed_total", { tool: input.tool });
    return { decision: "allow", reason: evaluation.reason, ruleId: evaluation.ruleId, actionHash };
  } catch (err) {
    const reason = `gate_error:${err instanceof Error ? err.message : "unknown"}`;
    Audit.record(db, { userId: input.userId, event: "policy.denied", target: input.tool, meta: { action: input.action, reason } }, now);
    metrics?.inc("policy_denials_total", { tool: input.tool, reason });
    return { decision: "deny", reason, ruleId: null };
  }
}

function approvalView(row: any): ApprovalView {
  return {
    id: row.id,
    userId: row.user_id,
    tool: row.tool,
    action: row.action,
    scope: row.scope ?? null,
    state: row.state,
    expires_at: row.expires_at,
    nonce: row.nonce,
    action_hash: row.action_hash,
    decision: row.decision ?? null,
    created_at: row.created_at,
    decided_at: row.decided_at ?? null,
    consumed_at: row.consumed_at ?? null,
    on_timeout: row.on_timeout ?? "deny",
  };
}
