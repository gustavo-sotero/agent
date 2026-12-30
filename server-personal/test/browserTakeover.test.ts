import { expect, test } from "bun:test";
import { allowPolicy, api, makeTestApp, registerUser } from "./helpers/app";
import { testProfileKeyFile } from "./helpers/profile";
import { createStreamHub, disconnectDeviceStreams, handleStreamMessage, validateStreamFrame, validateStreamInputAction, createStreamHub as makeHub, type StreamConnection } from "../src/browser/stream";
import { createInputGrant, validateInputGrant, releaseInputGrant } from "../src/browser/takeover";

function fakeConn(sessionId = "s1", userId = "u1", deviceId = "d1") {
  const sent: any[] = [];
  let closed = false;
  let closeCode: number | undefined;
  let closeReason: string | undefined;
  const conn: StreamConnection = {
    state: { userId, deviceId, sessionId, createdAt: Date.now(), lastActivityAt: Date.now(), messageTimes: [], closed: false },
    send(text: string) { sent.push(JSON.parse(text)); },
    close(code?: number, reason?: string) { closed = true; closeCode = code; closeReason = reason; },
  };
  return { conn, sent, isClosed: () => closed, get closeCode() { return closeCode; }, get closeReason() { return closeReason; } };
}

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

test("stream frame limits, resolution cap, rate limit, idle timeout and input grant checks (unit fake conn)", async () => {
  const hub = createStreamHub();
  const a = fakeConn("s1", "u1", "d1");
  hub.register(a.conn);
  const t = makeTestAppWithProfile();
  try {
    const owner = { id: "u1", email: "u@example.test", passwordHash: "", createdAt: new Date().toISOString() };
    t.app.db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "u@example.test", "x", owner.createdAt);
    t.app.db.query("INSERT INTO browser_sessions (id, user_id, site, origin, status, ttl_seconds, created_at, updated_at) VALUES ('s1','u1','https://example.test','https://example.test','active',3600,?,?)").run(owner.createdAt, owner.createdAt);
    // frame too large / bad resolution
    const big = Buffer.alloc(300 * 1024).toString("base64");
    expect(validateStreamFrame({ data: big }, a.conn.state, Date.now()).code).toBe("frame_too_large");
    expect(validateStreamFrame({ width: 4000, height: 100 }, a.conn.state, Date.now()).code).toBe("resolution_limit");
    expect(validateStreamFrame({ width: 800, height: 600, compressed: true, data: "AA==" }, a.conn.state, Date.now()).ok).toBe(true);
    // rate limit 30/s
    const b = fakeConn("s2");
    let lastCode: string | undefined;
    for (let i = 0; i < 40; i++) {
      const r = handleStreamMessage(t.app.db, t.cfg, b.conn, JSON.stringify({ type: "frame", data: "AA==" }), { hub, nowMs: 1000 });
      if (!r.ok) lastCode = r.code;
    }
    expect(lastCode).toBe("rate_limited");
    // idle timeout rejects and closes
    const idle = fakeConn("s3");
    idle.conn.state.lastActivityAt = 0;
    const idleRes = handleStreamMessage(t.app.db, t.cfg, idle.conn, JSON.stringify({ type: "ping" }), { hub, nowMs: 60_000, idleTimeoutMs: 30_000 });
    expect(idleRes.code).toBe("idle_timeout");
    expect(idle.isClosed()).toBe(true);
    // input without grant rejected
    const c = fakeConn("s1", "u1", "d1");
    const noGrant = handleStreamMessage(t.app.db, t.cfg, c.conn, JSON.stringify({ type: "input", action: { type: "click", selector: "#x" } }), { hub, now: new Date() });
    expect(noGrant.ok).toBe(false);
    expect(noGrant.code).toBe("input_grant_required");
    expect(c.sent.some((m) => m.type === "error" && m.code === "input_grant_required")).toBe(true);
    // grant bound to user/device/session; wrong device rejected, replay/revoked invalid
    const g = createInputGrant(t.app.db, { userId: "u1", deviceId: "d1", sessionId: "s1", ttlSeconds: 30, now: new Date() });
    expect(validateInputGrant(t.app.db, g.id, { userId: "u1", deviceId: "d2", sessionId: "s1" }).ok).toBe(false);
    expect(validateInputGrant(t.app.db, g.id, { userId: "u2", deviceId: "d1", sessionId: "s1" }).ok).toBe(false);
    expect(validateInputGrant(t.app.db, g.id, { userId: "u1", deviceId: "d1", sessionId: "s2" }).ok).toBe(false);
    expect(validateInputGrant(t.app.db, g.id, { userId: "u1", deviceId: "d1", sessionId: "s1" }).ok).toBe(true);
    const okInput = handleStreamMessage(t.app.db, t.cfg, c.conn, JSON.stringify({ type: "input", grantId: g.id, action: { type: "type", selector: "#x", text: "hi" } }), { hub, now: new Date(), onInput: () => ({ ok: true }) });
    expect(okInput.ok).toBe(true);
    releaseInputGrant(t.app.db, "u1", "s1", new Date());
    const afterRelease = handleStreamMessage(t.app.db, t.cfg, c.conn, JSON.stringify({ type: "input", grantId: g.id }), { hub, now: new Date(Date.now() + 1000) });
    expect(afterRelease.ok).toBe(false);
    expect(afterRelease.code).toBe("input_grant_released");

    // Session expiry/revocation is revalidated on input even while the connection is open.
    const expiredConn = fakeConn("s1", "u1", "d1");
    const gExpired = createInputGrant(t.app.db, { userId: "u1", deviceId: "d1", sessionId: "s1", ttlSeconds: 30, now: new Date() });
    let forwarded = 0;
    t.app.db.query("UPDATE browser_sessions SET expires_at = ? WHERE id = 's1'").run(new Date(Date.now() - 1000).toISOString());
    const expiredRes = handleStreamMessage(t.app.db, t.cfg, expiredConn.conn, JSON.stringify({ type: "input", grantId: gExpired.id, action: { type: "click", selector: "#x" } }), { hub, now: new Date(), onInput: () => { forwarded += 1; return { ok: true }; } });
    expect(expiredRes).toMatchObject({ ok: false, code: "session_revoked" });
    expect(expiredConn.isClosed()).toBe(true);
    expect(expiredConn.closeCode).toBe(4401);
    expect(forwarded).toBe(0);
    t.app.db.query("UPDATE browser_sessions SET expires_at = NULL WHERE id = 's1'").run();

    // Queued input revalidates grant immediately before host call (TOCTOU release while first input is in flight).
    const gQueue = createInputGrant(t.app.db, { userId: "u1", deviceId: "d1", sessionId: "s1", ttlSeconds: 30, now: new Date() });
    const queueConn = fakeConn("s1", "u1", "d1");
    const hostCalls: string[] = [];
    let releaseFirst!: () => void;
    const firstGate = new Promise<void>((resolve) => { releaseFirst = resolve; });
    const onInput = async (input: any) => {
      hostCalls.push(input.action.type);
      if (input.action.type === "click") await firstGate;
      return { ok: true };
    };
    const r1 = handleStreamMessage(t.app.db, t.cfg, queueConn.conn, JSON.stringify({ type: "input", grantId: gQueue.id, action: { type: "click", x: 1, y: 2 } }), { hub, now: new Date(), onInput });
    const r2 = handleStreamMessage(t.app.db, t.cfg, queueConn.conn, JSON.stringify({ type: "input", grantId: gQueue.id, action: { type: "key", key: "Enter" } }), { hub, now: new Date(), onInput });
    expect(r1.ok).toBe(true);
    expect(r2.ok).toBe(true);
    releaseInputGrant(t.app.db, "u1", "s1", new Date());
    releaseFirst();
    await queueConn.conn.state.inputChain;
    expect(hostCalls).toEqual(["click"]);
    expect(queueConn.sent.some((m) => m.type === "error" && m.code === "input_grant_released")).toBe(true);
  } finally {
    await t.stop();
  }
});

