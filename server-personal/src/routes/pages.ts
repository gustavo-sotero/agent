import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { RateLimiter } from "../shared/rateLimit";
import { createPage, deletePage, escapeHtml, getPage, listPages, renderSafeMarkdown } from "../files/pages";
import {
  createShareLink,
  deleteShareLink,
  getShareLinkOwner,
  listShareLinks,
  resolveShareToken,
  revokeShareLink,
} from "../files/shareLinks";
import { readFileContent } from "../files/store";

const PUBLIC_HEADERS = {
  "content-type": "text/html; charset=utf-8",
  "cache-control": "no-store",
  "content-security-policy": "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'",
  "x-content-type-options": "nosniff",
  "referrer-policy": "no-referrer",
};

function htmlPage(title: string, bodyHtml: string): string {
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="referrer" content="no-referrer">
<title>${escapeHtml(title)}</title>
<style>body{font-family:system-ui,sans-serif;max-width:760px;margin:0 auto;padding:24px;line-height:1.5;color:#111;background:#fff}pre{white-space:pre-wrap;word-break:break-word}code{background:#f2f2f2;padding:1px 4px;border-radius:4px}</style>
</head>
<body><main>${bodyHtml}</main></body>
</html>`;
}

export function registerPageRoutes(router: Router): void {
  const publicLimiter = new RateLimiter(60, 60_000);

  router.post("/v1/pages", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req);
    const page = createPage(ctx.db, auth.userId, body ?? {}, new Date());
    return jsonResponse({ page }, 201);
  });

  router.get("/v1/pages", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ pages: listPages(ctx.db, auth.userId) });
  });

  router.get("/v1/pages/:id", (ctx) => {
    const auth = authenticate(ctx);
    const page = getPage(ctx.db, auth.userId, ctx.params.id);
    if (!page) throw new HttpError(404, "page_not_found", "Page not found");
    return jsonResponse({ page });
  });

  router.delete("/v1/pages/:id", (ctx) => {
    const auth = authenticate(ctx);
    const found = deletePage(ctx.db, auth.userId, ctx.params.id, new Date());
    if (!found) throw new HttpError(404, "page_not_found", "Page not found");
    return jsonResponse({ ok: true, id: ctx.params.id });
  });

  router.post("/v1/shares", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req);
    let content = body?.content;
    if (content === undefined && typeof body?.pageId === "string") {
      const page = getPage(ctx.db, auth.userId, body.pageId);
      if (!page) throw new HttpError(404, "page_not_found", "Page not found");
      content = page.markdown;
      if (body.title === undefined) body.title = page.title;
    }
    const created = createShareLink(
      ctx.db,
      auth.userId,
      { ...body, content },
      ctx.config,
      { now: new Date() },
    );
    ctx.metrics.inc("share_links_created_total", { kind: created.share.kind });
    return jsonResponse(created, 201);
  });

  router.get("/v1/shares", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ shares: listShareLinks(ctx.db, auth.userId) });
  });

  router.get("/v1/shares/:id", (ctx) => {
    const auth = authenticate(ctx);
    const share = getShareLinkOwner(ctx.db, auth.userId, ctx.params.id);
    if (!share) throw new HttpError(404, "share_not_found", "Share link not found");
    return jsonResponse({ share });
  });

  router.delete("/v1/shares/:id", (ctx) => {
    const auth = authenticate(ctx);
    const revoke = ctx.url.searchParams.get("purge") === "1";
    const found = revoke
      ? deleteShareLink(ctx.db, auth.userId, ctx.params.id, new Date())
      : revokeShareLink(ctx.db, auth.userId, ctx.params.id, new Date());
    if (!found) throw new HttpError(404, "share_not_found", "Share link not found");
    return jsonResponse({ ok: true, id: ctx.params.id, revoked: !revoke, deleted: revoke });
  });

  router.post("/v1/shares/:id/revoke", (ctx) => {
    const auth = authenticate(ctx);
    const found = revokeShareLink(ctx.db, auth.userId, ctx.params.id, new Date());
    if (!found) throw new HttpError(404, "share_not_found", "Share link not found");
    return jsonResponse({ ok: true, id: ctx.params.id, revoked: true });
  });

  // Public private-page/share endpoint: hashed capability token, no-store, CSP, escaped content.
  router.get("/p/:token", (ctx) => {
    const limit = publicLimiter.hit(`${ctx.ip}`, Date.now());
    if (!limit.allowed) {
      throw new HttpError(429, "rate_limited", "Too many requests", { "Retry-After": String(limit.retryAfterSec) });
    }
    const resolved = resolveShareToken(ctx.db, ctx.params.token, new Date());
    if (resolved.status === "not_found") throw new HttpError(404, "share_not_found", "Share link not found");
    if (resolved.status === "revoked") throw new HttpError(410, "share_revoked", "Share link was revoked");
    if (resolved.status === "expired") throw new HttpError(410, "share_expired", "Share link has expired");
    const row = resolved.row!;
    ctx.metrics.inc("share_links_accessed_total", { kind: row.kind });
    if (row.kind === "file" && row.file_id) {
      const content = readFileContent(ctx.db, row.user_id, row.file_id, ctx.config.dataDir);
      if (!content) throw new HttpError(404, "file_not_found", "File not found");
      const body = new Uint8Array(content.data.byteLength);
      body.set(content.data);
      return new Response(body, {
        status: 200,
        headers: {
          ...PUBLIC_HEADERS,
          "content-type": content.meta.mime ?? "application/octet-stream",
          "content-length": String(content.data.byteLength),
          "content-disposition": `inline; filename="${content.meta.name.replace(/["\\\r\n]/g, "_")}"`,
        },
      });
    }
    const title = row.title || "Shared page";
    const bodyHtml =
      row.kind === "text"
        ? `<pre>${escapeHtml(row.content ?? "")}</pre>`
        : `<article>${renderSafeMarkdown(row.content ?? "")}</article>`;
    return new Response(htmlPage(title, bodyHtml), { status: 200, headers: PUBLIC_HEADERS });
  });
}
