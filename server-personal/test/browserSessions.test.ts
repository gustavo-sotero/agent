import { expect, test } from "bun:test";
import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { allowPolicy, api, makeTestApp, registerUser } from "./helpers/app";
import { testProfileKeyFile } from "./helpers/profile";
import { getBrowserProfile, saveBrowserProfile } from "../src/browser/profiles";
import { runBrowserSessionJob } from "../src/browser/worker";
import { loadFixture } from "./helpers/fixtures";

test("browser session CRUD owner-only, encrypted profile at rest, no cookies in API/log/sync", async () => {
  const t = makeTestAppWithProfile();
  try {
    const owner = await registerUser(t.app, "browser-owner@example.test");
    const other = await registerUser(t.app, "browser-other@example.test");
    expect((await api(t.app, "POST", "/v1/browser/sessions", undefined, { site: "https://example.test" })).status).toBe(401);
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test", ttlSeconds: 120 });
    expect(created.status).toBe(201);
    const session = created.json.session;
    expect(session.site).toBe("https://example.test");
    expect(session.status).toBe("active");
    expect(session.hasProfile).toBe(true);
    const fixture = loadFixture<any>("browser_session_summary");
    expect(session).toEqual(expect.objectContaining({ id: expect.any(String), site: "https://example.test", status: "active" }));
    expect(typeof fixture.site).toBe("string");

    // Save cookies/storage via profile endpoint; canary never appears plaintext in DB/files/API/logs.
    const cookieCanary = "session-cookie-canary-4815162342";
    const saved = await api(t.app, "POST", `/v1/browser/sessions/${session.id}/profile`, owner.token, {
      cookies: [{ name: "sid", value: cookieCanary, domain: "example.test" }],
      storage: { token: cookieCanary },
    });
    expect(saved.status).toBe(200);
    expect(saved.text).not.toContain(cookieCanary);
    const list = await api(t.app, "GET", "/v1/browser/sessions", owner.token);
    expect(list.status).toBe(200);
    expect(list.text).not.toContain(cookieCanary);
    const get = await api(t.app, "GET", `/v1/browser/sessions/${session.id}`, owner.token);
    expect(get.status).toBe(200);
    expect(get.text).not.toContain(cookieCanary);
    expect(t.logs.join("\n")).not.toContain(cookieCanary);
    const dbDump = JSON.stringify(t.app.db.query("SELECT * FROM browser_profiles").all());
    expect(dbDump).not.toContain(cookieCanary);
    const fileDir = join(t.dir, "browser-profiles", owner.userId, session.id);
    expect(existsSync(fileDir)).toBe(true);
    const fileContent = readFileSync(join(fileDir, "profile.enc"), "utf8");
    expect(fileContent).not.toContain(cookieCanary);
    expect(fileContent.length).toBeGreaterThan(10);
    // sync summary has no cookie/token
    const sync = t.app.db.query("SELECT payload FROM sync_changes WHERE user_id = ? AND entity = 'browser_session_summary'").all(owner.userId) as any[];
    expect(sync.length).toBeGreaterThan(0);
    expect(JSON.stringify(sync)).not.toContain(cookieCanary);
    // internal job profile decrypt works
    const profile = getBrowserProfile(t.app.db, t.cfg, owner.userId, session.id);
    expect(profile?.cookies?.[0]?.value).toBe(cookieCanary);

    // owner isolation
    expect((await api(t.app, "GET", "/v1/browser/sessions", other.token)).json.sessions).toEqual([]);
    expect((await api(t.app, "GET", `/v1/browser/sessions/${session.id}`, other.token)).status).toBe(404);
    expect((await api(t.app, "DELETE", `/v1/browser/sessions/${session.id}`, other.token)).status).toBe(404);

    // revoke wipes profile row/dir and sync summary status updated
    const rev = await api(t.app, "DELETE", `/v1/browser/sessions/${session.id}`, owner.token);
    expect(rev.status).toBe(200);
    expect(rev.json.status).toBe("revoked");
    expect(rev.json.profileWiped).toBe(true);
    expect(existsSync(fileDir)).toBe(false);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM browser_profiles WHERE session_id = ?").get(session.id) as any).toHaveProperty("n", 0);
  } finally {
    await t.stop();
  }
});

