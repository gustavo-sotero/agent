import { expect, test } from "bun:test";
import { api, makeTestApp, registerUser, TEST_SECRET } from "./helpers/app";
import { testProfileKeyFile } from "./helpers/profile";
import { createInputGrant } from "../src/browser/takeover";
import { InternalClient } from "../src/jobs/internalClient";

function wsUrl(appUrl: string, path: string) {
  return `${appUrl.replace(/^http/, "ws")}${path}`;
}

async function openWs(url: string, token: string): Promise<{ ws: WebSocket; messages: any[]; closed: Promise<{ code: number; reason: string }>; waitFor: (pred: (m: any) => boolean, timeoutMs?: number) => Promise<any> }> {
  const ws = new WebSocket(url, { headers: { Authorization: `Bearer ${token}` } } as any);
  const messages: any[] = [];
  let resolveClosed!: (v: { code: number; reason: string }) => void;
  const closed = new Promise<{ code: number; reason: string }>((resolve) => { resolveClosed = resolve; });
  ws.addEventListener("message", (ev: any) => {
    try {
      messages.push(JSON.parse(typeof ev.data === "string" ? ev.data : Buffer.from(ev.data).toString("utf8")));
    } catch {
      messages.push(ev.data);
    }
  });
  ws.addEventListener("close", (ev: any) => resolveClosed({ code: ev.code, reason: ev.reason ?? "" }));
  const waiters: { pred: (m: any) => boolean; resolve: (m: any) => void }[] = [];
  ws.addEventListener("message", () => {
    for (const m of [...messages]) {
      const idx = waiters.findIndex((w) => w.pred(m));
      if (idx >= 0) {
        const [w] = waiters.splice(idx, 1);
        w.resolve(m);
      }
    }
  });
  await new Promise<void>((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error("ws open timeout")), 3000);
    ws.addEventListener("open", () => { clearTimeout(timer); resolve(); });
    ws.addEventListener("error", () => { clearTimeout(timer); reject(new Error("ws error")); });
  });
  const waitFor = (pred: (m: any) => boolean, timeoutMs = 3000) => {
    for (const m of messages) if (pred(m)) return Promise.resolve(m);
    return new Promise<any>((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("ws waitFor timeout; messages=" + JSON.stringify(messages))), timeoutMs);
      waiters.push({ pred, resolve: (m) => { clearTimeout(timer); resolve(m); } });
    });
  };
  return { ws, messages, closed, waitFor };
}

function wsOpened(url: string, timeoutMs = 1500): Promise<boolean> {
  return new Promise((resolve) => {
    let settled = false;
    const ws = new WebSocket(url);
    const finish = (opened: boolean) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      try { ws.close(); } catch {}
      resolve(opened);
    };
    const timer = setTimeout(() => finish(false), timeoutMs);
    ws.addEventListener("open", () => finish(true));
    ws.addEventListener("error", () => finish(false));
    ws.addEventListener("close", () => finish(false));
  });
}

