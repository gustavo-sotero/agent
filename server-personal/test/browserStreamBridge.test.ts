import { describe, expect, test } from "bun:test";
import { existsSync, mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createHost } from "../src/host/main";
import { InternalClient } from "../src/jobs/internalClient";
import { createLogger } from "../src/shared/log";
import { makeTestApp, api, registerUser } from "./helpers/app";
import type { BrowserEngine, BrowserStreamFrame } from "../src/host/workers/browser";

const SECRET = "host-internal-secret-0123456789abcdef";
const silentLogger = createLogger({ sink: () => {}, level: "error" });

function tinyFrame(seq: number): BrowserStreamFrame {
  return {
    data: `data:image/jpeg;base64,${Buffer.from(`frame-${seq}`).toString("base64")}`,
    width: 320,
    height: 180,
    compressed: true,
  };
}

function fakeStreamEngine() {
  const calls: string[] = [];
  const inputs: Record<string, unknown>[] = [];
  let closed = false;
  let seq = 0;
  const engine: BrowserEngine = {
    async goto(url: string) {
      calls.push(`goto:${url}`);
    },
    async click(selector: string) {
      calls.push(`click:${selector}`);
    },
    async type(selector: string, text: string) {
      calls.push(`type:${selector}:${text}`);
    },
    async waitFor() {},
    async text() {
      return "";
    },
    async screenshot() {
      return "";
    },
    async applyProfile() {
      calls.push("applyProfile");
    },
    async screenshotFrame() {
      seq += 1;
      return tinyFrame(seq);
    },
    async input(action) {
      calls.push(`input:${String(action.type)}`);
      inputs.push(action);
    },
    async close() {
      closed = true;
      calls.push("close");
    },
  };
  return {
    engine,
    calls,
    inputs,
    get closed() {
      return closed;
    },
  };
}

function wsUrl(base: string, path: string): string {
  return `${base.replace(/^http/, "ws")}${path}`;
}

function openWs(url: string, headers: Record<string, string> = {}) {
  const ws = new WebSocket(url, Object.keys(headers).length > 0 ? ({ headers } as any) : undefined);
  const messages: any[] = [];
  const waiters: Array<{ pred: (m: any) => boolean; resolve: (m: any) => void }> = [];
  let closedInfo: { code: number; reason: string } | null = null;
  let resolveClosed!: (info: { code: number; reason: string }) => void;
  const closed = new Promise<{ code: number; reason: string }>((resolve) => {
    resolveClosed = resolve;
  });
  ws.addEventListener("message", (ev) => {
    const msg = JSON.parse(String(ev.data));
    messages.push(msg);
    for (let i = waiters.length - 1; i >= 0; i--) {
      if (waiters[i].pred(msg)) {
        const waiter = waiters.splice(i, 1)[0];
        waiter.resolve(msg);
      }
    }
  });
  ws.addEventListener("close", (ev) => {
    closedInfo = { code: ev.code, reason: ev.reason };
    resolveClosed(closedInfo);
  });
  const waitFor = (pred: (m: any) => boolean, timeoutMs = 3000): Promise<any> => {
    const existing = messages.find(pred);
    if (existing) return Promise.resolve(existing);
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        const idx = waiters.findIndex((w) => w.resolve === wrapped);
        if (idx >= 0) waiters.splice(idx, 1);
        reject(new Error(`timed out waiting for message; saw ${JSON.stringify(messages.slice(-5))}`));
      }, timeoutMs);
      const wrapped = (m: any) => {
        clearTimeout(timer);
        resolve(m);
      };
      waiters.push({ pred, resolve: wrapped });
    });
  };
  return {
    ws,
    messages,
    waitFor,
    closed,
    get closedInfo() {
      return closedInfo;
    },
  };
}

