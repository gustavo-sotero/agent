import { expect, test } from "bun:test";
import { existsSync } from "node:fs";
import { join } from "node:path";
import { allowPolicy, api, makeTestApp, registerUser } from "./helpers/app";
import { createInputGrant } from "../src/browser/takeover";
import { getBrowserProfile, wipeBrowserProfile } from "../src/browser/profiles";
import { Audit } from "../src/observability/audit";
import { HostStreamBridge } from "../src/browser/streamBridge";
import { createStreamHub, type StreamConnection } from "../src/browser/stream";
import { testProfileKeyFile } from "./helpers/profile";

function wsUrl(appUrl: string, path: string) {
  return `${appUrl.replace(/^http/, "ws")}${path}`;
}

async function openWs(url: string, token: string): Promise<{
  ws: WebSocket;
  messages: any[];
  closed: Promise<{ code: number; reason: string }>;
  waitFor: (pred: (m: any) => boolean, timeoutMs?: number) => Promise<any>;
}> {
  const ws = new WebSocket(url, { headers: { Authorization: `Bearer ${token}` } } as any);
  const messages: any[] = [];
  let resolveClosed!: (v: { code: number; reason: string }) => void;
  const closed = new Promise<{ code: number; reason: string }>((resolve) => {
    resolveClosed = resolve;
  });
  ws.addEventListener("message", (ev: any) => {
    try {
      messages.push(JSON.parse(typeof ev.data === "string" ? ev.data : Buffer.from(ev.data).toString("utf8")));
    } catch {
      messages.push(ev.data);
    }
  });
  ws.addEventListener("close", (ev: any) => resolveClosed({ code: ev.code, reason: ev.reason ?? "" }));
  const waiters: { pred: (m: any) => boolean; resolve: (m: any) => void }[] = [];
  const check = () => {
    for (const m of [...messages]) {
      const idx = waiters.findIndex((w) => w.pred(m));
      if (idx >= 0) {
        const [w] = waiters.splice(idx, 1);
        w.resolve(m);
      }
    }
  };
  ws.addEventListener("message", check);
  await new Promise<void>((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error("ws open timeout")), 3000);
    ws.addEventListener("open", () => {
      clearTimeout(timer);
      resolve();
    });
    ws.addEventListener("error", () => reject(new Error("ws error")));
  });
  const waitFor = (pred: (m: any) => boolean, timeoutMs = 3000) => {
    for (const m of messages) if (pred(m)) return Promise.resolve(m);
    return new Promise<any>((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("ws waitFor timeout; messages=" + JSON.stringify(messages))), timeoutMs);
      waiters.push({
        pred,
        resolve: (m) => {
          clearTimeout(timer);
          resolve(m);
        },
      });
    });
  };
  return { ws, messages, closed, waitFor };
}

function fakeHost() {
  const state = {
    opened: [] as any[],
    openedProfiles: [] as unknown[],
    inputs: [] as any[],
    inputLog: [] as string[],
    closeCalls: [] as { streamId: string; exportProfile: boolean }[],
    frameSeq: 0,
    frameCalls: 0,
    failInput: false,
    openGate: null as Promise<void> | null,
    failOpen: null as any,
    frameError: null as any,
    closeDelayMs: 0,
  };
  const host: any = {
    async runJob() {
      return { state: "done" as const };
    },
    async cancelJob() {
      return { ok: true, cancelled: true };
    },
    async streamOpen(input: any) {
      state.opened.push(input);
      state.openedProfiles.push(input.storageState);
      if (state.openGate) await state.openGate;
      if (state.failOpen) throw state.failOpen;
      return { ok: true, width: 1280, height: 800 };
    },
    async streamFrame() {
      state.frameCalls += 1;
      if (state.frameError) throw state.frameError;
      state.frameSeq += 1;
      if (state.frameSeq === 1) {
        return {
          frame: { seq: 1, width: 1280, height: 800, data: Buffer.from("jpeg-bytes").toString("base64"), imageType: "jpeg" as const, bytes: 10 },
        };
      }
      return { frame: null };
    },
    async streamInput(_streamId: string, action: any) {
      state.inputLog.push("start");
      state.inputs.push(action);
      await Bun.sleep(40);
      if (state.failInput) {
        state.inputLog.push("rejected");
        const err: any = new Error("rejected");
        err.code = "input_rejected";
        throw err;
      }
      state.inputLog.push("end");
      return { ok: true as const };
    },
    async streamClose(streamId: string, exportProfile = true) {
      state.closeCalls.push({ streamId, exportProfile });
      if (state.closeDelayMs > 0) await Bun.sleep(state.closeDelayMs);
      return exportProfile
        ? { ok: true as const, profile: { cookies: [{ name: "sid", value: "v" }], storage: { k: "v" } } }
        : { ok: true as const };
    },
  };
  return { host, state };
}

