import { expect, test } from "bun:test";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";
import { loadFixture } from "./helpers/fixtures";
import { base64urlSha256 } from "../src/oauth/pkce";
import { getConnectionAccessTokenForJob, runOAuthConnectionJob } from "../src/oauth/refresh";
import { createConnection } from "../src/oauth/connections";

function oauthEnv() {
  return {
    OAUTH_CLIENT_ID: "client-123",
    OAUTH_CLIENT_SECRET: "client-secret-0123456789",
    OAUTH_AUTHORIZE_URL: "https://provider.example.test/oauth/authorize",
    OAUTH_TOKEN_URL: "https://provider.example.test/oauth/token",
    OAUTH_REVOKE_URL: "https://provider.example.test/oauth/revoke",
    OAUTH_REDIRECT_BASE: "https://agent.example.test/v1/oauth/callback",
  };
}

test("oauth start signed single-use state + PKCE; callback validates state/replay/expiry and encrypts tokens; list masks; job refresh; revoke deletes", async () => {
  const tokenCalls: any[] = [];
  let revokeCalls = 0;
  let failExchange = false;
  let refreshTokenCounter = 0;
  const fakeFetch = (async (url: any, init: any) => {
    const u = String(url);
    if (u.endsWith("/oauth/revoke")) {
      revokeCalls += 1;
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    }
    if (u.endsWith("/oauth/token")) {
      const body = new URLSearchParams(String(init.body));
      tokenCalls.push({ url: u, headers: init.headers, body: Object.fromEntries(body.entries()) });
      if (failExchange) return new Response(JSON.stringify({ error: "invalid_grant" }), { status: 400 });
      if (body.get("grant_type") === "refresh_token") {
        refreshTokenCounter += 1;
        return new Response(JSON.stringify({ access_token: `refreshed-access-${refreshTokenCounter}`, refresh_token: "refresh-2", expires_in: 3600, token_type: "Bearer" }), { status: 200 });
      }
      return new Response(
        JSON.stringify({
          access_token: "access-token-canary-987654321",
          refresh_token: "refresh-token-canary-123456789",
          expires_in: 30,
          scope: "read write",
          token_type: "Bearer",
          account_id: "acct-1",
        }),
        { status: 200 },
      );
    }
    return new Response("not found", { status: 404 });
  }) as any;
  const t = makeTestApp(oauthEnv(), { deps: { oauthFetchImpl: fakeFetch } });
  try {
    const owner = await registerUser(t.app, "oauth-owner@example.test");
    const other = await registerUser(t.app, "oauth-other@example.test");
    const start = await api(t.app, "POST", "/v1/oauth/connections/start", owner.token, { provider: "example", scopes: ["read", "write"] });
    expect(start.status).toBe(200);
    const authUrl = new URL(start.json.url);
    expect(authUrl.origin + authUrl.pathname).toBe("https://provider.example.test/oauth/authorize");
    expect(authUrl.searchParams.get("client_id")).toBe("client-123");
    expect(authUrl.searchParams.get("response_type")).toBe("code");
    expect(authUrl.searchParams.get("redirect_uri")).toBe("https://agent.example.test/v1/oauth/callback");
    expect(authUrl.searchParams.get("scope")).toBe("read write");
    expect(authUrl.searchParams.get("code_challenge_method")).toBe("S256");
    const challenge = authUrl.searchParams.get("code_challenge")!;
    const state = authUrl.searchParams.get("state")!;
    expect(state.length).toBeGreaterThan(20);
    // state stored hashed only; verifier encrypted
    const stateRow = t.app.db.query("SELECT * FROM oauth_states WHERE user_id = ?").get(owner.userId) as any;
    expect(stateRow.state_hash).not.toBe(state);
    expect(stateRow.used_at).toBeNull();
    expect(stateRow.verifier_ciphertext).not.toContain("canary");

    // wrong state rejected
    const bad = await api(t.app, "GET", `/v1/oauth/callback?state=tampered.state&code=abc`);
    expect(bad.status).toBe(400);
    // valid callback exchanges code over HTTPS with PKCE verifier
    const cb = await api(t.app, "GET", `/v1/oauth/callback?state=${encodeURIComponent(state)}&code=code-canary-123`);
    expect(cb.status).toBe(200);
    expect(cb.json.connection.tokenMasked).toBe("***");
    expect(cb.text).not.toContain("access-token-canary-987654321");
    expect(cb.text).not.toContain("refresh-token-canary-123456789");
    expect(tokenCalls.length).toBe(1);
    expect(new URL(tokenCalls[0].url).protocol).toBe("https:");
    expect(tokenCalls[0].body.grant_type).toBe("authorization_code");
    expect(tokenCalls[0].body.code).toBe("code-canary-123");
    expect(tokenCalls[0].body.client_id).toBe("client-123");
    expect(tokenCalls[0].body.client_secret).toBe("client-secret-0123456789");
    expect(base64urlSha256(tokenCalls[0].body.code_verifier)).toBe(challenge);
    // replay state rejected
    const replay = await api(t.app, "GET", `/v1/oauth/callback?state=${encodeURIComponent(state)}&code=code-canary-123`);
    expect([409, 410]).toContain(replay.status);
    // encrypted at rest, not in logs
    const connRow = t.app.db.query("SELECT * FROM connections WHERE user_id = ?").get(owner.userId) as any;
    expect(connRow.access_ciphertext).not.toContain("access-token-canary-987654321");
    expect(connRow.refresh_ciphertext).not.toContain("refresh-token-canary-123456789");
    expect(t.logs.join("\n")).not.toContain("access-token-canary-987654321");
    expect(t.logs.join("\n")).not.toContain("code-canary-123");
    expect(t.logs.join("\n")).not.toContain("refresh-token-canary-123456789");
    // list masks and isolates
    const list = await api(t.app, "GET", "/v1/connections", owner.token);
    expect(list.status).toBe(200);
    expect(list.json.connections.length).toBe(1);
    expect(list.json.connections[0].tokenMasked).toBe("***");
    expect(list.text).not.toContain("access-token-canary");
    expect(list.text).not.toContain(connRow.access_ciphertext);
    expect((await api(t.app, "GET", "/v1/connections", other.token)).json.connections).toEqual([]);
    expect((await api(t.app, "DELETE", `/v1/connections/${connRow.id}`, other.token)).status).toBe(404);

    // expiry state rejected
    const start2 = await api(t.app, "POST", "/v1/oauth/connections/start", owner.token, { provider: "example", scopes: ["read"] });
    const state2 = new URL(start2.json.url).searchParams.get("state")!;
    t.app.db.query("UPDATE oauth_states SET expires_at = '2000-01-01T00:00:00.000Z' WHERE user_id = ? AND used_at IS NULL").run(owner.userId);
    const expired = await api(t.app, "GET", `/v1/oauth/callback?state=${encodeURIComponent(state2)}&code=x`);
    expect(expired.status).toBe(410);

    // provider error mapping does not create connection
    const start3 = await api(t.app, "POST", "/v1/oauth/connections/start", owner.token, { provider: "example", scopes: ["read"] });
    const state3 = new URL(start3.json.url).searchParams.get("state")!;
    failExchange = true;
    const failed = await api(t.app, "GET", `/v1/oauth/callback?state=${encodeURIComponent(state3)}&code=x`);
    expect(failed.status).toBe(502);
    expect(failed.json.error.code).toBe("oauth_token_exchange_failed");
    failExchange = false;
    // State is single-use and is consumed before the exchange: a transient failure burns it
    // (user starts a new connection) instead of allowing replay of the same callback.
    const replayAfterFailure = await api(t.app, "GET", `/v1/oauth/callback?state=${encodeURIComponent(state3)}&code=x`);
    expect([409, 410]).toContain(replayAfterFailure.status);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM connections").get() as any).toHaveProperty("n", 1);

    // transparent job-only refresh: connection expires_at past -> refresh via fake
    t.app.db.query("UPDATE connections SET expires_at = '2000-01-01T00:00:00.000Z' WHERE id = ?").run(connRow.id);
    const token = await getConnectionAccessTokenForJob(t.app.db, t.cfg, owner.userId, connRow.id, { fetchImpl: fakeFetch });
    expect(token).toBe("refreshed-access-1");
    const refreshCall = tokenCalls.find((c) => c.body.grant_type === "refresh_token");
    expect(refreshCall).toBeTruthy();
    expect(refreshCall.body.refresh_token).toBe("refresh-token-canary-123456789");
    expect((await api(t.app, "GET", "/v1/connections", owner.token)).text).not.toContain("refreshed-access-1");

    // revoke calls provider fake and deletes local; second delete 404
    const rev = await api(t.app, "DELETE", `/v1/connections/${connRow.id}`, owner.token);
    expect(rev.status).toBe(200);
    expect(rev.json.revoked).toBe(true);
    expect(rev.json.providerRevoked).toBe(true);
    expect(revokeCalls).toBe(1);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM connections WHERE id = ?").get(connRow.id) as any).toHaveProperty("n", 0);
    expect((await api(t.app, "DELETE", `/v1/connections/${connRow.id}`, owner.token)).status).toBe(404);
    // fixture contract fields
    const fixture = loadFixture<any>("oauth_callback");
    expect(fixture.state).toBeTruthy();
    expect(fixture.pkceVerifier).toBeUndefined();
  } finally {
    await t.stop();
  }
});

