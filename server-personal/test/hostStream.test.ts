import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createHost } from "../src/host/main";
import { InternalClient, InternalClientError } from "../src/jobs/internalClient";
import type { BrowserEngine, StreamInputAction } from "../src/host/workers/browser";

const SECRET = "host-stream-secret-0123456789abcdef";

function fakeEngine() {
  const state = {
    closed: false,
    gotos: [] as string[],
    profiles: [] as unknown[],
    profileApplied: undefined as unknown,
    inputs: [] as StreamInputAction[],
    captures: 0,
    profileExported: false,
  };
  const engine: BrowserEngine = {
    async goto(url) {
      state.gotos.push(url);
    },
    async click() {},
    async type() {},
    async waitFor() {},
    async text() {
      return "";
    },
    async screenshot() {
      return "";
    },
    async applyProfile(profile) {
      state.profileApplied = profile;
    },
    async exportProfile() {
      state.profileExported = true;
      return { cookies: [{ name: "sid", value: "abc" }], storage: { token: "x" } };
    },
    async captureJpeg() {
      state.captures += 1;
      return { data: Buffer.from(`jpeg-${state.captures}`).toString("base64"), width: 1280, height: 800 };
    },
    async streamInput(action) {
      state.inputs.push(action);
    },
    async close() {
      state.closed = true;
    },
  };
  return { engine, state };
}

test("host persistent stream endpoints: HMAC, JPEG frame, CDP input mapping, profile export and idempotent close", async () => {
  const fake = fakeEngine();
  const host = createHost({
    port: 0,
    secret: SECRET,
    dataDir: mkdtempSync(join(tmpdir(), "host-stream-")),
    browserEngineFactory: async () => fake.engine,
    allowLoopback: true,
    browserProfileKey: "host-stream-test-profile-key",
  });
  const client = new InternalClient({ baseUrl: host.url, secret: SECRET });
  try {
    const opened = await client.streamOpen({
      streamId: "stream_open_1",
      userId: "u1",
      sessionId: "bs1",
      site: "http://127.0.0.1:8080/login",
      storageState: { cookies: [{ name: "a", value: "b" }], storage: {} },
    });
    expect(opened).toEqual({ ok: true, width: 1280, height: 800 });
    expect(fake.state.gotos).toEqual(["http://127.0.0.1:8080/login"]);
    expect(fake.state.profileApplied).toEqual({ cookies: [{ name: "a", value: "b" }], storage: {} });

    const frame = await client.streamFrame("stream_open_1", 0);
    expect(frame.frame?.seq).toBe(1);
    expect(frame.frame?.width).toBe(1280);
    expect(frame.frame?.height).toBe(800);
    expect(frame.frame?.imageType).toBe("jpeg");
    expect(Buffer.from(frame.frame!.data, "base64").toString()).toBe("jpeg-1");
    expect(frame.frame!.bytes).toBeLessThanOrEqual(256 * 1024);

    // click/type/key/scroll all reach the host stream engine and return ok.
    for (const action of [
      { type: "click", x: 10, y: 20 },
      { type: "type", selector: "#email", text: "a@example.test" },
      { type: "key", key: "Enter" },
      { type: "scroll", deltaY: 120 },
    ]) {
      expect(await client.streamInput("stream_open_1", action)).toEqual({ ok: true });
    }
    expect(fake.state.inputs.map((a) => a.type)).toEqual(["click", "type", "key", "scroll"]);

    // Forbidden action is rejected by host validation even if the client bypasses server validation.
    await expect(client.streamInput("stream_open_1", { type: "script", script: "alert(1)" })).rejects.toMatchObject({
      code: "input_action_forbidden",
    });
    await expect((client as any).request("POST", "/internal/browser/stream/input", { streamId: "missing", action: { type: "click" } })).rejects.toBeInstanceOf(InternalClientError);

    // One active stream by default.
    await expect(
      client.streamOpen({ streamId: "stream_open_2", userId: "u1", sessionId: "bs2", site: "http://127.0.0.1:8080" }),
    ).rejects.toMatchObject({ code: "stream_limit" });

    const closed = await client.streamClose("stream_open_1", true);
    expect(closed).toEqual({ ok: true, profile: { cookies: [{ name: "sid", value: "abc" }], storage: { token: "x" } } });
    expect(fake.state.closed).toBe(true);
    expect(fake.state.profileExported).toBe(true);
    // Idempotent close
    expect(await client.streamClose("stream_open_1", true)).toEqual({ ok: true });
    await expect(client.streamFrame("stream_open_1", 0)).rejects.toMatchObject({ code: "stream_not_found" });

    // Unsigned requests are rejected.
    const unsigned = await fetch(`${host.url}/internal/browser/stream/open`, { method: "POST", body: "{}" });
    expect(unsigned.status).toBe(401);
    expect(host.server.port).toBeGreaterThan(0);
  } finally {
    await host.stop();
  }
});