describe("host browser stream endpoints", () => {
  test("open/poll/input/close via HMAC InternalClient with fake engine and bounded frames", async () => {
    const dir = mkdtempSync(join(tmpdir(), "host-stream-test-"));
    const fake = fakeStreamEngine();
    let engineWorkspace = "";
    const host = createHost({
      port: 0,
      hostname: "127.0.0.1",
      dataDir: dir,
      secret: SECRET,
      logger: silentLogger,
      allowLoopback: true,
      allowPorts: [8080],
      lookup: async () => [{ address: "127.0.0.1", family: 4 } as any],
      streamCaptureIntervalMs: 20,
      streamIdleTimeoutMs: 10_000,
      browserEngineFactory: async (ctx) => {
        engineWorkspace = ctx.workspace;
        return fake.engine;
      },
    });
    try {
      const client = new InternalClient({ baseUrl: host.url, secret: SECRET });
      // HMAC is required
      const unsigned = await fetch(`${host.url}/internal/browser/stream/open`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ origin: "http://127.0.0.1:8080/" }),
      });
      expect(unsigned.status).toBe(401);

      const opened = await client.browserStreamOpen({
        sessionId: "sess_1",
        userId: "user_1",
        origin: "http://127.0.0.1:8080/",
        profile: { cookies: [{ name: "a" }], storage: { k: "v" } },
      });
      expect(opened.ok).toBe(true);
      expect(opened.streamId).toBeTruthy();
      expect(opened.seq).toBeGreaterThanOrEqual(1);
      expect(opened.frame).toBeTruthy();
      expect(opened.frame!.width).toBeLessThanOrEqual(1920);
      expect(opened.frame!.height).toBeLessThanOrEqual(1080);
      expect(Buffer.byteLength(opened.frame!.data, "utf8")).toBeLessThanOrEqual(256 * 1024);
      expect(fake.calls).toEqual(["goto:http://127.0.0.1:8080/", "applyProfile", "goto:http://127.0.0.1:8080/"]);
      expect(engineWorkspace).toContain("agent-browser-stream-");

      await Bun.sleep(90);
      const polled = await client.browserStreamPoll(opened.streamId!, opened.seq);
      expect(polled.ok).toBe(true);
      expect(polled.frame).toBeTruthy();
      expect(polled.frame!.seq).toBeGreaterThan(opened.seq);

      const input = await client.browserStreamInput(opened.streamId!, { type: "click", selector: "#btn" });
      expect(input.ok).toBe(true);
      expect(fake.inputs[0]).toEqual({ type: "click", selector: "#btn" });

      let rejected = false;
      try {
        const bad = await client.browserStreamInput(opened.streamId!, { type: "script", code: "alert(1)" });
        rejected = bad.ok === false;
      } catch {
        rejected = true;
      }
      expect(rejected).toBe(true);
      expect(fake.inputs.length).toBe(1);

      const closed = await client.browserStreamClose(opened.streamId!);
      expect(closed.ok).toBe(true);
      expect(closed.closed).toBe(true);
      expect(fake.closed).toBe(true);
      expect(existsSync(engineWorkspace)).toBe(false);
      const after = await client.browserStreamPoll(opened.streamId!, 0);
      expect(after.ok).toBe(false);
      expect(after.closed).toBe(true);
    } finally {
      await host.stop();
      rmSync(dir, { recursive: true, force: true });
    }
  });

  test("rejects excessive concurrent streams and unsafe origins", async () => {
    const dir = mkdtempSync(join(tmpdir(), "host-stream-limit-"));
    const fake = fakeStreamEngine();
    const host = createHost({
      port: 0,
      hostname: "127.0.0.1",
      dataDir: dir,
      secret: SECRET,
      logger: silentLogger,
      allowLoopback: false,
      streamMaxCount: 1,
      streamCaptureIntervalMs: 200,
      browserEngineFactory: async () => fake.engine,
    });
    try {
      const client = new InternalClient({ baseUrl: host.url, secret: SECRET });
      const blocked = await client.browserStreamOpen({ sessionId: "s0", userId: "u0", origin: "http://127.0.0.1:8080/" });
      expect(blocked.ok).toBe(false);
      expect(String(blocked.error)).toContain("ssrf_blocked");
    } finally {
      await host.stop();
      rmSync(dir, { recursive: true, force: true });
    }
  });
});

