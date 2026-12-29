import type { Router } from "../shared/http";
import type { RequestContext } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { Audit } from "../observability/audit";
import { getJobLimits } from "../host/limits";
import { enqueueJob, getJob, listJobs, type JobState } from "../jobs/queue";
import type { Dispatcher } from "../jobs/dispatcher";
import { gateIfPolicyExists } from "../policy/gate";

export interface JobRouteContext extends RequestContext {
  dispatcher?: Dispatcher;
}

export function registerJobRoutes(router: Router, getDispatcher: () => Dispatcher | undefined): void {
  router.get("/v1/jobs", (ctx) => {
    const auth = authenticate(ctx);
    const state = ctx.url.searchParams.get("state")?.trim() || undefined;
    if (state && !["queued", "running", "done", "failed", "cancelled"].includes(state)) {
      throw new HttpError(422, "validation_error", "state filter is invalid");
    }
    const limit = Number(ctx.url.searchParams.get("limit") ?? "50");
    const jobs = listJobs(ctx.db, auth.userId, {
      state: state as JobState | undefined,
      limit: Number.isFinite(limit) && limit > 0 ? Math.trunc(limit) : 50,
    });
    return jsonResponse({ jobs });
  });

  router.get("/v1/jobs/:id", (ctx) => {
    const auth = authenticate(ctx);
    const job = getJob(ctx.db, ctx.params.id, auth.userId);
    if (!job) throw new HttpError(404, "job_not_found", "Job not found");
    return jsonResponse({ job });
  });

  router.post("/v1/jobs", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req);
    const kind = typeof body.kind === "string" ? body.kind.trim() : "";
    if (!kind || !getJobLimits(kind)) throw new HttpError(422, "validation_error", "kind is not supported");
    const idempotencyKey =
      typeof body.idempotencyKey === "string" && body.idempotencyKey.trim()
        ? body.idempotencyKey.trim()
        : typeof body.idempotency_key === "string" && body.idempotency_key.trim()
          ? body.idempotency_key.trim()
          : "";
    if (!idempotencyKey) throw new HttpError(422, "validation_error", "idempotencyKey is required");
    if (idempotencyKey.length > 256) throw new HttpError(422, "validation_error", "idempotencyKey is too long");
    const payload = body.payload === undefined ? {} : body.payload;
    const grantId = typeof body.grantId === "string" && body.grantId ? body.grantId : undefined;
    const payloadForGate: Record<string, any> =
      payload && typeof payload === "object" && !Array.isArray(payload) ? { ...(payload as Record<string, any>) } : {};
    for (const key of Object.keys(payloadForGate)) {
      // Server-internal routing flags (grant ids, gate-passed markers) can never come from callers.
      if (key === "grantId" || key.startsWith("_")) delete payloadForGate[key];
    }
    const maxAttempts = typeof body.maxAttempts === "number" ? body.maxAttempts : undefined;
    const gate = await gateIfPolicyExists(ctx.db, ctx.config, {
      userId: auth.userId,
      tool: "jobs",
      action: kind,
      actionData: payloadForGate,
      scope: "tool",
      context: {
        externalOutput: false,
        grantId,
      },
      metrics: ctx.metrics,
    });
    if (gate.decision !== "allow") {
      if (gate.decision === "deny") {
        throw new HttpError(403, "policy_denied", `Job blocked by policy: ${gate.reason}`);
      }
      return jsonResponse(
        { approvalRequired: true, approvalId: gate.approvalId, url: gate.url, gate: { decision: gate.decision, reason: gate.reason } },
        202,
      );
    }
    const storedPayload = grantId ? { ...payloadForGate, _grantId: grantId } : payloadForGate;
    const result = enqueueJob(ctx.db, {
      userId: auth.userId,
      kind,
      idempotencyKey,
      payload: storedPayload,
      maxAttempts,
      now: new Date(),
      metrics: ctx.metrics,
    });
    if (!result.existing) {
      Audit.record(
        ctx.db,
        { userId: auth.userId, event: "job.enqueued", target: result.job.id, ip: ctx.ip, meta: { kind, idempotencyKey } },
        new Date(),
      );
      const dispatcher = getDispatcher();
      if (dispatcher && body.dispatch !== false) {
        void dispatcher.dispatchJob(result.job.id).catch(() => undefined);
      }
    }
    return jsonResponse({ job: result.job, existing: result.existing }, result.existing ? 200 : 202);
  });

  router.post("/v1/jobs/:id/cancel", async (ctx) => {
    const auth = authenticate(ctx);
    await readJson<any>(ctx.req);
    const dispatcher = getDispatcher();
    if (dispatcher) {
      const res = await dispatcher.cancelJob(ctx.params.id, { userId: auth.userId });
      if (!res.found) throw new HttpError(404, "job_not_found", "Job not found");
      return jsonResponse({ ok: true, job: res.job, cancelled: res.cancelled });
    }
    throw new HttpError(503, "dispatcher_unavailable", "Dispatcher is not configured");
  });
}
