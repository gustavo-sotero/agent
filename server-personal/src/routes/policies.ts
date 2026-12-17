import type { Router, RequestContext } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { getPolicy, putPolicy } from "../policy/store";
import { PolicyConflictError, PolicyValidationError } from "../policy/schema";

export function registerPolicyRoutes(router: Router): void {
  router.get("/v1/policies", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse(getPolicy(ctx.db, auth.userId));
  });

  router.put("/v1/policies", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req);
    try {
      const saved = putPolicy(ctx.db, auth.userId, body, {
        now: new Date(),
        expectedVersion: headerExpectedVersion(ctx),
      });
      ctx.metrics.inc("policy_updates_total");
      return jsonResponse(saved);
    } catch (err) {
      if (err instanceof PolicyConflictError) throw new HttpError(409, "version_conflict", err.message);
      if (err instanceof PolicyValidationError) throw new HttpError(422, "validation_error", err.message);
      throw err;
    }
  });
}

function headerExpectedVersion(ctx: RequestContext): number | undefined {
  const raw = ctx.req.headers.get("if-match")?.trim().replace(/^"|"$/g, "");
  if (raw === undefined || raw === "") return undefined;
  if (!/^\d+$/.test(raw)) throw new HttpError(422, "validation_error", "If-Match must be a policy version");
  return Number(raw);
}
