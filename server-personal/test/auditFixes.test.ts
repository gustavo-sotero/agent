import { describe, expect, test } from "bun:test";
import { validatePolicy, PolicyValidationError } from "../src/policy/schema";
import { evaluate } from "../src/policy/evaluate";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";

describe("audit regressions", () => {
  test("policy accepts on_timeout cancel and tool scope per D22 contract", () => {
    const doc = validatePolicy({
      version: 1,
      rules: [
        { id: "r1", scope: "tool", tool: "mail_send", action: "send", decision: "allow", on_timeout: "cancel" },
        { id: "r2", scope: "global", tool: "mail_send", action: "send", decision: "deny" },
      ],
    });
    expect(doc.rules[0]?.on_timeout).toBe("cancel");
    expect(doc.rules[0]?.scope).toBe("tool");
    expect(evaluate(doc, { tool: "mail_send", action: "send" }).decision).toBe("allow");
    expect(evaluate(doc, { tool: "mail_send", action: "send", target: "x", scope: "agent" }).decision).toBe("allow");
    expect(() =>
      validatePolicy({ version: 1, rules: [{ id: "bad", decision: "ask", on_timeout: "ask" }] }),
    ).toThrow(PolicyValidationError);
  });

  test("rooms /run route executes a turn with the server model provider and enforces auth", async () => {
    const t = makeTestApp({}, { deps: { roomModelProvider: async (req: any) => req.role === "leader" && req.tasks === undefined ? { text: "plan", tasks: [{ title: "Research", description: "find facts", owner: "Researcher" }] } : { text: "done: " + req.role } } });
    try {
      const u = await registerUser(t.app);
      await allowPolicy(t.app, u.token);
      const room = await api(t.app, "POST", "/v1/rooms", u.token, { title: "Launch", objective: "Ship", maxAgents: 4, budgetCents: 500 });
      expect(room.status).toBe(201);
      const roomId = room.json.room.id;
      for (const [name, role] of [["Lead", "leader"], ["Researcher", "specialist"], ["Writer", "specialist"]] as const) {
        const a = await api(t.app, "POST", `/v1/rooms/${roomId}/agents`, u.token, { name, role });
        expect(a.status).toBe(201);
      }
      const denied = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, undefined, { prompt: "Research the topic" });
      expect(denied.status).toBe(401);
      const run = await api(t.app, "POST", `/v1/rooms/${roomId}/run`, u.token, { prompt: "Research the topic" });
      expect(run.status).toBe(200);
      expect(run.json.ok).toBe(true);
      expect(run.json.response).toContain("done: review");
      expect(run.json.tasks.length).toBe(1);
    } finally {
      await t.stop();
    }
  });
});