test("host stream refreshes idle timeout on frame polling and closes after polling stops, applies profile before goto, forwards limits/pointer fields", async () => {
  const order: string[] = [];
  const inputs: StreamInputAction[] = [];
  let capturedLimits: any = null;
  let captureCalls = 0;
  let closed = 0;
  let exported = 0;
  const engine: BrowserEngine = {
    async goto(url) {
      order.push(`goto:${url}`);
    },
    async applyProfile(profile) {
      order.push(`applyProfile:${JSON.stringify(profile)}`);
    },
    async click() {},
    async type() {},
    async waitFor() {},
    async text() {
      return "";
    },
    async screenshot() {
      return "";
    },
    async captureJpeg() {
      captureCalls += 1;
      return { data: Buffer.from(`jpeg-${captureCalls}`).toString("base64"), width: 1280, height: 800 };
    },
    async streamInput(action) {
      inputs.push(action);
    },
    async exportProfile() {
      exported += 1;
      return { cookies: [{ name: "sid", value: "v" }], storage: { k: "v" } };
    },
    async close() {
      closed += 1;
    },
  };
  const host = createHost({
    port: 0,
    secret: SECRET,
    dataDir: mkdtempSync(join(tmpdir(), "host-stream-poll-")),
    allowLoopback: true,
    browserProfileKey: "host-stream-test-profile-key",
    streamIdleTimeoutMs: 120,
    browserEngineFactory: async (ctx) => {
      capturedLimits = ctx.limits;
      return engine;
    },
  });
  const client = new InternalClient({ baseUrl: host.url, secret: SECRET });
  try {
    const storageState = { cookies: [{ name: "sid", value: "existing" }], storage: { token: "abc" } };
    await client.streamOpen({
      streamId: "stream_poll_idle",
      userId: "u1",
      sessionId: "bs1",
      site: "http://127.0.0.1:8080/app",
      storageState,
    });
    expect(order).toEqual([
      `applyProfile:${JSON.stringify(storageState)}`,
      "goto:http://127.0.0.1:8080/app",
    ]);
    expect(capturedLimits).toEqual(expect.objectContaining({ memoryMb: 1024, timeoutMs: 120_000, contexts: 1 }));

    await client.streamInput("stream_poll_idle", {
      type: "pointer",
      x: 12,
      y: 34,
      button: "right",
      click: false,
    });
    expect(inputs.at(-1)).toMatchObject({ type: "pointer", x: 12, y: 34, button: "right", click: false });

    // Active server pumping (a connected viewer) keeps the host stream alive past idleTimeoutMs without input.
    const started = Date.now();
    let sawFrame = 0;
    let captureDelta = captureCalls;
    while (Date.now() - started < 300) {
      const frame = await client.streamFrame("stream_poll_idle", 0);
      if (frame.frame) { sawFrame++; expect(frame.frame.seq).toBeGreaterThan(0); }
      expect(host.streams.activeCount()).toBe(1);
      await Bun.sleep(20);
    }
    expect(sawFrame).toBeGreaterThan(0);
    // Host frame-rate cap: at most ~2 captures per second even while polled every 20ms.
    expect(captureCalls - captureDelta).toBeLessThanOrEqual(2);
    expect(closed).toBe(0);

    // Once polling stops (client left / server gone), the stream is abandoned and closes after the idle timeout.
    const stopDeadline = Date.now() + 800;
    while (host.streams.activeCount() > 0 && Date.now() < stopDeadline) {
      await Bun.sleep(20);
    }
    expect(captureCalls).toBeGreaterThan(0);
    expect(host.streams.activeCount()).toBe(0);
    expect(closed).toBeGreaterThanOrEqual(1);
    // Host idle close exports the profile before discarding the ephemeral browser context.
    expect(exported).toBeGreaterThanOrEqual(1);
    await expect(client.streamFrame("stream_poll_idle", 0)).rejects.toMatchObject({ code: "stream_not_found" });
  } finally {
    await host.stop();
  }
});

