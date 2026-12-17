import { expect, test } from "bun:test";
import { sha256Hex } from "../src/shared/ids";
import { Audit } from "../src/observability/audit";
import { renderSafeMarkdown } from "../src/files/pages";
import { api, makeTestApp, registerUser } from "./helpers/app";

test("safe markdown escapes raw HTML", () => {
  const html = renderSafeMarkdown("# Title\n\n<script>alert('x')</script>\n\n**bold** and `code`");
  expect(html).not.toContain("<script>");
  expect(html).toContain("&lt;script&gt;");
  expect(html).toContain("<h1>Title</h1>");
  expect(html).toContain("<strong>bold</strong>");
  expect(html).toContain("<code>code</code>");
});

test("private page/share link: token shown once with hash stored, CSP/no-store, escaped content, revoke/expiry, owner isolation", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "pages-owner@example.test");
    const other = await registerUser(t.app, "pages-other@example.test");
    const page = await api(t.app, "POST", "/v1/pages", owner.token, {
      title: "Private <b>page</b>",
      markdown: "# Secret notes\n\n<script>alert('xss')</script>\n\nHello",
    });
    expect(page.status).toBe(201);
    const pageId = page.json.page.id;

    const created = await api(t.app, "POST", "/v1/shares", owner.token, { pageId, ttlSeconds: 3600 });
    expect(created.status).toBe(201);
    const token = created.json.token;
    expect(token.length).toBeGreaterThanOrEqual(32);
    expect(created.json.url).toContain(`/p/${token}`);
    const row = t.app.db.query("SELECT * FROM share_links WHERE id = ?").get(created.json.share.id) as any;
    expect(row.share_token_hash).toBe(sha256Hex(token));
    expect(row.share_token_hash).not.toBe(token);
    // List never returns the token or hash.
    const list = await api(t.app, "GET", "/v1/shares", owner.token);
    expect(list.status).toBe(200);
    expect(list.text).not.toContain(token);
    expect(list.text).not.toContain(row.share_token_hash);
    expect((await api(t.app, "GET", "/v1/shares", other.token)).json.shares).toEqual([]);
    expect((await api(t.app, "DELETE", `/v1/shares/${created.json.share.id}`, other.token)).status).toBe(404);

    // Public access before expiry with headers and escaped content.
    const pub = await api(t.app, "GET", `/p/${token}`);
    expect(pub.status).toBe(200);
    expect(pub.headers.get("cache-control")).toBe("no-store");
    expect(pub.headers.get("content-security-policy")).toContain("default-src 'none'");
    expect(pub.headers.get("x-content-type-options")).toBe("nosniff");
    expect(pub.text).toContain("&lt;script&gt;");
    expect(pub.text).not.toContain("<script>alert");
    expect(pub.text).toContain("Private &lt;b&gt;page&lt;/b&gt;");
    // Token never appears in logs.
    expect(t.logs.join("\n")).not.toContain(token);
    // views increment
    const after = t.app.db.query("SELECT views FROM share_links WHERE id = ?").get(created.json.share.id) as any;
    expect(after.views).toBe(1);

    // Unknown token -> 404.
    expect((await api(t.app, "GET", `/p/${"z".repeat(43)}`)).status).toBe(404);

    // Expired -> 410.
    const expired = await api(t.app, "POST", "/v1/shares", owner.token, { kind: "text", title: "Exp", content: "soon", ttlSeconds: 60 });
    t.app.db.query("UPDATE share_links SET expires_at = ? WHERE id = ?").run("2000-01-01T00:00:00.000Z", expired.json.share.id);
    const expRes = await api(t.app, "GET", `/p/${expired.json.token}`);
    expect(expRes.status).toBe(410);
    expect(expRes.json.error.code).toBe("share_expired");

    // Revoked -> 410.
    const revoked = await api(t.app, "DELETE", `/v1/shares/${created.json.share.id}`, owner.token);
    expect(revoked.status).toBe(200);
    const revRes = await api(t.app, "GET", `/p/${token}`);
    expect(revRes.status).toBe(410);
    expect(revRes.json.error.code).toBe("share_revoked");

    // Purge deletes row.
    const purge = await api(t.app, "DELETE", `/v1/shares/${created.json.share.id}?purge=1`, owner.token);
    expect(purge.status).toBe(200);
    expect(t.app.db.query("SELECT id FROM share_links WHERE id = ?").get(created.json.share.id)).toBeNull();
    expect(Audit.list(t.app.db, owner.userId).map((e) => e.event)).toContain("share.created");
  } finally {
    await t.stop();
  }
});

test("file share link serves blob content and stops after revoke", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "share-file@example.test");
    const up = await api(t.app, "POST", "/v1/files?name=doc.txt", owner.token, "shared file body", { "content-type": "text/plain" });
    expect(up.status).toBe(201);
    const created = await api(t.app, "POST", "/v1/shares", owner.token, { kind: "file", fileId: up.json.file.id });
    expect(created.status).toBe(201);
    const pub = await fetch(`${t.app.url}/p/${created.json.token}`);
    expect(pub.status).toBe(200);
    expect(await pub.text()).toBe("shared file body");
    expect(pub.headers.get("cache-control")).toBe("no-store");
    expect(pub.headers.get("content-security-policy")).toContain("default-src 'none'");
    // File delete makes the link 404 (file gone).
    await api(t.app, "DELETE", `/v1/files/${up.json.file.id}`, owner.token);
    expect((await api(t.app, "GET", `/p/${created.json.token}`)).status).toBe(404);
  } finally {
    await t.stop();
  }
});

test("public /p/:token is rate limited", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "share-rate@example.test");
    const created = await api(t.app, "POST", "/v1/shares", owner.token, { kind: "text", content: "hi", ttlSeconds: 3600 });
    const token = created.json.token;
    for (let i = 0; i < 60; i++) {
      const res = await api(t.app, "GET", `/p/${token}`);
      expect(res.status).toBe(200);
    }
    const limited = await api(t.app, "GET", `/p/${token}`);
    expect(limited.status).toBe(429);
    expect(limited.headers.get("retry-after")).toBeTruthy();
  } finally {
    await t.stop();
  }
});
