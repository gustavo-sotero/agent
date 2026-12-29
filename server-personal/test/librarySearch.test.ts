import { expect, test } from "bun:test";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";
import { sha256Hex } from "../src/shared/ids";

test("library hybrid search ranking, excerpts/source/citations, topK<=20, cross-user isolation", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "search-owner@example.test");
    await allowPolicy(t.app, owner.token);
    const other = await registerUser(t.app, "search-other@example.test");
    const docA = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "Alpha Guide",
      origin: "upload",
      content: "alpha beta gamma renewable energy solar panels storage",
    });
    const docB = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "Delta Guide",
      origin: "page",
      content: "delta epsilon unrelated cooking recipe",
    });
    expect(docA.status).toBe(201);
    expect(docB.status).toBe(201);
    const res = await api(t.app, "GET", "/v1/library/search?q=alpha%20solar&mode=hybrid", owner.token);
    expect(res.status).toBe(200);
    expect(res.json.mode).toBe("hybrid");
    expect(res.json.results.length).toBeGreaterThan(0);
    const top = res.json.results[0];
    expect(top.itemId).toBe(docA.json.item.id);
    expect(top.excerpt).toContain("alpha");
    expect(top.source.title).toBe("Alpha Guide");
    expect(top.source.origin).toBe("upload");
    expect(top.citation.itemId).toBe(docA.json.item.id);
    expect(typeof top.score).toBe("number");
    expect(top.score).toBeGreaterThan(0);
    // topK cap
    const capped = await api(t.app, "GET", "/v1/library/search?q=alpha&topK=999", owner.token);
    expect(capped.json.results.length).toBeLessThanOrEqual(20);
    // lexical mode deterministic
    const bm25 = await api(t.app, "GET", "/v1/library/search?q=recipe&mode=bm25", owner.token);
    expect(bm25.json.results[0].itemId).toBe(docB.json.item.id);
    // cross-user isolation
    const otherRes = await api(t.app, "GET", "/v1/library/search?q=alpha", other.token);
    expect(otherRes.json.results).toEqual([]);
    // content not logged
    expect(t.logs.join("\n")).not.toContain("renewable energy");
  } finally {
    await t.stop();
  }
});

test("library share token TTL/revoke/content and token redaction in logs", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "share-lib@example.test");
    await allowPolicy(t.app, owner.token);
    const other = await registerUser(t.app, "share-lib-other@example.test");
    const item = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "Shareable",
      content: "shareable content alpha",
    });
    const itemId = item.json.item.id;
    const share = await api(t.app, "POST", `/v1/library/items/${itemId}/share`, owner.token, { ttlSeconds: 3600 });
    expect(share.status).toBe(201);
    const token = share.json.token;
    const tokenHash = sha256Hex(token);
    expect(share.json.url).toContain(`/v1/library/content/${token}`);
    // no hash/token in list
    const list = await api(t.app, "GET", "/v1/library/shares", owner.token);
    expect(list.text).not.toContain(token);
    expect(list.text).not.toContain(tokenHash);
    // public content works
    const pub = await api(t.app, "GET", `/v1/library/content/${token}`);
    expect(pub.status).toBe(200);
    expect(pub.json.item.title).toBe("Shareable");
    expect(pub.json.item.content).toContain("shareable content");
    expect(t.logs.join("\n")).not.toContain(token);
    // expired -> 410
    const exp = await api(t.app, "POST", `/v1/library/items/${itemId}/share`, owner.token, { ttlSeconds: 60 });
    t.app.db.query("UPDATE library_shares SET expires_at = '2000-01-01T00:00:00.000Z' WHERE id = ?").run(exp.json.share.id);
    const expRes = await api(t.app, "GET", `/v1/library/content/${exp.json.token}`);
    expect(expRes.status).toBe(410);
    // other user cannot revoke
    expect((await api(t.app, "DELETE", `/v1/library/shares/${tokenHash}`, other.token)).status).toBe(404);
    // revoke by tokenHash -> 410
    const rev = await api(t.app, "DELETE", `/v1/library/shares/${tokenHash}`, owner.token);
    expect(rev.status).toBe(200);
    const revRes = await api(t.app, "GET", `/v1/library/content/${token}`);
    expect(revRes.status).toBe(410);
    expect(revRes.json.error.code).toBe("library_share_revoked");
  } finally {
    await t.stop();
  }
});
