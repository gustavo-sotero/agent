import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { cryptoSecretFor, decryptString, encryptString } from "../security/crypto";
import { gateEffect, requireGrant, type GateDeps } from "../policy/gate";
import { getConnectionRow } from "./connections";
import { getOAuthProviderConfig } from "./state";
import { pinnedFetch } from "../net/pinnedFetch";

export interface RefreshDeps {
  now?: Date;
  fetchImpl?: typeof fetch;
  metrics?: Metrics;
  timeoutMs?: number;
}

/** Refreshes an expired access token server-side; tokens are never returned to API/model/log. */
export async function refreshOAuthConnection(
  db: Database,
  config: Config,
  userId: string,
  connectionId: string,
  deps: RefreshDeps = {},
): Promise<{ refreshed: boolean; expiresAt: string | null }> {
  const now = deps.now ?? new Date();
  const row = getConnectionRow(db, userId, connectionId);
  if (!row) throw new HttpError(404, "connection_not_found", "Connection not found");
  if (!row.refresh_ciphertext) return { refreshed: false, expiresAt: row.expires_at ?? null };
  const providerConfig = getOAuthProviderConfig(config, row.provider);
  const secret = cryptoSecretFor(config, "oauth-connection");
  let refreshToken: string;
  try {
    refreshToken = decryptString(row.refresh_ciphertext, secret, "oauth-connection");
  } catch {
    throw new HttpError(500, "connection_corrupt", "OAuth connection credentials could not be read");
  }
  const form = new URLSearchParams();
  form.set("grant_type", "refresh_token");
  form.set("refresh_token", refreshToken);
  form.set("client_id", providerConfig.clientId);
  form.set("client_secret", providerConfig.clientSecret);
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), Math.max(1, deps.timeoutMs ?? 15_000));
  let res: Response;
  try {
    res = await (deps.fetchImpl ?? pinnedFetch)(providerConfig.tokenUrl, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded", accept: "application/json" },
      body: form.toString(),
      signal: controller.signal,
    });
  } catch {
    clearTimeout(timer);
    Audit.record(db, { userId, event: "oauth.refresh_failed", target: connectionId, meta: { reason: "network_error" } }, now);
    deps.metrics?.inc("oauth_refresh_failed_total", { provider: row.provider });
    throw new HttpError(502, "oauth_refresh_failed", "OAuth token refresh failed");
  }
  clearTimeout(timer);
  let body: any = null;
  try {
    body = await res.json();
  } catch {
    body = null;
  }
  if (!res.ok || typeof body?.access_token !== "string" || !body.access_token) {
    db.query("UPDATE connections SET status = 'error', updated_at = ? WHERE id = ? AND user_id = ?").run(now.toISOString(), connectionId, userId);
    Audit.record(db, { userId, event: "oauth.refresh_failed", target: connectionId, meta: { status: res.status } }, now);
    deps.metrics?.inc("oauth_refresh_failed_total", { provider: row.provider });
    throw new HttpError(502, "oauth_refresh_failed", "OAuth token refresh failed");
  }
  const accessCipher = encryptString(body.access_token, secret, "oauth-connection");
  const nextRefresh = typeof body.refresh_token === "string" && body.refresh_token ? encryptString(body.refresh_token, secret, "oauth-connection") : row.refresh_ciphertext;
  const expiresIn = typeof body.expires_in === "number" ? body.expires_in : Number(body.expires_in);
  const expiresAt = Number.isFinite(expiresIn) && expiresIn > 0 ? new Date(now.getTime() + expiresIn * 1000).toISOString() : row.expires_at ?? null;
  db.query(
    `UPDATE connections SET access_ciphertext = ?, refresh_ciphertext = ?, expires_at = ?, status = 'connected',
       last_refreshed_at = ?, updated_at = ? WHERE id = ? AND user_id = ?`,
  ).run(accessCipher, nextRefresh, expiresAt, now.toISOString(), now.toISOString(), connectionId, userId);
  Audit.record(db, { userId, event: "oauth.refreshed", target: connectionId, meta: { provider: row.provider } }, now);
  deps.metrics?.inc("oauth_refreshes_total", { provider: row.provider });
  return { refreshed: true, expiresAt };
}

