import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { verifyMcpToken, scopeAllows, type VerifiedMcpToken } from "./tokens";
import { catalogToolByName, publicCatalog } from "./catalog";
import { mcpRateLimiter } from "./rateLimit";

export const MCP_SERVER_INFO = { name: "agent-personal-server", version: "0.2.0" };
export const MCP_PROTOCOL_VERSION = "2025-03-26";

export interface McpCallResult {
  status: number;
  body: any;
  token?: VerifiedMcpToken;
}

function recordRequest(
  db: Database,
  input: {
    userId?: string | null;
    clientId?: string | null;
    tokenId?: string | null;
    method: string;
    toolName?: string | null;
    requiredScope?: string | null;
    decision?: string | null;
    status: string;
    errorCode?: string | null;
    durationMs?: number;
    now: Date;
  },
): void {
  try {
    db.query(
      `INSERT INTO mcp_requests (user_id, client_id, token_id, method, tool_name, required_scope, decision, status, error_code, duration_ms, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    ).run(
      input.userId ?? null,
      input.clientId ?? null,
      input.tokenId ?? null,
      String(input.method).slice(0, 64),
      input.toolName ? String(input.toolName).slice(0, 128) : null,
      input.requiredScope ? String(input.requiredScope).slice(0, 64) : null,
      input.decision ? String(input.decision).slice(0, 32) : null,
      input.status,
      input.errorCode ? String(input.errorCode).slice(0, 64) : null,
      input.durationMs ?? null,
      input.now.toISOString(),
    );
  } catch {
    // audit row best-effort; never breaks MCP call
  }
}

export async function handleMcpRequest(
  db: Database,
  config: Config,
  rawToken: string | null,
  body: any,
  opts: {
    now?: Date;
    metrics?: Metrics;
    gateDeps?: any;
    fetchImpl?: typeof fetch;
    hostClient?: import("../jobs/hostEmbeddings").HostEmbeddingClient;
    skipRateLimit?: boolean;
  } = {},
): Promise<McpCallResult> {
  const started = Date.now();
  const now = opts.now ?? new Date();
  const requestId = body && typeof body === "object" && body.id !== undefined ? body.id : null;
  const method = body && typeof body === "object" && typeof body.method === "string" ? body.method : "invalid";

  if (!rawToken) {
    recordRequest(db, { method, status: "unauthorized", errorCode: "unauthorized", now, durationMs: Date.now() - started });
    return { status: 401, body: { error: { code: "unauthorized", message: "MCP bearer token required" } } };
  }
  const token = verifyMcpToken(db, rawToken, now);
  if (!token) {
    recordRequest(db, { method, status: "unauthorized", errorCode: "invalid_token", now, durationMs: Date.now() - started });
    opts.metrics?.inc("mcp_requests_total", { method, status: "unauthorized" });
    return { status: 401, body: { error: { code: "unauthorized", message: "Invalid or revoked MCP token" } } };
  }
  if (!opts.skipRateLimit) {
    const limit = mcpRateLimiter.hit(token.tokenId, now.getTime());
    if (!limit.allowed) {
      recordRequest(db, { userId: token.userId, clientId: token.clientId, tokenId: token.tokenId, method, status: "rate_limited", errorCode: "rate_limited", now, durationMs: Date.now() - started });
      opts.metrics?.inc("mcp_requests_total", { method, status: "rate_limited" });
      return {
        status: 429,
        body: { error: { code: "rate_limited", message: "MCP rate limit exceeded" } },
        token,
      };
    }
  }
  const jsonrpcError = (code: number, message: string, data?: unknown, updatedAt?: Date) => {
    recordRequest(db, {
      userId: token.userId,
      clientId: token.clientId,
      tokenId: token.tokenId,
      method,
      status: "error",
      errorCode: message,
      decision: "deny",
      now: updatedAt ?? now,
      durationMs: Date.now() - started,
    });
    opts.metrics?.inc("mcp_requests_total", { method, status: "error" });
    return {
      status: 200,
      token,
      body: { jsonrpc: "2.0", id: requestId, error: { code, message, ...(data !== undefined ? { data } : {}) } },
    };
  };
  if (!body || typeof body !== "object" || Array.isArray(body) || typeof body.method !== "string") {
    return jsonrpcError(-32600, "Invalid JSON-RPC request");
  }
  if (method === "notifications/initialized" || method === "notifications/cancelled") {
    recordRequest(db, { userId: token.userId, clientId: token.clientId, tokenId: token.tokenId, method, status: "ok", decision: "allow", now, durationMs: Date.now() - started });
    opts.metrics?.inc("mcp_requests_total", { method, status: "ok" });
    return { status: 202, token, body: null };
  }
  if (method === "initialize") {
    recordRequest(db, { userId: token.userId, clientId: token.clientId, tokenId: token.tokenId, method, status: "ok", decision: "allow", now, durationMs: Date.now() - started });
    opts.metrics?.inc("mcp_requests_total", { method, status: "ok" });
    return {
      status: 200,
      token,
      body: {
        jsonrpc: "2.0",
        id: requestId,
        result: {
          protocolVersion: MCP_PROTOCOL_VERSION,
          capabilities: { tools: {} },
          serverInfo: MCP_SERVER_INFO,
        },
      },
    };
  }
  if (method === "tools/list") {
    recordRequest(db, { userId: token.userId, clientId: token.clientId, tokenId: token.tokenId, method, status: "ok", decision: "allow", now, durationMs: Date.now() - started });
    opts.metrics?.inc("mcp_requests_total", { method, status: "ok" });
    return {
      status: 200,
      token,
      body: { jsonrpc: "2.0", id: requestId, result: { tools: publicCatalog(token.scopes) } },
    };
  }
  if (method === "tools/call") {
    const params = body.params && typeof body.params === "object" ? body.params : {};
    const name = typeof params.name === "string" ? params.name.trim() : "";
    const args = params.arguments && typeof params.arguments === "object" ? params.arguments : {};
    const tool = catalogToolByName(name);
    if (!tool) {
      return jsonrpcError(-32602, `Unknown or unavailable tool: ${name.slice(0, 64)}`);
    }
    if (!scopeAllows(token.scopes, tool.scope)) {
      recordRequest(db, {
        userId: token.userId,
        clientId: token.clientId,
        tokenId: token.tokenId,
        method,
        toolName: tool.name,
        requiredScope: tool.scope,
        decision: "deny",
        status: "forbidden",
        errorCode: "insufficient_scope",
        now,
        durationMs: Date.now() - started,
      });
      opts.metrics?.inc("mcp_requests_total", { method, status: "forbidden" });
      return {
        status: 200,
        token,
        body: { jsonrpc: "2.0", id: requestId, error: { code: -32003, message: `Insufficient scope: ${tool.scope}` } },
      };
    }
    try {
      const result = await tool.handler({
        db,
        config,
        userId: token.userId,
        args,
        now,
        metrics: opts.metrics,
        gateDeps: opts.gateDeps,
        fetchImpl: opts.fetchImpl,
        hostClient: opts.hostClient,
      });
      const isError = result && typeof result === "object" && (result as any).ok === false;
      const decision = isError && (result as any).approvalRequired ? "ask" : isError ? "deny" : "allow";
      recordRequest(db, {
        userId: token.userId,
        clientId: token.clientId,
        tokenId: token.tokenId,
        method,
        toolName: tool.name,
        requiredScope: tool.scope,
        decision,
        status: isError ? "error" : "ok",
        errorCode: isError ? (result as any).reason ?? "denied" : null,
        now,
        durationMs: Date.now() - started,
      });
      opts.metrics?.inc("mcp_requests_total", { method, tool: tool.name, status: isError ? "error" : "ok" });
      if (tool.kind === "read" || tool.kind === "app_read") {
        opts.metrics?.inc("mcp_reads_total", { tool: tool.name });
      }
      return {
        status: 200,
        token,
        body: {
          jsonrpc: "2.0",
          id: requestId,
          result: {
            content: [{ type: "text", text: JSON.stringify(result ?? null) }],
            structuredContent: result ?? null,
            isError: Boolean(isError),
          },
        },
      };
    } catch (err) {
      if (err instanceof HttpError) {
        recordRequest(db, {
          userId: token.userId,
          clientId: token.clientId,
          tokenId: token.tokenId,
          method,
          toolName: tool.name,
          requiredScope: tool.scope,
          decision: "deny",
          status: "error",
          errorCode: err.code,
          now,
          durationMs: Date.now() - started,
        });
        opts.metrics?.inc("mcp_requests_total", { method, tool: tool.name, status: "error" });
        return {
          status: 200,
          token,
          body: { jsonrpc: "2.0", id: requestId, error: { code: -32000, message: `${err.code}: ${err.message}` } },
        };
      }
      recordRequest(db, {
        userId: token.userId,
        clientId: token.clientId,
        tokenId: token.tokenId,
        method,
        toolName: tool.name,
        status: "error",
        errorCode: "internal_error",
        now,
        durationMs: Date.now() - started,
      });
      Audit.record(db, { userId: token.userId, event: "mcp.tool_error", target: tool.name, meta: { error: "internal_error" } }, now);
      return {
        status: 200,
        token,
        body: { jsonrpc: "2.0", id: requestId, error: { code: -32603, message: "Internal error" } },
      };
    }
  }
  return jsonrpcError(-32601, `Method not found: ${method.slice(0, 64)}`);
}