test("HostStreamBridge broadcasts host frames, requires active grant, awaits host input before ack, rejects forbidden actions and wipes on revoke", async () => {
  const fake = fakeHost();
  const t = makeTestAppWithProfile({}, { hostClient: fake.host });
  try {
    const owner = await registerUser(t.app, "bridge-owner@example.test");
    const other = await registerUser(t.app, "bridge-other@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id;
    const ws = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${sessionId}/stream`), owner.token);
    const ready = await ws.waitFor((m) => m.type === "ready");
    expect(ready.readOnly).toBe(true);
    const frame = await ws.waitFor((m) => m.type === "frame");
    expect(frame.seq).toBe(1);
    expect(frame.width).toBeLessThanOrEqual(1920);
    expect(frame.height).toBeLessThanOrEqual(1080);
    expect(frame.imageType).toBe("jpeg");
    expect(Buffer.from(frame.data, "base64").toString()).toBe("jpeg-bytes");
    expect(fake.state.opened[0]?.sessionId).toBe(sessionId);

    // No grant: rejected before host is called.
    ws.ws.send(JSON.stringify({ type: "input", action: { type: "click", x: 10, y: 10 } }));
    expect((await ws.waitFor((m) => m.type === "error" && m.code === "input_grant_required")).code).toBe("input_grant_required");
    expect(fake.state.inputs).toHaveLength(0);

    // Active grant: valid input reaches host, ack only after host accepts.
    const grant = createInputGrant(t.app.db, { userId: owner.userId, deviceId: owner.deviceId, sessionId, ttlSeconds: 30, now: new Date() });
    ws.ws.send(JSON.stringify({ type: "input", grantId: grant.id, action: { type: "click", x: 10, y: 10 } }));
    const ack = await ws.waitFor((m) => m.type === "input_ack" && m.grantId === grant.id);
    expect(ack.actionType).toBe("click");
    expect(fake.state.inputs).toEqual([{ type: "click", x: 10, y: 10 }]);
    expect(fake.state.inputLog).toEqual(["start", "end"]);

    // Forbidden action is rejected on server even with a grant and never reaches host.
    ws.ws.send(JSON.stringify({ type: "input", grantId: grant.id, action: { type: "script", script: "alert(1)" } }));
    expect((await ws.waitFor((m) => m.type === "error" && m.code === "input_action_forbidden")).code).toBe("input_action_forbidden");
    expect(fake.state.inputs).toHaveLength(1);

    // Host rejection maps to error, not an ack.
    fake.state.failInput = true;
    ws.ws.send(JSON.stringify({ type: "input", grantId: grant.id, action: { type: "key", key: "Enter" } }));
    expect((await ws.waitFor((m) => m.type === "error" && m.code === "input_rejected")).code).toBe("input_rejected");
    fake.state.failInput = false;

    // Expired grant never reaches host.
    const expired = createInputGrant(t.app.db, { userId: owner.userId, deviceId: owner.deviceId, sessionId, ttlSeconds: 1, now: new Date(Date.now() - 5000) });
    ws.ws.send(JSON.stringify({ type: "input", grantId: expired.id, action: { type: "click", x: 1, y: 1 } }));
    expect((await ws.waitFor((m) => m.type === "error" && m.code === "input_grant_expired")).code).toBe("input_grant_expired");
    expect(fake.state.inputs).toHaveLength(2);

    // Wrong-device grant is rejected; host not called.
    const wrongDevice = createInputGrant(t.app.db, { userId: owner.userId, deviceId: other.deviceId, sessionId, ttlSeconds: 30, now: new Date() });
    ws.ws.send(JSON.stringify({ type: "input", grantId: wrongDevice.id, action: { type: "key", key: "Tab" } }));
    expect((await ws.waitFor((m) => m.type === "error" && /input_binding|input_grant/.test(String(m.code)))).code).toContain("input_");
    expect(fake.state.inputs).toHaveLength(2);

    // Rejections are audited with metadata only (reason/actionType), never the action body/script.
    const rejectedAudit = Audit.list(t.app.db, owner.userId).filter((e: any) => e.event === "browser.input_rejected");
    expect(rejectedAudit.length).toBeGreaterThanOrEqual(4);
    const rejectReasons = rejectedAudit.map((e: any) => JSON.parse(e.meta).reason);
    expect(rejectReasons).toContain("input_grant_required");
    expect(rejectReasons).toContain("input_action_forbidden");
    expect(JSON.stringify(rejectedAudit)).not.toContain("alert(1)");

    // Revoke closes stream with 4401, closes host stream without export and wipes profile.
    const del = await api(t.app, "DELETE", `/v1/browser/sessions/${sessionId}`, owner.token);
    expect(del.status).toBe(200);
    expect((await ws.closed).code).toBe(4401);
    expect(fake.state.closeCalls.some((c) => c.exportProfile === false)).toBe(true);
    expect(getBrowserProfile(t.app.db, t.cfg, owner.userId, sessionId)).toBeNull();
    expect(t.logs.join("\n")).not.toContain(owner.token);
  } finally {
    await t.stop();
  }
});

test("normal stream disconnect exports and saves the encrypted browser profile; update/reauth errors are metadata-safe", async () => {
  const fake = fakeHost();
  const t = makeTestAppWithProfile({}, { hostClient: fake.host });
  try {
    const owner = await registerUser(t.app, "bridge-profile@example.test");
    await allowPolicy(t.app, owner.token);
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id;
    const ws = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${sessionId}/stream`), owner.token);
    await ws.waitFor((m) => m.type === "ready");
    await ws.waitFor((m) => m.type === "frame");
    ws.ws.close();
    let profile: unknown = null;
    const deadline = Date.now() + 2000;
    while (Date.now() < deadline) {
      profile = getBrowserProfile(t.app.db, t.cfg, owner.userId, sessionId) as any;
      if (Array.isArray(profile?.cookies) && profile.cookies.length > 0) break;
      await Bun.sleep(20);
    }
    expect(profile).toEqual({ cookies: [{ name: "sid", value: "v" }], storage: { k: "v" } });
    expect(fake.state.closeCalls.some((c) => c.exportProfile === true)).toBe(true);
    const status = await api(t.app, "GET", `/v1/browser/sessions/${sessionId}/profile/status`, owner.token);
    expect(status.json).toMatchObject({ hasProfile: true, cookieCount: 1, storageKeys: 1 });
  } finally {
    await t.stop();
  }
});

