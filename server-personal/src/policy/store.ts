import type { Database } from "bun:sqlite";
import { withTransaction } from "../db/Db";
import { Audit } from "../observability/audit";
import {
  PolicyConflictError,
  PolicyValidationError,
  defaultPolicy,
  validatePolicy,
  type PolicyDocument,
} from "./schema";

export interface LoadedPolicy {
  version: number;
  rules: PolicyDocument["rules"];
  valid: boolean;
  error?: string;
}

export function loadPolicy(db: Database, userId: string): LoadedPolicy {
  const row = db.query("SELECT version, rules_json FROM policies WHERE user_id = ?").get(userId) as
    | { version: number; rules_json: string }
    | null;
  if (!row) return { ...defaultPolicy(), valid: true };
  try {
    const parsed = JSON.parse(row.rules_json);
    const doc = validatePolicy({ version: row.version, rules: parsed });
    return { version: doc.version, rules: doc.rules, valid: true };
  } catch (err) {
    return {
      version: Number(row.version ?? 0),
      rules: [],
      valid: false,
      error: err instanceof Error ? err.message : String(err),
    };
  }
}

export function getPolicy(db: Database, userId: string): { version: number; rules: PolicyDocument["rules"] } {
  const loaded = loadPolicy(db, userId);
  return { version: loaded.version, rules: loaded.rules };
}

export function hasPolicy(db: Database, userId: string): boolean {
  const row = db.query("SELECT version FROM policies WHERE user_id = ?").get(userId) as { version: number } | null;
  return Boolean(row && Number(row.version) > 0);
}

export interface PutPolicyOptions {
  now?: Date;
  expectedVersion?: number;
}

export function putPolicy(
  db: Database,
  userId: string,
  input: unknown,
  opts: PutPolicyOptions = {},
): { version: number; rules: PolicyDocument["rules"] } {
  const raw = input && typeof input === "object" && !Array.isArray(input) ? (input as Record<string, unknown>) : input;
  // validatePolicy accepts expectedVersion/baseVersion keys so they can travel in the body.
  const doc = validatePolicy(raw);
  const body = raw as Record<string, unknown>;
  const expectedRaw = opts.expectedVersion ?? body.expectedVersion ?? body.baseVersion;
  const now = opts.now ?? new Date();
  return withTransaction(db, () => {
    const row = db.query("SELECT version FROM policies WHERE user_id = ?").get(userId) as { version: number } | null;
    const current = row ? Number(row.version) : 0;
    if (expectedRaw !== undefined) {
      if (typeof expectedRaw !== "number" || !Number.isInteger(expectedRaw) || expectedRaw < 0) {
        throw new PolicyValidationError("expectedVersion must be a non-negative integer");
      }
      if (expectedRaw !== current) {
        throw new PolicyConflictError(`stale policy version: current is ${current}, got ${expectedRaw}`);
      }
    }
    if (doc.version <= current) {
      throw new PolicyConflictError(`stale policy version: current is ${current}, got ${doc.version}`);
    }
    const rulesJson = JSON.stringify(doc.rules);
    db.query(
      `INSERT INTO policies (user_id, version, rules_json, updated_at) VALUES (?, ?, ?, ?)
       ON CONFLICT(user_id) DO UPDATE SET version = excluded.version, rules_json = excluded.rules_json, updated_at = excluded.updated_at`,
    ).run(userId, doc.version, rulesJson, now.toISOString());
    Audit.record(
      db,
      {
        userId,
        event: "policy.updated",
        target: "policy",
        meta: { version: doc.version, previousVersion: current, ruleCount: doc.rules.length },
      },
      now,
    );
    return { version: doc.version, rules: doc.rules };
  });
}
