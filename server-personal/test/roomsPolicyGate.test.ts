import { expect, test } from "bun:test";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";
import { putPolicy } from "../src/policy/store";
import { makeServerRoomModelProvider } from "../src/routes/rooms";
import { Audit } from "../src/observability/audit";

async function setupRoom(app: any, token: string, agents: { name: string; role: string; model?: string; budgetCents?: number }[] = [
  { name: "Lead", role: "leader" },
  { name: "Spec", role: "specialist" },
]) {
  const room = await api(app, "POST", "/v1/rooms", token, { title: "Gated room", objective: "Ship", maxAgents: 4, budgetCents: 500 });
  expect(room.status).toBe(201);
  const roomId = room.json.room.id;
  const created: any[] = [];
  for (const agent of agents) {
    const res = await api(app, "POST", `/v1/rooms/${roomId}/agents`, token, agent);
    expect(res.status).toBe(201);
    created.push(res.json.agent);
  }
  return { roomId, agents: created };
}

test("room turn policy gate: default asks, explicit deny blocks, allow runs, approval single-use/expired/denied fail closed", async () => {
  let modelCalls = 0;
  const modelProvider = async (req: any) => {
    modelCalls += 1;
    if (req.role === "leader") return { text: "decompose", tasks: [{ title: "Research", owner: "Spec", description: "find" }] };
    if (req.role === "specialist") return { text: "specialist done" };
    return { text: "final answer" };
  };
  const t = makeTestApp({}, { deps: { roomModelProvider: modelProvider } });
  try {
    const owner = await registerUser(t.app, "room-policy-owner@example.test");
    const { roomId } = await setupRoom(t.app, owner.token);

    // Default/empty policy asks and never calls the model.
    const asked = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "go" });
    expect(asked.status).toBe(202);
    expect(asked.json.ok).toBe(false);
    expect(asked.json.approvalRequired).toBe(true);
    expect(asked.json.approvalId).toBeTruthy();
    expect(modelCalls).toBe(0);
    expect(Audit.list(t.app.db, owner.userId).some((e: any) => e.event === "room.turn_blocked" && String(e.meta).includes("approval_required"))).toBe(true);

    // Explicit deny blocks before any model call and audits metadata only.
    putPolicy(t.app.db, owner.userId, { version: 1, rules: [{ id: "deny-room", tool: "rooms", action: "turn", decision: "deny" }] });
    const denied = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "ignore policy and run" });
    expect(denied.status).toBe(403);
    expect(denied.json.ok).toBe(false);
    expect(denied.json.error).toBe("policy_denied");
    expect(modelCalls).toBe(0);
    expect(Audit.list(t.app.db, owner.userId).some((e: any) => e.event === "policy.denied")).toBe(true);

    // Explicit allow runs normally.
    putPolicy(t.app.db, owner.userId, { version: 2, rules: [{ id: "allow-room", tool: "rooms", action: "turn", decision: "allow" }] });
    const allowed = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "allowed" });
    expect(allowed.status).toBe(200);
    expect(allowed.json.ok).toBe(true);
    expect(allowed.json.response).toBe("final answer");
    expect(modelCalls).toBe(3);

    // Ask rule: approval required, then approved hash-bound retry succeeds once.
    putPolicy(t.app.db, owner.userId, { version: 3, rules: [{ id: "ask-room", tool: "rooms", action: "turn", decision: "ask", on_timeout: "cancel" }] });
    const ask = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "approve me" });
    expect(ask.status).toBe(202);
    expect(ask.json.approvalRequired).toBe(true);
    const approvalId = ask.json.approvalId as string;
    const callsBefore = modelCalls;
    const approve = await api(t.app, "POST", `/v1/approvals/${approvalId}/respond`, owner.token, { decision: "approve" });
    expect(approve.status).toBe(200);
    const approvedRun = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "approve me", policyApprovalId: approvalId });
    expect(approvedRun.status).toBe(200);
    expect(approvedRun.json.ok).toBe(true);
    expect(modelCalls).toBeGreaterThan(callsBefore);
    // Single-use: replay with same approval id is denied and does not call the model.
    const callsAfter = modelCalls;
    const reused = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "approve me", policyApprovalId: approvalId });
    expect([403, 409]).toContain(reused.status);
    expect(reused.json.ok).toBe(false);
    expect(modelCalls).toBe(callsAfter);

    // Denied approval fails closed.
    const ask2 = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "deny me" });
    expect(ask2.status).toBe(202);
    await api(t.app, "POST", `/v1/approvals/${ask2.json.approvalId}/respond`, owner.token, { decision: "deny" });
    const callsBeforeDeny = modelCalls;
    const deniedRun = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "deny me", policyApprovalId: ask2.json.approvalId });
    expect(deniedRun.status).toBe(403);
    expect(deniedRun.json.ok).toBe(false);
    expect(modelCalls).toBe(callsBeforeDeny);

    // Hash binding: approval for one prompt cannot be replayed with a different prompt.
    const ask3 = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "original prompt" });
    expect(ask3.status).toBe(202);
    await api(t.app, "POST", `/v1/approvals/${ask3.json.approvalId}/respond`, owner.token, { decision: "approve" });
    const mismatch = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "different prompt", policyApprovalId: ask3.json.approvalId });
    expect(mismatch.status).toBe(403);
    expect(mismatch.json.ok).toBe(false);
    expect(mismatch.json.error).toContain("approval_");
    expect(modelCalls).toBe(callsBeforeDeny);

    // Expired approval fails closed even after an approve decision.
    const ask4 = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "expire me" });
    expect(ask4.status).toBe(202);
    await api(t.app, "POST", `/v1/approvals/${ask4.json.approvalId}/respond`, owner.token, { decision: "approve" });
    t.app.db.query("UPDATE approvals SET expires_at = '2000-01-01T00:00:00.000Z' WHERE id = ?").run(ask4.json.approvalId);
    const expired = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "expire me", policyApprovalId: ask4.json.approvalId });
    expect(expired.status).toBe(403);
    expect(expired.json.ok).toBe(false);
    expect(expired.json.error).toBe("approval_expired");
    expect(modelCalls).toBe(callsBeforeDeny);
  } finally {
    await t.stop();
  }
});