test("disconnectDeviceStreams closes only the revoked device on a shared session", () => {
  const hub = createStreamHub();
  const d1 = fakeConn("shared-session", "u1", "d1");
  const d2 = fakeConn("shared-session", "u1", "d2");
  hub.register(d1.conn);
  hub.register(d2.conn);
  const closed = disconnectDeviceStreams(hub, "u1", "d1");
  expect(closed).toBe(1);
  expect(d1.isClosed()).toBe(true);
  expect(d1.closeCode).toBe(4401);
  expect(d1.sent.some((m) => m.type === "error" && m.code === "device_revoked")).toBe(true);
  expect(d2.isClosed()).toBe(false);
  expect(d2.sent).toEqual([]);
  expect(hub.connections.get("shared-session")?.size).toBe(1);
});

test("stream validation measures decoded bytes, enforces strict base64 and rejects dangerous input action types", () => {
  const freshState = () => ({
    userId: "u1",
    deviceId: "d1",
    sessionId: "s1",
    createdAt: 0,
    lastActivityAt: 0,
    messageTimes: [] as number[],
    closed: false,
  });
  const small = Buffer.from("hello stream").toString("base64");
  const smallRes = validateStreamFrame({ width: 800, height: 600, data: small }, freshState(), 1000);
  expect(smallRes.ok).toBe(true);
  expect(smallRes.frame?.bytes).toBe(12);

  // 200 KiB of raw bytes encodes to ~273 KiB of base64 text (> 256 KiB string length, <= 256 KiB decoded).
  const underLimit = Buffer.alloc(200 * 1024, 1).toString("base64");
  expect(underLimit.length).toBeGreaterThan(256 * 1024);
  const underRes = validateStreamFrame({ data: underLimit }, freshState(), 1000);
  expect(underRes.ok).toBe(true);
  expect(underRes.frame?.bytes).toBe(200 * 1024);

  const overLimit = Buffer.alloc(300 * 1024, 2).toString("base64");
  expect(validateStreamFrame({ data: overLimit }, freshState(), 1000)).toMatchObject({ ok: false, code: "frame_too_large" });
  // Non-canonical base64 ("AB==" decodes to the same byte as canonical "AA==") is rejected.
  expect(validateStreamFrame({ data: "AB==" }, freshState(), 1000)).toMatchObject({ ok: false, code: "invalid_frame" });
  expect(validateStreamFrame({ data: "AA==" }, freshState(), 1000).ok).toBe(true);
  expect(validateStreamFrame({ data: "not base64!!!" }, freshState(), 1000)).toMatchObject({ ok: false, code: "invalid_frame" });

  for (const type of ["input", "focus", "focusSelector", "script", "evaluate", "download"]) {
    const res = validateStreamInputAction({ type });
    expect(res.ok).toBe(false);
  }
  for (const type of ["script", "evaluate", "download"]) {
    expect(validateStreamInputAction({ type, script: "1" }).code).toBe("input_action_forbidden");
  }
  expect(validateStreamInputAction({ type: "click", selector: "#ok" }).ok).toBe(true);
  expect(validateStreamInputAction({ type: "pointer", x: 1, y: 2, button: "right", click: false }).ok).toBe(true);
});