test("internal host browser proxy: HMAC auth, frame forwarding, input only with active grant, release stops input, no secret logs", async () => {
  // Host-proxy fallback applies when the configured host client has no persistent stream API.
  const t = makeTestAppWithProfile({}, {
    hostClient: {
      runJob: async () => { throw new Error("unused"); },
      cancelJob: async () => ({ ok: true }),
    } as any,
  });
  try {
    const owner = await registerUser(t.app, "proxy-owner@example.test");
    const other = await registerUser(t.app, "proxy-other@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    expect(created.status).toBe(201);
    const sessionId = created.json.session.id;

    // Unauthenticated / bad-signature internal proxy upgrades are rejected and register no proxy.
    expect(await wsOpened(wsUrl(t.app.url, `/internal/browser/proxy/${sessionId}`))).toBe(false);
    expect(
      await wsOpened(wsUrl(t.app.url, `/internal/browser/proxy/${sessionId}?timestamp=${Date.now()}&signature=${"0".repeat(64)}`)),
    ).toBe(false);

    // Also an owner's client stream sees nothing until a host proxy pushes frames.
    const client = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${sessionId}/stream`), owner.token);
    const ready = await client.waitFor((m) => m.type === "ready");
    expect(ready.readOnly).toBe(true);

    // Active grant + no host proxy: input must fail explicitly, never ack silently.
    const grant = createInputGrant(t.app.db, {
      userId: owner.userId,
      deviceId: owner.deviceId,
      sessionId,
      ttlSeconds: 30,
      now: new Date(),
    });
    client.ws.send(JSON.stringify({ type: "input", grantId: grant.id, action: { type: "click", selector: "#submit" } }));
    const unavailable = await client.waitFor((m) => m.type === "error" && m.code === "input_stream_unavailable");
    expect(unavailable.code).toBe("input_stream_unavailable");

    // Other user's session/stream cannot receive this session's host frames; internal client signs the host URL.
    expect((await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/takeover`, other.token, {})).status).toBe(404);
    const internal = new InternalClient({ baseUrl: t.app.url, secret: TEST_SECRET });
    const host = await openWs(internal.browserProxyUrl(sessionId));
    const hostReady = await host.waitFor((m) => m.type === "ready");
    expect(hostReady.role).toBe("host_proxy");
    expect(hostReady.sessionId).toBe(sessionId);

    // Host -> client validated frame forwarding.
    host.ws.send(JSON.stringify({ type: "frame", width: 800, height: 600, compressed: true, data: "QUJD" }));
    const frame = await client.waitFor((m) => m.type === "frame");
    expect(frame.width).toBe(800);
    expect(frame.height).toBe(600);
    expect(frame.data).toBe("QUJD");
    expect(frame.compressed).toBe(true);
    const frameAck = await host.waitFor((m) => m.type === "frame_ack");
    expect(frameAck.delivered).toBeGreaterThanOrEqual(1);
    // Invalid frames are validated and never forwarded.
    host.ws.send(JSON.stringify({ type: "frame", width: 4000, height: 100, data: "AA==" }));
    const frameErr = await host.waitFor((m) => m.type === "error" && m.code === "resolution_limit");
    expect(frameErr.code).toBe("resolution_limit");
    expect(client.messages.some((m) => m.type === "frame" && m.width === 4000)).toBe(false);

    // Input with active grant is forwarded to the host proxy and acked to the client.
    client.ws.send(JSON.stringify({ type: "input", grantId: grant.id, action: { type: "click", selector: "#submit" } }));
    const inputAck = await client.waitFor((m) => m.type === "input_ack");
    expect(inputAck.grantId).toBe(grant.id);
    const forwarded = await host.waitFor((m) => m.type === "input" && m.grantId === grant.id);
    expect(forwarded.action).toEqual({ type: "click", selector: "#submit" });
    expect(forwarded.userId).toBe(owner.userId);
    expect(forwarded.deviceId).toBe(owner.deviceId);
    expect(forwarded.sessionId).toBe(sessionId);

    // Release ends grant immediately: input is rejected and not forwarded to host afterwards.
    const release = await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/release`, owner.token, {});
    expect(release.status).toBe(200);
    expect(release.json.released).toBe(true);
    const hostInputsBefore = host.messages.filter((m) => m.type === "input").length;
    client.ws.send(JSON.stringify({ type: "input", grantId: grant.id, action: { type: "click", selector: "#submit" } }));
    const released = await client.waitFor((m) => m.type === "error" && m.code === "input_grant_released");
    expect(released.code).toBe("input_grant_released");
    await Bun.sleep(80);
    expect(host.messages.filter((m) => m.type === "input").length).toBe(hostInputsBefore);

    // Host proxy stays internal: only sessions owned by live auth can stream, and no secrets are logged.
    expect((await api(t.app, "GET", `/v1/browser/sessions/${sessionId}/stream`, other.token)).status).toBe(404);
    const logs = t.logs.join("\n");
    expect(logs).not.toContain(TEST_SECRET);
    expect(logs).not.toContain(owner.token);
    expect(logs).not.toContain(other.token);
    expect(logs.toLowerCase()).not.toContain("signature=");

    client.ws.close();
    host.ws.close();
  } finally {
    await t.stop();
  }
});

function makeTestAppWithProfile(env: Record<string, string | undefined> = {}, opts: any = {}) { return makeTestApp({ BROWSER_PROFILE_KEY_FILE: testProfileKeyFile(), ...env }, opts); }
