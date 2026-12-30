import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { constantTimeEqual, newId, randomToken, sha256Hex } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";

export const MCP_SCOPE_RE = /^(read|write|run):[a-z0-9_*-]+$/;

export interface McpClientView {
  id: string;
  name: string;
  scopes: string[];
  createdAt: string;
  updatedAt: string;
  revokedAt: string | null;
}

export interface McpTokenView {
  id: string;
  clientId: string;
  label: string | null;
  scopes: string[];
  lastUsedAt: string | null;
  revokedAt: string | null;
  createdAt: string;
}

export function validateScopes(value: unknown, fallback: string[] = ["read:*"]): string[] {
  if (value === undefined) return [...fallback];
  if (!Array.isArray(value)) throw new HttpError(422, "validation_error", "scopes must be an array");
  if (value.length === 0) throw new HttpError(422, "validation_error", "scopes must not be empty");
  if (value.length > 32) throw new HttpError(422, "validation_error", "too many scopes");
  const out: string[] = [];
  for (const raw of value) {
    if (typeof raw !== "string" || !MCP_SCOPE_RE.test(raw.trim())) {
      throw new HttpError(422, "validation_error", "scopes must match read:*/write:*/run:* patterns");
    }
    const scope = raw.trim();
    if (!out.includes(scope)) out.push(scope);
  }
  return out;
}

export function parseScopesJson(text: string | null): string[] {
  if (!text) return [];
  try {
    const parsed = JSON.parse(text);
    return Array.isArray(parsed) ? parsed.map(String) : [];
  } catch {
    return [];
  }
}

export function scopeAllows(scopes: string[], required: string): boolean {
  if (!required) return true;
  if (scopes.includes(required)) return true;
  const [kind] = required.split(":");
  if (scopes.includes(`${kind}:*`)) return true;
  if (scopes.includes("*")) return true;
  return false;
}

function clientView(row: any): McpClientView {
  return {
    id: row.id,
    name: row.name,
    scopes: parseScopesJson(row.scopes_json),
    createdAt: row.created_at,
    updatedAt: row.updated_at,
    revokedAt: row.revoked_at ?? null,
  };
}

function tokenView(row: any): McpTokenView {
  return {
    id: row.id,
    clientId: row.client_id,
    label: row.label ?? null,
    scopes: parseScopesJson(row.scopes_json),
    lastUsedAt: row.last_used_at ?? null,
    revokedAt: row.revoked_at ?? null,
    createdAt: row.created_at,
  };
}

export function createMcpClient(
  db: Database,
  userId: string,
  input: { name?: unknown; scopes?: unknown },
  opts: { now?: Date; metrics?: Metrics } = {},
): McpClientView {
  const now = opts.now ?? new Date();
  if (!input || typeof input !== "object") throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  const name = typeof input.name === "string" ? input.name.trim() : "";
  if (!name || name.length > 128) throw new HttpError(422, "validation_error", "name is required (max 128 chars)");
  const scopes = validateScopes(input.scopes, ["read:*"]);
  const id = newId("mcp");
  const ts = now.toISOString();
  db.query("INSERT INTO mcp_clients (id, user_id, name, scopes_json, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?)").run(
    id,
    userId,
    name,
    JSON.stringify(scopes),
    ts,
    ts,
  );
  Audit.record(db, { userId, event: "mcp.client_created", target: id, meta: { scopes } }, now);
  opts.metrics?.inc("mcp_clients_created_total");
  return clientView(db.query("SELECT * FROM mcp_clients WHERE id = ?").get(id));
}

export function listMcpClients(db: Database, userId: string): McpClientView[] {
  return (db.query("SELECT * FROM mcp_clients WHERE user_id = ? ORDER BY created_at DESC, id DESC").all(userId) as any[]).map(clientView);
}

export function getMcpClient(db: Database, userId: string, id: string): McpClientView | null {
  const row = db.query("SELECT * FROM mcp_clients WHERE id = ? AND user_id = ?").get(id, userId) as any;
  return row ? clientView(row) : null;
}

export function deleteMcpClient(db: Database, userId: string, id: string, now: Date = new Date()): boolean {
  const row = db.query("SELECT id FROM mcp_clients WHERE id = ? AND user_id = ?").get(id, userId);
  if (!row) return false;
  db.query("DELETE FROM mcp_clients WHERE id = ? AND user_id = ?").run(id, userId);
  Audit.record(db, { userId, event: "mcp.client_deleted", target: id, meta: {} }, now);
  return true;
}

