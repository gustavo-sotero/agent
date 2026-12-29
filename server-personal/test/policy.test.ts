import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadConfig } from "../src/shared/config";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadFixture } from "./helpers/fixtures";
import { api, makeTestApp, registerUser } from "./helpers/app";
import {
  DEFAULT_APPROVAL_TTL_S,
  PolicyValidationError,
  validatePolicy,
  type PolicyDocument,
} from "../src/policy/schema";
import { evaluate } from "../src/policy/evaluate";
import { getPolicy, putPolicy } from "../src/policy/store";
import { PolicyConflictError } from "../src/policy/schema";
import { checkLimits, usageSnapshot } from "../src/policy/limits";
import { Audit } from "../src/observability/audit";

const EMPTY_USAGE = { money_cents: 0, tokens: 0, messages: 0, jobs_per_day: 0 };

test("policy_document fixture validates and evaluates defaults", () => {
  const fixture = loadFixture<any>("policy_document");
  const doc = validatePolicy(fixture);
  expect(doc.version).toBe(1);
  expect(doc.rules.length).toBe(1);
  expect(doc.rules[0].approval_ttl_s).toBe(900);
  expect(doc.rules[0].on_timeout).toBe("deny");
  // 2026-12-16T12:00:00Z is 09:00 in America/Sao_Paulo (not quiet hours 22:00-07:00).
  const day = evaluate(doc, { tool: "mail_send", action: "send", now: new Date("2026-12-16T12:00:00Z") }, EMPTY_USAGE);
  expect(day.decision).toBe("ask");
  expect(day.ruleId).toBe("r1");
  expect(day.ttl).toBe(900);
  expect(day.onTimeout).toBe("deny");
  // 2026-12-16T02:00:00Z is 23:00 in Sao Paulo -> quiet hours deny.
  const night = evaluate(doc, { tool: "mail_send", action: "send", now: new Date("2026-12-16T02:00:00Z") }, EMPTY_USAGE);
  expect(night.decision).toBe("deny");
  expect(night.reason).toBe("quiet_hours");
});

test("default policy asks for unknown/external actions and never allows implicitly", () => {
  const doc: PolicyDocument = { version: 1, rules: [] };
  for (const tool of ["mail_send", "purchase", "unknown_tool", "browser"]) {
    const res = evaluate(doc, { tool, action: "do" }, EMPTY_USAGE);
    expect(res.decision).toBe("ask");
    expect(res.ruleId).toBeNull();
    expect(res.ttl).toBe(DEFAULT_APPROVAL_TTL_S);
    expect(res.onTimeout).toBe("deny");
  }
});

test("validation rejects bad bounds, TTL, timezone, duplicate ids and gate-disabling fields", () => {
  const base = () => ({ version: 1, rules: [{ id: "a", decision: "allow" }] });
  expect(validatePolicy(base()).rules[0].approval_ttl_s).toBeUndefined();
  const bad: any[] = [
    { version: 0, rules: [] },
    { version: 1, rules: "nope" },
    { version: 1, rules: [{ id: "a", decision: "maybe" }] },
    { version: 1, rules: [{ id: "a", decision: "allow", approval_ttl_s: 59 }] },
    { version: 1, rules: [{ id: "a", decision: "allow", approval_ttl_s: 86401 }] },
    { version: 1, rules: [{ id: "a", decision: "allow", approval_ttl_s: 900.5 }] },
    { version: 1, rules: [{ id: "a", decision: "allow", limits: { money_cents: -1 } }] },
    { version: 1, rules: [{ id: "a", decision: "allow", limits: { tokens: 1.5 } }] },
    { version: 1, rules: [{ id: "a", decision: "allow", limits: { jobs_per_day: 100000 } }] },
    { version: 1, rules: [{ id: "a", decision: "allow", limits: { bogus: 1 } }] },
    { version: 1, rules: [{ id: "a", decision: "allow", quiet_hours: { start: "25:00", end: "07:00", timezone: "UTC" } }] },
    { version: 1, rules: [{ id: "a", decision: "allow", quiet_hours: { start: "22:00", end: "07:00", timezone: "Not/AZone" } }] },
    { version: 1, rules: [{ id: "a", decision: "allow" }, { id: "a", decision: "deny" }] },
    { version: 1, rules: [{ id: "a", decision: "allow", gate: "off" }] },
    { version: 1, rules: [{ id: "a", decision: "allow", skipGate: true }] },
    { version: 1, rules: [{ id: "a", decision: "allow" }], gate: "off" },
    { version: 1, rules: [{ id: "a", decision: "allow" }], disableGate: true },
    { version: 1, rules: [{ id: "a", decision: "allow", on_timeout: "ask" }] },
    { version: 1, rules: [{ id: "a", decision: "allow", scope: "routine" }] },
    { version: 1, rules: [{ id: "a", decision: "allow", scope: "agent" }] },
    { version: 1, rules: [{ id: "a", decision: "allow", scope: "tool" }] },
  ];
  for (const doc of bad) {
    expect(() => validatePolicy(doc)).toThrow(PolicyValidationError);
  }
  // Defaults for ttl/on_timeout are applied during evaluation.
  const ok = validatePolicy({ version: 1, rules: [{ id: "r", decision: "ask" }] });
  expect(evaluate(ok, { tool: "x" }, EMPTY_USAGE).ttl).toBe(900);
  expect(evaluate(ok, { tool: "x" }, EMPTY_USAGE).onTimeout).toBe("deny");
  const scopeTool = validatePolicy({
    version: 1,
    rules: [{ id: "t", scope: "tool", tool: "browser", decision: "ask", on_timeout: "cancel" }],
  });
  const evalTool = evaluate(scopeTool, { tool: "browser", action: "open", scope: "tool" }, EMPTY_USAGE);
  expect(evalTool.decision).toBe("ask");
  expect(evalTool.onTimeout).toBe("cancel");
  expect(evalTool.ruleId).toBe("t");
});