test("WSS ready is sent only after host stream open; host open failure closes cleanly with stream_unavailable/1011", async () => {
  const fake = fakeHost();
  let releaseOpen: () => void = () => {};
  fake.state.openGate = new Promise<void>((resolve) => {
    releaseOpen = resolve;
  });
  const t = makeTestAppWithProfile({}, { hostClient: fake.host });
  try {
    const owner = await registerUser(t.app, "bridge-open@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id;
    const ws = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${sessionId}/stream`), owner.token);
    const deadline = Date.now() + 1000;
    while (fake.state.opened.length === 0 && Date.now() < deadline) await Bun.sleep(5);
    expect(fake.state.opened.length).toBe(1);
    await Bun.sleep(25);
    expect(ws.messages.some((m) => m.type === "ready")).toBe(false);
    releaseOpen();
    const ready = await ws.waitFor((m) => m.type === "ready");
    expect(ready.sessionId).toBe(sessionId);
    ws.ws.close();
    await ws.closed;
  } finally {
    releaseOpen();
    await t.stop();
  }

  const failFake = fakeHost();
  failFake.state.failOpen = Object.assign(new Error("host open failed"), { code: "stream_open_failed" });
  const t2 = makeTestAppWithProfile({}, { hostClient: failFake.host });
  try {
    const owner = await registerUser(t2.app, "bridge-open-fail@example.test");
    const created = await api(t2.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const ws = await openWs(wsUrl(t2.app.url, `/v1/browser/sessions/${created.json.session.id}/stream`), owner.token);
    const err = await ws.waitFor((m) => m.type === "error");
    expect(err.code).toBe("stream_unavailable");
    const closed = await ws.closed;
    expect(closed.code).toBe(1011);
    expect(closed.reason).toBe("stream_unavailable");
    expect(ws.messages.some((m) => m.type === "ready")).toBe(false);
  } finally {
    await t2.stop();
  }
});

test("server stream idle watchdog closes an idle WSS with 4408 without inbound messages", async () => {
  const t = makeTestAppWithProfile(
    {},
    {
      hostClient: {
        runJob: async () => ({ state: "done" as const }),
        cancelJob: async () => ({ ok: true, cancelled: false }),
      },
      streamIdleTimeoutMs: 80,
      streamIdleCheckIntervalMs: 10,
    },
  );
  try {
    const owner = await registerUser(t.app, "stream-idle@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const ws = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${created.json.session.id}/stream`), owner.token);
    const ready = await ws.waitFor((m) => m.type === "ready");
    expect(ready.idleTimeoutMs).toBe(80);
    const closed = await ws.closed;
    expect(closed.code).toBe(4408);
    expect(closed.reason).toBe("idle_timeout");
    expect(ws.messages.some((m) => m.type === "error" && m.code === "idle_timeout")).toBe(true);
  } finally {
    await t.stop();
  }
});

