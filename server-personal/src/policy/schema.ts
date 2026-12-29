export type PolicyDecisionKind = "allow" | "ask" | "deny";
export type PolicyScope = "global" | "agent" | "routine" | "tool";

export const DEFAULT_APPROVAL_TTL_S = 900;
export const MIN_APPROVAL_TTL_S = 60;
export const MAX_APPROVAL_TTL_S = 86400;
export const MAX_RULES = 200;

export interface PolicyLimits {
  money_cents?: number;
  tokens?: number;
  messages?: number;
  jobs_per_day?: number;
}

export interface QuietHours {
  start: string;
  end: string;
  timezone: string;
}

export interface PolicyRule {
  id: string;
  scope?: PolicyScope;
  target?: string;
  tool?: string;
  action?: string;
  decision: PolicyDecisionKind;
  limits?: PolicyLimits;
  quiet_hours?: QuietHours;
  approval_ttl_s?: number;
  on_timeout?: "deny" | "cancel";
}

export interface PolicyDocument {
  version: number;
  rules: PolicyRule[];
}

export interface PolicyCost {
  money_cents?: number;
  tokens?: number;
  messages?: number;
  jobs_per_day?: number;
}

export interface PolicyRequest {
  tool: string;
  action?: string;
  scope?: string;
  target?: string;
  now?: Date;
  cost?: PolicyCost;
}

export interface UsageSnapshot {
  money_cents: number;
  tokens: number;
  messages: number;
  jobs_per_day: number;
}

export interface PolicyEvaluation {
  decision: PolicyDecisionKind;
  ruleId: string | null;
  reason: string;
  limits?: PolicyLimits;
  ttl: number;
  onTimeout: "deny" | "cancel";
}

export class PolicyValidationError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "PolicyValidationError";
  }
}

export class PolicyConflictError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "PolicyConflictError";
  }
}

const DOC_KEYS = new Set(["version", "rules", "expectedVersion", "baseVersion"]);
const RULE_KEYS = new Set([
  "id",
  "scope",
  "target",
  "tool",
  "action",
  "decision",
  "limits",
  "quiet_hours",
  "approval_ttl_s",
  "on_timeout",
  "description",
]);
const LIMIT_KEYS: (keyof PolicyLimits)[] = ["money_cents", "tokens", "messages", "jobs_per_day"];
const LIMIT_MAX: Record<keyof PolicyLimits, number> = {
  money_cents: 10_000_000,
  tokens: 10_000_000,
  messages: 10_000,
  jobs_per_day: 10_000,
};
const SCOPES = new Set(["global", "agent", "routine", "tool"]);
const DECISIONS = new Set(["allow", "ask", "deny"]);
const NAME_RE = /^[A-Za-z0-9_.:-]{1,64}$/;
const TIME_RE = /^([01]\d|2[0-3]):([0-5]\d)$/;

function isPlainObject(v: unknown): v is Record<string, unknown> {
  return Boolean(v) && typeof v === "object" && !Array.isArray(v);
}

function assertAllowedKeys(obj: Record<string, unknown>, allowed: Set<string>, label: string): void {
  for (const key of Object.keys(obj)) {
    if (!allowed.has(key)) {
      throw new PolicyValidationError(`${label} has unsupported field "${key}"`);
    }
  }
}

export function isValidTimeZone(tz: string): boolean {
  if (typeof tz !== "string" || tz.length === 0 || tz.length > 64) return false;
  try {
    new Intl.DateTimeFormat("en-GB", { timeZone: tz }).format(new Date());
    return true;
  } catch {
    return false;
  }
}

