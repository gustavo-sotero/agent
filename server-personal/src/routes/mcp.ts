import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate, extractBearer } from "../auth/tokens";
import {
  createMcpClient,
  createMcpToken,
  deleteMcpClient,
  getMcpClient,
  listMcpClients,
  listMcpTokens,
  revokeMcpToken,
} from "../mcp/tokens";
import { handleMcpRequest, recordMcpRequest } from "../mcp/server";

export interface McpRouteDeps {
  gateDeps?: any;
  fetchImpl?: typeof fetch;
}

export function registerMcpRoutes(router: Router, deps: McpRouteDeps = {}): void {
  router.get("/v1/mcp/clients", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ clients: listMcpClients(ctx.db, auth.userId) });
  });

  router.post("/v1/mcp/clients", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 32 * 1024);
    const client = createMcpClient(ctx.db, auth.userId, body ?? {}, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ client }, 201);
  });

  router.get("/v1/mcp/clients/:id", (ctx) => {
    const auth = authenticate(ctx);
    const client = getMcpClient(ctx.db, auth.userId, ctx.params.id);
    if (!client) throw new HttpError(404, "mcp_client_not_found", "MCP client not found");
    return jsonResponse({ client });
  });

  router.delete("/v1/mcp/clients/:id", (ctx) => {
    const auth = authenticate(ctx);
    const found = deleteMcpClient(ctx.db, auth.userId, ctx.params.id, new Date());
    if (!found) throw new HttpError(404, "mcp_client_not_found", "MCP client not found");
    return jsonResponse({ ok: true, id: ctx.params.id });
  });

  router.post("/v1/mcp/clients/:id/tokens", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 16 * 1024).catch(() => ({}));
    const created = createMcpToken(ctx.db, auth.userId, ctx.params.id, body ?? {}, {
      now: new Date(),
      metrics: ctx.metrics,
    });
    return jsonResponse(created, 201);
  });

  router.get("/v1/mcp/tokens", (ctx) => {
    const auth = authenticate(ctx);
    const clientId = ctx.url.searchParams.get("clientId")?.trim() || undefined;
    return jsonResponse({ tokens: listMcpTokens(ctx.db, auth.userId, { clientId }) });
  });

  router.delete("/v1/mcp/tokens/:id", (ctx) => {
    const auth = authenticate(ctx);
    const found = revokeMcpToken(ctx.db, auth.userId, ctx.params.id, new Date());
    if (!found) throw new HttpError(404, "mcp_token_not_found", "MCP token not found");
    return jsonResponse({ ok: true, id: ctx.params.id, revoked: true });
  });

  // Streamable HTTP MCP endpoint: Bearer client token; JSON-RPC single request/response.
  router.post("/v1/mcp", async (ctx) => {
    const token = extractBearer(ctx.req);
    if (!token) {
      ctx.db.query("INSERT INTO mcp_requests (method, status, error_code, created_at) VALUES ('invalid','unauthorized','unauthorized',?)").run(new Date().toISOString());
      throw new HttpError(401, "unauthorized", "MCP bearer token required");
    }
    let body: any;
    try {
      body = await readJson<any>(ctx.req, 512 * 1024);
    } catch (err) {
      const code = err instanceof HttpError ? err.code : "invalid_json";
      // Malformed/oversized JSON-RPC bodies must still leave an audit row in mcp_requests.
      recordMcpRequest(ctx.db, {
        method: "invalid",
        decision: "deny",
        status: "error",
        errorCode: code,
        now: new Date(),
      });
      ctx.metrics.inc("mcp_requests_total", { method: "invalid", status: "error" });
      throw err;
    }
    const result = await handleMcpRequest(ctx.db, ctx.config, token, body, {
      now: new Date(),
      metrics: ctx.metrics,
      gateDeps: deps.gateDeps,
      fetchImpl: deps.fetchImpl,
    });
    if (result.status === 401) throw new HttpError(401, "unauthorized", result.body?.error?.message ?? "Invalid or revoked MCP token");
    if (result.status === 429) {
      throw new HttpError(429, "rate_limited", "MCP rate limit exceeded", { "Retry-After": "60" });
    }
    if (result.body === null) return new Response(null, { status: result.status });
    return jsonResponse(result.body, result.status);
  });
}
