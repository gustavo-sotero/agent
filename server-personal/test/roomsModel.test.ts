import { expect, test } from "bun:test";
import { existsSync, readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { api, makeTestApp, registerUser } from "./helpers/app";
import { loadFixture } from "./helpers/fixtures";
import { resolveWorkspaceFile, writeWorkspaceFile, roomWorkspaceDir, roomSharedDir } from "../src/rooms/workspace";
import { runRetention } from "../src/observability/retention";

test("rooms CRUD owner-only, cap 4 rejects 5th, validation, scope expansion approval, isolation", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "room-owner@example.test");
    const other = await registerUser(t.app, "room-other@example.test");
    expect((await api(t.app, "GET", "/v1/rooms", undefined)).status).toBe(401);
    // validation
    expect((await api(t.app, "POST", "/v1/rooms", owner.token, { title: "Bad", maxAgents: 5 })).status).toBe(422);
    expect((await api(t.app, "POST", "/v1/rooms", owner.token, { title: "Bad", maxAgents: 2 })).status).toBe(422);
    expect((await api(t.app, "POST", "/v1/rooms", owner.token, { title: "Bad", budgetCents: -1 })).status).toBe(422);
    const created = await api(t.app, "POST", "/v1/rooms", owner.token, {
      title: "Launch",
      objective: "Ship launch plan",
      maxAgents: 4,
      budgetCents: 500,
      maxTurns: 20,
      timeLimitMs: 60000,
    });
    expect(created.status).toBe(201);
    const room = created.json.room;
    expect(room.maxAgents).toBe(4);
    expect(room.agentCount).toBe(0);
    expect(room.status).toBe("active");
    const fixture = loadFixture<any>("room_summary");
    expect(room).toEqual(expect.objectContaining({ id: expect.any(String), title: "Launch", agentCount: 0, maxAgents: 4, status: "active" }));
    expect(fixture.maxAgents).toBe(4);
    const sync = t.app.db.query("SELECT payload FROM sync_changes WHERE user_id = ? AND entity = 'room_summary'").all(owner.userId) as any[];
    expect(sync.length).toBeGreaterThan(0);
    expect(JSON.parse(sync[0].payload)).toEqual(expect.objectContaining({ id: room.id, title: "Launch", agentCount: 0, maxAgents: 4, status: "active" }));

    // agents: first defaults to leader, then specialists; 5th rejected
    const a1 = await api(t.app, "POST", `/v1/rooms/${room.id}/agents`, owner.token, { name: "Lead", role: "leader", instructions: "coordinate" });
    expect(a1.status).toBe(201);
    const agents: any[] = [a1.json.agent];
    for (let i = 2; i <= 4; i++) {
      const r = await api(t.app, "POST", `/v1/rooms/${room.id}/agents`, owner.token, { name: `Agent${i}`, role: "specialist" });
      expect(r.status).toBe(201);
      agents.push(r.json.agent);
    }
    const fifth = await api(t.app, "POST", `/v1/rooms/${room.id}/agents`, owner.token, { name: "Agent5", role: "specialist" });
    expect(fifth.status).toBe(422);
    expect(fifth.json.error.code).toBe("room_agent_cap");
    // workspace dirs created and confined per room/agent + shared
    for (const ag of agents) {
      expect(existsSync(roomWorkspaceDir(t.dir, room.id, ag.id))).toBe(true);
    }
    expect(existsSync(roomSharedDir(t.dir, room.id))).toBe(true);
    // path traversal guard
    expect(() => writeWorkspaceFile(t.dir, room.id, agents[1].id, "../escape.txt", "x")).toThrow();
    expect(() => resolveWorkspaceFile(t.dir, room.id, agents[1].id, "../../other/agent/file.txt")).toThrow();
    expect(() => resolveWorkspaceFile(t.dir, room.id, "shared", "/absolute/path")).toThrow();
    expect(() => resolveWorkspaceFile(t.dir, room.id, "../room2", "x")).toThrow();
    // write within agent workspace does not appear in another agent's workspace
    writeWorkspaceFile(t.dir, room.id, agents[1].id, "private.txt", "agent-private");
    expect(existsSync(join(roomWorkspaceDir(t.dir, room.id, agents[1].id), "private.txt"))).toBe(true);
    expect(existsSync(join(roomWorkspaceDir(t.dir, room.id, agents[2].id), "private.txt"))).toBe(false);

    // tasks unique owner
    const task = await api(t.app, "POST", `/v1/rooms/${room.id}/tasks`, owner.token, { title: "Research", ownerAgentId: agents[1].id });
    expect(task.status).toBe(201);
    expect(task.json.task.ownerAgentId).toBe(agents[1].id);
    const multi = await api(t.app, "POST", `/v1/rooms/${room.id}/tasks`, owner.token, { title: "Bad", owners: [agents[1].id, agents[2].id] });
    expect(multi.status).toBe(422);
    const wrongOwner = await api(t.app, "POST", `/v1/rooms/${room.id}/tasks`, owner.token, { title: "Bad", ownerAgentId: "rag_nope" });
    expect(wrongOwner.status).toBe(422);

    // messages append-only; specialist cannot use direct user channel; room channel allowed
    const specialist = agents.find((a) => a.role === "specialist")!;
    const direct = await api(t.app, "POST", `/v1/rooms/${room.id}/messages`, owner.token, {
      senderType: "agent",
      senderAgentId: specialist.id,
      channel: "user",
      content: "hello user directly",
    });
    expect(direct.status).toBe(403);
    expect(direct.json.error.code).toBe("specialist_room_channel_only");
    const roomMsg = await api(t.app, "POST", `/v1/rooms/${room.id}/messages`, owner.token, {
      senderType: "agent",
      senderAgentId: specialist.id,
      channel: "room",
      content: "working in room",
    });
    expect(roomMsg.status).toBe(201);
    const msgList = await api(t.app, "GET", `/v1/rooms/${room.id}/messages`, owner.token);
    expect(msgList.json.messages.length).toBe(1);
    // append-only: no update/delete route
    expect((await api(t.app, "PATCH", `/v1/rooms/${room.id}/messages/${roomMsg.json.message.id}`, owner.token, { content: "x" })).status).toBe(404);
    expect((await api(t.app, "DELETE", `/v1/rooms/${room.id}/messages/${roomMsg.json.message.id}`, owner.token)).status).toBe(404);

    // scope expansion requires approval
    const patch1 = await api(t.app, "PATCH", `/v1/rooms/${room.id}/agents/${specialist.id}`, owner.token, { memoryScope: "shared" });
    expect(patch1.status).toBe(202);
    expect(patch1.json.approvalRequired).toBe(true);
    expect((await api(t.app, "GET", `/v1/rooms/${room.id}/agents`, owner.token)).json.agents.find((a: any) => a.id === specialist.id).memoryScope).toBe("room");
    expect((await api(t.app, "POST", `/v1/approvals/${patch1.json.approvalId}/respond`, owner.token, { decision: "approve" })).status).toBe(200);
    const patch2 = await api(t.app, "PATCH", `/v1/rooms/${room.id}/agents/${specialist.id}`, owner.token, {
      memoryScope: "shared",
      grantId: patch1.json.approvalId,
      approvedActionHash: patch1.json.actionHash,
    });
    expect(patch2.status).toBe(200);
    expect(patch2.json.agent.memoryScope).toBe("shared");

    // shared file sha256/library
    const sharedRes = await api(t.app, "POST", `/v1/rooms/${room.id}/files`, owner.token, { name: "plan.md", content: "shared room content alpha", agentId: specialist.id });
    expect(sharedRes.status).toBe(201);
    const shared = sharedRes.json.file;
    expect(shared.sha256).toMatch(/^[0-9a-f]{64}$/);
    expect(shared.libraryItemId).toBeTruthy();
    const libItem = t.app.db.query("SELECT * FROM library_items WHERE id = ?").get(shared.libraryItemId) as any;
    expect(libItem.sha256).toBe(shared.sha256);
    expect(existsSync(join(roomSharedDir(t.dir, room.id), "plan.md"))).toBe(true);
    expect(readFileSync(join(roomSharedDir(t.dir, room.id), "plan.md"), "utf8")).toBe("shared room content alpha");
    // duplicate path updates same row, library dedupe
    const shared2 = await api(t.app, "POST", `/v1/rooms/${room.id}/files`, owner.token, { name: "plan.md", content: "shared room content alpha" });
    expect(shared2.status).toBe(201);
    expect(shared2.json.file.id).toBe(shared.id);

    // pause/resume/cancel flags
    const paused = await api(t.app, "POST", `/v1/rooms/${room.id}/pause`, owner.token, {});
    expect(paused.status).toBe(200);
    expect(paused.json.room.status).toBe("paused");
    expect((await api(t.app, "POST", `/v1/rooms/${room.id}/resume`, owner.token, {})).json.room.status).toBe("active");
    const cancelled = await api(t.app, "POST", `/v1/rooms/${room.id}/cancel`, owner.token, {});
    expect(cancelled.json.room.status).toBe("cancelled");

    // cross-user isolation
    expect((await api(t.app, "GET", `/v1/rooms/${room.id}`, other.token)).status).toBe(404);
    expect((await api(t.app, "GET", "/v1/rooms", other.token)).json.rooms).toEqual([]);
    expect((await api(t.app, "PATCH", `/v1/rooms/${room.id}`, other.token, { title: "hack" })).status).toBe(404);
    expect((await api(t.app, "POST", `/v1/rooms/${room.id}/agents`, other.token, { name: "X" })).status).toBe(404);
    expect((await api(t.app, "POST", `/v1/rooms/${room.id}/messages`, other.token, { content: "x" })).status).toBe(404);
  } finally {
    await t.stop();
  }
});

