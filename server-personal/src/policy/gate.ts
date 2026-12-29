import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { evaluate } from "./evaluate";
import { loadPolicy } from "./store";
import { hasPolicy } from "./store";
import { usageSnapshot } from "./limits";
import {
  collectSecretValues,
  computeActionHash,
  consumeGrant,
  createApproval,
  getApprovalRow,
  redactAction,
} from "./approvals";
import { runAutoReview } from "./autoReview";
import { isPaused } from "./killswitch";
import type { ApprovalDecision, ApprovalView } from "./approvals";
import type { PolicyCost, PolicyEvaluation } from "./schema";

export interface GateContext {
  externalOutput?: boolean;
  text?: string;
  context?: unknown;
  grantId?: string;
  approvedActionHash?: string;
  /** Ignored on purpose: rules and callers can never disable the gate. */
  skipPolicy?: unknown;
  bypassGate?: unknown;
  [key: string]: unknown;
}

export interface GateInput {
  userId: string;
  tool: string;
  action: string;
  actionData?: unknown;
  scope?: string;
  target?: string;
  context?: GateContext;
  cost?: PolicyCost;
  /** Some effects (browser takeover, guardian cancel/dispute) always require approval, even under an allow rule. */
  forceApproval?: boolean;
  now?: Date;
  metrics?: Metrics;
  fetchImpl?: typeof fetch;
  timeoutMs?: number;
}

export interface GateResult {
  decision: "allow" | "ask" | "deny";
  status: "allowed" | "approval_required" | "denied";
  ruleId: string | null;
  reason: string;
  approvalRequired: boolean;
  approvalId?: string;
  token?: string;
  url?: string;
  actionHash?: string;
  expiresAt?: string;
  approval?: ApprovalView;
  evaluation?: PolicyEvaluation;
  autoReview?: { decision: string; reason: string };
  grantId?: string;
}

export interface GateDeps {
  fetchImpl?: typeof fetch;
  timeoutMs?: number;
  autoReviewKey?: string;
  autoReviewDailyLimit?: number;
  autoReviewBaseUrl?: string;
}

function denyResult(
  db: Database,
  input: GateInput,
  evalResult: PolicyEvaluation | null,
  reason: string,
  now: Date,
  extraMeta: Record<string, unknown> = {},
): GateResult {
  Audit.record(
    db,
    {
      userId: input.userId,
      event: "policy.denied",
      target: input.tool,
      meta: { action: input.action, ruleId: evalResult?.ruleId ?? null, reason, ...extraMeta },
    },
    now,
  );
  input.metrics?.inc("policy_denials_total", { tool: input.tool, reason });
  return {
    decision: "deny",
    status: "denied",
    ruleId: evalResult?.ruleId ?? null,
    reason,
    approvalRequired: false,
    evaluation: evalResult ?? undefined,
  };
}

function askResult(
  db: Database,
  config: Config,
  input: GateInput,
  evalResult: PolicyEvaluation,
  now: Date,
): GateResult {
  const actionData = input.actionData ?? input.context?.context ?? {};
  const canaries = [
    ...config.redactValues,
    ...collectSecretValues(actionData),
    ...collectSecretValues(input.context?.context),
  ];
  const created = createApproval(db, {
    userId: input.userId,
    tool: input.tool,
    action: input.action,
    actionData,
    scope: input.scope ?? input.target ?? null,
    ttl: evalResult.ttl,
    onTimeout: evalResult.onTimeout,
    now,
    key: config.approvalHmacKey,
    canaries,
    metrics: input.metrics,
  });
  Audit.record(
    db,
    {
      userId: input.userId,
      event: "policy.ask",
      target: input.tool,
      meta: { action: input.action, ruleId: evalResult.ruleId, approvalId: created.approval.id },
    },
    now,
  );
  input.metrics?.inc("policy_ask_total", { tool: input.tool });
  return {
    decision: "ask",
    status: "approval_required",
    ruleId: evalResult.ruleId,
    reason: evalResult.reason,
    approvalRequired: true,
    approvalId: created.approval.id,
    token: created.token,
    url: created.url,
    actionHash: created.action_hash,
    expiresAt: created.expiresAt,
    approval: created.approval,
    evaluation: evalResult,
  };
}

/**
 * Maps a gate action to kill-switch scopes. Global pause always matches; agent/routine/job
 * scopes match targets carried by routes (browser session/agent, routine/monitor/sentinel/room)
 * and explicit context ids used by jobs/commands.
 */
