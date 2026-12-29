import { expect, test } from "bun:test";
import { existsSync, mkdirSync, mkdtempSync, statSync, utimesSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createHost } from "../src/host/main";
import { HostControlClient } from "../src/host/controlClient";
// signInternalRequest used by signedPost helper.
import { runBrowserActions } from "../src/host/workers/browser";
import { signInternalRequest } from "../src/security/hmac";
import { createLogger } from "../src/shared/log";
import { createServer } from "../src/server/main";
import { loadConfig } from "../src/shared/config";
import { Metrics } from "../src/observability/metrics";
import { enqueueJob } from "../src/jobs/queue";
import { api, allowPolicy, registerUser } from "./helpers/app";

const SECRET = "host-internal-secret-0123456789abcdef";
const silentLogger = createLogger({ sink: () => {}, level: "error", canaries: [SECRET] });

async function signedPost(host: { url: string }, path: string, body: unknown): Promise<{ status: number; json: any }> {
  const bodyText = JSON.stringify(body);
  const sig = signInternalRequest(SECRET, { method: "POST", path, body: bodyText });
  const res = await fetch(`${host.url}${path}`, {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "x-agent-timestamp": sig.timestamp,
      "x-agent-signature": sig.signature,
    },
    body: bodyText,
  });
  let json: any = null;
  try {
    json = await res.json();
  } catch {
    json = null;
  }
  return { status: res.status, json };
}

function fakeEngine(opts: { hangOn?: string; gate?: Promise<void>; calls?: string[]; closedRef?: { count: number } } = {}) {
  const calls = opts.calls ?? [];
  const closedRef = opts.closedRef ?? { count: 0 };
  const engine = {
    async goto(url: string) {
      calls.push(`goto:${url}`);
      if (opts.hangOn === "goto") await opts.gate;
    },
    async click(selector: string) {
      calls.push(`click:${selector}`);
      if (opts.hangOn === "click") await opts.gate;
    },
    async type(selector: string, text: string) {
      calls.push(`type:${selector}:${text}`);
    },
    async waitFor() {
      calls.push("waitFor");
    },
    async text() {
      calls.push("text");
      return "ok";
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
      return { cookies: [], storage: {} };
    },
    async close() {
      closedRef.count += 1;
      calls.push("close");
    },
  };
  return { engine, calls, closedRef };
}

test("runBrowserActions stops before the next action when isPaused turns true", async () => {
  let paused = false;
  const calls: string[] = [];
  let closed = 0;
  const engine = {
    async goto() {
      calls.push("goto");
      paused = true;
    },
    async click() {
      calls.push("click");
    },
    async type() {
      calls.push("type");
    },
    async waitFor() {},
    async text() {
      calls.push("text");
      return "x";
    },
    async screenshot() {
      return "";
    },
    async close() {
      closed += 1;
    },
  };
  await expect(
    runBrowserActions({
      actions: [{ type: "goto", url: "https://example.com/" }, { type: "click", selector: "#a" }],
      engine: engine as any,
      workspace: mkdtempSync(join(tmpdir(), "browser-pause-")),
      outputDir: mkdtempSync(join(tmpdir(), "browser-pause-out-")),
      timeoutMs: 5_000,
      lookup: async () => [{ address: "93.184.216.34", family: 4 }],
      isPaused: () => paused,
    }),
  ).rejects.toThrow("paused");
  expect(calls).toEqual(["goto"]);
  expect(closed).toBe(1);
});