function validateRule(raw: unknown, index: number, seen: Set<string>): PolicyRule {
  if (!isPlainObject(raw)) throw new PolicyValidationError(`rules[${index}] must be an object`);
  assertAllowedKeys(raw, RULE_KEYS, `rules[${index}]`);
  const id = raw.id;
  if (typeof id !== "string" || !NAME_RE.test(id)) {
    throw new PolicyValidationError(`rules[${index}].id is required and must match [A-Za-z0-9_.:-]{1,64}`);
  }
  if (seen.has(id)) throw new PolicyValidationError(`duplicate rule id "${id}"`);
  seen.add(id);

  const rule: PolicyRule = { id, decision: "ask" };
  if (raw.scope !== undefined) {
    if (typeof raw.scope !== "string" || !SCOPES.has(raw.scope)) {
      throw new PolicyValidationError(`rules[${index}].scope must be global, agent, routine or tool`);
    }
    rule.scope = raw.scope as PolicyScope;
  } else {
    rule.scope = "global";
  }
  if (raw.target !== undefined) {
    if (typeof raw.target !== "string" || raw.target.trim() === "" || raw.target.length > 128) {
      throw new PolicyValidationError(`rules[${index}].target is invalid`);
    }
    rule.target = raw.target.trim();
  }
  if (raw.tool !== undefined) {
    if (typeof raw.tool !== "string" || !NAME_RE.test(raw.tool)) {
      throw new PolicyValidationError(`rules[${index}].tool is invalid`);
    }
    rule.tool = raw.tool;
  }
  if (raw.action !== undefined) {
    if (typeof raw.action !== "string" || !NAME_RE.test(raw.action)) {
      throw new PolicyValidationError(`rules[${index}].action is invalid`);
    }
    rule.action = raw.action;
  }
  if ((rule.scope === "agent" || rule.scope === "routine") && !rule.target) {
    throw new PolicyValidationError(`rules[${index}].target is required for ${rule.scope} scope`);
  }
  if (rule.scope === "tool" && !rule.target && !rule.tool) {
    throw new PolicyValidationError(`rules[${index}] with tool scope needs tool or target`);
  }
  if (raw.decision === undefined || typeof raw.decision !== "string" || !DECISIONS.has(raw.decision)) {
    throw new PolicyValidationError(`rules[${index}].decision must be allow, ask or deny`);
  }
  rule.decision = raw.decision as PolicyDecisionKind;

  if (raw.limits !== undefined) {
    if (!isPlainObject(raw.limits)) throw new PolicyValidationError(`rules[${index}].limits must be an object`);
    const limits: PolicyLimits = {};
    for (const key of Object.keys(raw.limits)) {
      if (!LIMIT_KEYS.includes(key as keyof PolicyLimits)) {
        throw new PolicyValidationError(`rules[${index}].limits has unsupported field "${key}"`);
      }
      const value = raw.limits[key];
      if (typeof value !== "number" || !Number.isInteger(value) || value < 0) {
        throw new PolicyValidationError(`rules[${index}].limits.${key} must be a non-negative integer`);
      }
      if (value > LIMIT_MAX[key as keyof PolicyLimits]) {
        throw new PolicyValidationError(`rules[${index}].limits.${key} exceeds bound ${LIMIT_MAX[key as keyof PolicyLimits]}`);
      }
      limits[key as keyof PolicyLimits] = value;
    }
    rule.limits = limits;
  }

  if (raw.quiet_hours !== undefined) {
    if (!isPlainObject(raw.quiet_hours)) throw new PolicyValidationError(`rules[${index}].quiet_hours must be an object`);
    const q = raw.quiet_hours;
    for (const key of Object.keys(q)) {
      if (!["start", "end", "timezone"].includes(key)) {
        throw new PolicyValidationError(`rules[${index}].quiet_hours has unsupported field "${key}"`);
      }
    }
    if (typeof q.start !== "string" || !TIME_RE.test(q.start)) {
      throw new PolicyValidationError(`rules[${index}].quiet_hours.start must be HH:MM`);
    }
    if (typeof q.end !== "string" || !TIME_RE.test(q.end)) {
      throw new PolicyValidationError(`rules[${index}].quiet_hours.end must be HH:MM`);
    }
    if (typeof q.timezone !== "string" || !isValidTimeZone(q.timezone)) {
      throw new PolicyValidationError(`rules[${index}].quiet_hours.timezone must be a valid IANA timezone`);
    }
    rule.quiet_hours = { start: q.start, end: q.end, timezone: q.timezone };
  }

  if (raw.approval_ttl_s !== undefined) {
    const ttl = raw.approval_ttl_s;
    if (typeof ttl !== "number" || !Number.isInteger(ttl)) {
      throw new PolicyValidationError(`rules[${index}].approval_ttl_s must be an integer`);
    }
    if (ttl < MIN_APPROVAL_TTL_S || ttl > MAX_APPROVAL_TTL_S) {
      throw new PolicyValidationError(
        `rules[${index}].approval_ttl_s must be between ${MIN_APPROVAL_TTL_S} and ${MAX_APPROVAL_TTL_S}`,
      );
    }
    rule.approval_ttl_s = ttl;
  }
  if (raw.on_timeout !== undefined) {
    if (raw.on_timeout !== "deny" && raw.on_timeout !== "cancel") {
      throw new PolicyValidationError(`rules[${index}].on_timeout must be deny or cancel`);
    }
    rule.on_timeout = raw.on_timeout;
  }
  if (raw.description !== undefined) {
    if (typeof raw.description !== "string" || raw.description.length > 256) {
      throw new PolicyValidationError(`rules[${index}].description is invalid`);
    }
  }
  return rule;
}

export function validatePolicy(input: unknown): PolicyDocument {
  if (!isPlainObject(input)) throw new PolicyValidationError("policy must be a JSON object");
  assertAllowedKeys(input, DOC_KEYS, "policy");
  // Explicitly refuse fields trying to disable the gate.
  for (const key of Object.keys(input)) {
    if (/gate|bypass|disable|enabled/i.test(key)) {
      throw new PolicyValidationError(`policy field "${key}" is not allowed; rules cannot disable the gate`);
    }
  }
  const version = input.version;
  if (typeof version !== "number" || !Number.isInteger(version) || version < 1 || version > 1_000_000_000) {
    throw new PolicyValidationError("version must be a positive integer");
  }
  if (!Array.isArray(input.rules)) throw new PolicyValidationError("rules must be an array");
  if (input.rules.length > MAX_RULES) throw new PolicyValidationError(`at most ${MAX_RULES} rules are allowed`);
  const seen = new Set<string>();
  const rules = input.rules.map((r, i) => validateRule(r, i, seen));
  return { version, rules };
}

export function defaultPolicy(): PolicyDocument {
  return { version: 0, rules: [] };
}