function pauseTargetsForGate(input: GateInput): { agentId?: string; routineId?: string; jobId?: string } {
  const context = input.context ?? {};
  const data =
    input.actionData && typeof input.actionData === "object" && !Array.isArray(input.actionData)
      ? (input.actionData as Record<string, unknown>)
      : {};
  const pick = (...values: unknown[]): string | undefined => {
    for (const value of values) if (typeof value === "string" && value.trim()) return value.trim();
    return undefined;
  };
  const browserSessionAction =
    input.scope === "browser_session" ||
    input.scope === "room_agent" ||
    (input.tool === "browser" && (input.action === "session_job" || input.action === "takeover"));
  const agentId = pick(
    context.agentId,
    context.agent,
    data.agentId,
    data.agent,
    data.sessionId,
    browserSessionAction ? input.target : undefined,
  );
  const routineTarget =
    input.scope === "routine" ||
    input.scope === "watch_topic" ||
    input.tool === "routines" ||
    input.tool === "monitor" ||
    (input.tool === "room" && input.action === "turn");
  const routineId = pick(
    context.routineId,
    data.routineId,
    data.monitorId,
    routineTarget ? input.target : undefined,
  );
  const jobId = pick(context.jobId, input.tool === "jobs" ? input.target : undefined, data.jobId);
  return { agentId, routineId, jobId };
}

/**
 * Policy gate called before any external effect.
 * - kill-switch pause (global/agent/routine/job) denies before any policy or approval;
 * - deny blocks and audits;
 * - ask creates a pending single-use approval and returns approval_required;
 * - allow may still require the separate fail-closed auto-review for external text output.
 */
export async function gateEffect(
  db: Database,
  config: Config,
  input: GateInput,
  deps: GateDeps = {},
): Promise<GateResult> {
  const now = input.now ?? new Date();
  try {
    const paused = isPaused(db, input.userId, pauseTargetsForGate(input));
    if (paused.paused) {
      return denyResult(db, input, null, "killswitch_paused", now, {
        pauseScope: paused.scope ?? null,
        pauseTarget: paused.targetId ?? null,
      });
    }
    const loaded = loadPolicy(db, input.userId);
    if (!loaded.valid) {
      const evaluation: PolicyEvaluation = {
        decision: "deny",
        ruleId: null,
        reason: `policy_invalid:${loaded.error ?? "parse_error"}`,
        ttl: 900,
        onTimeout: "deny",
      };
      return denyResult(db, input, evaluation, evaluation.reason, now);
    }
    const usage = usageSnapshot(db, input.userId, now);
    let evaluation = evaluate({ version: loaded.version, rules: loaded.rules }, {
      tool: input.tool,
      action: input.action,
      scope: input.scope,
      target: input.target,
      now,
      cost: input.cost,
    }, usage);
    if (evaluation.decision === "deny") {
      return denyResult(db, input, evaluation, evaluation.reason, now);
    }
    if (input.forceApproval === true && evaluation.decision === "allow") {
      evaluation = { ...evaluation, decision: "ask", reason: "approval_always_required" };
    }
    if (evaluation.decision === "ask") {
      // An explicit approved single-use grant matching this exact action may satisfy a
      // policy ask; invalid/pending/mismatched grants still fall back to a fresh ask.
      const presentedGrant = input.context?.grantId;
      if (presentedGrant) {
        const grantData = input.actionData ?? input.context?.context ?? {};
        const grantScope = input.scope ?? input.target ?? "";
        const grantCanaries = [
          ...config.redactValues,
          ...collectSecretValues(grantData),
          ...collectSecretValues(input.context?.context),
        ];
        const grantExpectedHash = computeActionHash(grantData, grantScope, grantCanaries);
        // Never trust a caller-supplied hash: it must match the action computed here.
        const grantRow = getApprovalRow(db, String(presentedGrant));
        if (
          grantRow &&
          grantRow.user_id === input.userId &&
          grantRow.state === "approved" &&
          !grantRow.consumed_at &&
          grantRow.action_hash === grantExpectedHash &&
          now.getTime() <= Date.parse(grantRow.expires_at)
        ) {
          // fall through to allow path (auto-review and atomic consume still apply)
        } else {
          return askResult(db, config, input, evaluation, now);
        }
      } else {
        return askResult(db, config, input, evaluation, now);
      }
    }

    // allow path
    const actionData = input.actionData ?? input.context?.context ?? {};
    const scope = input.scope ?? input.target ?? "";
    const canaries = [
      ...config.redactValues,
      ...collectSecretValues(actionData),
      ...collectSecretValues(input.context?.context),
    ];
    const expectedHash = computeActionHash(actionData, scope, canaries);

    // If the caller presents a grant, validate it here; execution consumes it atomically.
    if (input.context?.grantId) {
      const row = getApprovalRow(db, String(input.context.grantId));
      if (
        !row ||
        row.user_id !== input.userId ||
        row.state !== "approved" ||
        row.consumed_at ||
        row.action_hash !== expectedHash ||
        now.getTime() > Date.parse(row.expires_at)
      ) {
        return denyResult(db, input, evaluation, "grant_invalid", now, { grantId: input.context.grantId });
      }
    }

    let autoReview: GateResult["autoReview"];
    if (input.context?.externalOutput === true) {
      const review = await runAutoReview(db, config, {
        userId: input.userId,
        tool: input.tool,
        action: input.action,
        text: input.context.text,
        context: input.context.context,
        actionData: input.actionData,
        now,
        metrics: input.metrics,
        fetchImpl: deps.fetchImpl ?? input.fetchImpl,
        timeoutMs: deps.timeoutMs ?? input.timeoutMs,
        key: deps.autoReviewKey,
        dailyLimit: deps.autoReviewDailyLimit,
        baseUrl: deps.autoReviewBaseUrl,
      });
      autoReview = { decision: review.decision, reason: review.reason };
      if (review.decision === "deny") {
        return { ...denyResult(db, input, evaluation, `auto_review:${review.reason}`, now), autoReview };
      }
      if (review.decision === "ask") {
        const res = askResult(db, config, input, evaluation, now);
        return { ...res, reason: `auto_review:${review.reason}`, autoReview };
      }
    }

    Audit.record(
      db,
      {
        userId: input.userId,
        event: "policy.allowed",
        target: input.tool,
        meta: { action: input.action, ruleId: evaluation.ruleId, grantId: input.context?.grantId ?? null },
      },
      now,
    );
    input.metrics?.inc("policy_allowed_total", { tool: input.tool });
    return {
      decision: "allow",
      status: "allowed",
      ruleId: evaluation.ruleId,
      reason: evaluation.reason,
      approvalRequired: false,
      actionHash: expectedHash,
      evaluation,
      autoReview,
      grantId: input.context?.grantId,
    };
  } catch (err) {
    // Fail closed on any unexpected gate error.
    return denyResult(db, input, null, `gate_error:${err instanceof Error ? err.message : "unknown"}`, now);
  }
}

