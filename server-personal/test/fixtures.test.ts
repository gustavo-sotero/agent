import { expect, test } from "bun:test";
import { loadFixture, fixtureNames } from "./helpers/fixtures";

const expected = [
  "sync_pull_handoff", "sync_pull_command", "sync_push_command_result",
  "tool_browser_open_result", "tool_browser_read_result", "tool_browser_fill_request",
  "browser_dialog_result", "browser_script", "browser_snapshot_contract", "tool_web_search_result",
  "automation_run_request", "watcher_state", "policy_document", "approval_decision",
  "webhook_delivery", "mail_inbound", "mail_thread", "library_item", "watch_evidence",
  "receipt", "obligation", "meeting_summary", "room_summary", "browser_session_summary",
  "vault_fill_grant", "oauth_callback", "mcp_tools_list", "mcp_call", "activity_report",
];

type Check = (value: any, path: string) => void;

const isObj = (v: any): v is Record<string, any> => Boolean(v) && typeof v === "object" && !Array.isArray(v);
const isArr = (v: any): v is any[] => Array.isArray(v);
const isStr = (v: any) => typeof v === "string";
const isNum = (v: any) => typeof v === "number" && Number.isFinite(v);
const isInt = (v: any) => Number.isInteger(v);
const isBool = (v: any) => typeof v === "boolean";

function obj(path: string, field: string, value: any, check: (...args: any[]) => void): void {
  expect(isObj(value), `${path}.${field} must be an object`).toBe(true);
  check(value, `${path}.${field}`);
}

function required(value: any, path: string, key: string, predicate: (v: any) => boolean, label: string): void {
  expect(isObj(value), `${path} must be an object`).toBe(true);
  expect(Object.prototype.hasOwnProperty.call(value, key), `${path} lacks ${key}`).toBe(true);
  expect(predicate(value[key]), `${path}.${key} must be ${label}`).toBe(true);
}

function checkKeys(value: any, path: string, spec: Record<string, (v: any) => boolean>): void {
  for (const [key, predicate] of Object.entries(spec)) {
    required(value, path, key, predicate, key);
  }
}

const stringArray = (v: any) => isArr(v) && v.every(isStr);
const objectArray = (v: any) => isArr(v) && v.every(isObj);

