import { expect, test } from "bun:test";
import { loadFixture, fixtureNames } from "./helpers/fixtures";

const expected = [
  "sync_pull_handoff", "sync_pull_command", "sync_push_command_result",
  "tool_browser_open_result", "tool_browser_read_result", "tool_browser_fill_request",
  "browser_dialog_result", "browser_script", "tool_web_search_result", "automation_run_request",
  "watcher_state", "policy_document", "approval_decision", "webhook_delivery", "mail_inbound",
  "mail_thread", "library_item", "watch_evidence", "receipt", "obligation", "meeting_summary",
  "room_summary", "browser_session_summary", "vault_fill_grant", "oauth_callback", "mcp_tools_list",
  "mcp_call", "activity_report",
];

const isStr = (v: unknown): v is string => typeof v === "string";
const isNum = (v: unknown): v is number => typeof v === "number" && Number.isFinite(v);
const isObj = (v: unknown): v is Record<string, any> => Boolean(v) && typeof v === "object" && !Array.isArray(v);
const isBool = (v: unknown): v is boolean => typeof v === "boolean";

function assertStrFields(obj: Record<string, any>, keys: string[], label: string) {
  for (const key of keys) {
    if (!isStr(obj[key]) || obj[key].length === 0) throw new Error(`${label}.${key} must be a non-empty string`);
  }
}

function syncChangeRow(fixture: any, expectedEntity: string) {
  expect(isObj(fixture.query)).toBe(true);
  expect(isStr(fixture.query.entity)).toBe(true);
  expect(isNum(fixture.query.since)).toBe(true);
  expect(isNum(fixture.query.wait)).toBe(true);
  expect(isObj(fixture.response)).toBe(true);
  expect(Array.isArray(fixture.response.changes)).toBe(true);
  expect(fixture.response.changes.length).toBeGreaterThan(0);
  expect(isNum(fixture.response.cursor)).toBe(true);
  const row = fixture.response.changes[0];
  expect(isObj(row)).toBe(true);
  expect(isNum(row.seq)).toBe(true);
  assertStrFields(row, ["id", "entity", "stamp"], "sync change");
  expect(typeof row.deleted).toBe("boolean");
  expect(row.entity).toBe(expectedEntity);
  expect(isObj(row.payload)).toBe(true);
  return row;
}