/**
 * Gate external effects even when the user has not saved a policy: the default policy applies
 * (ask), never an implicit allow. Kept as a named helper for route call sites.
 */
export async function gateIfPolicyExists(
  db: Database,
  config: Config,
  input: GateInput,
  deps: GateDeps = {},
): Promise<GateResult> {
  return gateEffect(db, config, input, deps);
}

export interface RequireGrantInput {
  grantId: string;
  actionHash: string;
  userId?: string;
  now?: Date;
  metrics?: Metrics;
}

/** Atomically consumes an approval grant at execution time. */
export function requireGrant(
  db: Database,
  input: RequireGrantInput,
): { ok: boolean; reason?: string; approval?: ApprovalView } {
  // Check ownership before consuming so a wrong user cannot burn another account's grant.
  const pre = getApprovalRow(db, input.grantId);
  if (input.userId && pre && pre.user_id !== input.userId) {
    return { ok: false, reason: "wrong_owner" };
  }
  const res = consumeGrant(db, input.grantId, input.actionHash, { now: input.now, metrics: input.metrics });
  if (!res.ok) {
    Audit.record(
      db,
      {
        userId: input.userId ?? null,
        event: "policy.grant_rejected",
        target: input.grantId,
        meta: { reason: res.reason ?? "invalid" },
      },
      input.now ?? new Date(),
    );
    input.metrics?.inc("policy_grant_rejections_total", { reason: res.reason ?? "invalid" });
  }
  if (res.ok && input.userId && res.approval && res.approval.userId !== input.userId) {
    return { ok: false, reason: "wrong_owner" };
  }
  return res;
}

export function describeGateDecision(result: GateResult): string {
  return `${result.decision}:${result.reason}`;
}

export { redactAction };
