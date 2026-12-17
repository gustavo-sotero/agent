import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { createOAuthStart } from "../oauth/state";
import { completeOAuthCallback, listConnections, revokeConnection } from "../oauth/connections";

export interface OAuthRouteDeps {
  fetchImpl?: typeof fetch;
}

export function registerOAuthRoutes(router: Router, deps: OAuthRouteDeps = {}): void {
  router.post("/v1/oauth/connections/start", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 32 * 1024);
    const result = createOAuthStart(ctx.db, ctx.config, auth.userId, body ?? {}, {
      now: new Date(),
      metrics: ctx.metrics,
    });
    return jsonResponse(result, 200);
  });

  // Public callback: validates signed single-use state + PKCE, exchanges code over HTTPS.
  router.get("/v1/oauth/callback", async (ctx) => {
    const state = ctx.url.searchParams.get("state");
    const code = ctx.url.searchParams.get("code");
    const error = ctx.url.searchParams.get("error");
    const errorDescription = ctx.url.searchParams.get("error_description");
    const result = await completeOAuthCallback(
      ctx.db,
      ctx.config,
      { state, code, error, error_description: errorDescription },
      { now: new Date(), fetchImpl: deps.fetchImpl, metrics: ctx.metrics },
    );
    ctx.metrics.inc("oauth_callback_total", { outcome: "ok" });
    return jsonResponse(result, 200, { "cache-control": "no-store" });
  });

  router.get("/v1/connections", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ connections: listConnections(ctx.db, auth.userId) });
  });

  router.delete("/v1/connections/:id", async (ctx) => {
    const auth = authenticate(ctx);
    const result = await revokeConnection(ctx.db, ctx.config, auth.userId, ctx.params.id, {
      now: new Date(),
      fetchImpl: deps.fetchImpl,
      metrics: ctx.metrics,
    });
    return jsonResponse(result);
  });
}