test("host pause aborts an in-flight browser session job, closes the engine and supports /internal/cancel", async () => {
  const dir = mkdtempSync(join(tmpdir(), "host-session-pause-"));
  let releaseGate!: () => void;
  const gate = new Promise<void>((resolve) => {
    releaseGate = resolve;
  });
  const calls: string[] = [];
  const closedRef = { count: 0 };
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: dir,
    secret: SECRET,
    logger: silentLogger,
    allowLoopback: true,
    allowPorts: [8080],
    lookup: async () => [{ address: "127.0.0.1", family: 4 }],
    browserEngineFactory: async () => fakeEngine({ hangOn: "goto", gate, calls, closedRef }).engine as any,
  });
  try {
    const running = signedPost(host, "/internal/browser/session-job", {
      jobId: "sess_job_1",
      origin: "http://127.0.0.1:8080/",
      actions: [{ type: "goto", url: "http://127.0.0.1:8080/" }, { type: "text" }],
      profile: { cookies: [], storage: {} },
      timeoutMs: 10_000,
      userId: "u1",
      routineId: "r-session",
      sessionId: "sess-1",
    });
    // Wait for goto to start, then pause by routine scope.
    for (let i = 0; i < 50 && !calls.includes("goto:http://127.0.0.1:8080/"); i++) await Bun.sleep(10);
    expect(calls).toContain("goto:http://127.0.0.1:8080/");
    const paused = await signedPost(host, "/internal/pause", { userId: "u1", scope: "routine", id: "r-session", reason: "test" });
    expect(paused.status).toBe(200);
    expect(paused.json.paused.paused).toBeUndefined();
    expect(paused.json.cancelledActivities.length).toBeGreaterThanOrEqual(1);
    const res = await running;
    expect(res.json.ok).toBe(false);
    expect(res.json.state).toBe("cancelled");
    expect(res.json.error).toBe("paused");
    expect(closedRef.count).toBe(1);
    expect(calls).not.toContain("text");
    releaseGate();

    // /internal/cancel aborts a session job registered by jobId too.
    closedRef.count = 0;
    calls.length = 0;
    let release2!: () => void;
    const gate2 = new Promise<void>((resolve) => {
      release2 = resolve;
    });
    const host2 = createHost({
      port: 0,
      hostname: "127.0.0.1",
      dataDir: mkdtempSync(join(tmpdir(), "host-session-cancel-")),
      secret: SECRET,
      logger: silentLogger,
      allowLoopback: true,
      allowPorts: [8080],
      lookup: async () => [{ address: "127.0.0.1", family: 4 }],
      browserEngineFactory: async () => fakeEngine({ hangOn: "goto", gate: gate2, calls, closedRef }).engine as any,
    });
    try {
      const running2 = signedPost(host2, "/internal/browser/session-job", {
        jobId: "sess_job_cancel",
        origin: "http://127.0.0.1:8080/",
        actions: [{ type: "goto", url: "http://127.0.0.1:8080/" }],
        timeoutMs: 10_000,
      });
      for (let i = 0; i < 50 && !calls.includes("goto:http://127.0.0.1:8080/"); i++) await Bun.sleep(10);
      const cancel = await signedPost(host2, "/internal/cancel", { jobId: "sess_job_cancel" });
      expect(cancel.status).toBe(200);
      expect(cancel.json.cancelled).toBe(true);
      const res2 = await running2;
      expect(res2.json.state).toBe("cancelled");
      expect(res2.json.error).toBe("cancelled");
      expect(closedRef.count).toBe(1);
      release2();
    } finally {
      await host2.stop();
    }
  } finally {
    await host.stop();
  }
});

test("host pause by agent scope keyed to sessionId aborts session job between actions", async () => {
  const dir = mkdtempSync(join(tmpdir(), "host-session-agent-pause-"));
  let releaseGate!: () => void;
  const gate = new Promise<void>((resolve) => { releaseGate = resolve; });
  const calls: string[] = [];
  const closedRef = { count: 0 };
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: dir,
    secret: SECRET,
    logger: silentLogger,
    allowLoopback: true,
    allowPorts: [8080],
    lookup: async () => [{ address: "127.0.0.1", family: 4 }],
    browserEngineFactory: async () => fakeEngine({ hangOn: "goto", gate, calls, closedRef }).engine as any,
  });
  try {
    const running = signedPost(host, "/internal/browser/session-job", {
      jobId: "sess_agent_job",
      origin: "http://127.0.0.1:8080/",
      actions: [{ type: "goto", url: "http://127.0.0.1:8080/" }, { type: "text" }],
      profile: { cookies: [], storage: {} },
      timeoutMs: 10_000,
      userId: "u1",
      sessionId: "sess-agent-1",
    });
    for (let i = 0; i < 50 && !calls.includes("goto:http://127.0.0.1:8080/"); i++) await Bun.sleep(10);
    expect(calls).toContain("goto:http://127.0.0.1:8080/");
    const paused = await signedPost(host, "/internal/pause", { userId: "u1", scope: "agent", id: "sess-agent-1", reason: "browser_takeover" });
    expect(paused.status).toBe(200);
    expect(paused.json.cancelledActivities.length).toBeGreaterThanOrEqual(1);
    const res = await running;
    expect(res.json.state).toBe("cancelled");
    expect(res.json.error).toBe("paused");
    expect(calls).not.toContain("text");
    expect(closedRef.count).toBe(1);
    releaseGate();
  } finally {
    await host.stop();
  }
});

