import { expect, test } from "bun:test";
import { existsSync, mkdtempSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createLogger } from "../src/shared/log";
import { createHost } from "../src/host/main";
import { JOB_LIMITS } from "../src/host/limits";
import { runBrowserWorker, type BrowserEngine } from "../src/host/workers/browser";
import { validateSessionActions, validateSessionJobInput } from "../src/browser/worker";

const silentLogger = createLogger({ sink: () => {}, level: "error" });

function fakeEngine(overrides: Partial<BrowserEngine> = {}) {
  const calls: any[] = [];
  let closed = 0;
  const engine: BrowserEngine = {
    async goto(url) {
      calls.push(["goto", url]);
    },
    async click(selector) {
      calls.push(["click", selector]);
    },
    async type(selector, text) {
      calls.push(["type", selector, text]);
    },
    async waitFor(opts) {
      calls.push(["waitFor", opts]);
    },
    async text(selector) {
      calls.push(["text", selector]);
      return "page result";
    },
    async screenshot(name) {
      calls.push(["screenshot", name]);
      return Buffer.from("PNGDATA").toString("base64");
    },
    async evaluate(script) {
      calls.push(["evaluate", script]);
      return "evaluated";
    },
    async close() {
      closed += 1;
    },
    ...overrides,
  };
  return { engine, calls, get closed() { return closed; } };
}

test("browser limits match plan: 120s timeout, 1GB memory, 1 context", () => {
  expect(JOB_LIMITS.browser).toMatchObject({ timeoutMs: 120_000, memoryMb: 1024, contexts: 1 });
});

test("browser worker executes action DSL with fake engine, confines screenshot output and closes context", async () => {
  const workspace = mkdtempSync(join(tmpdir(), "browser-ws-"));
  const fake = fakeEngine();
  let factories = 0;
  const res = await runBrowserWorker({
    jobId: "browser_1",
    payload: {
      actions: [
        { type: "goto", url: "https://example.com/page" },
        { type: "waitFor", selector: "#result", timeoutMs: 1000 },
        { type: "click", selector: "#btn" },
        { type: "type", selector: "#q", text: "hello" },
        { type: "text", selector: "#result" },
        { type: "screenshot", name: "shot.png" },
      ],
    },
    workspace,
    limits: JOB_LIMITS.browser,
    timeoutMs: 5000,
    nowMs: () => Date.now(),
    lookup: async () => [{ address: "93.184.216.34", family: 4 }],
    engineFactory: async () => {
      factories += 1;
      return fake.engine;
    },
  });
  expect(res.state).toBe("done");
  expect(factories).toBe(1);
  expect(fake.closed).toBe(1);
  const result = res.result as any;
  expect(result.texts).toEqual(["page result"]);
  expect(result.lastText).toBe("page result");
  expect(result.contextClosed).toBe(true);
  expect(result.screenshots.length).toBe(1);
  expect(result.screenshots[0].path).toBe("output/shot.png");
  expect(existsSync(join(workspace, "output", "shot.png"))).toBe(true);
  expect(readFileSync(join(workspace, "output", "shot.png"), "utf8")).toBe("PNGDATA");
  expect(fake.calls.map((c) => c[0])).toEqual(["goto", "waitFor", "click", "type", "text", "screenshot"]);
  expect(fake.calls[0][1]).toBe("https://example.com/page");
});

test("browser worker blocks SSRF navigation and never calls engine", async () => {
  const workspace = mkdtempSync(join(tmpdir(), "browser-ssrf-"));
  for (const url of ["http://127.0.0.1/", "http://169.254.169.254/latest/meta-data/", "file:///etc/passwd", "https://private.example/"]) {
    const fake = fakeEngine();
    const res = await runBrowserWorker({
      jobId: "browser_ssrf",
      payload: { actions: [{ type: "goto", url }] },
      workspace,
      limits: JOB_LIMITS.browser,
      timeoutMs: 2000,
      nowMs: () => Date.now(),
      lookup: async () => [{ address: "10.0.0.5", family: 4 }],
      engineFactory: async () => fake.engine,
    });
    expect(res.state).toBe("failed");
    expect(String(res.error)).toMatch(/ssrf_blocked|invalid_scheme|port_blocked/);
    expect(fake.calls).toEqual([]);
    expect(fake.closed).toBe(1);
  }
});

test("browser worker enforces timeout and closes the context", async () => {
  const workspace = mkdtempSync(join(tmpdir(), "browser-timeout-"));
  const fake = fakeEngine({
    async goto() {
      await new Promise(() => {});
    },
  });
  const started = Date.now();
  const res = await runBrowserWorker({
    jobId: "browser_timeout",
    payload: { actions: [{ type: "goto", url: "https://example.com/" }] },
    workspace,
    limits: JOB_LIMITS.browser,
    timeoutMs: 60,
    nowMs: () => Date.now(),
    lookup: async () => [{ address: "93.184.216.34", family: 4 }],
    engineFactory: async () => fake.engine,
  });
  expect(res.state).toBe("failed");
  expect(res.error).toBe("timeout");
  expect(Date.now() - started).toBeLessThan(3000);
  expect(fake.closed).toBe(1);
});