const checks: Record<string, (f: any) => void> = {
  sync_pull_handoff(f) {
    const row = syncChangeRow(f, "handoff");
    expect(row.deleted).toBe(false);
    assertStrFields(row.payload, ["jobId", "ref", "title", "state", "host", "endedAt"], "handoff.payload");
    expect(isStr(row.payload.result)).toBe(true);
  },
  sync_pull_command(f) {
    const row = syncChangeRow(f, "command");
    expect(row.deleted).toBe(false);
    expect(isStr(row.payload.commandId)).toBe(true);
    expect(row.payload.routineId === null || isStr(row.payload.routineId)).toBe(true);
    assertStrFields(row.payload, ["prompt", "dueAt", "expiresAt"], "command.payload");
    expect(isObj(row.payload.payload)).toBe(true);
  },
  sync_push_command_result(f) {
    expect(f.request.entity).toBe("command_result");
    expect(f.response).toEqual({ ok: true, seq: expect.any(Number) });
    assertStrFields(f.request.payload, ["commandId", "state", "result", "endedAt"], "command_result.payload");
  },
  tool_browser_open_result(f) {
    assertStrFields(f, ["url", "title", "text"], "open");
    expect(Array.isArray(f.refs)).toBe(true);
    for (const r of f.refs) assertStrFields(r, ["ref", "role", "name"], "open.refs[]");
    expect(f.mode).toBeUndefined();
    expect(f.snapshot).toBeUndefined();
  },
  tool_browser_read_result(f) {
    expect(typeof f.full).toBe("boolean");
    expect(f.mode).toBeUndefined();
    expect(f.snapshot).toBeUndefined();
    assertStrFields(f, ["url", "title", "text"], "read");
    expect(Array.isArray(f.refs)).toBe(true);
    for (const r of f.refs) assertStrFields(r, ["ref", "role", "name"], "read.refs[]");
    expect(Array.isArray(f.diff.added)).toBe(true);
    expect(Array.isArray(f.diff.changed)).toBe(true);
    expect(Array.isArray(f.diff.removed)).toBe(true);
    expect(isNum(f.diff.wordChanges)).toBe(true);
  },
  tool_browser_fill_request(f) {
    expect(Array.isArray(f.fields)).toBe(true);
    expect(f.fields.length).toBeGreaterThan(0);
    for (const field of f.fields) assertStrFields(field, ["ref", "value"], "fill.fields[]");
    expect(typeof f.submit).toBe("boolean");
  },
  browser_dialog_result(f) {
    expect(["alert", "confirm", "prompt"]).toContain(f.pending.kind);
    expect(isStr(f.pending.message)).toBe(true);
    expect(isStr(f.pending.defaultValue)).toBe(true);
    expect(["accept", "dismiss"]).toContain(f.action);
    const result = f.result;
    expect(result.ok).toBe(true);
    expect(result.answered).toBe(true);
    expect(result.kind).toBe(f.pending.kind);
    expect(result.action).toBe(f.action);
    expect(result.promptText).toBe("");
    expect(result.result).toEqual({ answered: true });
  },
  browser_script(f) {
    expect(Array.isArray(f.steps)).toBe(true);
    expect(f.steps.length).toBeGreaterThan(0);
    for (const step of f.steps) {
      expect(isStr(step.op)).toBe(true);
      if (step.op === "navigate") expect(isStr(step.url)).toBe(true);
      if (step.op === "click") expect(isStr(step.ref)).toBe(true);
    }
    expect(typeof f.stopOnError).toBe("boolean");
    expect(f.result.ok).toBe(true);
    expect(isNum(f.result.completedSteps)).toBe(true);
  },
  tool_web_search_result(f) {
    expect(isStr(f.provider)).toBe(true);
    expect(Array.isArray(f.results)).toBe(true);
    expect(f.results.length).toBeGreaterThan(0);
    for (const r of f.results) assertStrFields(r, ["title", "url", "snippet"], "search.results[]");
  },
  automation_run_request(f) {
    expect(isNum(f.id)).toBe(true);
    assertStrFields(f, ["context", "clientMessageId"], "automation");
  },
  watcher_state(f) {
    expect(typeof f.fire).toBe("boolean");
    expect(isStr(f.message)).toBe(true);
    expect(isObj(f.state)).toBe(true);
  },
  policy_document(f) {
    expect(Array.isArray(f.rules)).toBe(true);
    expect(f.rules.length).toBeGreaterThan(0);
    for (const rule of f.rules) {
      assertStrFields(rule, ["id", "scope", "decision"], "policy.rule");
      expect(["allow", "ask", "deny"]).toContain(rule.decision);
      if (rule.limits !== undefined) {
        for (const key of ["money_cents", "tokens", "messages", "jobs_per_day"]) expect(isNum(rule.limits[key])).toBe(true);
      }
      if (rule.quiet_hours !== undefined) assertStrFields(rule.quiet_hours, ["start", "end", "timezone"], "quiet_hours");
      if (rule.approval_ttl_s !== undefined) expect(isNum(rule.approval_ttl_s)).toBe(true);
      if (rule.on_timeout !== undefined) expect(["deny", "allow"]).toContain(rule.on_timeout);
    }
  },
  approval_decision(f) {
    assertStrFields(f.approval, ["id", "userId", "tool", "action", "state", "expires_at", "nonce", "action_json", "action_hash", "created_at", "decided_at", "decided_by", "grant_consumed_at"], "approval");
    expect(["pending", "approved", "denied", "expired"]).toContain(f.approval.state);
    expect(isObj(JSON.parse(f.approval.action_json))).toBe(true);
    expect(["approve", "deny"]).toContain(f.decision.decision);
    expect(isStr(f.decision.action_hash)).toBe(true);
    expect(f.decision.action_hash).toBe(f.approval.action_hash);
  },
  webhook_delivery(f) {
    expect(Object.keys(f.headers).sort()).toEqual(["webhook-id", "webhook-signature", "webhook-timestamp"]);
    assertStrFields(f.headers, ["webhook-id", "webhook-signature", "webhook-timestamp"], "webhook.headers");
    expect(f.deliveryId).toBe(f.headers["webhook-id"]);
    expect(isObj(f.body)).toBe(true);
    expect(isStr(f.body.event_type)).toBe(true);
    expect(isObj(f.body.data)).toBe(true);
  },
  mail_inbound(f) {
    for (const key of ["message_id", "from", "to", "subject", "body"]) {
      expect(isStr(f[key])).toBe(true);
      expect(f[key].length).toBeGreaterThan(0);
    }
    expect(isObj(f.headers)).toBe(true);
    expect(f.headers["message-id"]).toBe(f.message_id);
  },
  mail_thread(f) {
    assertStrFields(f, ["id", "subject", "label"], "mail_thread");
    expect(Array.isArray(f.messages)).toBe(true);
    expect(f.messages.length).toBeGreaterThan(0);
    for (const m of f.messages) {
      assertStrFields(m, ["id", "from"], "mail_thread.messages[]");
      expect(typeof m.untrusted).toBe("boolean");
    }
  },
  library_item(f) {
    assertStrFields(f, ["id", "title", "origin", "sha256"], "library_item");
    expect(f.status).toBe("ready");
    expect(isNum(f.chunks)).toBe(true);
    expect(f.chunks).toBeGreaterThan(0);
  },
  watch_evidence(f) {
    assertStrFields(f, ["id", "topicId"], "watch_evidence");
    expect(typeof f.changed).toBe("boolean");
    expect(Array.isArray(f.citations)).toBe(true);
    expect(f.citations.length).toBeGreaterThan(0);
    for (const c of f.citations) assertStrFields(c, ["source", "time", "sha256", "digest"], "citation");
  },
  receipt(f) {
    assertStrFields(f, ["id", "merchant", "currency"], "receipt");
    expect(isNum(f.totalCents)).toBe(true);
    expect(f.totalCents).toBeGreaterThanOrEqual(0);
    expect(isNum(f.confidence)).toBe(true);
    expect(f.confidence).toBeGreaterThanOrEqual(0);
    expect(f.confidence).toBeLessThanOrEqual(1);
    assertStrFields(f.source, ["kind", "id"], "receipt.source");
    expect(["mail", "library"]).toContain(f.source.kind);
  },
  obligation(f) {
    assertStrFields(f, ["id", "kind", "dueAt", "title", "status"], "obligation");
  },
  meeting_summary(f) {
    assertStrFields(f, ["id", "title", "consentAt"], "meeting_summary");
    expect(isObj(f.suggestions)).toBe(true);
    expect(Array.isArray(f.suggestions.tasks)).toBe(true);
    expect(Array.isArray(f.suggestions.memories)).toBe(true);
  },
  room_summary(f) {
    assertStrFields(f, ["id", "title", "status"], "room_summary");
    expect(isNum(f.agentCount)).toBe(true);
    expect(isNum(f.maxAgents)).toBe(true);
    expect(f.maxAgents).toBeGreaterThanOrEqual(f.agentCount);
    expect(f.maxAgents).toBeGreaterThanOrEqual(1);
  },
  browser_session_summary(f) {
    assertStrFields(f, ["id", "site", "status"], "browser_session_summary");
    expect(["active", "revoked", "expired", "evicted"]).toContain(f.status);
  },
  vault_fill_grant(f) {
    assertStrFields(f, ["grantId", "userId", "deviceId", "browserSessionId", "origin", "selector"], "vault_fill_grant");
    expect(new URL(f.origin).protocol).toBe("https:");
    expect(isNum(f.ttlSeconds)).toBe(true);
    expect(f.ttlSeconds).toBeGreaterThanOrEqual(1);
    expect(f.ttlSeconds).toBeLessThanOrEqual(120);
  },
  oauth_callback(f) {
    assertStrFields(f, ["state", "code", "provider"], "oauth_callback");
    expect(f.pkceVerifier).toBeUndefined();
    expect(f.accessToken).toBeUndefined();
    expect(f.refreshToken).toBeUndefined();
  },
  mcp_tools_list(f) {
    expect(Array.isArray(f.tools)).toBe(true);
    expect(f.tools.length).toBeGreaterThan(0);
    for (const tool of f.tools) {
      assertStrFields(tool, ["name", "description"], "mcp.tool");
      expect(isObj(tool.inputSchema)).toBe(true);
      expect(tool.inputSchema.type).toBe("object");
      expect(tool.name.toLowerCase()).not.toMatch(/vault|shell|system|secret|arbitrary|phone/);
    }
  },
  mcp_call(f) {
    assertStrFields(f, ["name"], "mcp_call");
    expect(isObj(f.arguments)).toBe(true);
    const listed = loadFixture<any>("mcp_tools_list").tools.map((t: any) => t.name);
    expect(listed).toContain(f.name);
  },
  activity_report(f) {
    assertStrFields(f, ["from", "to"], "activity_report");
    expect(Array.isArray(f.actions)).toBe(true);
    expect(Array.isArray(f.denials)).toBe(true);
    expect(isNum(f.costs.tokens)).toBe(true);
    expect(isNum(f.costs.cents)).toBe(true);
  },
};