test("bridge close is idempotent: concurrent WS export close and DELETE wipe cannot save profile after revoke", async () => {
  const fake = fakeHost();
  fake.state.closeDelayMs = 80;
  const t = makeTestAppWithProfile({}, { hostClient: fake.host });
  try {
    const owner = await registerUser(t.app, "bridge-tombstone@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id;
    const ws = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${sessionId}/stream`), owner.token);
    await ws.waitFor((m) => m.type === "ready");
    await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/profile`, owner.token, {
      cookies: [{ name: "sid", value: "old" }],
      storage: {},
    });
    ws.ws.close();
    const deadline = Date.now() + 1000;
    while (fake.state.closeCalls.length === 0 && Date.now() < deadline) await Bun.sleep(5);
    expect(fake.state.closeCalls.length).toBe(1);
    expect(fake.state.closeCalls[0].exportProfile).toBe(true);
    const del = await api(t.app, "DELETE", `/v1/browser/sessions/${sessionId}`, owner.token);
    expect(del.status).toBe(200);
    expect(fake.state.closeCalls.length).toBe(1);
    await Bun.sleep(130);
    expect(fake.state.closeCalls.length).toBe(1);
    expect(getBrowserProfile(t.app.db, t.cfg, owner.userId, sessionId)).toBeNull();
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM browser_profiles WHERE session_id = ?").get(sessionId)).toEqual({ n: 0 });
    expect(existsSync(join(t.dir, "browser-profiles", owner.userId, sessionId))).toBe(false);
  } finally {
    await t.stop();
  }
});