test("most-specific rule wins: tool+action > tool > scope target > global", () => {
  const doc: PolicyDocument = {
    version: 1,
    rules: [
      { id: "global", scope: "global", decision: "ask" },
      { id: "scope-target", scope: "routine", target: "r-morning", decision: "deny" },
      { id: "tool-only", tool: "mail_send", decision: "ask" },
      { id: "tool-action", tool: "mail_send", action: "send", decision: "allow" },
    ],
  };
  expect(evaluate(doc, { tool: "mail_send", action: "send", scope: "routine", target: "r-morning" }, EMPTY_USAGE).ruleId).toBe("tool-action");
  expect(evaluate(doc, { tool: "mail_send", action: "draft", scope: "routine", target: "r-morning" }, EMPTY_USAGE).ruleId).toBe("tool-only");
  expect(evaluate(doc, { tool: "print", action: "send", scope: "routine", target: "r-morning" }, EMPTY_USAGE).ruleId).toBe("scope-target");
  expect(evaluate(doc, { tool: "print", action: "send" }, EMPTY_USAGE).ruleId).toBe("global");

  const scoped: PolicyDocument = {
    version: 1,
    rules: [
      { id: "global", scope: "global", decision: "allow" },
      { id: "routine-only", scope: "routine", target: "r1", decision: "deny" },
    ],
  };
  expect(evaluate(scoped, { tool: "x", scope: "routine", target: "r1" }, EMPTY_USAGE).decision).toBe("deny");
  expect(evaluate(scoped, { tool: "x", scope: "routine", target: "r2" }, EMPTY_USAGE).decision).toBe("allow");
});

test("caps deny when money/tokens/messages/jobs exceed limits; evaluation fails closed on invalid policy", () => {
  const doc: PolicyDocument = {
    version: 1,
    rules: [
      {
        id: "limited",
        scope: "global",
        decision: "allow",
        limits: { money_cents: 100, tokens: 1000, messages: 2, jobs_per_day: 3 },
      },
    ],
  };
  expect(evaluate(doc, { tool: "x", cost: { money_cents: 100 } }, { ...EMPTY_USAGE, money_cents: 1 }).decision).toBe("deny");
  expect(evaluate(doc, { tool: "x", cost: { tokens: 10 } }, { ...EMPTY_USAGE, tokens: 995 }).decision).toBe("deny");
  expect(evaluate(doc, { tool: "x" }, { ...EMPTY_USAGE, messages: 2 }).decision).toBe("deny");
  expect(evaluate(doc, { tool: "x" }, { ...EMPTY_USAGE, jobs_per_day: 3 }).decision).toBe("deny");
  const ok = evaluate(doc, { tool: "x", cost: { money_cents: 100 } }, EMPTY_USAGE);
  expect(ok.decision).toBe("allow");
  expect(ok.limits?.money_cents).toBe(100);
  // Invalid policy fails closed with deny, never ask/allow.
  const invalid = evaluate({ version: 1, rules: [{ id: "a", decision: "allow", skipGate: true }] }, { tool: "x" }, EMPTY_USAGE);
  expect(invalid.decision).toBe("deny");
  expect(invalid.reason).toContain("policy_invalid");
  const badTool = evaluate(doc, { tool: "" }, EMPTY_USAGE);
  expect(badTool.decision).toBe("deny");
  expect(checkLimits({ messages: 1 }, EMPTY_USAGE, { messages: 2 }).allowed).toBe(false);
});

