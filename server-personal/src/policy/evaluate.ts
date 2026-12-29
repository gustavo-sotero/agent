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
import { checkLimits } from "./limits";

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
  if (!rule.scope || rule.scope === "global") {
    if (rule.target && rule.target !== req.target) return false;
    return true;
  }
  if (rule.scope === "tool") {
    // Tool-scoped rules are keyed by their tool/action fields (checked in ruleMatches);
    // target is optional and narrows by scope target when present.
    if (rule.target !== undefined && req.target !== rule.target) return false;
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
  if (hasTool && hasAction) return 4;
  if (hasTool) return 3;
  if (rule.scope && rule.scope !== "global") return 2;
  if (rule.target) return 2;
  return 1;
}

export function selectRule(doc: PolicyDocument, req: PolicyRequest): PolicyRule | null {
  let best: PolicyRule | null = null;
  let bestScore = -1;
  for (const rule of doc.rules) {
    if (!ruleMatches(rule, req)) continue;
    const score = specificity(rule);
    if (score > bestScore) {
      best = rule;
      bestScore = score;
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
