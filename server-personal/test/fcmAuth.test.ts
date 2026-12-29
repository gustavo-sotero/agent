import { expect, test } from "bun:test";
import { createVerify } from "node:crypto";
import {
  createServiceAccountTokenProvider,
  decodeServiceAccountPrivateKey,
  FcmAuthError,
  parseServiceAccount,
} from "../src/fcm/auth";
import { serviceAccountJson, testRsaKey, testWeakRsaPrivateKeyPem } from "./helpers/fcm";

test("service account token exchange times out as fcm_auth_failed and clears the pending promise", async () => {
  const account = parseServiceAccount(serviceAccountJson());
  let calls = 0;
  const fetchImpl = (() => {
    calls += 1;
    if (calls === 1) return new Promise<Response>(() => {});
    return Promise.resolve(new Response(JSON.stringify({ access_token: "recovered-token", expires_in: 3600 }), {
      status: 200,
      headers: { "content-type": "application/json" },
    }));
  }) as unknown as typeof fetch;
  const provider = createServiceAccountTokenProvider(account, { fetchImpl, timeoutMs: 30 });
  const started = Date.now();
  let error: unknown;
  try {
    await provider.getAccessToken(1_700_000_000_000);
  } catch (err) {
    error = err;
  }
  expect(error).toBeInstanceOf(FcmAuthError);
  expect((error as FcmAuthError).code).toBe("fcm_auth_failed");
  expect(Date.now() - started).toBeLessThan(1000);
  expect(await provider.getAccessToken(1_700_000_000_000)).toBe("recovered-token");
});

test("parseServiceAccount validates required fields and rejects malformed or weak keys without leaking key material", () => {
  const account = parseServiceAccount(serviceAccountJson());
  expect(account.client_email).toBe("agent-push@example-project.iam.gserviceaccount.com");
  expect(account.project_id).toBe("example-project");
  expect(decodeServiceAccountPrivateKey(account.private_key).length).toBeGreaterThan(1000);

  for (const raw of [
    "not json",
    "[]",
    JSON.stringify({ private_key: account.private_key, project_id: "p" }),
    JSON.stringify({ client_email: "a@b.test", private_key: account.private_key }),
    JSON.stringify({ client_email: "not-an-email", private_key: account.private_key, project_id: "p" }),
    JSON.stringify({ client_email: "a@b.test", private_key: "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----", project_id: "p" }),
  ]) {
    expect(() => parseServiceAccount(raw)).toThrow();
  }

  const weakKey = testWeakRsaPrivateKeyPem();
  let weakError = "";
  try {
    parseServiceAccount(serviceAccountJson({ private_key: weakKey }));
  } catch (err) {
    weakError = err instanceof Error ? err.message : String(err);
  }
  expect(weakError).toContain("at least 2048");
  expect(weakError).not.toContain("BEGIN PRIVATE KEY");
  expect(weakError).not.toContain(weakKey.slice(40, 80));
});

test("service account token provider signs an RS256 JWT and caches until 60s before expiry", async () => {
  const account = parseServiceAccount(serviceAccountJson());
  const calls: Array<{ url: string; init: any; form: URLSearchParams }> = [];
  let tokenCounter = 0;
  const fetchImpl = (async (url: any, init: any) => {
    const form = new URLSearchParams(String(init.body));
    calls.push({ url: String(url), init, form });
    tokenCounter += 1;
    return new Response(JSON.stringify({ access_token: `oauth-token-${tokenCounter}`, expires_in: 3600, token_type: "Bearer" }), {
      status: 200,
      headers: { "content-type": "application/json" },
    });
  }) as typeof fetch;

  const tokenUrl = "https://oauth.fake.test/token";
  const provider = createServiceAccountTokenProvider(account, { fetchImpl, tokenUrl });
  const startMs = 1_700_000_000_000;
  expect(await provider.getAccessToken(startMs)).toBe("oauth-token-1");
  expect(calls.length).toBe(1);
  expect(calls[0].url).toBe(tokenUrl);
  expect(calls[0].init.method).toBe("POST");
  expect(calls[0].init.headers["content-type"]).toBe("application/x-www-form-urlencoded");
  expect(calls[0].form.get("grant_type")).toBe("urn:ietf:params:oauth:grant-type:jwt-bearer");
  const assertion = calls[0].form.get("assertion")!;
  const [headerB64, payloadB64, sigB64] = assertion.split(".");
  const header = JSON.parse(Buffer.from(headerB64, "base64url").toString("utf8"));
  const payload = JSON.parse(Buffer.from(payloadB64, "base64url").toString("utf8"));
  expect(header).toEqual({ alg: "RS256", typ: "JWT" });
  expect(payload).toEqual({
    iss: account.client_email,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: tokenUrl,
    iat: Math.floor(startMs / 1000),
    exp: Math.floor(startMs / 1000) + 3600,
  });
  const verifier = createVerify("RSA-SHA256");
  verifier.update(`${headerB64}.${payloadB64}`);
  verifier.end();
  expect(verifier.verify(testRsaKey().publicKeyPem, Buffer.from(sigB64, "base64url"))).toBe(true);

  // Cached until the 60-second refresh skew boundary.
  expect(await provider.getAccessToken(startMs + 3_539_999)).toBe("oauth-token-1");
  expect(calls.length).toBe(1);
  expect(await provider.getAccessToken(startMs + 3_540_000)).toBe("oauth-token-2");
  expect(calls.length).toBe(2);
  expect(await provider.getAccessToken(startMs + 3_540_001)).toBe("oauth-token-2");
  expect(calls.length).toBe(2);
});

test("token exchange failures map to typed fcm_auth_failed without secrets", async () => {
  const account = parseServiceAccount(serviceAccountJson());
  const cases: Array<typeof fetch> = [
    (async () => {
      throw new Error("network down with-canary-secret-value");
    }) as any,
    (async () => new Response("nope", { status: 500 })) as any,
    (async () => new Response("not json", { status: 200 })) as any,
    (async () => new Response(JSON.stringify({ access_token: "", expires_in: 3600 }), { status: 200 })) as any,
    (async () => new Response(JSON.stringify({ access_token: "tok", expires_in: 0 }), { status: 200 })) as any,
  ];
  for (const fetchImpl of cases) {
    const provider = createServiceAccountTokenProvider(account, { fetchImpl });
    let caught: unknown;
    try {
      await provider.getAccessToken(Date.now());
    } catch (err) {
      caught = err;
    }
    expect(caught).toBeInstanceOf(FcmAuthError);
    expect((caught as FcmAuthError).code).toBe("fcm_auth_failed");
    expect(String(caught)).not.toContain("canary-secret-value");
    expect(String(caught)).not.toContain(account.private_key.slice(30, 70));
  }
});
