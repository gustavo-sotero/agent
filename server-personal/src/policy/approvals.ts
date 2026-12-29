import type { Database } from "bun:sqlite";
import { createHmac } from "node:crypto";
import { withTransaction } from "../db/Db";
import { constantTimeEqual, newId, randomToken, sha256Hex } from "../shared/ids";
import { redactString } from "../shared/log";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { DEFAULT_APPROVAL_TTL_S, MAX_APPROVAL_TTL_S, MIN_APPROVAL_TTL_S } from "./schema";
import { insertChange } from "../sync/changes";

export type ApprovalState = "pending" | "approved" | "denied" | "expired";
export type ApprovalDecision = "approve" | "deny";

export class ApprovalError extends Error {
  status: number;
  code: string;
  approval?: ApprovalView;
  constructor(status: number, code: string, message: string, approval?: ApprovalView) {
    super(message);
    this.name = "ApprovalError";
    this.status = status;
    this.code = code;
    this.approval = approval;
  }
}

export const SECRET_FIELD_RE =
  /(password|passwd|secret|token|api[_-]?key|apikey|cvv|pan|card[_-]?number|authorization|cookie|credential|private[_-]?key|otp|totp)/i;

const SECRET_VALUE_PATTERNS: RegExp[] = [
  /Bearer\s+[A-Za-z0-9._~+/=-]{8,}/gi,
  /sk-[A-Za-z0-9_-]{8,}/g,
  /whsec_[A-Za-z0-9_-]{8,}/g,
  /ghp_[A-Za-z0-9]{8,}/g,
  /AKIA[0-9A-Z]{12,}/g,
];

export function redactSecretValue(value: string, canaries: string[] = []): string {
  let out = canaries.length ? redactString(value, canaries) : value;
  for (const re of SECRET_VALUE_PATTERNS) out = out.replace(re, "[REDACTED]");
  return out;
}

/** Collects scalar values stored under secret-shaped keys so they can be redacted elsewhere. */
export function collectSecretValues(value: unknown, keyHint?: string, out: string[] = []): string[] {
  if (keyHint && SECRET_FIELD_RE.test(keyHint) && typeof value === "string" && value.length >= 4) {
    out.push(value);
  }
  if (Array.isArray(value)) {
    for (const v of value) collectSecretValues(v, undefined, out);
  } else if (value && typeof value === "object") {
    for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
      collectSecretValues(v, k, out);
    }
  }
  return out;
}

export function redactAction(action: unknown, canaries: string[] = [], keyHint?: string): unknown {
  if (keyHint && SECRET_FIELD_RE.test(keyHint) && (action === null || typeof action !== "object")) return "[REDACTED]";
  if (typeof action === "string") return redactSecretValue(action, canaries);
  if (Array.isArray(action)) return action.map((v) => redactAction(v, canaries));
  if (action && typeof action === "object") {
    const out: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(action as Record<string, unknown>)) {
      out[k] = redactAction(v, canaries, k);
    }
    return out;
  }
  return action;
}

export function canonicalJson(value: unknown): string {
  if (value === null || typeof value !== "object") return JSON.stringify(value);
  if (Array.isArray(value)) return `[${value.map((v) => canonicalJson(v)).join(",")}]`;
  const obj = value as Record<string, unknown>;
  const keys = Object.keys(obj).sort();
  return `{${keys.map((k) => `${JSON.stringify(k)}:${canonicalJson(obj[k])}`).join(",")}}`;
}

export function computeActionHash(action: unknown, scope: string | null | undefined = "", canaries: string[] = []): string {
  const redacted = redactAction(action, canaries);
  return sha256Hex(`${canonicalJson(redacted)}|${scope ?? ""}`);
}

export function approvalToken(
  key: string,
  input: { id: string; actionHash: string; expiresAt: string; nonce: string },
): string {
  const payload = `${input.id}|${input.actionHash}|${input.expiresAt}|${input.nonce}`;
  return createHmac("sha256", key).update(payload, "utf8").digest("base64url");
}

export interface ApprovalView {
  id: string;
  userId: string;
  tool: string;
  action: string;
  scope: string | null;
  state: ApprovalState;
  expires_at: string;
  nonce: string;
  action_hash: string;
  decision: string | null;
  created_at: string;
  decided_at: string | null;
  decided_by?: string | null;
  consumed_at: string | null;
  grant_consumed_at?: string | null;
  on_timeout: string;
}

export interface ApprovalRow {
  id: string;
  user_id: string;
  tool: string;
  action: string;
  scope: string | null;
  action_json: string;
  action_hash: string;
  state: ApprovalState;
  token_hash: string;
  nonce: string;
  expires_at: string;
  decided_at: string | null;
  decided_by?: string | null;
  decision: string | null;
  consumed_at: string | null;
  on_timeout: string;
  created_at: string;
  updated_at: string;
}