test("host stop/closeAll exports active stream profiles before discarding contexts", async () => {
  const fake = fakeEngine();
  const host = createHost({
    port: 0,
    secret: SECRET,
    dataDir: mkdtempSync(join(tmpdir(), "host-stream-stop-")),
    browserEngineFactory: async () => fake.engine,
    allowLoopback: true,
    browserProfileKey: "host-stream-test-profile-key",
  });
  const client = new InternalClient({ baseUrl: host.url, secret: SECRET });
  try {
    await client.streamOpen({ streamId: "stream_stop", userId: "u1", sessionId: "bs1", site: "http://127.0.0.1:8080/app" });
    expect(fake.state.profileExported).toBe(false);
    await host.stop();
    expect(fake.state.profileExported).toBe(true);
    expect(fake.state.closed).toBe(true);
    expect(host.streams.activeCount()).toBe(0);
  } finally {
    await host.stop().catch(() => undefined);
  }
});

test("host stream rejects SSRF sites, oversized frames and closes idle sessions", async () => {
  const fake = fakeEngine();
  let captureData = Buffer.from("ok").toString("base64");
  fake.engine.captureJpeg = async () => ({ data: captureData, width: 1280, height: 800 });
  const host = createHost({
    port: 0,
    secret: SECRET,
    dataDir: mkdtempSync(join(tmpdir(), "host-stream-idle-")),
    browserEngineFactory: async () => fake.engine,
    streamIdleTimeoutMs: 80,
    allowLoopback: true,
    browserProfileKey: "host-stream-test-profile-key",
  });
  const client = new InternalClient({ baseUrl: host.url, secret: SECRET });
  try {
    await expect(
      client.streamOpen({ streamId: "blocked", userId: "u1", sessionId: "bs1", site: "http://169.254.169.254/latest/meta-data" }),
    ).rejects.toMatchObject({ code: "site_blocked" });
    await client.streamOpen({ streamId: "oversize", userId: "u1", sessionId: "bs1", site: "http://127.0.0.1:8080" });
    captureData = Buffer.alloc(256 * 1024 + 8, 1).toString("base64");
    await expect(client.streamFrame("oversize", 0)).rejects.toMatchObject({ code: "frame_too_large" });
    await Bun.sleep(160);
    expect(host.streams.activeCount()).toBe(0);
    await expect(client.streamFrame("oversize", 0)).rejects.toMatchObject({ code: "stream_not_found" });
  } finally {
    await host.stop();
  }
});

test("host stream enforces max streams for concurrent opens and dedupes unchanged frames with long-poll", async () => {
  const fake = fakeEngine();
  let factoryCalls = 0;
  let data = Buffer.from("same-frame").toString("base64");
  fake.engine.captureJpeg = async () => ({ data, width: 1280, height: 800 });
  const host = createHost({
    port: 0,
    secret: SECRET,
    dataDir: mkdtempSync(join(tmpdir(), "host-stream-concurrent-")),
    browserEngineFactory: async () => {
      factoryCalls += 1;
      await Bun.sleep(30);
      return fake.engine;
    },
    allowLoopback: true,
    browserProfileKey: "host-stream-test-profile-key",
  });
  const client = new InternalClient({ baseUrl: host.url, secret: SECRET });
  try {
    const [a, b] = await Promise.allSettled([
      client.streamOpen({ streamId: "conc_a", userId: "u1", sessionId: "bs1", site: "http://127.0.0.1:8080" }),
      client.streamOpen({ streamId: "conc_b", userId: "u1", sessionId: "bs2", site: "http://127.0.0.1:8080" }),
    ]);
    expect(a.status).toBe("fulfilled");
    expect(b.status).toBe("rejected");
    expect((b as PromiseRejectedResult).reason).toMatchObject({ code: "stream_limit" });
    expect(factoryCalls).toBe(1);

    const first = await client.streamFrame("conc_a", 0);
    expect(first.frame?.seq).toBe(1);
    const unchanged = await client.streamFrame("conc_a", 0);
    expect(unchanged.frame).toBeNull();
    setTimeout(() => { data = Buffer.from("changed-frame").toString("base64"); }, 60);
    const changed = await client.streamFrame("conc_a", 500);
    expect(changed.frame?.seq).toBe(2);
    expect(Buffer.from(changed.frame!.data, "base64").toString()).toBe("changed-frame");
    await client.streamClose("conc_a", false);
  } finally {
    await host.stop();
  }
});
