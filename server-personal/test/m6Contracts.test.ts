import { expect, test } from "bun:test";
import { api, allowPolicy, makeTestApp, registerUser, TEST_MAIL_INBOUND_SECRET } from "./helpers/app";
import { mailInboundSignature } from "../src/mail/inbound";

function mailHeaders(raw: string, ts = Math.floor(Date.now() / 1000)) {
  return {
    "content-type": "application/json",
    "x-mail-timestamp": String(ts),
    "x-mail-signature": mailInboundSignature(TEST_MAIL_INBOUND_SECRET, String(ts), raw),
  };
}

test("M6 mail contracts: normal reply by threadId addresses parent sender; partial identity update keeps owners/aliases", async () => {
  const t = makeTestApp({ MAIL_INBOUND_SECRET: TEST_MAIL_INBOUND_SECRET });
  try {
    const owner = await registerUser(t.app, "m6-mail@example.test");
    const put = await api(t.app, "PUT", "/v1/mail/identity", owner.token, {
      address: "agent@example.test",
      aliases: [{ alias: "support@example.test", context: "support" }],
      verifiedOwners: ["owner@example.test"],
      dailyLimit: 10,
      assistantDisclosure: true,
      enabled: true,
    });
    expect(put.status).toBe(200);
    const raw = JSON.stringify({
      message_id: "<m6-parent@example.test>",
      from: "owner@example.test",
      to: "agent@example.test",
      subject: "Hello",
      body: "Please reply",
    });
    const inbound = await api(t.app, "POST", "/v1/mail/inbound", undefined, raw, mailHeaders(raw));
    expect(inbound.status).toBe(202);
    const threads = await api(t.app, "GET", "/v1/mail/threads", owner.token);
    const threadId = threads.json.threads[0].id;
    const thread = await api(t.app, "GET", `/v1/mail/threads/${threadId}`, owner.token);
    const parent = thread.json.thread.messages[0];

    // Normal reply addressed by threadId only: to parent's sender (not self), inReplyTo parent.
    const draft = await api(t.app, "POST", "/v1/mail/drafts", owner.token, {
      threadId,
      body: "Thanks",
    });
    expect(draft.status).toBe(201);
    expect(draft.json.draft.to).toEqual(["owner@example.test"]);
    expect(draft.json.draft.to).not.toContain("agent@example.test");
    expect(draft.json.draft.inReplyTo).toBe(parent.messageId);

    // Partial update (only context) must not wipe verified owners or aliases.
    const partial = await api(t.app, "PUT", "/v1/mail/identity", owner.token, { context: "updated context" });
    expect(partial.status).toBe(200);
    expect(partial.json.identity.context).toBe("updated context");
    expect(partial.json.identity.address).toBe("agent@example.test");
    expect(partial.json.identity.verifiedOwners).toContain("owner@example.test");
    expect(partial.json.identity.aliases.map((a: any) => a.alias)).toContain("support@example.test");
  } finally {
    await t.stop();
  }
});

test("M6 rooms contracts: title/name aliases, snake_case agent fields, forceApproval on expansion and integer budget", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "m6-rooms@example.test");
    await allowPolicy(t.app, owner.token);
    const created = await api(t.app, "POST", "/v1/rooms", owner.token, {
      name: "Alias Room",
      objective: "Test",
      maxAgents: 3,
    });
    expect(created.status).toBe(201);
    expect(created.json.room.title).toBe("Alias Room");
    const roomId = created.json.room.id;
    const patched = await api(t.app, "PATCH", `/v1/rooms/${roomId}`, owner.token, { name: "Renamed Room" });
    expect(patched.status).toBe(200);
    expect(patched.json.room.title).toBe("Renamed Room");

    const lead = await api(t.app, "POST", `/v1/rooms/${roomId}/agents`, owner.token, {
      name: "Lead",
      role: "leader",
      memory_scope: "shared",
      budget_cents: 100,
    });
    expect(lead.status).toBe(201);
    expect(lead.json.agent.memoryScope).toBe("shared");
    expect(lead.json.agent.budgetCents).toBe(100);
    const agentId = lead.json.agent.id;

    // Fractional cents rejected.
    const fractional = await api(t.app, "PATCH", `/v1/rooms/${roomId}/agents/${agentId}`, owner.token, { budget_cents: 1.5 });
    expect(fractional.status).toBe(422);

    // Expansion requires approval even under an allow-all policy; snake_case budget updates.
    const expand = await api(t.app, "PATCH", `/v1/rooms/${roomId}/agents/${agentId}`, owner.token, { budget_cents: 250 });
    expect(expand.status).toBe(202);
    expect(expand.json.approvalRequired).toBe(true);
    expect(expand.json.approvalId).toBeTruthy();
    const approve = await api(t.app, "POST", `/v1/approvals/${expand.json.approvalId}/respond`, owner.token, { decision: "approve" });
    expect(approve.status).toBe(200);
    const applied = await api(t.app, "PATCH", `/v1/rooms/${roomId}/agents/${agentId}`, owner.token, {
      budget_cents: 250,
      grantId: expand.json.approvalId,
      approvedActionHash: expand.json.actionHash,
    });
    expect(applied.status).toBe(200);
    expect(applied.json.agent.budgetCents).toBe(250);
  } finally {
    await t.stop();
  }
});

test("M6 sentinel contract: budget is strict integer cents (fractions rejected)", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "m6-sentinel@example.test");
    await allowPolicy(t.app, owner.token);
    const bad = await api(t.app, "POST", "/v1/watch-topics", owner.token, {
      name: "Fractional",
      objective: "x",
      sources: [{ url: "https://example.test/a" }],
      schedule: "60",
      budget: 1.5, maxPerDay: 10, quietHours: { start: "22:00", end: "07:00", timezone: "UTC" },
    });
    expect(bad.status).toBe(422);
    const ok = await api(t.app, "POST", "/v1/watch-topics", owner.token, {
      name: "Integer",
      objective: "x",
      sources: [{ url: "https://example.test/a" }],
      schedule: "60",
      budget: 20, maxPerDay: 10, quietHours: { start: "22:00", end: "07:00", timezone: "UTC" },
    });
    expect(ok.status).toBe(201);
    expect(ok.json.topic.budgetCents).toBe(20);
    const badPatch = await api(t.app, "PATCH", `/v1/watch-topics/${ok.json.topic.id}`, owner.token, { budget: 2.5 });
    expect(badPatch.status).toBe(422);
  } finally {
    await t.stop();
  }
});
