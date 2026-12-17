import type { Database } from "bun:sqlite";
import { createHmac } from "node:crypto";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { constantTimeEqual, newId, randomToken, sha256Hex } from "../shared/ids";
import { withTransaction } from "../db/Db";
import { cryptoSecretFor, decryptString, encryptString } from "../security/crypto";

export const OAUTH_STATE_TTL_SECONDS = 600;

export interface OAuthProviderConfig {
  provider: string;
  clientId: string;
  clientSecret: string;
  authorizeUrl: string;
  tokenUrl: string;
  revokeUrl?: string;
  redirectUri: string;
}

function asHttpsUrl(value: string | undefined, name: string): string | undefined {
  if (!value || !value.trim()) return undefined;
  let url: URL;
  try {
    url = new URL(value.trim());
  } catch {
    throw new HttpError(503, "oauth_not_configured", `${name} is not a valid URL`);
  }
  if (url.protocol !== "https:" && url.hostname !== "127.0.0.1" && url.hostname !== "localhost") {
    throw new HttpError(503, "oauth_not_configured", `${name} must use HTTPS`);
  }
  return url.toString();
}

export function getOAuthProviderConfig(config: Config, providerRaw: string): OAuthProviderConfig {
  const provider = String(providerRaw ?? "").trim().toLowerCase();
  if (!/^[a-z0-9_-]{1,64}$/.test(provider)) throw new HttpError(422, "validation_error", "provider is invalid");
  const specific = config.oauthProviders?.[provider] ?? {};
  const clientId = specific.clientId ?? config.oauthClientId;
  const clientSecret = specific.clientSecret ?? config.oauthClientSecret;
  const authorizeUrl = asHttpsUrl(specific.authorizeUrl ?? config.oauthAuthorizeUrl, "OAuth authorize URL");
  const tokenUrl = asHttpsUrl(specific.tokenUrl ?? config.oauthTokenUrl, "OAuth token URL");
  const revokeUrl = asHttpsUrl(specific.revokeUrl ?? config.oauthRevokeUrl, "OAuth revoke URL");
  if (!clientId || !clientSecret || !authorizeUrl || !tokenUrl) {
    throw new HttpError(503, "oauth_not_configured", "OAuth provider client configuration is incomplete (OAUTH_CLIENT_ID/SECRET and URLs)");
  }
  let redirectUri: string;
  const base = config.oauthRedirectBase?.trim();
  if (base) {
    redirectUri = /\/v1\/oauth\/callback$/.test(base) ? base : `${base.replace(/\/+$/, "")}/v1/oauth/callback`;
  } else {
    redirectUri = `${config.publicUrl.replace(/\/+$/, "")}/v1/oauth/callback`;
  }
  return { provider, clientId, clientSecret, authorizeUrl, tokenUrl, revokeUrl, redirectUri };
}

export interface SignedStatePayload {
  nonce: string;
  userId: string;
  provider: string;
  redirectUri: string;
  stateId: string;
  expiresAt: string;
}

function stateKey(config: Config): string {
  return `${config.approvalHmacKey}:oauth-state-v1`;
}

export function signOAuthState(payload: SignedStatePayload, config: Config): string {
  const body = Buffer.from(JSON.stringify(payload), "utf8").toString("base64url");
  const sig = createHmac("sha256", stateKey(config)).update(body, "utf8").digest("base64url");
  return `${body}.${sig}`;
}

export function verifySignedOAuthState(state: string, config: Config): SignedStatePayload {
  if (typeof state !== "string" || state.length < 16 || state.length > 4096) {
    throw new HttpError(400, "invalid_state", "OAuth state is invalid");
  }
  const parts = state.split(".");
  if (parts.length !== 2) throw new HttpError(400, "invalid_state", "OAuth state is invalid");
  const expected = createHmac("sha256", stateKey(config)).update(parts[0], "utf8").digest("base64url");
  if (!constantTimeEqual(expected, parts[1])) throw new HttpError(400, "invalid_state", "OAuth state signature is invalid");
  let payload: SignedStatePayload;
  try {
    payload = JSON.parse(Buffer.from(parts[0], "base64url").toString("utf8"));
  } catch {
    throw new HttpError(400, "invalid_state", "OAuth state payload is invalid");
  }
  if (!payload || typeof payload !== "object" || typeof payload.userId !== "string" || typeof payload.stateId !== "string") {
    throw new HttpError(400, "invalid_state", "OAuth state payload is invalid");
  }
  return payload;
}

