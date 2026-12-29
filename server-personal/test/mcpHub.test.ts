import { expect, test } from "bun:test";
import { api, makeTestApp, registerUser, allowPolicy } from "./helpers/app";
import { loadFixture } from "./helpers/fixtures";
import { sha256Hex } from "../src/shared/ids";
import { handleMcpRequest } from "../src/mcp/server";
import { resetMcpRateLimit } from "../src/mcp/rateLimit";

test("MCP client/token CRUD owner-only, plaintext once/hash stored, revoke immediate, tools/list curated excludes forbidden, scopes enforced", async () => {
  resetMcpRateLimit();
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "mcp-owner@example.test");
    await allowPolicy(t.app, owner.token);
    const other = await registerUser(t.app, "mcp-other@example.test");
    expect((await api(t.app, "GET", "/v1/mcp/clients", undefined)).status).toBe(401);
    const client = await api(t.app, "POST", "/v1/mcp/clients", owner.token, { name: "Laptop", scopes: ["read:*", "write:*", "run:*"] });
    expect(client.status).toBe(201);
    const clientId = client.json.client.id;
    expect((await api(t.app, "GET", "/v1/mcp/clients", other.token)).json.clients).toEqual([]);
    expect((await api(t.app, "DELETE", `/v1/mcp/clients/${clientId}`, other.token)).status).toBe(404);
    // create token -> plaintext once, hash stored
    const tok = await api(t.app, "POST", `/v1/mcp/clients/${clientId}/tokens`, owner.token, { label: "dev" });
    expect(tok.status).toBe(201);
    const plaintext = tok.json.token;
    expect(plaintext.startsWith("mcp_")).toBe(true);
    const tokenRow = t.app.db.query("SELECT * FROM mcp_tokens WHERE id = ?").get(tok.json.tokenRecord.id) as any;
    expect(tokenRow.token_hash).toBe(sha256Hex(plaintext));
    expect(tokenRow.token_hash).not.toBe(plaintext);
    const tokenList = await api(t.app, "GET", "/v1/mcp/tokens", owner.token);
    expect(tokenList.status).toBe(200);
    expect(tokenList.text).not.toContain(plaintext);
    expect(tokenList.text).not.toContain(tokenRow.token_hash);
    expect((await api(t.app, "GET", "/v1/mcp/tokens", other.token)).json.tokens).toEqual([]);

    // unauthorized/invalid
    expect((await api(t.app, "POST", "/v1/mcp", undefined, { jsonrpc: "2.0", id: 1, method: "initialize" })).status).toBe(401);
    expect((await api(t.app, "POST", "/v1/mcp", "mcp_wrong", { jsonrpc: "2.0", id: 1, method: "initialize" })).status).toBe(401);
    // initialize
    const init = await api(t.app, "POST", "/v1/mcp", plaintext, { jsonrpc: "2.0", id: 1, method: "initialize", params: {} });
    expect(init.status).toBe(200);
    expect(init.json.result.serverInfo.name).toBe("agent-personal-server");
    expect(init.json.result.capabilities.tools).toBeDefined();
    // tools/list curated catalog excludes vault/system/shell/arbitrary files/secrets/phone tools
    const list = await api(t.app, "POST", "/v1/mcp", plaintext, { jsonrpc: "2.0", id: 2, method: "tools/list" });
    expect(list.status).toBe(200);
    const names = list.json.result.tools.map((x: any) => x.name);
    expect(names).toContain("library_search");
    for (const forbidden of ["vault_get", "shell", "exec", "read_file", "write_file", "system", "secret", "phone_call", "totp"]) {
      expect(names).not.toContain(forbidden);
    }
    for (const n of names) expect(n.toLowerCase()).not.toMatch(/vault|shell|system|secret|arbitrary/);
    const fixture = loadFixture<any>("mcp_tools_list");
    expect(names).toContain(fixture.tools[0].name);

    // direct server data read: library_search
    const item = await api(t.app, "POST", "/v1/library/items", owner.token, { title: "Notes", content: "example searchable content" });
    expect(item.status).toBe(201);
    const callFixture = loadFixture<any>("mcp_call");
    const search = await api(t.app, "POST", "/v1/mcp", plaintext, {
      jsonrpc: "2.0",
      id: 3,
      method: "tools/call",
      params: { name: callFixture.name, arguments: { q: "example" } },
    });
    expect(search.status).toBe(200);
    expect(search.json.result.isError).toBe(false);
    expect(search.json.result.structuredContent.results.length).toBeGreaterThan(0);

    // scope enforcement: read-only client token cannot call write tool
    const ro = await api(t.app, "POST", "/v1/mcp/clients", owner.token, { name: "ReadOnly", scopes: ["read:*"] });
    const roTok = await api(t.app, "POST", `/v1/mcp/clients/${ro.json.client.id}/tokens`, owner.token, {});
    const roPlain = roTok.json.token;
    const roList = await api(t.app, "POST", "/v1/mcp", roPlain, { jsonrpc: "2.0", id: 4, method: "tools/list" });
    const roNames = roList.json.result.tools.map((x: any) => x.name);
    expect(roNames).toContain("library_search");
    expect(roNames).not.toContain("app_task_create");
    const forbiddenCall = await api(t.app, "POST", "/v1/mcp", roPlain, {
      jsonrpc: "2.0",
      id: 5,
      method: "tools/call",
      params: { name: "app_task_create", arguments: { title: "nope" } },
    });
    expect(forbiddenCall.status).toBe(200);
    expect(forbiddenCall.json.error.code).toBe(-32003);

    // revoke token is effective immediately (<60s)
    const rev = await api(t.app, "DELETE", `/v1/mcp/tokens/${tok.json.tokenRecord.id}`, owner.token);
    expect(rev.status).toBe(200);
    const afterRevoke = await api(t.app, "POST", "/v1/mcp", plaintext, { jsonrpc: "2.0", id: 6, method: "initialize" });
    expect(afterRevoke.status).toBe(401);
    // audit rows recorded, no secrets in audit
    const rows = t.app.db.query("SELECT * FROM mcp_requests ORDER BY id ASC").all() as any[];
    expect(rows.length).toBeGreaterThan(3);
    expect(rows.some((r) => r.tool_name === "library_search" && r.status === "ok")).toBe(true);
    expect(JSON.stringify(rows)).not.toContain(plaintext);
  } finally {
    await t.stop();
  }
});

