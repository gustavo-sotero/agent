import type { Router } from "../shared/http";
import { HttpError, errorResponse, jsonResponse } from "../shared/http";
import { verifyInternalRequest } from "../security/hmac";
import { Audit } from "../observability/audit";
import type { Dispatcher } from "../jobs/dispatcher";

const MAX_CALLBACK_BODY = 512 * 1024;

export function registerInternalRoutes(router: Router, getDispatcher: () => Dispatcher | undefined): void {
  router.post("/internal/jobs/callback", async (ctx) => {
    const declared = ctx.req.headers.get("content-length");
    if (declared && Number(declared) > MAX_CALLBACK_BODY) {
      throw new HttpError(413, "payload_too_large", "Callback body is too large");
    }
    const bodyText = await ctx.req.text();
    if (Buffer.byteLength(bodyText, "utf8") > MAX_CALLBACK_BODY) {
      throw new HttpError(413, "payload_too_large", "Callback body is too large");
    }
    const verification = verifyInternalRequest({
      secret: ctx.config.hostInternalSecret,
      method: ctx.req.method,
      path: `${ctx.url.pathname}${ctx.url.search}`,
      body: bodyText,
      timestamp: ctx.req.headers.get("x-agent-timestamp"),
      signature: ctx.req.headers.get("x-agent-signature"),
    });
    if (!verification.ok) {
      Audit.record(ctx.db, {
        userId: null,
        event: "internal.callback_rejected",
        target: "/internal/jobs/callback",
        ip: ctx.ip,
        meta: { reason: verification.reason },
      });
      ctx.metrics.inc("internal_callback_rejected_total");
      return errorResponse(401, "invalid_signature", "Internal callback signature is missing or invalid");
    }
    let body: any;
    try {
      body = bodyText.trim() === "" ? {} : JSON.parse(bodyText);
    } catch {
      throw new HttpError(400, "invalid_json", "Callback body must be valid JSON");
    }
    const jobId = typeof body.jobId === "string" ? body.jobId.trim() : "";
    const state = typeof body.state === "string" ? body.state.trim() : "";
    if (!jobId) throw new HttpError(422, "validation_error", "jobId is required");
    if (state !== "done" && state !== "failed" && state !== "cancelled") {
      throw new HttpError(422, "validation_error", "state must be done, failed or cancelled");
    }
    const dispatcher = getDispatcher();
    if (!dispatcher) throw new HttpError(503, "dispatcher_unavailable", "Dispatcher is not configured");
    const job = await dispatcher.handleResultCallback({
      jobId,
      state,
      result: body.result,
      error: typeof body.error === "string" ? body.error : undefined,
    });
    if (!job) throw new HttpError(404, "job_not_found", "Job not found");
    ctx.metrics.inc("internal_callbacks_total");
    return jsonResponse({ ok: true, job });
  });
}
