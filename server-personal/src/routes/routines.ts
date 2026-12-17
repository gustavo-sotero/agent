import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { Audit } from "../observability/audit";
import { withTransaction } from "../db/Db";
import { gateIfPolicyExists, requireGrant } from "../policy/gate";
import {
  deleteRoutineCore,
  emitRoutineChange,
  getRoutine,
  listRoutines,
  upsertRoutineCore,
  normalizeRoutineInput,
} from "../scheduler/routines";

export function registerRoutineRoutes(router: Router): void {
  router.get("/v1/routines", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ routines: listRoutines(ctx.db, auth.userId) });
  });

  router.get("/v1/routines/:routineId", (ctx) => {
    const auth = authenticate(ctx);
    const routine = getRoutine(ctx.db, auth.userId, ctx.params.routineId);
    if (!routine || routine.deleted) throw new HttpError(404, "routine_not_found", "Routine not found");
    return jsonResponse({ routine });
  });

  router.post("/v1/routines", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req);
    const now = new Date();
    let input;
    try {
      input = normalizeRoutineInput(body);
    } catch (err) {
      throw new HttpError(422, "validation_error", err instanceof Error ? err.message : String(err));
    }
    const gate = await gateIfPolicyExists(ctx.db, ctx.config, {
      userId: auth.userId,
      tool: "routines",
      action: "upsert",
      actionData: input,
      scope: "routine",
      target: input.routineId,
      context: {
        externalOutput: false,
        grantId: typeof body.grantId === "string" && body.grantId ? body.grantId : undefined,
      },
      metrics: ctx.metrics,
    });
    if (gate.decision !== "allow") {
      if (gate.decision === "deny") {
        throw new HttpError(403, "policy_denied", `Routine blocked by policy: ${gate.reason}`);
      }
      return jsonResponse(
        { approvalRequired: true, approvalId: gate.approvalId, url: gate.url, gate: { decision: gate.decision, reason: gate.reason } },
        202,
      );
    }
    const grantId = typeof body.grantId === "string" && body.grantId ? body.grantId : undefined;
    if (grantId) {
      const consumed = requireGrant(ctx.db, {
        grantId,
        actionHash: gate.actionHash ?? "",
        userId: auth.userId,
        now,
        metrics: ctx.metrics,
      });
      if (!consumed.ok) throw new HttpError(403, "grant_invalid", `Approval grant rejected: ${consumed.reason ?? "invalid"}`);
    }
    const routine = withTransaction(ctx.db, () => {
      const view = upsertRoutineCore(ctx.db, auth.userId, input, now);
      emitRoutineChange(ctx.db, auth.userId, view, view.routineId, false, now);
      return view;
    });
    Audit.record(ctx.db, { userId: auth.userId, event: "routine.upserted", target: routine.routineId, ip: ctx.ip }, now);
    ctx.metrics.inc("routines_upserted_total");
    return jsonResponse({ routine }, 201);
  });

  router.delete("/v1/routines/:routineId", (ctx) => {
    const auth = authenticate(ctx);
    const now = new Date();
    const found = withTransaction(ctx.db, () => {
      const existed = deleteRoutineCore(ctx.db, auth.userId, ctx.params.routineId, now);
      emitRoutineChange(ctx.db, auth.userId, null, ctx.params.routineId, true, now);
      return existed;
    });
    if (!found) throw new HttpError(404, "routine_not_found", "Routine not found");
    Audit.record(ctx.db, { userId: auth.userId, event: "routine.deleted", target: ctx.params.routineId, ip: ctx.ip }, now);
    ctx.metrics.inc("routines_deleted_total");
    return jsonResponse({ ok: true, routineId: ctx.params.routineId });
  });
}
