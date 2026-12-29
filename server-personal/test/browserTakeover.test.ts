import { expect, test } from "bun:test";
import { allowPolicy, api, makeTestApp, registerUser } from "./helpers/app";
import { createStreamHub, handleStreamMessage, validateStreamFrame, createStreamHub as makeHub, type StreamConnection } from "../src/browser/stream";
import { createInputGrant, validateInputGrant, releaseInputGrant } from "../src/browser/takeover";

function fakeConn(sessionId = "s1", userId = "u1", deviceId = "d1") {
  const sent: any[] = [];
  let closed = false;
  const conn: StreamConnection = {
    state: { userId, deviceId, sessionId, createdAt: Date.now(), lastActivityAt: Date.now(), messageTimes: [], closed: false },
    send(text: string) { sent.push(JSON.parse(text)); },
    close() { closed = true; },
  };
  return { conn, sent, isClosed: () => closed };
}

function wsUrl(appUrl: string, path: string) {
  return `${appUrl.replace(/^http/, "ws")}${path}`;
}

async function openWs(url: string, headers: Record<string, string> = {}): Promise<{ ws: WebSocket; messages: any[]; closed: Promise<{ code: number; reason: string }>; waitFor: (pred: (m: any) => boolean, timeoutMs?: number) => Promise<any> }> {
  const ws = new WebSocket(url, Object.keys(headers).length > 0 ? ({ headers } as any) : undefined);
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

test("stream frame limits, resolution cap, rate limit, idle timeout and input grant checks (unit fake conn)", () => {
  const hub = createStreamHub();
  const a = fakeConn("s1", "u1", "d1");
  hub.register(a.conn);
  const t = makeTestApp();
  try {
    const owner = { id: "u1", email: "u@example.test", passwordHash: "", createdAt: new Date().toISOString() };
    t.app.db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "u@example.test", "x", owner.createdAt);
    t.app.db.query("INSERT INTO browser_sessions (id, user_id, site, origin, status, ttl_seconds, created_at, updated_at) VALUES ('s1','u1','https://example.test','https://example.test','active',3600,?,?)").run(owner.createdAt, owner.createdAt);
    t.app.db.query("INSERT INTO browser_sessions (id, user_id, site, origin, status, ttl_seconds, created_at, updated_at) VALUES ('s2','u1','https://example.test','https://example.test','active',3600,?,?)").run(owner.createdAt, owner.createdAt);
    // frame too large / bad resolution
    const big = "a".repeat(300 * 1024);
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
    const okInput = handleStreamMessage(t.app.db, t.cfg, c.conn, JSON.stringify({ type: "input", grantId: g.id, action: { type: "type", selector: "#x", text: "hi" } }), { hub, now: new Date() });
    expect(okInput.ok).toBe(true);
    releaseInputGrant(t.app.db, "u1", "s1", new Date());
    const afterRelease = handleStreamMessage(t.app.db, t.cfg, c.conn, JSON.stringify({ type: "input", grantId: g.id }), { hub, now: new Date(Date.now() + 1000) });
    expect(afterRelease.ok).toBe(false);
    expect(afterRelease.code).toBe("input_grant_released");
  } finally {
    void t.stop();
  }
});

test("WSS stream auth/owner/read-only default, takeover requires approval + pauses agent, input rejected before/after release/expired, release resumes, revoke closes, metrics", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "ws-owner@example.test");
    const other = await registerUser(t.app, "ws-other@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id;
    // HTTP auth/owner checks on stream path
    expect((await api(t.app, "GET", `/v1/browser/sessions/${sessionId}/stream`)).status).toBe(401);
    // Query-string tokens are rejected (never logged/leaked); Authorization header is required.
    expect((await api(t.app, "GET", `/v1/browser/sessions/${sessionId}/stream?token=${encodeURIComponent(owner.token)}`)).status).toBe(401);
    expect((await api(t.app, "GET", `/v1/browser/sessions/${sessionId}/stream`, other.token)).status).toBe(404);
    expect((await api(t.app, "GET", `/v1/browser/sessions/${sessionId}/stream`, owner.token)).status).toBe(426);

    // Connect WSS with Authorization header
    const ws = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${sessionId}/stream`), { authorization: `Bearer ${owner.token}` });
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
    // input accepted with grant
    ws.ws.send(JSON.stringify({ type: "input", grantId, action: { type: "click", selector: "#btn" } }));
    const ack = await ws.waitFor((m) => m.type === "input_ack");
    expect(ack.grantId).toBe(grantId);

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