test("public stream errors carry code+message and malformed messages close with 4400", async () => {
  const hub = createStreamHub();
  const t = makeTestAppWithProfile();
  try {
    const conn = fakeConn("s-proto");
    expect(handleStreamMessage(t.app.db, t.cfg, conn.conn, "not-json", { hub }).code).toBe("invalid_json");
    expect(conn.sent.at(-1)).toMatchObject({ type: "error", code: "invalid_json" });
    expect(typeof conn.sent.at(-1).message).toBe("string");
    expect(conn.closeCode).toBe(4400);
    const conn2 = fakeConn("s-proto2");
    const msg = handleStreamMessage(t.app.db, t.cfg, conn2.conn, "[]", { hub });
    expect(msg.ok).toBe(false);
    expect(conn2.closeCode).toBe(4400);
    expect(conn2.sent.at(-1)).toMatchObject({ type: "error", code: "invalid_message" });
    const ping = fakeConn("s-proto3");
    handleStreamMessage(t.app.db, t.cfg, ping.conn, JSON.stringify({ type: "ping" }), { hub });
    expect(ping.sent.at(-1)).toEqual({ type: "pong" });
  } finally {
    await t.stop();
  }
});

test("handleStreamMessage rate-limits non-frame messages and serializes concurrent input results FIFO", async () => {
  const t = makeTestAppWithProfile();
  try {
    const owner = await registerUser(t.app, "stream-fifo@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    expect(created.status).toBe(201);
    const sessionId = created.json.session.id as string;

    // Rate limiting applies to every valid message, not only frame messages.
    const flood = fakeConn(sessionId, owner.userId, owner.deviceId);
    const nowMs = Date.now();
    for (let i = 0; i < 30; i += 1) {
      const res = handleStreamMessage(t.app.db, t.cfg, flood.conn, JSON.stringify({ type: "ping" }), { nowMs });
      expect(res.ok).toBe(true);
    }
    const limited = handleStreamMessage(t.app.db, t.cfg, flood.conn, JSON.stringify({ type: "ping" }), { nowMs });
    expect(limited).toMatchObject({ ok: false, code: "rate_limited" });
    expect(flood.sent.at(-1)).toMatchObject({ type: "error", code: "rate_limited" });

    // Multiple concurrent host input calls resolve out of order but acks/errors stay in request order.
    const grant = createInputGrant(t.app.db, {
      userId: owner.userId,
      deviceId: owner.deviceId,
      sessionId,
      ttlSeconds: 30,
      now: new Date(),
    });
    const conn = fakeConn(sessionId, owner.userId, owner.deviceId);
    const hub = createStreamHub();
    const started: string[] = [];
    const delays: Record<string, number> = { click: 60, key: 20, type: 5 };
    const onInput = (input: any) => {
      const type = input.action.type as string;
      started.push(type);
      return new Promise<any>((resolve) => {
        setTimeout(() => {
          if (type === "key") resolve({ ok: false, code: "input_rejected" });
          else resolve({ ok: true });
        }, delays[type]);
      });
    };
    const now = new Date();
    const messages = [
      { type: "input", grantId: grant.id, action: { type: "click", x: 10, y: 20 } },
      { type: "input", grantId: grant.id, action: { type: "key", key: "Enter" } },
      { type: "input", grantId: grant.id, action: { type: "type", selector: "#q", text: "hi" } },
    ];
    for (const message of messages) {
      const res = handleStreamMessage(t.app.db, t.cfg, conn.conn, JSON.stringify(message), { hub, now, onInput });
      expect(res.ok).toBe(true);
    }
    await conn.conn.state.inputChain;
    expect(started).toEqual(["click", "key", "type"]);
    expect(conn.sent.map((m) => m.type)).toEqual(["input_ack", "error", "input_ack"]);
    expect(conn.sent[0]).toMatchObject({ type: "input_ack", actionType: "click", grantId: grant.id });
    expect(conn.sent[1]).toMatchObject({ type: "error", code: "input_rejected" });
    expect(conn.sent[2]).toMatchObject({ type: "input_ack", actionType: "type", grantId: grant.id });
  } finally {
    await t.stop();
  }
});

test("WSS stream auth/owner/read-only default, takeover requires approval + pauses agent, input rejected before/after release/expired, release resumes, revoke closes, metrics", async () => {
  const t = makeTestAppWithProfile(
    {},
    {
      hostClient: {
        runJob: async () => ({ state: "done" as const }),
        cancelJob: async () => ({ ok: true, cancelled: false }),
      } as any,
    },
  );
  try {
    const owner = await registerUser(t.app, "ws-owner@example.test");
    const other = await registerUser(t.app, "ws-other@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id;
    // HTTP auth/owner checks on stream path
    expect((await api(t.app, "GET", `/v1/browser/sessions/${sessionId}/stream`)).status).toBe(401);
    expect((await api(t.app, "GET", `/v1/browser/sessions/${sessionId}/stream`, other.token)).status).toBe(404);
    expect((await api(t.app, "GET", `/v1/browser/sessions/${sessionId}/stream`, owner.token)).status).toBe(426);

    // A query-string token is never accepted; only the Authorization header authenticates WSS.
    const queryTokenStatus = await new Promise<number>((resolve) => {
      const bad = new WebSocket(`${wsUrl(t.app.url, `/v1/browser/sessions/${sessionId}/stream`)}?token=${encodeURIComponent(owner.token)}`);
      bad.addEventListener("open", () => { bad.close(); resolve(101); });
      bad.addEventListener("error", () => resolve(401));
    });
    expect(queryTokenStatus).toBe(401);
    const ws = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${sessionId}/stream`), owner.token);
    const ready = await ws.waitFor((m) => m.type === "ready");
    expect(ready.readOnly).toBe(true);
    expect(ready.sessionId).toBe(sessionId);
    // input rejected before grant
    ws.ws.send(JSON.stringify({ type: "input", action: { type: "click", selector: "#btn" } }));
    const rejected = await ws.waitFor((m) => m.type === "error" && m.code === "input_grant_required");
    expect(rejected.code).toBe("input_grant_required");
    // ping keeps alive
    ws.ws.send(JSON.stringify({ type: "ping" }));
    await ws.waitFor((m) => m.type === "pong");

    // takeover requires approval (default policy ask)
    const take1 = await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/takeover`, owner.token, {});
    expect(take1.status).toBe(202);
    expect(take1.json.approvalRequired).toBe(true);
    expect(take1.json.approvalId).toBeTruthy();
    const flagBefore = t.app.db.query("SELECT paused FROM user_flags WHERE user_id = ? AND scope = 'agent' AND target_id = ?").get(owner.userId, sessionId) as any;
    expect(flagBefore?.paused ?? 0).toBe(0);
    // even an allow policy cannot bypass the mandatory takeover approval
    await allowPolicy(t.app, owner.token, [{ id: "allow-all", scope: "global", decision: "allow" }]);
    const takeAllow = await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/takeover`, owner.token, {});
    expect(takeAllow.status).toBe(202);
    expect(takeAllow.json.approvalRequired).toBe(true);
    const approve = await api(t.app, "POST", `/v1/approvals/${take1.json.approvalId}/respond`, owner.token, { decision: "approve" });
    expect(approve.status).toBe(200);
    const take2 = await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/takeover`, owner.token, {
      grantId: take1.json.approvalId,
      approvedActionHash: take1.json.actionHash,
      ttlSeconds: 30,
    });
    expect(take2.status).toBe(200);
    expect(take2.json.ok).toBe(true);
    expect(take2.json.paused).toBe(true);
    const grantId = take2.json.grant.id;
    const flagPaused = t.app.db.query("SELECT paused FROM user_flags WHERE user_id = ? AND scope = 'agent' AND target_id = ?").get(owner.userId, sessionId) as any;
    expect(flagPaused.paused).toBe(1);
    // input with no host proxy connected returns explicit unavailable error (never a silent ack)
    ws.ws.send(JSON.stringify({ type: "input", grantId, action: { type: "click", selector: "#btn" } }));
    const unavailable = await ws.waitFor((m) => m.type === "error" && m.code === "input_stream_unavailable");
    expect(unavailable.code).toBe("input_stream_unavailable");

    // release ends grant immediately and resumes agent
    const release = await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/release`, owner.token, {});
    expect(release.status).toBe(200);
    expect(release.json.released).toBe(true);
    expect(release.json.resumed).toBe(true);
    const flagResumed = t.app.db.query("SELECT paused FROM user_flags WHERE user_id = ? AND scope = 'agent' AND target_id = ?").get(owner.userId, sessionId) as any;
    expect(flagResumed.paused).toBe(0);
    ws.ws.send(JSON.stringify({ type: "input", grantId, action: { type: "click", selector: "#btn" } }));
    const rejectedAfter = await ws.waitFor((m) => m.type === "error" && String(m.code).includes("input_grant_released"));
    expect(rejectedAfter.code).toContain("released");

    // grant expires -> rejected
    const expiredGrant = createInputGrant(t.app.db, { userId: owner.userId, deviceId: owner.deviceId, sessionId, ttlSeconds: 1, now: new Date(Date.now() - 5000) });
    ws.ws.send(JSON.stringify({ type: "input", grantId: expiredGrant.id }));
    const expiredMsg = await ws.waitFor((m) => m.type === "error" && m.code === "input_grant_expired");
    expect(expiredMsg.code).toBe("input_grant_expired");

    // revoke session closes stream
    const del = await api(t.app, "DELETE", `/v1/browser/sessions/${sessionId}`, owner.token);
    expect(del.status).toBe(200);
    const closeInfo = await ws.closed;
    expect(closeInfo.code).toBe(4401);
    // metrics include takeover duration/release
    const metricsText = await (await fetch(`${t.app.url}/metrics`, { headers: { authorization: `Bearer ${owner.token}` } })).text();
    expect(metricsText).toContain("browser_takeover_releases_total");
    expect(metricsText).toContain("browser_takeover_duration_ms");
    expect(t.logs.join("\n")).not.toContain(owner.token);
  } finally {
    await t.stop();
  }
});

function makeTestAppWithProfile(env: Record<string, string | undefined> = {}, opts: any = {}) { return makeTestApp({ BROWSER_PROFILE_KEY_FILE: testProfileKeyFile(), ...env }, opts); }
