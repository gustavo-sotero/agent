import { expect, test } from "bun:test";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";

function makeFakeProvider(counter: { calls: number }) {
  return async (req: any) => {
    counter.calls += 1;
    if (req.role === "leader") {
      return {
        text: "Decomposed",
        tasks: [{ title: "Draft", description: "Write the draft", owner: req.agent.name }],
        usage: { tokens: 10, costCents: 1 },
      };
    }
    if (req.role === "specialist") return { text: "Specialist result", usage: { tokens: 10, costCents: 1 } };
    return { text: "Final reviewed answer", usage: { tokens: 10, costCents: 1 } };
  };
}

test("room turn route is policy-gated, grant-bound and executes with the configured provider", async () => {
  const counter = { calls: 0 };
  const t = makeTestApp(undefined, { deps: { roomModelProvider: makeFakeProvider(counter) } as any });
  try {
    const owner = await registerUser(t.app, "room-turn-route@example.test");
    const room = await api(t.app, "POST", "/v1/rooms", owner.token, { title: "Launch", objective: "Ship it", maxAgents: 3 });
    const roomId = room.json.room.id;
    await api(t.app, "POST", `/v1/rooms/${roomId}/agents`, owner.token, { name: "Leader", role: "leader" });

    // Default policy asks before any model call.
    const ask = await api(t.app, "POST", `/v1/rooms/${roomId}/turn`, owner.token, { prompt: "Plan the launch" });
    expect(ask.status).toBe(202);
    expect(ask.json.approvalRequired).toBe(true);
    expect(ask.json.approvalId).toBeTruthy();
    expect(ask.json.url).toContain("/a/");
    expect(counter.calls).toBe(0);

    const approved = await api(t.app, "POST", `/v1/approvals/${ask.json.approvalId}/respond`, owner.token, { decision: "approve" });
    expect(approved.status).toBe(200);
    const run = await api(t.app, "POST", `/v1/rooms/${roomId}/turn`, owner.token, {
      prompt: "Plan the launch",
      grantId: ask.json.approvalId,
    });
    expect(run.status).toBe(200);
    expect(run.json.ok).toBe(true);
    expect(run.json.result.response).toBe("Final reviewed answer");
    expect(counter.calls).toBeGreaterThan(0);

    // Consumed grant cannot be replayed: falls back to a fresh approval.
    const replay = await api(t.app, "POST", `/v1/rooms/${roomId}/turn`, owner.token, {
      prompt: "Plan the launch",
      grantId: ask.json.approvalId,
    });
    expect(replay.status).toBe(202);
    expect(replay.json.approvalRequired).toBe(true);
  } finally {
    await t.stop();
  }
});

test("room turn route executes under an allow policy, respects room isolation and pause", async () => {
  const counter = { calls: 0 };
  const t = makeTestApp(undefined, { deps: { roomModelProvider: makeFakeProvider(counter) } as any });
  try {
    const owner = await registerUser(t.app, "room-turn-allow@example.test");
    const other = await registerUser(t.app, "room-turn-other@example.test");
    await allowPolicy(t.app, owner.token);
    const room = await api(t.app, "POST", "/v1/rooms", owner.token, { title: "Allow", objective: "Go", maxAgents: 3 });
    const roomId = room.json.room.id;
    await api(t.app, "POST", `/v1/rooms/${roomId}/agents`, owner.token, { name: "Leader", role: "leader" });
    expect((await api(t.app, "POST", `/v1/rooms/${roomId}/turn`, other.token, { prompt: "x" })).status).toBe(404);
    const run = await api(t.app, "POST", `/v1/rooms/${roomId}/turn`, owner.token, { prompt: "Go" });
    expect(run.status).toBe(200);
    expect(run.json.ok).toBe(true);
    await api(t.app, "POST", `/v1/rooms/${roomId}/pause`, owner.token, {});
    const callsBefore = counter.calls;
    const paused = await api(t.app, "POST", `/v1/rooms/${roomId}/turn`, owner.token, { prompt: "Again" });
    expect(paused.status).toBe(409);
    expect(paused.json.error).toBe("room_paused");
    expect(counter.calls).toBe(callsBefore);
  } finally {
    await t.stop();
  }
});