test("room message and task creation honor Idempotency-Key / idempotencyKey retries without duplicate rows", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "room-idem-owner@example.test");
    const roomRes = await api(t.app, "POST", "/v1/rooms", owner.token, { title: "Idem", maxAgents: 3 });
    const roomId = roomRes.json.room.id;
    const lead = await api(t.app, "POST", `/v1/rooms/${roomId}/agents`, owner.token, { name: "Lead", role: "leader" });
    const agentId = lead.json.agent.id;

    const taskBody = { title: "Ship it", ownerAgentId: agentId };
    const t1 = await api(t.app, "POST", `/v1/rooms/${roomId}/tasks`, owner.token, taskBody, { "idempotency-key": "task-key-1" });
    expect(t1.status).toBe(201);
    const t2 = await api(t.app, "POST", `/v1/rooms/${roomId}/tasks`, owner.token, taskBody, { "idempotency-key": "task-key-1" });
    expect(t2.status).toBe(200);
    expect(t2.json.duplicate).toBe(true);
    expect(t2.json.task.id).toBe(t1.json.task.id);
    expect(t1.json.task.id).toBeTruthy();
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM room_tasks WHERE room_id = ?").get(roomId) as any).n).toBe(1);

    const t3 = await api(t.app, "POST", `/v1/rooms/${roomId}/tasks`, owner.token, { ...taskBody, idempotencyKey: "task-key-1" });
    expect(t3.status).toBe(200);
    expect(t3.json.task.id).toBe(t1.json.task.id);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM room_tasks WHERE room_id = ?").get(roomId) as any).n).toBe(1);

    const t4 = await api(t.app, "POST", `/v1/rooms/${roomId}/tasks`, owner.token, taskBody, { "idempotency-key": "task-key-2" });
    expect(t4.status).toBe(201);
    expect(t4.json.task.id).not.toBe(t1.json.task.id);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM room_tasks WHERE room_id = ?").get(roomId) as any).n).toBe(2);

    const msgBody = { content: "hello room" };
    const m1 = await api(t.app, "POST", `/v1/rooms/${roomId}/messages`, owner.token, msgBody, { "idempotency-key": "msg-key-1" });
    expect(m1.status).toBe(201);
    const m2 = await api(t.app, "POST", `/v1/rooms/${roomId}/messages`, owner.token, msgBody, { "idempotency-key": "msg-key-1" });
    expect(m2.status).toBe(200);
    expect(m2.json.duplicate).toBe(true);
    expect(m2.json.message.id).toBe(m1.json.message.id);
    expect(m2.json.message.content).toBe("hello room");
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM room_messages WHERE room_id = ?").get(roomId) as any).n).toBe(1);

    const m3 = await api(t.app, "POST", `/v1/rooms/${roomId}/messages`, owner.token, { ...msgBody, idempotencyKey: "msg-key-1" });
    expect(m3.status).toBe(200);
    expect(m3.json.message.id).toBe(m1.json.message.id);
    const m4 = await api(t.app, "POST", `/v1/rooms/${roomId}/messages`, owner.token, msgBody, { "idempotency-key": "msg-key-2" });
    expect(m4.status).toBe(201);
    expect(m4.json.message.id).not.toBe(m1.json.message.id);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM room_messages WHERE room_id = ?").get(roomId) as any).n).toBe(2);

    // Long keys are rejected cleanly rather than silently ignored.
    const tooLong = await api(t.app, "POST", `/v1/rooms/${roomId}/messages`, owner.token, msgBody, { "idempotency-key": "x".repeat(257) });
    expect(tooLong.status).toBe(422);
    expect(tooLong.json.error.code).toBe("validation_error");
  } finally {
    await t.stop();
  }
});