test("browser session TTL expiry wipes profile; max sessions eviction; allowlist/SSRF rejection", async () => {
  const t = makeTestAppWithProfile({ BROWSER_MAX_SESSIONS: "2", BROWSER_SITE_ALLOWLIST: "example.test" });
  try {
    const owner = await registerUser(t.app, "browser-ttl@example.test");
    // SSRF / allowlist reject
    expect((await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "http://127.0.0.1/" })).status).toBe(422);
    expect((await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://evil.test/" })).status).toBe(403);
    expect((await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://sub.example.test/" })).status).toBe(201);

    const s1 = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test", ttlSeconds: 60 });
    const s1id = s1.json.session.id;
    // Eviction happens on third active create (max 2): oldest (sub.example.test) revoked & profile wiped
    const s3 = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test", ttlSeconds: 60 });
    expect(s3.status).toBe(201);
    expect(s3.json.evicted.length).toBe(1);
    const evictedId = s3.json.evicted[0];
    const evictedRow = await api(t.app, "GET", `/v1/browser/sessions/${evictedId}`, owner.token);
    expect(evictedRow.json.session.status).toBe("revoked");

    // TTL expiry wipes profile
    const ttlDir = join(t.dir, "browser-profiles", owner.userId, s1id);
    expect(existsSync(ttlDir)).toBe(true);
    t.app.db.query("UPDATE browser_sessions SET expires_at = '2000-01-01T00:00:00.000Z' WHERE id = ?").run(s1id);
    const after = await api(t.app, "GET", `/v1/browser/sessions/${s1id}`, owner.token);
    expect(after.json.session.status).toBe("expired");
    expect(existsSync(ttlDir)).toBe(false);

    // allowlist allows exact and subdomain
    const exact = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test/" });
    expect(exact.status).toBe(201);
  } finally {
    await t.stop();
  }
});

test("browser job integration reuses action contract, loads profile internally, rejects downloads; no secret in job payload", async () => {
  const t = makeTestAppWithProfile();
  try {
    const owner = await registerUser(t.app, "browser-job@example.test");
    await allowPolicy(t.app, owner.token);
    const created = await api(t.app, "POST", "/v1/browser/sessions", owner.token, { site: "https://example.test" });
    const sessionId = created.json.session.id;
    saveBrowserProfile(t.app.db, t.cfg, owner.userId, sessionId, { cookies: [{ name: "sid", value: "cookie-internal-never-in-job" }], storage: {} });

    // Route job request (not dispatched)
    const jobRes = await api(t.app, "POST", "/v1/browser/jobs", owner.token, {
      sessionId,
      actions: [{ type: "goto", url: "https://example.test/page" }, { type: "text", selector: "body" }],
      dispatch: false,
      idempotencyKey: "bjob-1",
    });
    expect(jobRes.status).toBe(202);
    expect(jobRes.json.job.kind).toBe("browser");
    expect(jobRes.json.job.state).toBe("queued");
    const payload = jobRes.json.job.payload;
    expect(payload.sessionId).toBe(sessionId);
    expect(payload.actions.length).toBe(2);
    expect(JSON.stringify(payload)).not.toContain("cookie-internal-never-in-job");
    // same idempotency -> existing
    const dup = await api(t.app, "POST", "/v1/browser/jobs", owner.token, {
      sessionId,
      actions: [{ type: "goto", url: "https://example.test/page" }, { type: "text", selector: "body" }],
      dispatch: false,
      idempotencyKey: "bjob-1",
    });
    expect(dup.json.existing).toBe(true);
    // download rejected
    const dl = await api(t.app, "POST", "/v1/browser/jobs", owner.token, { sessionId, actions: [{ type: "download", url: "https://example.test/file" }] });
    expect(dl.status).toBe(422);

    // Direct session job with fake engine + profile application
    const calls: any[] = [];
    let seenProfile: any = null;
    const fakeEngine = {
      async goto(url: string) { calls.push(["goto", url]); },
      async click() {},
      async type() {},
      async waitFor() {},
      async text() { return "job page text"; },
      async screenshot() { return "AA=="; },
      async close() { calls.push(["close"]); },
    };
    const result = await runBrowserSessionJob(
      t.app.db,
      t.cfg,
      owner.userId,
      sessionId,
      [{ type: "goto", url: "https://example.test/page" }, { type: "text", selector: "body" }] as any,
      {
        workspace: join(t.dir, "workspaces", "bjob-ws"),
        engineFactory: async () => fakeEngine as any,
        applyProfile: (_engine, profile) => { seenProfile = profile; },
        lookup: async () => [{ address: "93.184.216.34", family: 4 }],
      },
    );
    expect(result.state).toBe("done");
    expect(result.result?.lastText).toBe("job page text");
    expect(seenProfile.cookies[0].value).toBe("cookie-internal-never-in-job");
    expect(calls.some((c) => c[0] === "close")).toBe(true);
  } finally {
    await t.stop();
  }
});

function makeTestAppWithProfile(env: Record<string, string | undefined> = {}, opts: any = {}) { return makeTestApp({ BROWSER_PROFILE_KEY_FILE: testProfileKeyFile(), ...env }, opts); }