export function approvalView(row: any): ApprovalView {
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
    decided_by: row.decided_by ?? null,
    consumed_at: row.consumed_at ?? null,
    grant_consumed_at: row.consumed_at ?? null,
    on_timeout: row.on_timeout ?? "deny",
  };
}

/** Public approval summary for list/detail: never includes the nonce, hash or token material. */
export function approvalSummaryView(approval: ApprovalView | ApprovalWithAction): Omit<ApprovalView, "nonce" | "action_hash"> {
  const { nonce: _nonce, action_hash: _hash, ...summary } = approval;
  return summary;
}

/** Phase-C sync summary for approvals: owner-visible state only, never token/nonce/hash material. */
export function recordApprovalSync(
  db: Database,
  row: any,
  deleted: boolean = false,
  now: Date = new Date(),
): void {
  try {
    const view = approvalView(row);
    insertChange(
      db,
      row.user_id,
      {
        entity: "approval",
        id: row.id,
        deleted,
        stamp: now.toISOString(),
        payload: {
          id: view.id,
          tool: view.tool,
          action: view.action,
          scope: view.scope,
          state: view.state,
          decision: view.decision,
          on_timeout: view.on_timeout,
          expires_at: view.expires_at,
          created_at: view.created_at,
          decided_at: view.decided_at,
          decided_by: view.decided_by ?? null,
          grant_consumed_at: view.grant_consumed_at ?? null,
        },
      },
      now,
    );
  } catch {
    // Sync summary emission must never break the approval transaction.
  }
}

export interface ApprovalWithAction extends ApprovalView {
  actionData: unknown;
}

export function getApprovalWithAction(row: any): ApprovalWithAction {
  let actionData: unknown = {};
  try {
    actionData = JSON.parse(row.action_json);
  } catch {
    actionData = {};
  }
  return { ...approvalView(row), actionData };
}

export function getApprovalRow(db: Database, id: string): ApprovalRow | null {
  return (db.query("SELECT * FROM approvals WHERE id = ?").get(id) as ApprovalRow | null) ?? null;
}

export interface CreateApprovalInput {
  userId: string;
  tool: string;
  action: string;
  actionData?: unknown;
  scope?: string | null;
  ttl?: number;
  onTimeout?: "deny" | "cancel";
  now?: Date;
  key: string;
  canaries?: string[];
  id?: string;
  nonce?: string;
  metrics?: Metrics;
}

export interface CreatedApproval {
  approval: ApprovalView;
  action_hash: string;
  token: string;
  url: string;
  expiresAt: string;
}

export function createApproval(db: Database, input: CreateApprovalInput): CreatedApproval {
  const now = input.now ?? new Date();
  const ttlRaw = input.ttl ?? DEFAULT_APPROVAL_TTL_S;
  const ttl = Math.max(MIN_APPROVAL_TTL_S, Math.min(MAX_APPROVAL_TTL_S, Math.trunc(Number.isFinite(ttlRaw) ? ttlRaw : DEFAULT_APPROVAL_TTL_S)));
  const id = input.id ?? newId("apr");
  const nonce = input.nonce ?? randomToken(16);
  const expiresAt = new Date(now.getTime() + ttl * 1000).toISOString();
  const scope = input.scope ?? null;
  const redacted = redactAction(input.actionData ?? {}, input.canaries ?? []);
  const actionJson = canonicalJson(redacted);
  const actionHash = sha256Hex(`${actionJson}|${scope ?? ""}`);
  const token = approvalToken(input.key, { id, actionHash, expiresAt, nonce });
  const tokenHash = sha256Hex(token);
  const ts = now.toISOString();
  db.query(
    `INSERT INTO approvals (id, user_id, tool, action, scope, action_json, action_hash, state, token_hash, nonce,
       expires_at, decided_at, decision, consumed_at, on_timeout, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?, ?, NULL, NULL, NULL, ?, ?, ?)`,
  ).run(
    id,
    input.userId,
    input.tool,
    input.action,
    scope,
    actionJson,
    actionHash,
    tokenHash,
    nonce,
    expiresAt,
    input.onTimeout === "cancel" ? "cancel" : "deny",
    ts,
    ts,
  );
  Audit.record(
    db,
    {
      userId: input.userId,
      event: "approval.created",
      target: id,
      meta: { tool: input.tool, action: input.action, expiresAt },
    },
    now,
  );
  input.metrics?.inc("approvals_created_total", { tool: input.tool });
  const row = getApprovalRow(db, id)!;
  recordApprovalSync(db, row, false, now);
  return {
    approval: approvalView(row),
    action_hash: actionHash,
    token,
    url: `/a/${token}`,
    expiresAt,
  };
}