test("browser worker rejects output path traversal and invalid actions", async () => {
  const workspace = mkdtempSync(join(tmpdir(), "browser-confine-"));
  const fake = fakeEngine();
  const traversal = await runBrowserWorker({
    jobId: "browser_traversal",
    payload: { actions: [{ type: "screenshot", name: "../evil.png" }] },
    workspace,
    limits: JOB_LIMITS.browser,
    timeoutMs: 1000,
    nowMs: () => Date.now(),
    engineFactory: async () => fake.engine,
  });
  expect(traversal.state).toBe("failed");
  expect(String(traversal.error)).toContain("invalid_screenshot_name");
  expect(existsSync(join(workspace, "..", "evil.png"))).toBe(false);
  expect(fake.closed).toBe(1);

  const invalid = await runBrowserWorker({
    jobId: "browser_invalid",
    payload: { actions: [{ type: "unknown" as any }] },
    workspace,
    limits: JOB_LIMITS.browser,
    timeoutMs: 1000,
    nowMs: () => Date.now(),
    engineFactory: async () => fakeEngine().engine,
  });
  expect(invalid.state).toBe("failed");
  expect(String(invalid.error)).toContain("unsupported action");

  const notArray = await runBrowserWorker({
    jobId: "browser_bad",
    payload: { actions: "nope" as any },
    workspace,
    limits: JOB_LIMITS.browser,
    timeoutMs: 1000,
    nowMs: () => Date.now(),
  });
  expect(notArray.state).toBe("failed");
  expect(String(notArray.error)).toContain("invalid_action");
});

test("browser session DSL supports dialog accept/dismiss and validates dialog actions", async () => {
  const workspace = mkdtempSync(join(tmpdir(), "browser-dialog-"));
  const handled: any[] = [];
  const fake = fakeEngine({
    async handleDialog(dialog) {
      handled.push(dialog);
      return { ok: true, answered: true, kind: "prompt", action: dialog.action, promptText: dialog.action === "accept" ? (dialog.promptText ?? "default") : "", result: { answered: true } };
    },
  });
  const res = await runBrowserWorker({
    jobId: "browser_dialog",
    payload: { actions: [{ type: "dialog", action: "accept", promptText: "answer" }, { type: "dialog", dialogAction: "dismiss" }] as any },
    workspace,
    limits: JOB_LIMITS.browser,
    timeoutMs: 2000,
    nowMs: () => Date.now(),
    engineFactory: async () => fake.engine,
  });
  expect(res.state).toBe("done");
  expect(handled).toEqual([{ action: "accept", promptText: "answer" }, { action: "dismiss", promptText: undefined }]);
  const result = res.result as any;
  expect(JSON.parse(result.texts[0])).toMatchObject({ ok: true, answered: true, kind: "prompt", action: "accept", promptText: "answer" });

  // Engine without dialog support fails honestly.
  const unsupported = await runBrowserWorker({
    jobId: "browser_dialog_unsupported",
    payload: { actions: [{ type: "dialog", action: "accept" }] as any },
    workspace: mkdtempSync(join(tmpdir(), "browser-dialog-no-")),
    limits: JOB_LIMITS.browser,
    timeoutMs: 1000,
    nowMs: () => Date.now(),
    engineFactory: async () => fakeEngine().engine,
  });
  expect(unsupported.state).toBe("failed");
  expect(String(unsupported.error)).toContain("unsupported_action");

  const cfg = { browserSiteAllowlist: [] as string[] };
  expect(validateSessionActions([{ type: "dialog", action: "accept", promptText: "x" }], "https://example.test", cfg)).toHaveLength(1);
  expect(validateSessionActions([{ type: "dialog", action: "dismiss" }], "https://example.test", cfg)).toHaveLength(1);
  expect(() => validateSessionActions([{ type: "dialog", action: "maybe" }], "https://example.test", cfg)).toThrow();
  expect(() => validateSessionActions([{ type: "dialog", action: "accept", promptText: "x".repeat(4001) }], "https://example.test", cfg)).toThrow();
  expect(validateSessionJobInput({ sessionId: "s1", actions: [{ type: "dialog", action: "accept" }] }).actions).toHaveLength(1);
  expect(() => validateSessionJobInput({ sessionId: "s1", actions: [{ type: "dialog", action: "bad" }] })).toThrow();
});

test("host runner wires browser kind with injected fake engine", async () => {
  const dir = mkdtempSync(join(tmpdir(), "browser-host-"));
  const fake = fakeEngine();
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: dir,
    secret: "host-internal-secret-0123456789abcdef",
    logger: silentLogger,
    lookup: async () => [{ address: "93.184.216.34", family: 4 }],
    browserEngineFactory: async () => fake.engine,
  });
  try {
    const res = await host.runner.run({
      id: "job_browser_host",
      kind: "browser",
      payload: { actions: [{ type: "goto", url: "https://example.com/" }, { type: "text" }] },
    });
    expect(res.state).toBe("done");
    expect(fake.closed).toBe(1);
    expect((res.result as any).lastText).toBe("page result");
  } finally {
    await host.stop();
  }
});