test("room cap 3 configurable maxAgents=3 rejects 4th; close retention prunes messages older than 90d", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "room-cap3@example.test");
    const room = await api(t.app, "POST", "/v1/rooms", owner.token, { title: "Three", maxAgents: 3 });
    expect(room.status).toBe(201);
    const roomId = room.json.room.id;
    for (let i = 0; i < 3; i++) {
      const r = await api(t.app, "POST", `/v1/rooms/${roomId}/agents`, owner.token, { name: `A${i}`, role: i === 0 ? "leader" : "specialist" });
      expect(r.status).toBe(201);
    }
    const fourth = await api(t.app, "POST", `/v1/rooms/${roomId}/agents`, owner.token, { name: "A3", role: "specialist" });
    expect(fourth.status).toBe(422);
    expect(fourth.json.error.code).toBe("room_agent_cap");
    // messages and retention
    await api(t.app, "POST", `/v1/rooms/${roomId}/messages`, owner.token, { content: "old message" });
    const old = new Date(Date.now() - 100 * 24 * 3600 * 1000).toISOString();
    t.app.db.query("UPDATE room_messages SET created_at = ? WHERE room_id = ?").run(old, roomId);
    const closed = await api(t.app, "POST", `/v1/rooms/${roomId}/close`, owner.token, {});
    expect(closed.status).toBe(200);
    expect(closed.json.room.status).toBe("closed");
    expect(closed.json.room.closedAt).toBeTruthy();
    runRetention(t.app.db, { now: new Date() });
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM room_messages WHERE room_id = ?").get(roomId) as any).toHaveProperty("n", 0);
    // no multi-tenant shared config keys / room tables carry owner user_id
    const cols = (t.app.db.query("PRAGMA table_info(rooms)").all() as any[]).map((c) => c.name);
    expect(cols).toContain("user_id");
  } finally {
    await t.stop();
  }
});