test("browser session eviction and expiry close active streams and wipe profiles", async () => {
  const fake = fakeHost();
  const t = makeTestAppWithProfile({ BROWSER_MAX_SESSIONS: "2" }, { hostClient: fake.host });
  try {
    const owner = await registerUser(t.app, "bridge-expiry@example.test");
    const s1 = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test", ttlSeconds: 60 });
    const s2 = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test", ttlSeconds: 60 });
    const s1id = s1.json.session.id;
    const s2id = s2.json.session.id;
    await api(t.app, "POST", `/v1/browser/sessions/${s1id}/profile`, owner.token, {
      cookies: [{ name: "sid", value: "s1" }],
      storage: {},
    });
    t.app.db.query("UPDATE browser_sessions SET last_used_at = '2000-01-01T00:00:00.000Z' WHERE id = ?").run(s1id);
    const hostStreamIdFor = (sessionId: string) =>
      fake.state.opened.find((entry: any) => entry.sessionId === sessionId)?.streamId as string | undefined;

    const ws1 = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${s1id}/stream`), owner.token);
    await ws1.waitFor((m) => m.type === "ready");
    const s1Host = hostStreamIdFor(s1id);
    expect(s1Host).toBeTruthy();
    const s3 = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test", ttlSeconds: 60 });
    expect(s3.status).toBe(201);
    expect(s3.json.evicted).toContain(s1id);
    expect((await ws1.closed).code).toBe(4401);
    const deadline = Date.now() + 1500;
    while (Date.now() < deadline) {
      const closedHost = fake.state.closeCalls.some((c) => c.streamId === s1Host && c.exportProfile === false);
      const wiped =
        getBrowserProfile(t.app.db, t.cfg, owner.userId, s1id) === null &&
        !existsSync(join(t.dir, "browser-profiles", owner.userId, s1id));
      if (closedHost && wiped) break;
      await Bun.sleep(10);
    }
    expect(fake.state.closeCalls.some((c) => c.streamId === s1Host && c.exportProfile === false)).toBe(true);
    expect(getBrowserProfile(t.app.db, t.cfg, owner.userId, s1id)).toBeNull();
    expect(existsSync(join(t.dir, "browser-profiles", owner.userId, s1id))).toBe(false);

    await api(t.app, "POST", `/v1/browser/sessions/${s2id}/profile`, owner.token, {
      cookies: [{ name: "sid", value: "s2" }],
      storage: {},
    });
    const ws2 = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${s2id}/stream`), owner.token);
    await ws2.waitFor((m) => m.type === "ready");
    const s2Host = hostStreamIdFor(s2id);
    expect(s2Host).toBeTruthy();
    t.app.db.query("UPDATE browser_sessions SET expires_at = '2000-01-01T00:00:00.000Z' WHERE id = ?").run(s2id);
    const expired = await api(t.app, "GET", `/v1/browser/sessions/${s2id}`, owner.token);
    expect(expired.json.session.status).toBe("expired");
    expect((await ws2.closed).code).toBe(4401);
    const deadline2 = Date.now() + 1500;
    while (Date.now() < deadline2) {
      const closedHost = fake.state.closeCalls.some((c) => c.streamId === s2Host && c.exportProfile === false);
      const wiped =
        getBrowserProfile(t.app.db, t.cfg, owner.userId, s2id) === null &&
        !existsSync(join(t.dir, "browser-profiles", owner.userId, s2id));
      if (closedHost && wiped) break;
      await Bun.sleep(10);
    }
    expect(fake.state.closeCalls.some((c) => c.streamId === s2Host && c.exportProfile === false)).toBe(true);
    expect(getBrowserProfile(t.app.db, t.cfg, owner.userId, s2id)).toBeNull();
    expect(existsSync(join(t.dir, "browser-profiles", owner.userId, s2id))).toBe(false);
  } finally {
    await t.stop();
  }
});