function expireRowIfNeeded(db: Database, row: ApprovalRow, now: Date, metrics?: Metrics): ApprovalRow {
  if (row.state !== "pending" || now.getTime() <= Date.parse(row.expires_at)) return row;
  const ts = now.toISOString();
  const res = db
    .query("UPDATE approvals SET state = 'expired', decided_at = ?, updated_at = ? WHERE id = ? AND state = 'pending'")
    .run(ts, ts, row.id);
  if (res.changes === 1) {
    Audit.record(db, { userId: row.user_id, event: "approval.expired", target: row.id }, now);
    metrics?.inc("approvals_expired_total");
    recordApprovalSync(db, getApprovalRow(db, row.id)!, false, now);
  }
  return getApprovalRow(db, row.id)!;
}

export function expireStaleApprovals(db: Database, now: Date = new Date(), metrics?: Metrics): number {
  return withTransaction(db, () => {
    const rows = db.query("SELECT * FROM approvals WHERE state = 'pending'").all() as ApprovalRow[];
    let count = 0;
    for (const row of rows) {
      if (expireRowIfNeeded(db, row, now, metrics).state === "expired") count += 1;
    }
    return count;
  });
}

function assertTokenMatches(row: ApprovalRow, token: string, key: string): void {
  const expected = approvalToken(key, {
    id: row.id,
    actionHash: row.action_hash,
    expiresAt: row.expires_at,
    nonce: row.nonce,
  });
  if (!constantTimeEqual(expected, token) || !constantTimeEqual(sha256Hex(token), row.token_hash)) {
    throw new ApprovalError(403, "invalid_token", "Approval link is invalid");
  }
}

export function verifyApprovalToken(
  db: Database,
  token: string,
  key: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): ApprovalRow {
  if (typeof token !== "string" || token.length < 16 || token.length > 512) {
    throw new ApprovalError(403, "invalid_token", "Approval link is invalid");
  }
  const now = opts.now ?? new Date();
  const hash = sha256Hex(token);
  const row = db.query("SELECT * FROM approvals WHERE token_hash = ?").get(hash) as ApprovalRow | null;
  if (!row) throw new ApprovalError(403, "invalid_token", "Approval link is invalid");
  assertTokenMatches(row, token, key);
  if (row.state === "pending" && now.getTime() > Date.parse(row.expires_at)) {
    const expired = withTransaction(db, () => expireRowIfNeeded(db, row, now, opts.metrics));
    throw new ApprovalError(410, "approval_expired", "Approval link has expired", approvalView(expired));
  }
  if (row.state === "expired") {
    throw new ApprovalError(410, "approval_expired", "Approval link has expired", approvalView(row));
  }
  return row;
}

export function getApprovalByToken(db: Database, token: string, key: string, opts: { now?: Date } = {}): ApprovalWithAction {
  const row = verifyApprovalToken(db, token, key, opts);
  const fresh = withTransaction(db, () => expireRowIfNeeded(db, row, opts.now ?? new Date()));
  return getApprovalWithAction(fresh);
}

function transitionDecision(
  db: Database,
  row: ApprovalRow,
  decision: ApprovalDecision,
  now: Date,
  decidedBy: string,
  metrics?: Metrics,
): ApprovalRow {
  return withTransaction(db, () => {
    const current = getApprovalRow(db, row.id);
    if (!current) throw new ApprovalError(403, "invalid_token", "Approval link is invalid");
    const expired = expireRowIfNeeded(db, current, now, metrics);
    if (expired.state === "expired") {
      throw new ApprovalError(410, "approval_expired", "Approval link has expired", approvalView(expired));
    }
    if (current.state !== "pending") {
      throw new ApprovalError(410, "already_decided", "Approval has already been decided", approvalView(current));
    }
    const nextState: ApprovalState = decision === "approve" ? "approved" : "denied";
    const ts = now.toISOString();
    const res = db
      .query(
        "UPDATE approvals SET state = ?, decision = ?, decided_at = ?, decided_by = ?, updated_at = ? WHERE id = ? AND state = 'pending'",
      )
      .run(nextState, decision, ts, decidedBy, ts, current.id);
    if (res.changes !== 1) {
      const raced = getApprovalRow(db, current.id)!;
      throw new ApprovalError(410, "already_decided", "Approval has already been decided", approvalView(raced));
    }
    Audit.record(
      db,
      {
        userId: current.user_id,
        event: nextState === "approved" ? "approval.approved" : "approval.denied",
        target: current.id,
        meta: { tool: current.tool, action: current.action },
      },
      now,
    );
    metrics?.inc(nextState === "approved" ? "approvals_approved_total" : "approvals_denied_total");
    const updated = getApprovalRow(db, current.id)!;
    recordApprovalSync(db, updated, false, now);
    return updated;
  });
}