test("policy store: version conflict, invalid JSON rejection with no partial save, audit", () => {
  const dir = mkdtempSync(join(tmpdir(), "policy-store-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "p1@example.test",
    "$argon2id$fake",
    "2026-12-16T00:00:00Z",
  );
  try {
    expect(getPolicy(db, "u1")).toEqual({ version: 0, rules: [] });
    const saved = putPolicy(db, "u1", { version: 1, rules: [{ id: "r1", scope: "global", tool: "mail_send", action: "send", decision: "ask" }] });
    expect(saved.version).toBe(1);
    expect(getPolicy(db, "u1").version).toBe(1);
    // stale version -> conflict
    expect(() => putPolicy(db, "u1", { version: 1, rules: [] })).toThrow(PolicyConflictError);
    expect(() => putPolicy(db, "u1", { version: 2, rules: [], expectedVersion: 0 })).toThrow(PolicyConflictError);
    // invalid body does not overwrite
    expect(() => putPolicy(db, "u1", { version: 2, rules: [{ id: "bad", decision: "allow", approval_ttl_s: 1 }] })).toThrow(PolicyValidationError);
    expect(getPolicy(db, "u1").version).toBe(1);
    const next = putPolicy(db, "u1", { version: 2, rules: [], expectedVersion: 1 });
    expect(next.version).toBe(2);
    expect(Audit.list(db, "u1").filter((e) => e.event === "policy.updated").length).toBe(2);
  } finally {
    db.close();
  }
});

test("GET/PUT /v1/policies: auth, validation, 409 stale, audit, fixture roundtrip", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app);
    const fixture = loadFixture<any>("policy_document");
    expect((await api(t.app, "GET", "/v1/policies")).status).toBe(401);
    expect((await api(t.app, "PUT", "/v1/policies", undefined, fixture)).status).toBe(401);
    const empty = await api(t.app, "GET", "/v1/policies", user.token);
    expect(empty.status).toBe(200);
    expect(empty.json).toEqual({ version: 0, rules: [] });

    const put = await api(t.app, "PUT", "/v1/policies", user.token, fixture);
    expect(put.status).toBe(200);
    expect(put.json.version).toBe(1);
    expect(put.json.rules.length).toBe(1);
    const got = await api(t.app, "GET", "/v1/policies", user.token);
    expect(got.json).toEqual(fixture);

    const stale = await api(t.app, "PUT", "/v1/policies", user.token, fixture);
    expect(stale.status).toBe(409);
    expect(stale.json.error.code).toBe("version_conflict");

    const invalid = await api(t.app, "PUT", "/v1/policies", user.token, {
      version: 2,
      rules: [{ id: "x", decision: "allow", approval_ttl_s: 10 }],
    });
    expect(invalid.status).toBe(422);
    const badJson = await api(t.app, "PUT", "/v1/policies", user.token, "{not-json", { "content-type": "application/json" });
    expect(badJson.status).toBe(400);
    expect((await api(t.app, "GET", "/v1/policies", user.token)).json.version).toBe(1);

    // Two accounts are isolated.
    const other = await registerUser(t.app);
    expect((await api(t.app, "GET", "/v1/policies", other.token)).json).toEqual({ version: 0, rules: [] });
  } finally {
    await t.stop();
  }
});

test("usage snapshot sums usage rows and job counts for cap checks", () => {
  const dir = mkdtempSync(join(tmpdir(), "policy-usage-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "u@example.test", "x", "2026-12-16T00:00:00Z");
  try {
    const now = new Date("2026-12-16T10:00:00Z");
    db.query("INSERT INTO usage (user_id, kind, quantity, day, meta, created_at) VALUES (?, ?, ?, ?, ?, ?)").run("u1", "money_cents", 25, "2026-12-16", null, now.toISOString());
    db.query("INSERT INTO usage (user_id, kind, quantity, day, meta, created_at) VALUES (?, ?, ?, ?, ?, ?)").run("u1", "tokens", 10, "2026-12-16", JSON.stringify({ tokens: 50 }), now.toISOString());
    db.query("INSERT INTO jobs (id, user_id, kind, idempotency_key, state, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)").run("j1", "u1", "script", "k1", "queued", now.toISOString(), now.toISOString());
    const snap = usageSnapshot(db, "u1", now);
    expect(snap.money_cents).toBe(25);
    expect(snap.tokens).toBe(60);
    expect(snap.jobs_per_day).toBe(1);
  } finally {
    db.close();
  }
});

// Silence unused import warning for loadConfig in isolated test runs.
void loadConfig;