test("host pause kills a running script child process tree and reports paused", async () => {
  const dir = mkdtempSync(join(tmpdir(), "host-pause-tree-"));
  const host = createHost({ port: 0, hostname: "127.0.0.1", dataDir: dir, secret: SECRET, logger: silentLogger });
  try {
    const script = `
      import { writeFileSync } from "node:fs";
      import { join } from "node:path";
      const dir = process.env.AGENT_WORKSPACE!;
      const hb = join(dir, "heartbeat.txt");
      const gc = join(dir, "grandchild.ts");
      writeFileSync(gc, 'import { appendFileSync } from "node:fs"; setInterval(() => { try { appendFileSync(' + JSON.stringify(hb) + ', "x"); } catch {} }, 40);');
      const child = Bun.spawn([process.execPath, gc], { stdout: "ignore", stderr: "ignore", stdin: "ignore" });
      writeFileSync(join(dir, "grandchild.pid"), String(child.pid));
      setInterval(() => {}, 1000);
    `;
    const started = Date.now();
    const running = signedPost(host, "/internal/run", {
      jobId: "job_pause_tree",
      kind: "script",
      payload: { script, timeoutMs: 30_000 },
    });
    const workspace = join(dir, "workspaces", "job_pause_tree");
    for (let i = 0; i < 100 && !existsSync(join(workspace, "grandchild.pid")); i++) await Bun.sleep(20);
    expect(existsSync(join(workspace, "grandchild.pid"))).toBe(true);
    await Bun.sleep(120);
    const paused = await signedPost(host, "/internal/pause", { scope: "job", id: "job_pause_tree", reason: "stop" });
    expect(paused.status).toBe(200);
    expect(paused.json.cancelledJobs).toContain("job_pause_tree");
    const res = await running;
    expect(Date.now() - started).toBeLessThan(5000);
    expect(res.json.state).toBe("cancelled");
    expect(res.json.error).toBe("paused");
    const hbPath = join(workspace, "heartbeat.txt");
    const size1 = existsSync(hbPath) ? statSync(hbPath).size : 0;
    await Bun.sleep(500);
    const size2 = existsSync(hbPath) ? statSync(hbPath).size : 0;
    expect(size2).toBe(size1);
    // Resume clears the job-scope pause.
    const resumed = await signedPost(host, "/internal/resume", { scope: "job", id: "job_pause_tree" });
    expect(resumed.json.removed).toBe(1);
  } finally {
    await host.stop();
  }
});

test("host cancels an in-flight monitor script and pauses a hung page monitor", async () => {
  const dir = mkdtempSync(join(tmpdir(), "host-monitor-pause-"));
  const gate = new Promise<void>(() => {});
  const calls: string[] = [];
  const closedRef = { count: 0 };
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: dir,
    secret: SECRET,
    logger: silentLogger,
    allowLoopback: true,
    allowPorts: [8080],
    lookup: async () => [{ address: "127.0.0.1", family: 4 }],
    browserEngineFactory: async () => fakeEngine({ hangOn: "click", gate, calls, closedRef }).engine as any,
  });
  try {
    const scriptRun = signedPost(host, "/internal/monitor/run", {
      kind: "script",
      script: "setInterval(() => {}, 1000);",
      monitorId: "mon-script-1",
      userId: "u1",
      timeoutMs: 30_000,
    });
    await Bun.sleep(150);
    const cancel = await signedPost(host, "/internal/cancel", { jobId: "mon-script-1" });
    expect(cancel.json.cancelled).toBe(true);
    const scriptRes = await Promise.race([
      scriptRun,
      Bun.sleep(4000).then(() => ({ status: 0, json: { ok: true, error: "timeout_wait" } })),
    ]);
    expect(scriptRes.json.ok).toBe(false);
    expect(["cancelled", "timeout"]).toContain(scriptRes.json.error);

    const pageRun = signedPost(host, "/internal/monitor/run", {
      kind: "page",
      actions: [
        { type: "goto", url: "http://127.0.0.1:8080/" },
        { type: "click", selector: "#slow" },
        { type: "text" },
      ],
      monitorId: "mon-page-1",
      userId: "u1",
      timeoutMs: 10_000,
    });
    for (let i = 0; i < 50 && !calls.includes("click:#slow"); i++) await Bun.sleep(10);
    expect(calls).toContain("click:#slow");
    const paused = await signedPost(host, "/internal/pause", { userId: "u1", scope: "routine", id: "mon-page-1" });
    expect(paused.status).toBe(200);
    const pageRes = await pageRun;
    expect(pageRes.json.ok).toBe(false);
    expect(pageRes.json.error).toBe("paused");
    expect(calls).not.toContain("text");
    expect(closedRef.count).toBe(1);
  } finally {
    await host.stop();
  }
});