test("every shared fixture parses, carries a version, and matches its declared shape/semantics", () => {
  expect([...fixtureNames()].sort()).toEqual([...expected].sort());
  expect(Object.keys(checks).sort()).toEqual([...expected].sort());
  for (const name of expected) {
    const value = loadFixture<any>(name);
    expect(isObj(value)).toBe(true);
    expect(Number.isInteger(value.version)).toBe(true);
    expect(value.version).toBeGreaterThan(0);
    try {
      checks[name](value);
    } catch (err) {
      throw new Error(`fixture ${name}: ${err instanceof Error ? err.message : String(err)}`);
    }
  }
});

test("browser result fixtures match the flat read and dialog output shapes", () => {
  const read = loadFixture<any>("tool_browser_read_result");
  expect(typeof read.full).toBe("boolean");
  expect(read.mode).toBeUndefined();
  expect(read.snapshot).toBeUndefined();
  for (const key of ["url", "title", "refs", "text", "diff"]) expect(read[key]).toBeDefined();

  const dialog = loadFixture<any>("browser_dialog_result");
  const result = dialog.result;
  expect(result.ok).toBe(true);
  expect(result.answered).toBe(true);
  expect(result.kind).toBe(dialog.pending.kind);
  expect(result.action).toBe(dialog.action);
  expect(result.promptText).toBe("");
  expect(result.result).toEqual({ answered: true });
});