test("device revoke revokes active input grants and closes only matching device stream connections", async () => {
  const t = makeTestAppWithProfile(
    {},
    {
      hostClient: {
        runJob: async () => ({ state: "done" as const }),
        cancelJob: async () => ({ ok: true, cancelled: false }),
      },
    },
  );
  try {
    const owner = await registerUser(t.app, "bridge-device-owner@example.test");
    const login = await api(t.app, "POST", "/v1/auth/login", undefined, {
      email: owner.email,
      password: "correct-horse-1",
      deviceName: "Tablet",
    });
    expect(login.status).toBe(200);
    const device2Token = login.json.token as string;
    const device2Id = login.json.deviceId as string;
    expect(device2Id).toBeTruthy();

    const s1 = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const s2 = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const s1id = s1.json.session.id;
    const s2id = s2.json.session.id;
    const ws1 = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${s1id}/stream`), owner.token);
    const ws2 = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${s2id}/stream`), device2Token);
    await ws1.waitFor((m) => m.type === "ready");
    await ws2.waitFor((m) => m.type === "ready");
    const grant1 = createInputGrant(t.app.db, {
      userId: owner.userId,
      deviceId: owner.deviceId,
      sessionId: s1id,
      ttlSeconds: 30,
      now: new Date(),
    });
    const grant2 = createInputGrant(t.app.db, {
      userId: owner.userId,
      deviceId: device2Id,
      sessionId: s2id,
      ttlSeconds: 30,
      now: new Date(),
    });

    const revoke = await api(t.app, "POST", "/v1/devices/revoke", device2Token, { deviceId: owner.deviceId });
    expect(revoke.status).toBe(200);
    const closed = await ws1.closed;
    expect(closed.code).toBe(4401);
    expect(closed.reason).toBe("device_revoked");
    expect(ws1.messages.some((m) => m.type === "error" && m.code === "device_revoked")).toBe(true);
    ws2.ws.send(JSON.stringify({ type: "ping" }));
    await ws2.waitFor((m) => m.type === "pong");
    const g1 = t.app.db.query("SELECT state FROM browser_input_grants WHERE id = ?").get(grant1.id) as any;
    const g2 = t.app.db.query("SELECT state FROM browser_input_grants WHERE id = ?").get(grant2.id) as any;
    expect(g1.state).toBe("revoked");
    expect(g2.state).toBe("active");
    ws2.ws.close();
  } finally {
    await t.stop();
  }
});

test("bridge closeAll (server stop) exports and saves active session profiles, never save revoked sessions", async () => {
  const t = makeTestAppWithProfile({ BROWSER_MAX_STREAMS: "2" });
  try {
    const owner = await registerUser(t.app, "bridge-closeall@example.test");
    const active = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const revoked = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const activeId = active.json.session.id as string;
    const revokedId = revoked.json.session.id as string;
    t.app.db.query("UPDATE browser_sessions SET status = 'revoked' WHERE id = ?").run(revokedId);

    const closeCalls: { streamId: string; exportProfile: boolean }[] = [];
    const client = {
      async streamOpen() {
        return { ok: true as const, width: 1280, height: 800 };
      },
      async streamFrame() {
        return { frame: null };
      },
      async streamInput() {
        return { ok: true as const };
      },
      async streamClose(streamId: string, exportProfile = true) {
        closeCalls.push({ streamId, exportProfile });
        return exportProfile
          ? { ok: true as const, profile: { cookies: [{ name: "sid", value: `v-${streamId}` }], storage: { k: streamId } } }
          : { ok: true as const };
      },
    };
    const hub = createStreamHub();
    const bridge = new HostStreamBridge({ db: t.app.db, config: t.cfg, client, hub, pumpIntervalMs: 5 });
    await bridge.open({ id: activeId, userId: owner.userId, site: "https://example.test" });
    await bridge.open({ id: revokedId, userId: owner.userId, site: "https://example.test" });
    expect(closeCalls).toEqual([]);
    await bridge.closeAll();
    expect(closeCalls.length).toBe(2);
    expect(closeCalls.every((c) => c.exportProfile === true)).toBe(true);
    expect(bridge.hasStream(activeId)).toBe(false);
    expect(bridge.hasStream(revokedId)).toBe(false);
    const activeStreamId = closeCalls[0].streamId;
    expect(getBrowserProfile(t.app.db, t.cfg, owner.userId, activeId)).toEqual({
      cookies: [{ name: "sid", value: `v-${activeStreamId}` }],
      storage: { k: activeStreamId },
    });
    // Revoked session keeps its existing (empty) profile; the exported profile is not saved over it.
    expect(getBrowserProfile(t.app.db, t.cfg, owner.userId, revokedId)).toEqual({ cookies: [], storage: {} });
  } finally {
    await t.stop();
  }
});