test("OAuth job helpers are library-only, policy-gated, and never return or log tokens", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "oauth-library@example.test");
    const conn = createConnection(t.app.db, t.cfg, owner.userId, {
      provider: "example",
      accessToken: "oauth-library-access-canary-12345",
      scopes: ["read"],
    });
    let seenToken = "";
    const blocked = await runOAuthConnectionJob(t.app.db, t.cfg, owner.userId, conn.id, async (token) => {
      seenToken = token;
      return "should-not-run";
    });
    expect(blocked.ok).toBe(false);
    expect((blocked as any).approvalRequired).toBe(true);
    expect(seenToken).toBe("");

    await allowPolicy(t.app, owner.token);
    const allowed = await runOAuthConnectionJob(t.app.db, t.cfg, owner.userId, conn.id, async (token) => {
      seenToken = token;
      return "connector-result";
    });
    expect(allowed.ok).toBe(true);
    expect((allowed as any).result).toBe("connector-result");
    expect(seenToken).toBe("oauth-library-access-canary-12345");
    expect(JSON.stringify(allowed)).not.toContain("oauth-library-access-canary-12345");
    expect(t.logs.join("\n")).not.toContain("oauth-library-access-canary-12345");
    expect(JSON.stringify(t.app.db.query("SELECT * FROM audit").all())).not.toContain("oauth-library-access-canary-12345");
    // No HTTP route exposes the token or token helpers.
    const list = await api(t.app, "GET", "/v1/connections", owner.token);
    expect(list.status).toBe(200);
    expect(list.text).not.toContain("oauth-library-access-canary-12345");
  } finally {
    await t.stop();
  }
});

test("oauth start fails closed without provider config", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "oauth-unconf@example.test");
    const res = await api(t.app, "POST", "/v1/oauth/connections/start", owner.token, { provider: "example", scopes: ["read"] });
    expect(res.status).toBe(503);
    expect(res.json.error.code).toBe("oauth_not_configured");
  } finally {
    await t.stop();
  }
});
