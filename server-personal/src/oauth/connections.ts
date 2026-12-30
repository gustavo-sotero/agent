import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { cryptoSecretFor, encryptString } from "../security/crypto";
import { consumeOAuthState, createOAuthStart, getOAuthProviderConfig } from "./state";
import { pinnedFetch } from "../net/pinnedFetch";

export interface ConnectionView {
  id: string;
  provider: string;
  label: string | null;
  scopes: string[];
  status: string;
  expiresAt: string | null;
  tokenMasked: string;
  providerAccountId: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface ConnectionRow {
  id: string;
  user_id: string;
  provider: string;
  label: string | null;
  scopes_json: string;
  token_ciphertext?: string;
  access_ciphertext: string | null;
  refresh_ciphertext: string | null;
  token_nonce: string | null;
  token_type: string | null;
  expires_at: string | null;
  status: string;
  provider_account_id: string | null;
  last_refreshed_at: string | null;
  created_at: string;
  updated_at: string;
}

function parseScopes(text: string | null): string[] {
  if (!text) return [];
  try {
    const parsed = JSON.parse(text);
    return Array.isArray(parsed) ? parsed.map(String) : typeof parsed === "string" ? parsed.split(/\s+/).filter(Boolean) : [];
  } catch {
    return text.split(/\s+/).filter(Boolean);
  }
}

export function connectionView(row: any): ConnectionView {
  return {
    id: row.id,
    provider: row.provider,
    label: row.label ?? null,
    scopes: parseScopes(row.scopes_json),
    status: row.status,
    expiresAt: row.expires_at ?? null,
    tokenMasked: "***",
    providerAccountId: row.provider_account_id ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function getConnectionRow(db: Database, userId: string, id: string): ConnectionRow | null {
  return (db.query("SELECT * FROM connections WHERE id = ? AND user_id = ?").get(id, userId) as ConnectionRow | null) ?? null;
}

export function listConnections(db: Database, userId: string): ConnectionView[] {
  return (db.query("SELECT * FROM connections WHERE user_id = ? ORDER BY created_at DESC, id DESC").all(userId) as any[]).map(connectionView);
}

export interface StoreConnectionInput {
  provider: string;
  label?: string | null;
  scopes?: string[] | string;
  accessToken: string;
  refreshToken?: string | null;
  tokenType?: string | null;
  expiresIn?: number | null;
  expiresAt?: string | null;
  providerAccountId?: string | null;
}

export function createConnection(
  db: Database,
  config: Config,
  userId: string,
  input: StoreConnectionInput,
  opts: { now?: Date; metrics?: Metrics } = {},
): ConnectionView {
  const now = opts.now ?? new Date();
  const ts = now.toISOString();
  const secret = cryptoSecretFor(config, "oauth-connection");
  const accessCipher = encryptString(input.accessToken, secret, "oauth-connection");
  const refreshCipher = input.refreshToken ? encryptString(input.refreshToken, secret, "oauth-connection") : null;
  let expiresAt = input.expiresAt ?? null;
  if (!expiresAt && typeof input.expiresIn === "number" && Number.isFinite(input.expiresIn)) {
    expiresAt = new Date(now.getTime() + input.expiresIn * 1000).toISOString();
  }
  const scopes = Array.isArray(input.scopes)
    ? input.scopes
    : typeof input.scopes === "string"
      ? input.scopes.split(/\s+/).filter(Boolean)
      : [];
  const id = newId("conn");
  db.query(
    `INSERT INTO connections (id, user_id, provider, label, scopes_json, access_ciphertext, refresh_ciphertext, token_nonce, token_type, expires_at,
       status, provider_account_id, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'connected', ?, ?, ?)`,
  ).run(
    id,
    userId,
    input.provider,
    input.label ?? null,
    JSON.stringify(scopes),
    accessCipher,
    refreshCipher,
    "server-encrypted",
    input.tokenType ?? "Bearer",
    expiresAt,
    input.providerAccountId ?? null,
    ts,
    ts,
  );
  Audit.record(db, { userId, event: "oauth.connected", target: id, meta: { provider: input.provider, scopes: scopes.length } }, now);
  opts.metrics?.inc("oauth_connections_total", { provider: input.provider });
  return connectionView(db.query("SELECT * FROM connections WHERE id = ?").get(id));
}

export interface CallbackDeps {
  now?: Date;
  fetchImpl?: typeof fetch;
  metrics?: Metrics;
  timeoutMs?: number;
}

export async function completeOAuthCallback(
  db: Database,
  config: Config,
  query: { state?: string | null; code?: string | null; error?: string | null; error_description?: string | null },
  deps: CallbackDeps = {},
): Promise<{ ok: true; connection: ConnectionView }> {
  const now = deps.now ?? new Date();
  if (typeof query.state !== "string" || !query.state.trim()) throw new HttpError(400, "invalid_state", "OAuth state is required");
  if (query.error) {
    throw new HttpError(400, "oauth_provider_error", `OAuth provider returned an error: ${String(query.error).slice(0, 64)}`);
  }
  if (typeof query.code !== "string" || !query.code.trim()) throw new HttpError(422, "validation_error", "OAuth authorization code is required");
  const consumed = consumeOAuthState(db, config, query.state.trim(), now);
  const row = consumed.row;
  const providerConfig = getOAuthProviderConfig(config, row.provider);
  const tokenUrl = new URL(providerConfig.tokenUrl);
  if (tokenUrl.protocol !== "https:" && tokenUrl.hostname !== "127.0.0.1" && tokenUrl.hostname !== "localhost") {
    throw new HttpError(503, "oauth_not_configured", "OAuth token endpoint must use HTTPS");
  }
  const form = new URLSearchParams();
  form.set("grant_type", "authorization_code");
  form.set("code", query.code.trim());
  form.set("redirect_uri", row.redirect_uri);
  form.set("client_id", providerConfig.clientId);
  form.set("client_secret", providerConfig.clientSecret);
  form.set("code_verifier", consumed.verifier);
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), Math.max(1, deps.timeoutMs ?? 15_000));
  let res: Response;
  try {
    res = await (deps.fetchImpl ?? pinnedFetch)(tokenUrl.toString(), {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded", accept: "application/json" },
      body: form.toString(),
      signal: controller.signal,
    });
  } catch (err) {
    clearTimeout(timer);
    Audit.record(db, { userId: row.user_id, event: "oauth.token_exchange_failed", target: row.provider, meta: { reason: "network_error" } }, now);
    deps.metrics?.inc("oauth_token_exchange_failed_total", { provider: row.provider });
    throw new HttpError(502, "oauth_token_exchange_failed", "OAuth token exchange failed");
  }
  clearTimeout(timer);
  let body: any = null;
  try {
    body = await res.json();
  } catch {
    body = null;
  }
  if (!res.ok) {
    const providerError = typeof body?.error === "string" ? body.error.slice(0, 64) : `http_${res.status}`;
    Audit.record(db, { userId: row.user_id, event: "oauth.token_exchange_failed", target: row.provider, meta: { status: res.status, error: providerError } }, now);
    deps.metrics?.inc("oauth_token_exchange_failed_total", { provider: row.provider });
    throw new HttpError(502, "oauth_token_exchange_failed", `OAuth token exchange failed (${providerError})`);
  }
  const accessToken = body?.access_token;
  if (typeof accessToken !== "string" || !accessToken) {
    throw new HttpError(502, "oauth_invalid_response", "OAuth provider returned no access token");
  }
  const refreshToken = typeof body?.refresh_token === "string" ? body.refresh_token : null;
  const expiresIn = typeof body?.expires_in === "number" && Number.isFinite(body.expires_in) ? body.expires_in : typeof body?.expires_in === "string" ? Number(body.expires_in) : null;
  const scopes = typeof body?.scope === "string" ? body.scope : parseScopes(row.scopes_json);
  const connection = createConnection(
    db,
    config,
    row.user_id,
    {
      provider: row.provider,
      label: typeof body?.account_label === "string" ? body.account_label : providerConfig.provider,
      scopes,
      accessToken,
      refreshToken,
      tokenType: typeof body?.token_type === "string" ? body.token_type : "Bearer",
      expiresIn: expiresIn && Number.isFinite(expiresIn) ? expiresIn : null,
      providerAccountId: typeof body?.account_id === "string" ? body.account_id : typeof body?.sub === "string" ? body.sub : null,
    },
    { now, metrics: deps.metrics },
  );
  deps.metrics?.inc("oauth_callbacks_completed_total", { provider: row.provider });
  return { ok: true, connection };
}

export { createOAuthStart };

export interface RevokeOptions {
  now?: Date;
  fetchImpl?: typeof fetch;
  metrics?: Metrics;
  timeoutMs?: number;
}

export async function revokeConnection(
  db: Database,
  config: Config,
  userId: string,
  id: string,
  opts: RevokeOptions = {},
): Promise<{ ok: true; id: string; revoked: true; providerRevoked: boolean }> {
  const now = opts.now ?? new Date();
  const row = getConnectionRow(db, userId, id);
  if (!row) throw new HttpError(404, "connection_not_found", "Connection not found");
  let providerRevoked = false;
  const providerConfig = (() => {
    try {
      return getOAuthProviderConfig(config, row.provider);
    } catch {
      return null;
    }
  })();
  if (providerConfig?.revokeUrl) {
    try {
      const { decryptString } = require("../security/crypto");
      const access = row.access_ciphertext
        ? decryptString(row.access_ciphertext, cryptoSecretFor(config, "oauth-connection"), "oauth-connection")
        : "";
      const form = new URLSearchParams();
      form.set("token", access);
      form.set("client_id", providerConfig.clientId);
      form.set("client_secret", providerConfig.clientSecret);
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), Math.max(1, opts.timeoutMs ?? 10_000));
      let res: Response;
      try {
        res = await (opts.fetchImpl ?? pinnedFetch)(providerConfig.revokeUrl, {
          method: "POST",
          headers: { "content-type": "application/x-www-form-urlencoded" },
          body: form.toString(),
          signal: controller.signal,
        });
      } finally {
        clearTimeout(timer);
      }
      providerRevoked = res.ok;
    } catch {
      providerRevoked = false;
    }
  }
  db.query("DELETE FROM connections WHERE id = ? AND user_id = ?").run(id, userId);
  Audit.record(db, { userId, event: "oauth.revoked", target: id, meta: { provider: row.provider, providerRevoked } }, now);
  opts.metrics?.inc("oauth_revocations_total", { provider: row.provider });
  return { ok: true, id, revoked: true, providerRevoked };
}
