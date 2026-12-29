import { expect, test } from "bun:test";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createHost } from "../src/host/main";
import { InternalClient } from "../src/jobs/internalClient";
import { createLogger } from "../src/shared/log";

const SECRET = "host-internal-secret-0123456789abcdef";
const silentLogger = createLogger({ sink: () => {}, level: "error" });

test("InternalClient.browserSessionJob forwards jobId/userId/sessionId/routineId identity to host", async () => {
  let captured: any = null;
  const client = new InternalClient({
    baseUrl: "http://host.internal",
    secret: SECRET,
    fetchImpl: (async (_url: any, init: any) => {
      captured = JSON.parse(String(init.body));
      return new Response(JSON.stringify({ ok: true, state: "done", result: { texts: [], lastText: null, screenshots: [], steps: 0 } }), {
        status: 200,
        headers: { "content-type": "application/json" },
      });
    }) as any,
  });
  const res = await client.browserSessionJob({
    origin: "https://example.test",
    actions: [{ type: "text" }],
    profile: { cookies: [], storage: {} },
    timeoutMs: 5000,
    jobId: "job_forward",
    userId: "user_1",
    sessionId: "sess_1",
    routineId: "routine_1",
    agentId: "agent_1",
  });
  expect(res.state).toBe("done");
  expect(captured).toMatchObject({
    jobId: "job_forward",
    userId: "user_1",
    sessionId: "sess_1",
    routineId: "routine_1",
    agentId: "agent_1",
    origin: "https://example.test",
    timeoutMs: 5000,
  });
});

test("host monitor script/page and browser session-job endpoints execute inside agent-host", async () => {
  const dir = mkdtempSync(join(tmpdir(), "agent-host-isolation-"));
  const calls: string[] = [];
  const fake = {
    async goto(url: string) {
      calls.push(`goto:${url}`);
    },
    async click() {},
    async type() {},
    async waitFor() {},
    async text() {
      return "hello";
    },
    async screenshot() {
      return "";
    },
    async evaluate() {
      return null;
    },
    async applyProfile() {
      calls.push("apply");
    },
    async exportProfile() {
      return { cookies: [{ name: "sid", value: "canary" }], storage: { key: "value" } };
    },
    async close() {
      calls.push("close");
    },
  };
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: dir,
    secret: SECRET,
    logger: silentLogger,
    allowLoopback: true,
    allowPorts: [8080],
    lookup: async () => [{ address: "127.0.0.1", family: 4 }],
    browserEngineFactory: async () => fake as any,
  });
  try {
    const client = new InternalClient({ baseUrl: host.url, secret: SECRET });
    const script = await client.runMonitor({
      kind: "script",
      script: 'console.log(JSON.stringify({fire:true,message:"fired",state:{n:1}}))',
    });
    expect(script.ok).toBe(true);
    expect(script.fire).toBe(true);
    expect((script.state as any)?.n).toBe(1);

    const page = await client.runMonitor({
      kind: "page",
      actions: [{ type: "goto", url: "http://127.0.0.1:8080/" }, { type: "text" }],
      timeoutMs: 5000,
    });
    expect(page.ok).toBe(true);
    expect(page.texts).toEqual(["hello"]);
    expect(calls).toContain("goto:http://127.0.0.1:8080/");

    const job = await client.browserSessionJob({
      origin: "http://127.0.0.1:8080/",
      actions: [{ type: "goto", url: "http://127.0.0.1:8080/" }, { type: "text" }],
      profile: { cookies: [], storage: {} },
      timeoutMs: 5000,
    });
    expect(job.ok).toBe(true);
    expect(job.state).toBe("done");
    expect(job.result?.texts).toEqual(["hello"]);
    expect(job.profile?.cookies?.length).toBe(1);
    expect(calls).toContain("apply");
    expect(calls).toContain("close");
  } finally {
    await host.stop();
    rmSync(dir, { recursive: true, force: true });
  }
});