export function createOAuthStart(
  db: Database,
  config: Config,
  userId: string,
  input: { provider?: unknown; scopes?: unknown },
  opts: { now?: Date; metrics?: any } = {},
): { provider: string; state: string; authorizationUrl: string; url: string; expiresAt: string; scopes: string[] } {
  const now = opts.now ?? new Date();
  if (!input || typeof input !== "object") throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  if (typeof input.provider !== "string" || !input.provider.trim()) throw new HttpError(422, "validation_error", "provider is required");
  const providerConfig = getOAuthProviderConfig(config, input.provider);
  let scopes: string[] = [];
  if (input.scopes !== undefined) {
    if (!Array.isArray(input.scopes) || input.scopes.some((s) => typeof s !== "string" || s.length > 128)) {
      throw new HttpError(422, "validation_error", "scopes must be an array of strings");
    }
    scopes = [...new Set(input.scopes.map((s: string) => s.trim()).filter(Boolean))];
  }
  if (scopes.length === 0) scopes = ["read"];
  const { generatePkce } = require("./pkce");
  const pkce = generatePkce();
  const stateId = newId("ost");
  const expiresAt = new Date(now.getTime() + OAUTH_STATE_TTL_SECONDS * 1000).toISOString();
  const payload: SignedStatePayload = {
    nonce: randomToken(16),
    userId,
    provider: providerConfig.provider,
    redirectUri: providerConfig.redirectUri,
    stateId,
    expiresAt,
  };
  const state = signOAuthState(payload, config);
  const stateHash = sha256Hex(state);
  const verifierCipher = encryptString(pkce.verifier, cryptoSecretFor(config, "oauth-state"), "oauth-state");
  db.query(
    `INSERT INTO oauth_states (id, user_id, provider, state_hash, verifier_ciphertext, redirect_uri, scopes_json, expires_at, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  ).run(stateId, userId, providerConfig.provider, stateHash, verifierCipher, providerConfig.redirectUri, JSON.stringify(scopes), expiresAt, now.toISOString());
  const url = new URL(providerConfig.authorizeUrl);
  url.searchParams.set("response_type", "code");
  url.searchParams.set("client_id", providerConfig.clientId);
  url.searchParams.set("redirect_uri", providerConfig.redirectUri);
  url.searchParams.set("scope", scopes.join(" "));
  url.searchParams.set("state", state);
  url.searchParams.set("code_challenge", pkce.challenge);
  url.searchParams.set("code_challenge_method", pkce.method);
  const { Audit } = require("../observability/audit");
  Audit.record(db, { userId, event: "oauth.start", target: stateId, meta: { provider: providerConfig.provider, scopes: scopes.length } }, now);
  opts.metrics?.inc("oauth_starts_total", { provider: providerConfig.provider });
  return { provider: providerConfig.provider, state, authorizationUrl: url.toString(), url: url.toString(), expiresAt, scopes };
}

export function consumeOAuthState(
  db: Database,
  config: Config,
  state: string,
  now: Date = new Date(),
): { row: any; verifier: string; payload: SignedStatePayload } {
  const payload = verifySignedOAuthState(state, config);
  if (now.getTime() >= Date.parse(payload.expiresAt)) {
    throw new HttpError(410, "state_expired", "OAuth state has expired");
  }
  const stateHash = sha256Hex(state);
  return withTransaction(db, () => {
    const row = db.query("SELECT * FROM oauth_states WHERE state_hash = ?").get(stateHash) as any;
    if (!row) throw new HttpError(400, "invalid_state", "OAuth state is unknown or invalid");
    if (row.user_id !== payload.userId || row.id !== payload.stateId) throw new HttpError(400, "invalid_state", "OAuth state binding mismatch");
    if (row.used_at) throw new HttpError(409, "state_reused", "OAuth state has already been used");
    if (now.getTime() >= Date.parse(row.expires_at)) throw new HttpError(410, "state_expired", "OAuth state has expired");
    const res = db.query("UPDATE oauth_states SET used_at = ? WHERE id = ? AND used_at IS NULL").run(now.toISOString(), row.id);
    if (res.changes !== 1) throw new HttpError(409, "state_reused", "OAuth state has already been used");
    let verifier: string;
    try {
      verifier = decryptString(row.verifier_ciphertext, cryptoSecretFor(config, "oauth-state"), "oauth-state");
    } catch {
      throw new HttpError(500, "state_corrupt", "OAuth state verifier could not be read");
    }
    return { row, verifier, payload };
  });
}