export function createMcpToken(
  db: Database,
  userId: string,
  clientId: string,
  input: { label?: unknown; scopes?: unknown } = {},
  opts: { now?: Date; metrics?: Metrics } = {},
): { token: string; tokenRecord: McpTokenView; clientId: string } {
  const now = opts.now ?? new Date();
  const client = db.query("SELECT * FROM mcp_clients WHERE id = ? AND user_id = ?").get(clientId, userId) as any;
  if (!client) throw new HttpError(404, "mcp_client_not_found", "MCP client not found");
  if (client.revoked_at) throw new HttpError(410, "mcp_client_revoked", "MCP client is revoked");
  const clientScopes = parseScopesJson(client.scopes_json);
  const scopes = validateScopes(input?.scopes, clientScopes);
  // Token scopes cannot exceed the client's configured scopes.
  for (const scope of scopes) {
    if (!clientScopes.includes(scope) && !clientScopes.includes(`${scope.split(":")[0]}:*`)) {
      throw new HttpError(403, "scope_exceeds_client", `Token scope ${scope} is not allowed by the client`);
    }
  }
  const plaintext = `mcp_${randomToken(32)}`;
  const id = newId("mcptok");
  const ts = now.toISOString();
  const label = typeof input?.label === "string" ? input.label.trim().slice(0, 128) : null;
  // Hash-only storage: no display prefix or plaintext token material is persisted.
  db.query(
    `INSERT INTO mcp_tokens (id, user_id, client_id, label, token_hash, token_prefix, scopes_json, created_at)
     VALUES (?, ?, ?, ?, ?, NULL, ?, ?)`,
  ).run(id, userId, clientId, label, sha256Hex(plaintext), JSON.stringify(scopes), ts);
  Audit.record(db, { userId, event: "mcp.token_created", target: id, meta: { clientId, scopes } }, now);
  opts.metrics?.inc("mcp_tokens_created_total");
  const row = db.query("SELECT * FROM mcp_tokens WHERE id = ?").get(id) as any;
  return { token: plaintext, tokenRecord: tokenView(row), clientId };
}

export function listMcpTokens(db: Database, userId: string, opts: { clientId?: string } = {}): McpTokenView[] {
  const rows = opts.clientId
    ? (db.query("SELECT * FROM mcp_tokens WHERE user_id = ? AND client_id = ? ORDER BY created_at DESC").all(userId, opts.clientId) as any[])
    : (db.query("SELECT * FROM mcp_tokens WHERE user_id = ? ORDER BY created_at DESC").all(userId) as any[]);
  return rows.map(tokenView);
}

export function revokeMcpToken(db: Database, userId: string, id: string, now: Date = new Date()): boolean {
  const row = db.query("SELECT * FROM mcp_tokens WHERE id = ? AND user_id = ?").get(id, userId) as any;
  if (!row) return false;
  if (!row.revoked_at) {
    db.query("UPDATE mcp_tokens SET revoked_at = ? WHERE id = ? AND user_id = ?").run(now.toISOString(), id, userId);
    Audit.record(db, { userId, event: "mcp.token_revoked", target: id, meta: { clientId: row.client_id } }, now);
  }
  return true;
}

export interface VerifiedMcpToken {
  userId: string;
  clientId: string;
  tokenId: string;
  scopes: string[];
}

/** Verifies a bearer client token on every request (no cache; revoke is immediate). */
export function verifyMcpToken(db: Database, plaintext: string, now: Date = new Date()): VerifiedMcpToken | null {
  if (typeof plaintext !== "string" || plaintext.length < 16 || plaintext.length > 256) return null;
  const hash = sha256Hex(plaintext);
  const row = db
    .query(
      `SELECT t.id, t.user_id, t.client_id, t.token_hash, t.scopes_json, t.revoked_at, t.last_used_at,
              c.revoked_at AS client_revoked_at, c.scopes_json AS client_scopes_json
       FROM mcp_tokens t JOIN mcp_clients c ON c.id = t.client_id
       WHERE t.token_hash = ?`,
    )
    .get(hash) as any;
  if (!row) return null;
  if (typeof row.token_hash !== "string" || !constantTimeEqual(row.token_hash, hash)) return null;
  if (row.revoked_at || row.client_revoked_at) return null;
  db.query("UPDATE mcp_tokens SET last_used_at = ? WHERE id = ?").run(now.toISOString(), row.id);
  return {
    userId: row.user_id,
    clientId: row.client_id,
    tokenId: row.id,
    scopes: parseScopesJson(row.scopes_json),
  };
}