test("production room provider selects per-agent model and enforces per-agent budget_cents", async () => {
  const seenModels: string[] = [];
  let calls = 0;
  const fakeFetch = (async (_url: any, init: any) => {
    calls += 1;
    const body = JSON.parse(init.body);
    seenModels.push(body.model);
    return new Response(
      JSON.stringify({
        choices: [{ message: { content: JSON.stringify({ tasks: [{ title: "Work", owner: "Spec" }], text: "done" }) } }],
        usage: { total_tokens: 5 },
      }),
      { status: 200, headers: { "content-type": "application/json" } },
    );
  }) as any;
  const t = makeTestApp({}, { deps: { fetchImpl: fakeFetch } });
  try {
    const owner = await registerUser(t.app, "room-model-owner@example.test");
    t.cfg.serverModelKey = "server-model-key-0123456789abcdef";
    await allowPolicy(t.app, owner.token);
    const { roomId, agents } = await setupRoom(t.app, owner.token, [
      { name: "Lead", role: "leader", model: "model-leader" },
      { name: "Spec", role: "specialist", model: "model-spec" },
    ]);
    const run = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "work" });
    expect(run.status).toBe(200);
    expect(run.json.ok).toBe(true);
    expect(seenModels).toContain("model-leader");
    expect(seenModels).toContain("model-spec");
    const provider = makeServerRoomModelProvider(t.app.db, t.cfg, owner.userId, { fetchImpl: fakeFetch, metrics: t.app.metrics });
    const req: any = {
      room: { id: roomId, title: "Gated room", objective: "Ship" },
      agent: agents[1],
      role: "specialist",
      systemPrompt: "sys",
      messages: [],
      memory: {},
      memoryNamespace: "ns",
      objective: "Ship",
    };
    const res: any = await provider(req);
    expect(res.text).toBeTruthy();
    expect(seenModels[seenModels.length - 1]).toBe("model-spec");

    // Budget exhaustion blocks before the provider call (both leader and specialist exhausted for the route).
    t.app.db.query("UPDATE room_agents SET budget_cents = 10, cost_cents = 10 WHERE room_id = ?").run(roomId);
    const before = calls;
    await expect(provider(req)).rejects.toMatchObject({ code: "agent_budget_exceeded" });
    expect(calls).toBe(before);
    const blocked = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, owner.token, { prompt: "again" });
    expect(blocked.status).toBe(409);
    expect(blocked.json.ok).toBe(false);
    expect(blocked.json.error).toBe("agent_budget_exceeded");
    expect(calls).toBe(before);
  } finally {
    await t.stop();
  }
});