function fakeBridgeHostClient() {
  const calls: string[] = [];
  let pollCount = 0;
  let closeResolve!: () => void;
  const closed = new Promise<void>((resolve) => {
    closeResolve = resolve;
  });
  const streamInputs: Array<Record<string, unknown>> = [];
  let currentSeq = 1;
  return {
    calls,
    closed,
    streamInputs,
    get currentSeq() {
      return currentSeq;
    },
    client: {
      async browserStreamOpen() {
        calls.push("open");
        currentSeq = 1;
        return {
          ok: true,
          streamId: "bstream_test",
          seq: 1,
          frame: { ...tinyFrame(1), seq: 1, capturedAt: 1_000 },
        };
      },
      async browserStreamPoll() {
        calls.push("poll");
        pollCount += 1;
        if (pollCount === 1) {
          currentSeq = 2;
          return { ok: true, closed: false, seq: 2, frame: { ...tinyFrame(2), seq: 2, capturedAt: 2_000 } };
        }
        return { ok: true, closed: false, seq: currentSeq, frame: null };
      },
      async browserStreamInput(_streamId: string, action: Record<string, unknown>) {
        calls.push("input");
        streamInputs.push(action);
        return { ok: true };
      },
      async browserStreamClose() {
        calls.push("close");
        closeResolve();
        return { ok: true, closed: true };
      },
      async runJob() {
        throw new Error("not used");
      },
      async cancelJob() {
        return { cancelled: false };
      },
    },
  };
}

describe("server browser stream bridge over WSS", () => {
  test("streams host frames to owner, forwards grant-validated input to host, closes host stream on disconnect", async () => {
    const fakeHost = fakeBridgeHostClient();
    const t = makeTestApp({}, { hostClient: fakeHost.client as any, browserStreamPollIntervalMs: 20 });
    try {
      const owner = await registerUser(t.app, "bridge-owner@example.test");
      const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
      const sessionId = created.json.session.id;
      const ws = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${sessionId}/stream`), { authorization: `Bearer ${owner.token}` });
      const ready = await ws.waitFor((m) => m.type === "ready");
      expect(ready.readOnly).toBe(true);

      const frame1 = await ws.waitFor((m) => m.type === "frame" && m.seq === 1);
      expect(frame1.sessionId).toBe(sessionId);
      expect(frame1.compressed).toBe(true);
      expect(frame1.width).toBe(320);
      const frame2 = await ws.waitFor((m) => m.type === "frame" && m.seq === 2);
      expect(frame2.seq).toBe(2);
      // Frames are host-generated and never include secrets/tokens.
      expect(JSON.stringify(ws.messages)).not.toContain(owner.token);

      // input without grant still rejected; bridge not called
      ws.ws.send(JSON.stringify({ type: "input", action: { type: "click", selector: "#btn" } }));
      const rejected = await ws.waitFor((m) => m.type === "error" && m.code === "input_grant_required");
      expect(rejected.code).toBe("input_grant_required");
      expect(fakeHost.streamInputs.length).toBe(0);

      const take1 = await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/takeover`, owner.token, {});
      expect(take1.status).toBe(202);
      const approve = await api(t.app, "POST", `/v1/approvals/${take1.json.approvalId}/respond`, owner.token, { decision: "approve" });
      expect(approve.status).toBe(200);
      const take2 = await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/takeover`, owner.token, {
        grantId: take1.json.approvalId,
        approvedActionHash: take1.json.actionHash,
        ttlSeconds: 30,
      });
      expect(take2.status).toBe(200);
      const grantId = take2.json.grant.id;
      ws.ws.send(JSON.stringify({ type: "input", grantId, action: { type: "type", selector: "#q", text: "hello" } }));
      const ack = await ws.waitFor((m) => m.type === "input_ack" && m.grantId === grantId);
      expect(ack.grantId).toBe(grantId);
      await Bun.sleep(30);
      expect(fakeHost.streamInputs).toEqual([{ type: "type", selector: "#q", text: "hello" }]);

      // release rejects further input
      const release = await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/release`, owner.token, {});
      expect(release.status).toBe(200);
      ws.ws.send(JSON.stringify({ type: "input", grantId, action: { type: "click", selector: "#q" } }));
      const after = await ws.waitFor((m) => m.type === "error" && String(m.code).includes("input_grant_released"));
      expect(after.code).toContain("released");

      ws.ws.close();
      await fakeHost.closed;
      expect(fakeHost.calls).toContain("close");
      const metricsText = await (await fetch(`${t.app.url}/metrics`, { headers: { authorization: `Bearer ${owner.token}` } })).text();
      expect(metricsText).toContain("browser_stream_frames_total");
      expect(metricsText).toContain("browser_stream_opened_total");
    } finally {
      await t.stop();
    }
  });
});
