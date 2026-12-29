import type { Config } from "../shared/config";
import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import {
  ApprovalError,
  approvalSummaryView,
  decideApprovalByToken,
  expireStaleApprovals,
  getApprovalByToken,
  getApprovalForOwner,
  listApprovals,
  respondApproval,
  type ApprovalDecision,
  type ApprovalWithAction,
} from "../policy/approvals";

const PAGE_HEADERS = {
  "content-type": "text/html; charset=utf-8",
  "cache-control": "no-store",
  "content-security-policy": "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'",
  "x-content-type-options": "nosniff",
  "referrer-policy": "no-referrer",
};

export function escapeHtml(value: unknown): string {
  return String(value ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function pageHtml(title: string, body: string): string {
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="referrer" content="no-referrer">
<title>${escapeHtml(title)}</title>
<style>
body{font-family:system-ui,sans-serif;margin:0;padding:24px;line-height:1.45;color:#111;background:#fafafa}
main{max-width:640px;margin:0 auto;background:#fff;border:1px solid #ddd;border-radius:10px;padding:20px}
pre{white-space:pre-wrap;word-break:break-word;background:#f4f4f4;padding:12px;border-radius:6px}
button{font:inherit;padding:10px 18px;margin:6px 8px 0 0;border-radius:8px;border:1px solid #888;background:#fff;cursor:pointer}
button[value=approve]{background:#14532d;color:#fff;border-color:#14532d}
button[value=deny]{background:#7f1d1d;color:#fff;border-color:#7f1d1d}
.muted{color:#555;font-size:.92em}
</style>
</head>
<body><main>${body}</main></body>
</html>`;
}

function htmlResponse(title: string, body: string, status = 200): Response {
  return new Response(pageHtml(title, body), { status, headers: PAGE_HEADERS });
}

function decisionPage(approval: ApprovalWithAction, token: string): Response {
  const actionText = JSON.stringify(approval.actionData ?? {}, null, 2);
  const pending = approval.state === "pending";
  const stateText = pending
    ? `<form method="post" action="/a/${encodeURIComponent(token)}">
<input type="hidden" name="token" value="${escapeHtml(token)}">
<button type="submit" name="decision" value="approve">Approve</button>
<button type="submit" name="decision" value="deny">Deny</button>
</form>`
    : `<p><strong>This approval is ${escapeHtml(approval.state)}.</strong></p>`;
  const body = `<h1>Approval required</h1>
<p><strong>${escapeHtml(approval.tool)}</strong> / ${escapeHtml(approval.action)}</p>
<p class="muted">Expires at ${escapeHtml(approval.expires_at)}</p>
<pre>${escapeHtml(actionText)}</pre>
${stateText}`;
  return htmlResponse("Approval required", body, pending ? 200 : 410);
}

async function readDecision(ctx: any): Promise<ApprovalDecision> {
  const contentType = (ctx.req.headers.get("content-type") ?? "").toLowerCase();
  let raw: any = {};
  if (contentType.includes("application/x-www-form-urlencoded") || contentType.includes("multipart/form-data")) {
    const text = await ctx.req.text();
    if (contentType.includes("multipart/form-data")) {
      try {
        const form = await new Response(text, { headers: { "content-type": contentType } }).formData();
        raw = { decision: form.get("decision") };
      } catch {
        raw = {};
      }
    } else {
      const params = new URLSearchParams(text);
      raw = { decision: params.get("decision") };
    }
  } else if (contentType.includes("application/json")) {
    raw = await readJson<any>(ctx.req, 16 * 1024);
  } else {
    const text = await ctx.req.text();
    if (text.trim().startsWith("{")) {
      try {
        raw = JSON.parse(text);
      } catch {
        raw = {};
      }
    } else {
      raw = { decision: new URLSearchParams(text).get("decision") };
    }
  }
  const decision = raw?.decision;
  if (decision !== "approve" && decision !== "deny") {
    throw new HttpError(422, "validation_error", "decision must be approve or deny");
  }
  return decision;
}

export function registerApprovalRoutes(router: Router, config: Config): void {
  router.get("/v1/approvals", (ctx) => {
    const auth = authenticate(ctx);
    expireStaleApprovals(ctx.db, new Date(), ctx.metrics);
    return jsonResponse({ approvals: listApprovals(ctx.db, auth.userId).map(approvalSummaryView) });
  });

  router.get("/v1/approvals/:id", (ctx) => {
    const auth = authenticate(ctx);
    expireStaleApprovals(ctx.db, new Date(), ctx.metrics);
    const approval = getApprovalForOwner(ctx.db, auth.userId, ctx.params.id);
    if (!approval) throw new HttpError(404, "approval_not_found", "Approval not found");
    return jsonResponse({ approval: approvalSummaryView(approval) });
  });

  router.post("/v1/approvals/:id/respond", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 16 * 1024);
    const decision = body?.decision;
    if (decision !== "approve" && decision !== "deny") {
      throw new HttpError(422, "validation_error", "decision must be approve or deny");
    }
    try {
      const approval = respondApproval(ctx.db, auth.userId, ctx.params.id, decision, config.approvalHmacKey, {
        now: new Date(),
        metrics: ctx.metrics,
      });
      ctx.notifier?.notify(auth.userId);
      return jsonResponse({ verdict: { decision, action_hash: approval.action_hash }, approval });
    } catch (err) {
      if (err instanceof ApprovalError) {
        throw new HttpError(err.status, err.code, err.message);
      }
      throw err;
    }
  });

  // Public decision page: token is an HMAC capability; page never renders action secrets.
  router.get("/a/:token", (ctx) => {
    try {
      const approval = getApprovalByToken(ctx.db, ctx.params.token, config.approvalHmacKey, { now: new Date() });
      return decisionPage(approval, ctx.params.token);
    } catch (err) {
      if (err instanceof ApprovalError) {
        if (err.status === 410 && err.approval) return decisionPage({ ...err.approval, actionData: {} }, ctx.params.token);
        if (err.status === 410) return htmlResponse("Approval expired", "<h1>Approval expired</h1>", 410);
        return htmlResponse("Invalid approval", "<h1>Approval link is invalid</h1>", err.status === 410 ? 410 : 403);
      }
      throw err;
    }
  });

  router.post("/a/:token", async (ctx) => {
    try {
      const decision = await readDecision(ctx);
      const approval = decideApprovalByToken(ctx.db, ctx.params.token, decision, config.approvalHmacKey, {
        now: new Date(),
        metrics: ctx.metrics,
      });
      ctx.notifier?.notify(approval.userId);
      const body = `<h1>Decision recorded</h1><p>This request was <strong>${escapeHtml(approval.state)}</strong>.</p><p class="muted">You can close this page.</p>`;
      return htmlResponse("Decision recorded", body, 200);
    } catch (err) {
      if (err instanceof HttpError) {
        return htmlResponse("Invalid request", `<h1>Invalid request</h1><p>${escapeHtml(err.message)}</p>`, err.status);
      }
      if (err instanceof ApprovalError) {
        const title = err.status === 410 ? "Approval unavailable" : "Invalid approval";
        return htmlResponse(
          title,
          `<h1>${escapeHtml(title)}</h1><p>${escapeHtml(err.message)}</p>`,
          err.status,
        );
      }
      throw err;
    }
  });
}