const SHAPES: Record<string, Check> = {
  activity_report: (v, p) => {
    checkKeys(v, p, {
      version: isInt,
      from: isStr,
      to: isStr,
      actions: isArr,
      costs: isObj,
      denials: isArr,
      outputs: isArr,
      summary: isObj,
      weekly: isObj,
    });
    checkKeys(v.costs, `${p}.costs`, { tokens: isNum, cents: isNum });
    checkKeys(v.summary, `${p}.summary`, {
      actionsCount: isNum,
      denialsCount: isNum,
      outputsCount: isNum,
      events: isObj,
      costs: isObj,
    });
    checkKeys(v.summary.costs, `${p}.summary.costs`, { tokens: isNum, cents: isNum });
    checkKeys(v.weekly, `${p}.weekly`, {
      from: isStr,
      to: isStr,
      actions: isNum,
      denials: isNum,
      outputs: isNum,
      costs: isObj,
    });
    checkKeys(v.weekly.costs, `${p}.weekly.costs`, { tokens: isNum, cents: isNum });
  },
  approval_decision: (v, p) => {
    checkKeys(v, p, { version: isInt, approval: isObj, decision: isObj });
    checkKeys(v.approval, `${p}.approval`, {
      id: isStr,
      userId: isStr,
      tool: isStr,
      action: isStr,
      state: isStr,
      expires_at: isStr,
      nonce: isStr,
    });
    checkKeys(v.decision, `${p}.decision`, { decision: isStr, action_hash: isStr });
  },
  automation_run_request: (v, p) => {
    checkKeys(v, p, { version: isInt, id: isNum, context: isStr, clientMessageId: isStr });
  },
  browser_dialog_result: (v, p) => {
    checkKeys(v, p, { version: isInt, pending: isObj, action: isStr, result: isObj });
    checkKeys(v.pending, `${p}.pending`, { kind: isStr, message: isStr, defaultValue: isStr });
    checkKeys(v.result, `${p}.result`, { answered: isBool });
  },
  browser_script: (v, p) => {
    checkKeys(v, p, { version: isInt, steps: objectArray, stopOnError: isBool, result: isObj });
    expect(v.steps.length).toBeGreaterThan(0);
    checkKeys(v.steps[0], `${p}.steps[0]`, { op: isStr });
  },
  browser_snapshot_contract: (v, p) => {
    checkKeys(v, p, {
      version: isInt,
      limits: isObj,
      snapshotCases: objectArray,
      staleCases: objectArray,
      dialogCases: objectArray,
    });
    checkKeys(v.limits, `${p}.limits`, {
      maxRefs: isNum,
      maxText: isNum,
      maxDiff: isNum,
      maxBytes: isNum,
      maxChars: isNum,
      dialogTimeoutMs: isNum,
    });
    expect(v.snapshotCases.length).toBeGreaterThan(0);
    checkKeys(v.snapshotCases[0], `${p}.snapshotCases[0]`, {
      name: isStr,
      mode: isStr,
      current: isObj,
      expected: isObj,
    });
    checkKeys(v.snapshotCases[0].current, `${p}.snapshotCases[0].current`, {
      url: isStr,
      title: isStr,
      els: isStr,
      text: isStr,
      refs: objectArray,
    });
    expect(v.staleCases.length).toBeGreaterThan(0);
    checkKeys(v.staleCases[0], `${p}.staleCases[0]`, {
      name: isStr,
      snapshot: isObj,
      attemptRef: isStr,
      expected: isObj,
    });
    expect(v.dialogCases.length).toBeGreaterThan(0);
    checkKeys(v.dialogCases[0], `${p}.dialogCases[0]`, {
      name: isStr,
      action: isStr,
      expected: isObj,
    });
  },
  browser_session_summary: (v, p) => {
    checkKeys(v, p, { version: isInt, id: isStr, site: isStr, status: isStr });
  },
  library_item: (v, p) => {
    checkKeys(v, p, { version: isInt, id: isStr, title: isStr, origin: isStr, sha256: isStr, status: isStr, chunks: isNum });
  },
  mail_inbound: (v, p) => {
    checkKeys(v, p, {
      version: isInt,
      message_id: isStr,
      from: isStr,
      to: isStr,
      subject: isStr,
      body: isStr,
      headers: isObj,
    });
  },
  mail_thread: (v, p) => {
    checkKeys(v, p, { version: isInt, id: isStr, subject: isStr, label: isStr, messages: objectArray });
    expect(v.messages.length).toBeGreaterThan(0);
    checkKeys(v.messages[0], `${p}.messages[0]`, { id: isStr, from: isStr, untrusted: isBool });
  },
  mcp_call: (v, p) => {
    checkKeys(v, p, { version: isInt, name: isStr, arguments: isObj });
  },
  mcp_tools_list: (v, p) => {
    checkKeys(v, p, { version: isInt, tools: objectArray });
    expect(v.tools.length).toBeGreaterThan(0);
    checkKeys(v.tools[0], `${p}.tools[0]`, { name: isStr, description: isStr, inputSchema: isObj });
  },
  meeting_summary: (v, p) => {
    checkKeys(v, p, { version: isInt, id: isStr, title: isStr, consentAt: isStr, suggestions: isObj });
    checkKeys(v.suggestions, `${p}.suggestions`, { tasks: isArr, memories: isArr });
  },
  oauth_callback: (v, p) => {
    checkKeys(v, p, { version: isInt, state: isStr, code: isStr, provider: isStr, pkceVerifier: isStr });
  },
  obligation: (v, p) => {
    checkKeys(v, p, { version: isInt, id: isStr, kind: isStr, dueAt: isStr, title: isStr, status: isStr });
  },
  policy_document: (v, p) => {
    checkKeys(v, p, { version: isInt, rules: objectArray });
    expect(v.rules.length).toBeGreaterThan(0);
    for (let i = 0; i < v.rules.length; i++) {
      checkKeys(v.rules[i], `${p}.rules[${i}]`, {
        id: isStr,
        scope: isStr,
        tool: isStr,
        action: isStr,
        decision: isStr,
        limits: isObj,
        quiet_hours: isObj,
        approval_ttl_s: isNum,
        on_timeout: isStr,
      });
      checkKeys(v.rules[i].limits, `${p}.rules[${i}].limits`, {
        money_cents: isNum,
        tokens: isNum,
        messages: isNum,
        jobs_per_day: isNum,
      });
      checkKeys(v.rules[i].quiet_hours, `${p}.rules[${i}].quiet_hours`, {
        start: isStr,
        end: isStr,
        timezone: isStr,
      });
    }
  },
  receipt: (v, p) => {
    checkKeys(v, p, {
      version: isInt,
      id: isStr,
      merchant: isStr,
      totalCents: isNum,
      currency: isStr,
      confidence: isNum,
      source: isObj,
    });
    checkKeys(v.source, `${p}.source`, { kind: isStr, id: isStr });
  },
  room_summary: (v, p) => {
    checkKeys(v, p, { version: isInt, id: isStr, title: isStr, agentCount: isNum, maxAgents: isNum, status: isStr });
  },
  sync_pull_command: (v, p) => {
    checkKeys(v, p, { version: isInt, query: isObj, response: isObj });
    checkKeys(v.query, `${p}.query`, { since: isNum, entity: isStr, wait: isNum });
    checkKeys(v.response, `${p}.response`, { changes: objectArray, cursor: isNum });
    expect(v.response.changes.length).toBeGreaterThan(0);
    checkKeys(v.response.changes[0], `${p}.response.changes[0]`, {
      seq: isNum,
      id: isStr,
      entity: isStr,
      deleted: isBool,
      stamp: isStr,
      payload: isObj,
    });
  },
  sync_pull_handoff: (v, p) => {
    checkKeys(v, p, { version: isInt, query: isObj, response: isObj });
    checkKeys(v.query, `${p}.query`, { since: isNum, entity: isStr, wait: isNum });
    checkKeys(v.response, `${p}.response`, { changes: objectArray, cursor: isNum });
    expect(v.response.changes.length).toBeGreaterThan(0);
    checkKeys(v.response.changes[0], `${p}.response.changes[0]`, {
      seq: isNum,
      id: isStr,
      entity: isStr,
      deleted: isBool,
      stamp: isStr,
      payload: isObj,
    });
  },
  sync_push_command_result: (v, p) => {
    checkKeys(v, p, { version: isInt, request: isObj, response: isObj });
    checkKeys(v.request, `${p}.request`, { entity: isStr, payload: isObj });
    checkKeys(v.request.payload, `${p}.request.payload`, {
      commandId: isStr,
      state: isStr,
      result: isStr,
      endedAt: isStr,
    });
    checkKeys(v.response, `${p}.response`, { ok: isBool, seq: isNum });
  },
  tool_browser_fill_request: (v, p) => {
    checkKeys(v, p, { version: isInt, fields: objectArray, submit: isBool });
    expect(v.fields.length).toBeGreaterThan(0);
    checkKeys(v.fields[0], `${p}.fields[0]`, { ref: isStr, value: isStr });
  },
  tool_browser_open_result: (v, p) => {
    checkKeys(v, p, { version: isInt, url: isStr, title: isStr, refs: objectArray, text: isStr });
    expect(v.refs.length).toBeGreaterThan(0);
    checkKeys(v.refs[0], `${p}.refs[0]`, { ref: isStr, role: isStr, name: isStr });
  },
  tool_browser_read_result: (v, p) => {
    checkKeys(v, p, { version: isInt, mode: isStr, snapshot: isObj });
    checkKeys(v.snapshot, `${p}.snapshot`, { url: isStr, title: isStr, text: isStr, refs: objectArray, diff: isObj });
    checkKeys(v.snapshot.diff, `${p}.snapshot.diff`, {
      added: isArr,
      changed: isArr,
      removed: isArr,
      wordChanges: isNum,
    });
  },
  tool_web_search_result: (v, p) => {
    checkKeys(v, p, { version: isInt, provider: isStr, results: objectArray });
    expect(v.results.length).toBeGreaterThan(0);
    checkKeys(v.results[0], `${p}.results[0]`, { title: isStr, url: isStr, snippet: isStr });
  },
  vault_fill_grant: (v, p) => {
    checkKeys(v, p, {
      version: isInt,
      grantId: isStr,
      userId: isStr,
      deviceId: isStr,
      browserSessionId: isStr,
      origin: isStr,
      selector: isStr,
      ttlSeconds: isNum,
    });
    expect(v.ttlSeconds).toBeGreaterThan(0);
    expect(v.ttlSeconds).toBeLessThanOrEqual(120);
  },
  watcher_state: (v, p) => {
    checkKeys(v, p, { version: isInt, fire: isBool, message: isStr, state: isObj });
  },
  watch_evidence: (v, p) => {
    checkKeys(v, p, { version: isInt, id: isStr, topicId: isStr, changed: isBool, citations: objectArray });
    expect(v.citations.length).toBeGreaterThan(0);
    checkKeys(v.citations[0], `${p}.citations[0]`, {
      source: isStr,
      time: isStr,
      sha256: isStr,
      digest: isStr,
    });
  },
  webhook_delivery: (v, p) => {
    checkKeys(v, p, { version: isInt, headers: isObj, deliveryId: isStr, body: isObj });
    checkKeys(v.headers, `${p}.headers`, {
      "webhook-id": isStr,
      "webhook-timestamp": isStr,
      "webhook-signature": isStr,
    });
  },
};