test("MCP invalid JSON and oversized bodies record mcp_requests error audit rows", async () => {
  resetMcpRateLimit();
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "mcp-badjson@example.test");
    const client = await api(t.app, "POST", "/v1/mcp/clients", owner.token, { name: "BadJson", scopes: ["read:*"] });
    const tok = await api(t.app, "POST", `/v1/mcp/clients/${client.json.client.id}/tokens`, owner.token, {});
    const plain = tok.json.token;
    const bad = await api(t.app, "POST", "/v1/mcp", plain, "{not valid json");
    expect(bad.status).toBe(400);
    const rowBad = t.app.db.query("SELECT * FROM mcp_requests ORDER BY rowid DESC LIMIT 1").get() as any;
    expect(rowBad.method).toBe("invalid");
    expect(rowBad.status).toBe("error");
    expect(rowBad.error_code).toBe("invalid_json");

    const huge = await api(t.app, "POST", "/v1/mcp", plain, JSON.stringify({ pad: "x".repeat(513 * 1024) }));
    expect(huge.status).toBe(413);
    const rowHuge = t.app.db.query("SELECT * FROM mcp_requests ORDER BY rowid DESC LIMIT 1").get() as any;
    expect(rowHuge.method).toBe("invalid");
    expect(rowHuge.status).toBe("error");
    expect(rowHuge.error_code).toBe("payload_too_large");
  } finally {
    await t.stop();
  }
});