test("host /internal/retention removes old workspaces and keeps recent ones", async () => {
  const dir = mkdtempSync(join(tmpdir(), "host-retention-"));
  const oldDir = join(dir, "workspaces", "old-job");
  const newDir = join(dir, "workspaces", "new-job");
  mkdirSync(oldDir, { recursive: true });
  mkdirSync(newDir, { recursive: true });
  writeFileSync(join(oldDir, "main.ts"), "old");
  writeFileSync(join(newDir, "main.ts"), "new");
  const oldTime = new Date(Date.now() - 40 * 24 * 60 * 60 * 1000);
  utimesSync(oldDir, oldTime, oldTime);
  utimesSync(join(oldDir, "main.ts"), oldTime, oldTime);
  const host = createHost({ port: 0, hostname: "127.0.0.1", dataDir: dir, secret: SECRET, logger: silentLogger });
  try {
    const client = new HostControlClient({ baseUrl: host.url, secret: SECRET });
    const res = await client.sweepWorkspaces({ maxAgeDays: 30 });
    expect(res.ok).toBe(true);
    expect(res.removed).toEqual(["old-job"]);
    expect(existsSync(oldDir)).toBe(false);
    expect(existsSync(newDir)).toBe(true);
  } finally {
    await host.stop();
  }
});

test("production pause/resume routes push pause state to agent-host and cancel running jobs", async () => {
  const hostDir = mkdtempSync(join(tmpdir(), "host-route-pause-"));
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: hostDir,
    secret: SECRET,
    logger: silentLogger,
  });
  const serverDir = mkdtempSync(join(tmpdir(), "server-route-pause-"));
  const cfg = loadConfig({
    DATA_DIR: serverDir,
    HOST_INTERNAL_SECRET: SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
    ALLOW_REGISTRATION: "1",
  });
  const app = createServer(cfg, { port: 0, hostUrl: host.url, logger: silentLogger, metrics: new Metrics() });
  try {
    const user = await registerUser(app, "pause-route@example.test");
    await allowPolicy(app, user.token);
    const { job } = enqueueJob(app.db, {
      userId: user.userId,
      kind: "script",
      idempotencyKey: "pause-route-job",
      payload: { script: "setInterval(() => {}, 1000);", timeoutMs: 30_000 },
    });
    const running = app.dispatcher.dispatchJob(job.id);
    await Bun.sleep(250);
    const pauseRes = await api(app, "POST", "/v1/control/pause", user.token, { scope: "global", reason: "integration" });
    expect(pauseRes.status).toBe(200);
    expect(pauseRes.json.flag.paused).toBe(true);
    expect(pauseRes.json.hostSynced).toBe(true);
    expect(pauseRes.json.cancelledJobs).toContain(job.id);
    const finished = await Promise.race([
      running,
      Bun.sleep(5000).then(() => null),
    ]);
    expect(finished).not.toBeNull();
    expect(finished!.state).toBe("cancelled");
    const probe = await signedPost(host, "/internal/run", {
      jobId: "probe_paused",
      kind: "script",
      payload: { script: "console.log(1)" },
    });
    expect(probe.json.state).toBe("cancelled");
    expect(probe.json.error).toBe("paused");

    const resumeRes = await api(app, "POST", "/v1/control/resume", user.token, { scope: "global" });
    expect(resumeRes.status).toBe(200);
    expect(resumeRes.json.hostSynced).toBe(true);
    const probe2 = await signedPost(host, "/internal/run", {
      jobId: "probe_resumed",
      kind: "script",
      payload: { script: "console.log(2)" },
    });
    expect(probe2.json.state).toBe("done");
  } finally {
    await app.stop();
    await host.stop();
  }
});