export function assertFixtureShape(name: string, value: any): void {
  const check = SHAPES[name];
  expect(check, `missing shape assertions for fixture ${name}`).toBeDefined();
  expect(isObj(value), `${name} must be a JSON object`).toBe(true);
  expect(Number.isInteger(value.version), `${name}.version must be an integer`).toBe(true);
  expect(value.version, `${name}.version must be positive`).toBeGreaterThan(0);
  check(value, name);
}

test("every shared fixture parses, carries a version and matches its explicit top-level shape", () => {
  for (const name of expected) {
    assertFixtureShape(name, loadFixture(name));
  }
  for (const name of expected) expect(fixtureNames()).toContain(name);
  expect(fixtureNames().sort()).toEqual([...expected].sort());
  expect(Object.keys(SHAPES).sort()).toEqual([...expected].sort());
});

test("feature fixtures expose the typed fields consumed by the app/server parsers", () => {
  const snapshots = loadFixture<any>("browser_snapshot_contract");
  expect(snapshots.snapshotCases.some((c: any) => c.expected?.diff)).toBe(true);
  expect(snapshots.staleCases.length).toBeGreaterThan(0);
  expect(snapshots.dialogCases.length).toBeGreaterThan(0);
  const mail = loadFixture<any>("mail_thread");
  expect(mail.id).toBe("thr-1");
  expect(mail.messages[0].untrusted).toBe(false);
  const library = loadFixture<any>("library_item");
  expect(library.chunks).toBeGreaterThan(0);
  expect(library.status).toBe("ready");
  const evidence = loadFixture<any>("watch_evidence");
  expect(evidence.changed).toBe(true);
  expect(evidence.citations[0].sha256).toBeTruthy();
  const receipt = loadFixture<any>("receipt");
  expect(receipt.totalCents).toBe(1200);
  expect(receipt.source.kind).toBe("mail");
  const obligation = loadFixture<any>("obligation");
  expect(obligation.kind).toBe("renewal");
  expect(obligation.status).toBe("open");
  const meeting = loadFixture<any>("meeting_summary");
  expect(meeting.consentAt).toBeTruthy();
  expect(Array.isArray(meeting.suggestions.tasks)).toBe(true);
  const room = loadFixture<any>("room_summary");
  expect(room.agentCount).toBeLessThanOrEqual(room.maxAgents);
  const oauth = loadFixture<any>("oauth_callback");
  expect(oauth.pkceVerifier).toBeTruthy();
});
