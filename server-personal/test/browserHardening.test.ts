import { expect, test } from "bun:test";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";
import { openWs, wsUrl } from "./helpers/ws";
import { createInputGrant } from "../src/browser/takeover";
import { handleStreamMessage, type StreamConnection } from "../src/browser/stream";
import { enqueueJob, getJob } from "../src/jobs/queue";

function fakeConn(sessionId: string, userId: string, deviceId: string, tokenHash?: string) {
  const sent: any[] = [];
  let closed = 0;
  let closeCode = 0;
  let closeReason = "";
  const conn: StreamConnection = {
    state: {
      userId,
      deviceId,
      sessionId,
      tokenHash,
      createdAt: Date.now(),
      lastActivityAt: Date.now(),
      messageTimes: [],
      closed: false,
    },
    send(text: string) {
      sent.push(JSON.parse(text));
    },
    close(code?: number, reason?: string) {
      closed += 1;
      closeCode = code ?? 0;
      closeReason = reason ?? "";
    },
  };
  return { conn, sent, get closed() { return closed; }, get closeCode() { return closeCode; }, get closeReason() { return closeReason; } };
}

test("device revocation closes an open browser WSS immediately and per-message re-auth rejects revoked tokens", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "ws-device-owner@example.test");
    const second = await api(t.app, "POST", "/v1/auth/login", undefined, {
      email: owner.email,
      password: "correct-horse-1",
      deviceName: "Tablet",
    });
    expect(second.status).toBe(200);
    const secondToken = second.json.token;
    const secondDeviceId = second.json.deviceId;
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id;

    const ws = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${sessionId}/stream`), {
      authorization: `Bearer ${secondToken}`,
    });
    await ws.waitFor((m) => m.type === "ready");
    const started = Date.now();
    const rev = await api(t.app, "POST", "/v1/devices/revoke", owner.token, { deviceId: secondDeviceId });
    expect(rev.status).toBe(200);
    const closed = await ws.closed;
    expect(Date.now() - started).toBeLessThan(5000);
    expect(closed.code).toBe(4401);
    expect(closed.reason).toBe("device_revoked");

    // Unit: a real connection carrying tokenHash is rejected on the next message if the device is revoked.
    const hashRow = t.app.db.query("SELECT token_hash FROM devices WHERE id = ?").get(owner.deviceId) as any;
    const c = fakeConn(sessionId, owner.userId, owner.deviceId, hashRow.token_hash);
    const pingOk = handleStreamMessage(t.app.db, t.cfg, c.conn, JSON.stringify({ type: "ping" }), { now: new Date() });
    expect(pingOk.ok).toBe(true);
    const revSelf = await api(t.app, "POST", "/v1/devices/revoke", owner.token, { deviceId: owner.deviceId });
    expect(revSelf.status).toBe(200);
    const rejected = handleStreamMessage(t.app.db, t.cfg, c.conn, JSON.stringify({ type: "ping" }), { now: new Date() });
    expect(rejected.ok).toBe(false);
    expect(rejected.code).toBe("device_revoked");
    expect(c.closed).toBe(1);
    expect(c.closeCode).toBe(4401);
  } finally {
    await t.stop();
  }
});

test("session expiry/eviction/revocation closes or rejects active WSS and revokes stream/fill grants", async () => {
  const t = makeTestApp({ BROWSER_MAX_SESSIONS: "2" });
  try {
    const owner = await registerUser(t.app, "ws-expiry-owner@example.test");
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id;
    const ws = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${sessionId}/stream`), {
      authorization: `Bearer ${owner.token}`,
    });
    await ws.waitFor((m) => m.type === "ready");
    const grant = createInputGrant(t.app.db, { userId: owner.userId, deviceId: owner.deviceId, sessionId, ttlSeconds: 120 });
    t.app.db.query("UPDATE browser_sessions SET expires_at = '2000-01-01T00:00:00.000Z' WHERE id = ?").run(sessionId);
    // Any message lazily expires the session, revokes grants and closes the socket.
    ws.ws.send(JSON.stringify({ type: "ping" }));
    const expiredMsg = await ws.waitFor((m) => m.type === "error" && m.code === "session_expired");
    expect(expiredMsg.code).toBe("session_expired");
    const closed = await ws.closed;
    expect(closed.code).toBe(4401);
    const grantRow = t.app.db.query("SELECT state FROM browser_input_grants WHERE id = ?").get(grant.id) as any;
    expect(grantRow.state).toBe("revoked");

    // Direct handler rejects input on an inactive session and returns a terminal code.
    const c = fakeConn(sessionId, owner.userId, owner.deviceId);
    const res = handleStreamMessage(t.app.db, t.cfg, c.conn, JSON.stringify({ type: "input", grantId: grant.id }), { now: new Date() });
    expect(res.ok).toBe(false);
    expect(res.code).toBe("session_expired");
    expect(res.close).toBe(true);

    // Eviction (max sessions) closes the evicted session's active stream too.
    const s1 = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const s1id = s1.json.session.id;
    const ws2 = await openWs(wsUrl(t.app.url, `/v1/browser/sessions/${s1id}/stream`), {
      authorization: `Bearer ${owner.token}`,
    });
    await ws2.waitFor((m) => m.type === "ready");
    const s2 = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const s3 = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    expect(s2.status).toBe(201);
    expect(s3.status).toBe(201);
    const closed2 = await ws2.closed;
    expect(closed2.code).toBe(4401);
    expect(closed2.reason).toBe("session_evicted");
  } finally {
    await t.stop();
  }
});