export function decideApprovalByToken(
  db: Database,
  token: string,
  decision: ApprovalDecision,
  key: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): ApprovalView {
  const now = opts.now ?? new Date();
  const row = verifyApprovalToken(db, token, key, opts);
  const result = transitionDecision(db, row, decision, now, "link", opts.metrics);
  return approvalView(result);
}

export function respondApproval(
  db: Database,
  userId: string,
  id: string,
  decision: ApprovalDecision,
  key: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): ApprovalView {
  const now = opts.now ?? new Date();
  const row = getApprovalRow(db, id);
  if (!row || row.user_id !== userId) {
    throw new ApprovalError(404, "approval_not_found", "Approval not found");
  }
  const expected = approvalToken(key, {
    id: row.id,
    actionHash: row.action_hash,
    expiresAt: row.expires_at,
    nonce: row.nonce,
  });
  if (!constantTimeEqual(sha256Hex(expected), row.token_hash)) {
    throw new ApprovalError(403, "invalid_token", "Approval binding is invalid");
  }
  const result = transitionDecision(db, row, decision, now, "owner", opts.metrics);
  return approvalView(result);
}

export interface ConsumeGrantResult {
  ok: boolean;
  reason?: string;
  approval?: ApprovalView;
}

/**
 * Atomically consumes an approved grant bound to `actionHash`. Single use: a second call
 * (or expired/mismatched hash) returns ok:false with no side effects.
 */
export function consumeGrant(
  db: Database,
  id: string,
  actionHash: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): ConsumeGrantResult {
  const now = opts.now ?? new Date();
  return withTransaction(db, () => {
    const row = getApprovalRow(db, id);
    if (!row) return { ok: false, reason: "not_found" };
    if (row.state !== "expired" && row.consumed_at === null && now.getTime() > Date.parse(row.expires_at)) {
      const ts = now.toISOString();
      db.query("UPDATE approvals SET state = 'expired', decided_at = COALESCE(decided_at, ?), updated_at = ? WHERE id = ?").run(
        ts,
        ts,
        id,
      );
      Audit.record(db, { userId: row.user_id, event: "approval.expired", target: id }, now);
      opts.metrics?.inc("approvals_expired_total");
    }
    const expired = getApprovalRow(db, id)!;
    if (expired.state === "expired") {
      Audit.record(db, { userId: row.user_id, event: "approval.consume_rejected", target: id, meta: { reason: "expired" } }, now);
      return { ok: false, reason: "expired", approval: approvalView(expired) };
    }
    if (row.state !== "approved") {
      Audit.record(db, { userId: row.user_id, event: "approval.consume_rejected", target: id, meta: { reason: "not_approved" } }, now);
      return { ok: false, reason: row.state === "denied" ? "denied" : row.state === "pending" ? "not_approved" : row.state, approval: approvalView(row) };
    }
    if (row.consumed_at) {
      Audit.record(db, { userId: row.user_id, event: "approval.consume_rejected", target: id, meta: { reason: "reused" } }, now);
      return { ok: false, reason: "reused", approval: approvalView(row) };
    }
    if (!constantTimeEqual(row.action_hash, actionHash)) {
      Audit.record(db, { userId: row.user_id, event: "approval.consume_rejected", target: id, meta: { reason: "action_hash_mismatch" } }, now);
      return { ok: false, reason: "action_hash_mismatch", approval: approvalView(row) };
    }
    const ts = now.toISOString();
    const res = db
      .query("UPDATE approvals SET consumed_at = ?, updated_at = ? WHERE id = ? AND state = 'approved' AND consumed_at IS NULL")
      .run(ts, ts, id);
    if (res.changes !== 1) return { ok: false, reason: "reused", approval: approvalView(getApprovalRow(db, id)!) };
    Audit.record(db, { userId: row.user_id, event: "approval.consumed", target: id, meta: { tool: row.tool, action: row.action } }, now);
    opts.metrics?.inc("approvals_consumed_total");
    const consumed = getApprovalRow(db, id)!;
    recordApprovalSync(db, consumed, false, now);
    return { ok: true, approval: approvalView(consumed) };
  });
}

export function listApprovals(db: Database, userId: string, limit = 100): ApprovalView[] {
  const rows = db
    .query("SELECT * FROM approvals WHERE user_id = ? ORDER BY created_at DESC, id DESC LIMIT ?")
    .all(userId, Math.max(1, Math.min(limit, 200))) as ApprovalRow[];
  return rows.map(approvalView);
}

export function getApprovalForOwner(db: Database, userId: string, id: string): ApprovalWithAction | null {
  const row = db.query("SELECT * FROM approvals WHERE id = ? AND user_id = ?").get(id, userId) as ApprovalRow | null;
  return row ? getApprovalWithAction(row) : null;
}