test("server stop exports active stream profiles before shutting down", async () => {
  const fake = fakeHost();
  const t = makeTestAppWithProfile({}, { hostClient: fake.host });
  let stopped = false;
  try {
    const owner = await registerUser(t.app, "bridge-stop@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const ws = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${created.json.session.id}/stream`), owner.token);
    await ws.waitFor((m) => m.type === "ready");
    await t.stop();
    stopped = true;
    expect(fake.state.closeCalls.some((c) => c.exportProfile === true)).toBe(true);
  } finally {
    if (!stopped) await t.stop().catch(() => undefined);
  }
});

test("bridge fatal pump error stops the pump, signals 1011 and saves profile only for active sessions", async () => {
  const t = makeTestAppWithProfile();
  try {
    const owner = await registerUser(t.app, "bridge-fatal@example.test");
    const active = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const inactive = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const activeId = active.json.session.id as string;
    const inactiveId = inactive.json.session.id as string;
    wipeBrowserProfile(t.app.db, t.cfg, owner.userId, inactiveId);
    t.app.db.query("UPDATE browser_sessions SET status = 'revoked' WHERE id = ?").run(inactiveId);

    const runCase = async (sessionId: string) => {
      const hub = createStreamHub();
      const sent: any[] = [];
      let closeInfo: { code?: number; reason?: string } = {};
      const conn: StreamConnection = {
        state: {
          userId: owner.userId,
          deviceId: owner.deviceId,
          sessionId,
          createdAt: Date.now(),
          lastActivityAt: Date.now(),
          messageTimes: [],
          closed: false,
        },
        send(text: string) {
          sent.push(JSON.parse(text));
        },
        close(code?: number, reason?: string) {
          closeInfo = { code, reason };
        },
      };
      hub.register(conn);
      let frameCalls = 0;
      const closeCalls: { streamId: string; exportProfile: boolean }[] = [];
      const client = {
        async streamOpen() {
          return { ok: true as const, width: 1280, height: 800 };
        },
        async streamFrame() {
          frameCalls += 1;
          const err: any = new Error("stream not found");
          err.code = "stream_not_found";
          err.status = 404;
          throw err;
        },
        async streamInput() {
          return { ok: true as const };
        },
        async streamClose(streamId: string, exportProfile = true) {
          closeCalls.push({ streamId, exportProfile });
          return exportProfile
            ? { ok: true as const, profile: { cookies: [{ name: "sid", value: "fatal-profile" }], storage: { k: "v" } } }
            : { ok: true as const };
        },
      };
      const bridge = new HostStreamBridge({ db: t.app.db, config: t.cfg, client, hub, pumpIntervalMs: 5 });
      await bridge.open({ id: sessionId, userId: owner.userId, site: "https://example.test" });
      await bridge.pump(sessionId);
      return { hub, sent, closeInfo, frameCalls, closeCalls };
    };

    const activeRes = await runCase(activeId);
    expect(activeRes.frameCalls).toBe(1);
    expect(activeRes.hub.connections.size).toBe(0);
    expect(activeRes.sent).toContainEqual({ type: "error", code: "stream_unavailable", message: "Browser stream is unavailable." });
    expect(activeRes.closeInfo).toEqual({ code: 1011, reason: "stream_unavailable" });
    expect(activeRes.closeCalls).toEqual([{ streamId: expect.any(String), exportProfile: true }]);
    expect(getBrowserProfile(t.app.db, t.cfg, owner.userId, activeId)).toEqual({
      cookies: [{ name: "sid", value: "fatal-profile" }],
      storage: { k: "v" },
    });

    const inactiveRes = await runCase(inactiveId);
    expect(inactiveRes.frameCalls).toBe(1);
    expect(inactiveRes.hub.connections.size).toBe(0);
    expect(inactiveRes.sent).toContainEqual({ type: "error", code: "stream_unavailable", message: "Browser stream is unavailable." });
    expect(inactiveRes.closeInfo).toEqual({ code: 1011, reason: "stream_unavailable" });
    expect(inactiveRes.closeCalls).toEqual([{ streamId: expect.any(String), exportProfile: true }]);
    expect(getBrowserProfile(t.app.db, t.cfg, owner.userId, inactiveId)).toBeNull();
  } finally {
    await t.stop();
  }
});

test("bridge detects a session expired mid-stream, closes the stream with 4401 and wipes its profile", async () => {
  const t = makeTestAppWithProfile();
  try {
    const owner = await registerUser(t.app, "bridge-expire@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id as string;
    const hub = createStreamHub();
    let closeInfo: { code?: number; reason?: string } = {};
    const conn: StreamConnection = {
      state: {
        userId: owner.userId,
        deviceId: owner.deviceId,
        sessionId,
        createdAt: Date.now(),
        lastActivityAt: Date.now(),
        messageTimes: [],
        closed: false,
      },
      send() {},
      close(code?: number, reason?: string) {
        closeInfo = { code, reason };
      },
    };
    hub.register(conn);
    let frameCalls = 0;
    const closeCalls: { streamId: string; exportProfile: boolean; wipeProfile: boolean }[] = [];
    const client = {
      async streamOpen() {
        return { ok: true as const, width: 1280, height: 800 };
      },
      async streamFrame() {
        frameCalls += 1;
        // Expire the session on the server between pump iterations.
        t.app.db.query("UPDATE browser_sessions SET expires_at = ? WHERE id = ?").run("2000-01-01T00:00:00.000Z", sessionId);
        return { seq: 1, width: 1280, height: 800, data: Buffer.from("frame").toString("base64"), imageType: "jpeg" as const };
      },
      async streamInput() {
        return { ok: true as const };
      },
      async streamClose(streamId: string, exportProfile = true, wipeProfile = false) {
        closeCalls.push({ streamId, exportProfile, wipeProfile });
        return { ok: true as const };
      },
    };
    const bridge = new HostStreamBridge({ db: t.app.db, config: t.cfg, client, hub, pumpIntervalMs: 5, now: () => new Date("2026-12-30T12:00:00Z") });
    await bridge.open({ id: sessionId, userId: owner.userId, site: "https://example.test" });
    await bridge.pump(sessionId);
    await bridge.pump(sessionId);
    expect(frameCalls).toBeLessThanOrEqual(1);
    expect(hub.connections.size).toBe(0);
    expect(closeInfo).toEqual({ code: 4401, reason: "session_revoked" });
    expect(closeCalls).toHaveLength(1);
    expect(closeCalls[0]).toMatchObject({ exportProfile: false, wipeProfile: true });
    expect(getBrowserProfile(t.app.db, t.cfg, owner.userId, sessionId)).toBeNull();
    const row = t.app.db.query("SELECT status FROM browser_sessions WHERE id = ?").get(sessionId) as any;
    expect(row.status).toBe("expired");
  } finally {
    await t.stop();
  }
});

function makeTestAppWithProfile(env: Record<string, string | undefined> = {}, opts: any = {}) { return makeTestApp({ BROWSER_PROFILE_KEY_FILE: testProfileKeyFile(), ...env }, opts); }