test("takeover, revoke and expiry cancel/block queued and running browser session jobs", async () => {
  let releaseRunning!: () => void;
  let runningStarted!: () => void;
  const runningStartedPromise = new Promise<void>((resolve) => { runningStarted = resolve; });
  const cancelledHostJobs: string[] = [];
  const hostCalls: string[] = [];
  const hostClient = {
    async runJob() {
      return { state: "done", result: {} };
    },
    async cancelJob(jobId: string) {
      cancelledHostJobs.push(jobId);
      releaseRunning?.();
      return { ok: true, cancelled: true };
    },
    async browserSessionJob(input: any) {
      hostCalls.push(input.sessionId);
      runningStarted();
      await new Promise<void>((resolve) => { releaseRunning = resolve; });
      return { ok: true, state: "done", result: { texts: [], lastText: null, screenshots: [], steps: 1 } };
    },
    async pause() { return { ok: true }; },
    async resume() { return { ok: true }; },
  };
  const t = makeTestApp(undefined, { hostClient: hostClient as any });
  try {
    const owner = await registerUser(t.app, "ws-jobs-owner@example.test");
    await allowPolicy(t.app, owner.token);
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id;

    // Running job is aborted/cancelled on takeover (host cancel forwarded via dispatcher).
    const queued = await api(t.app, "POST", "/v1/browser/jobs", owner.token, {
      sessionId,
      actions: [{ type: "text", selector: "body" }],
      dispatch: false,
      idempotencyKey: "hardening-running-job",
    });
    expect(queued.status).toBe(202);
    const jobId = queued.json.job.id;
    const dispatchPromise = t.app.dispatcher.dispatchJob(jobId);
    await runningStartedPromise;
    expect(getJob(t.app.db, jobId)?.state).toBe("running");
    // Takeover requires approval; approve then start takeover.
    const take1 = await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/takeover`, owner.token, {});
    expect(take1.status).toBe(202);
    const approve = await api(t.app, "POST", `/v1/approvals/${take1.json.approvalId}/respond`, owner.token, { decision: "approve" });
    expect(approve.status).toBe(200);
    // A second queued session job must also be cancelled/blocked by takeover.
    const queued2 = enqueueJob(t.app.db, {
      userId: owner.userId,
      kind: "browser",
      idempotencyKey: "hardening-queued-job",
      payload: { sessionId, actions: [{ type: "text" }], site: "https://example.test" },
    });
    const take2 = await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/takeover`, owner.token, {
      grantId: take1.json.approvalId,
      approvedActionHash: take1.json.actionHash,
      ttlSeconds: 30,
    });
    expect(take2.status).toBe(200);
    expect(take2.json.cancelledJobs).toContain(jobId);
    expect(getJob(t.app.db, jobId)?.state).toBe("cancelled");
    expect(getJob(t.app.db, queued2.job.id)?.state).toBe("cancelled");
    expect(cancelledHostJobs).toContain(jobId);
    // New browser jobs for the paused session are denied by the central gate.
    const blocked = await api(t.app, "POST", "/v1/browser/jobs", owner.token, {
      sessionId,
      actions: [{ type: "text" }],
      dispatch: false,
      idempotencyKey: "hardening-blocked-job",
    });
    expect(blocked.status).toBe(403);
    expect(String(blocked.json.error.message)).toContain("killswitch_paused");
    const finished = await dispatchPromise;
    expect(finished?.state).toBe("cancelled");
    await api(t.app, "POST", `/v1/browser/sessions/${sessionId}/release`, owner.token, {});
  } finally {
    releaseRunning?.();
    await t.stop();
  }

  // Revoke cancels queued/running jobs and expiry cancels queued jobs.
  const t2 = makeTestApp();
  try {
    const owner = await registerUser(t2.app, "ws-jobs-revoke@example.test");
    await allowPolicy(t2.app, owner.token);
    const s = await api(t2.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sid = s.json.session.id;
    const job = await api(t2.app, "POST", "/v1/browser/jobs", owner.token, {
      sessionId: sid,
      actions: [{ type: "text" }],
      dispatch: false,
      idempotencyKey: "hardening-revoke-job",
    });
    expect(job.status).toBe(202);
    const del = await api(t2.app, "DELETE", `/v1/browser/sessions/${sid}`, owner.token);
    expect(del.status).toBe(200);
    expect(getJob(t2.app.db, job.json.job.id)?.state).toBe("cancelled");

    const s2 = await api(t2.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sid2 = s2.json.session.id;
    const job2 = enqueueJob(t2.app.db, {
      userId: owner.userId,
      kind: "browser",
      idempotencyKey: "hardening-expiry-job",
      payload: { sessionId: sid2, actions: [{ type: "text" }], site: "https://example.test" },
    });
    t2.app.db.query("UPDATE browser_sessions SET expires_at = '2000-01-01T00:00:00.000Z' WHERE id = ?").run(sid2);
    const expired = await api(t2.app, "GET", `/v1/browser/sessions/${sid2}`, owner.token);
    expect(expired.json.session.status).toBe("expired");
    expect(getJob(t2.app.db, job2.job.id)?.state).toBe("cancelled");
    const noRun = await t2.app.dispatcher.dispatchJob(job2.job.id);
    expect(noRun?.state).toBe("cancelled");
  } finally {
    await t2.stop();
  }
});