/**
 * Job-only helper: returns a valid access token for internal host/job calls. Never export
 * this through HTTP routes, logs, model output or audit metadata.
 */
export async function getConnectionAccessTokenForJob(
  db: Database,
  config: Config,
  userId: string,
  connectionId: string,
  deps: RefreshDeps = {},
): Promise<string> {
  const now = deps.now ?? new Date();
  let row = getConnectionRow(db, userId, connectionId);
  if (!row) throw new HttpError(404, "connection_not_found", "Connection not found");
  if (row.status === "revoked") throw new HttpError(410, "connection_revoked", "Connection is revoked");
  if (row.expires_at && now.getTime() >= Date.parse(row.expires_at) - 60_000) {
    if (row.refresh_ciphertext) {
      await refreshOAuthConnection(db, config, userId, connectionId, deps);
      row = getConnectionRow(db, userId, connectionId)!;
    } else {
      throw new HttpError(401, "connection_expired", "OAuth connection token has expired");
    }
  }
  if (!row.access_ciphertext) throw new HttpError(401, "connection_missing_token", "OAuth connection has no access token");
  try {
    return decryptString(row.access_ciphertext, cryptoSecretFor(config, "oauth-connection"), "oauth-connection");
  } catch {
    throw new HttpError(500, "connection_corrupt", "OAuth connection credentials could not be read");
  }
}

export interface OAuthConnectionJobOptions extends RefreshDeps {
  purpose?: string;
  grantId?: string;
  gateDeps?: GateDeps;
}

/**
 * Policy-gated job helper: gates OAuth connection use, consumes a single-use approval grant
 * when presented, obtains the token internally via getConnectionAccessTokenForJob and passes
 * it only to `callApi`. The token is never returned, logged or included in audit metadata.
 */
export async function runOAuthConnectionJob<T>(
  db: Database,
  config: Config,
  userId: string,
  connectionId: string,
  callApi: (accessToken: string) => Promise<T> | T,
  opts: OAuthConnectionJobOptions = {},
): Promise<
  | { ok: true; result: T }
  | {
      ok: false;
      status: string;
      reason: string;
      approvalRequired?: boolean;
      approvalId?: string;
      url?: string;
      actionHash?: string;
    }
> {
  const now = opts.now ?? new Date();
  const purpose = typeof opts.purpose === "string" ? opts.purpose.slice(0, 128) : "job";
  const grantId = typeof opts.grantId === "string" && opts.grantId.trim() ? opts.grantId.trim() : undefined;
  const gate = await gateEffect(
    db,
    config,
    {
      userId,
      tool: "oauth",
      action: "connection_use",
      actionData: { connectionId, purpose },
      scope: "connection",
      target: connectionId,
      context: { externalOutput: false, grantId },
      now,
      metrics: opts.metrics,
    },
    opts.gateDeps ?? {},
  );
  if (gate.decision !== "allow") {
    return {
      ok: false,
      status: gate.status,
      reason: gate.reason,
      approvalRequired: gate.decision === "ask",
      approvalId: gate.approvalId,
      url: gate.url,
      actionHash: gate.actionHash,
    };
  }
  if (grantId) {
    const consumed = requireGrant(db, {
      grantId,
      actionHash: gate.actionHash ?? "",
      userId,
      now,
      metrics: opts.metrics,
    });
    if (!consumed.ok) {
      return {
        ok: false,
        status: "denied",
        reason: `grant_${consumed.reason ?? "invalid"}`,
        approvalRequired: false,
      };
    }
  }
  let token: string;
  try {
    token = await getConnectionAccessTokenForJob(db, config, userId, connectionId, opts);
  } catch (err) {
    const code = err instanceof HttpError ? err.code : "connection_unavailable";
    return { ok: false, status: "failed", reason: code };
  }
  try {
    const result = await callApi(token);
    return { ok: true, result };
  } catch (err) {
    const code = err instanceof HttpError ? err.code : "connection_job_failed";
    return { ok: false, status: "failed", reason: code };
  }
}