test("MCP app-data read uses command queue then snapshot with expiry; write gated by policy/approval; rate limit; audit 30d retention", async () => {
  resetMcpRateLimit();
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "mcp-appdata@example.test");
    const client = await api(t.app, "POST", "/v1/mcp/clients", owner.token, { name: "App", scopes: ["read:app", "write:app"] });
    const tok = await api(t.app, "POST", `/v1/mcp/clients/${client.json.client.id}/tokens`, owner.token, { scopes: ["read:app", "write:app"] });
    const plain = tok.json.token;
    // no snapshot -> queued command, honest not fresh
    const read1 = await api(t.app, "POST", "/v1/mcp", plain, {
      jsonrpc: "2.0",
      id: 10,
      method: "tools/call",
      params: { name: "app_data_read", arguments: { kind: "tasks" } },
    });
    expect(read1.status).toBe(200);
    const sc1 = read1.json.result.structuredContent;
    expect(sc1.available).toBe(false);
    expect(sc1.queued).toBe(true);
    expect(sc1.commandId).toBeTruthy();
    const cmd = await api(t.app, "GET", `/v1/commands/${sc1.commandId}`, owner.token);
    expect(cmd.status).toBe(200);
    expect(cmd.json.command.payload.type).toBe("app_data_read");
    // app acks command with tasks snapshot -> stored
    const ack = await api(t.app, "POST", `/v1/commands/${sc1.commandId}/ack`, owner.token, {
      commandId: sc1.commandId,
      state: "done",
      result: JSON.stringify({ tasks: [{ id: "t1", title: "Buy milk", status: "open" }] }),
    });
    expect(ack.status).toBe(200);
    const read2 = await api(t.app, "POST", "/v1/mcp", plain, {
      jsonrpc: "2.0",
      id: 11,
      method: "tools/call",
      params: { name: "app_data_read", arguments: { kind: "tasks" } },
    });
    const sc2 = read2.json.result.structuredContent;
    expect(sc2.available).toBe(true);
    expect(sc2.source).toBe("snapshot");
    expect(sc2.payload.tasks[0].title).toBe("Buy milk");
    // expire snapshot -> stale/queued, never claim fresh
    t.app.db.query("UPDATE app_data_snapshots SET expires_at = '2000-01-01T00:00:00.000Z' WHERE user_id = ?").run(owner.userId);
    const read3 = await api(t.app, "POST", "/v1/mcp", plain, {
      jsonrpc: "2.0",
      id: 12,
      method: "tools/call",
      params: { name: "app_data_read", arguments: { kind: "tasks", maxAgeSeconds: 60 } },
    });
    const sc3 = read3.json.result.structuredContent;
    expect(sc3.available).toBe(false);
    expect(sc3.stale).toBe(true);
    expect(sc3.queued).toBe(true);

    // write without policy -> approval required, no command queued beyond earlier read command
    const beforeCommands = (t.app.db.query("SELECT COUNT(*) AS n FROM commands").get() as any).n;
    const write1 = await api(t.app, "POST", "/v1/mcp", plain, {
      jsonrpc: "2.0",
      id: 13,
      method: "tools/call",
      params: { name: "app_task_create", arguments: { title: "Call plumber" } },
    });
    expect(write1.status).toBe(200);
    expect(write1.json.result.isError).toBe(true);
    expect(write1.json.result.structuredContent.approvalRequired).toBe(true);
    expect(write1.json.result.structuredContent.approvalId).toBeTruthy();
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM commands").get() as any).n).toBe(beforeCommands);
    // with policy allow -> queued command
    await allowPolicy(t.app, owner.token);
    const write2 = await api(t.app, "POST", "/v1/mcp", plain, {
      jsonrpc: "2.0",
      id: 14,
      method: "tools/call",
      params: { name: "app_task_create", arguments: { title: "Call plumber" } },
    });
    expect(write2.json.result.isError).toBe(false);
    expect(write2.json.result.structuredContent.queued).toBe(true);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM commands").get() as any).n).toBe(beforeCommands + 1);

    // run:* scope tool
    const runClient = await api(t.app, "POST", "/v1/mcp/clients", owner.token, { name: "Runner", scopes: ["run:*"] });
    const runTok = await api(t.app, "POST", `/v1/mcp/clients/${runClient.json.client.id}/tokens`, owner.token, { scopes: ["run:*"] });
    const runRes = await api(t.app, "POST", "/v1/mcp", runTok.json.token, {
      jsonrpc: "2.0",
      id: 15,
      method: "tools/call",
      params: { name: "run_routine", arguments: { routineId: "r1", prompt: "do it" } },
    });
    expect(runRes.json.result.isError).toBe(false);
    expect(runRes.json.result.structuredContent.queued).toBe(true);

    // rate limit via handleMcpRequest (429 after configured limit)
    resetMcpRateLimit();
    let lastStatus = 0;
    for (let i = 0; i < 125; i++) {
      const res = await handleMcpRequest(t.app.db, t.cfg, plain, { jsonrpc: "2.0", id: 100 + i, method: "initialize" }, { now: new Date() });
      lastStatus = res.status;
      if (lastStatus === 429) break;
    }
    expect(lastStatus).toBe(429);
    // 30d retention rule covers mcp_requests
    const { RETENTION_RULES } = await import("../src/observability/retention");
    expect(RETENTION_RULES.find((r) => r.table === "mcp_requests")?.ttlDays).toBe(30);
  } finally {
    await t.stop();
  }
});
