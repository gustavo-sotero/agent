import { expect, test } from "bun:test";
import { existsSync, readFileSync, readdirSync } from "node:fs";
import { join } from "node:path";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";
import { processLibraryItem } from "../src/library/ingest";
import { deleteLibraryItem, retryPendingLibraryDeletes, purgeLibraryByOrigin, libraryUsage } from "../src/library/retention";
import { loadFixture } from "./helpers/fixtures";

const fakeOcr = {
  name: "fake_ocr",
  async extract(input: any) {
    return `OCR text for ${input.fileName}: alpha beta searchable content`;
  },
};
const fakeTranscribe = {
  name: "fake_whisper",
  async transcribe() {
    return { text: "Transcript: decision to ship library search", engine: "local" };
  },
};

test("library ingest text/image/audio with fake workers, chunks ~800 tokens, embeddings recorded, metadata fixture shape", async () => {
  const t = makeTestApp(undefined, { deps: { ocrEngine: fakeOcr, transcribeAdapter: fakeTranscribe } });
  try {
    const owner = await registerUser(t.app, "lib-owner@example.test");
    await allowPolicy(t.app, owner.token);
    // text upload through multipart route
    const form = new FormData();
    form.set("file", new Blob(["hello library content ".repeat(500)], { type: "text/plain" }), "doc.txt");
    form.set("title", "Doc");
    form.set("origin", "upload");
    const created = await api(t.app, "POST", "/v1/library/items", owner.token, form);
    expect(created.status).toBe(201);
    const item = created.json.item;
    expect(item.status).toBe("ready");
    expect(item.sha256).toMatch(/^[0-9a-f]{64}$/);
    expect(item.chunks).toBeGreaterThanOrEqual(1);
    expect(item.engine).toContain("local");
    const chunkRows = t.app.db.query("SELECT * FROM library_chunks WHERE item_id = ?").all(item.id) as any[];
    expect(chunkRows.length).toBe(item.chunks);
    expect(chunkRows[0].embedding).toBeTruthy();
    expect(chunkRows[0].embedding_engine).toBe("local");
    expect(chunkRows[0].token_count).toBeLessThanOrEqual(900);
    // fixture shape contract
    const fixture = loadFixture<any>("library_item");
    expect(fixture.status).toBe("ready");
    expect(item).toEqual(expect.objectContaining({ id: expect.any(String), title: "Doc", origin: "upload", sha256: expect.any(String), status: "ready", chunks: expect.any(Number) }));

    // dedupe by sha256 returns same item
    const dup = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "Duplicate",
      content: "hello library content ".repeat(500),
    });
    expect(dup.status).toBe(200);
    expect(dup.json.dedupe ?? dup.json.existing ?? dup.json.deduped).toBe(true);
    expect(dup.json.item.id).toBe(item.id);

    // image via fake OCR
    const img = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "scan.png",
      mime: "image/png",
      contentBase64: Buffer.from("\x89PNG\r\n\x1a\nfakepngbytes").toString("base64"),
    });
    expect(img.status).toBe(201);
    expect(img.json.item.status).toBe("ready");
    expect(img.json.item.engine).toContain("fake_ocr");
    const ocrDer = t.app.db.query("SELECT * FROM library_derivatives WHERE item_id = ? AND kind = 'ocr'").get(img.json.item.id) as any;
    expect(ocrDer).toBeTruthy();
    expect(ocrDer.content).toContain("OCR text");

    // audio via fake transcribe
    const audio = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "memo.mp3",
      mime: "audio/mpeg",
      contentBase64: Buffer.from("ID3fakeaudio").toString("base64"),
    });
    expect(audio.status).toBe(201);
    expect(audio.json.item.status).toBe("ready");
    expect(audio.json.item.engine).toContain("local");
    const trDer = t.app.db.query("SELECT * FROM library_derivatives WHERE item_id = ? AND kind = 'transcript'").get(audio.json.item.id) as any;
    expect(trDer.content).toContain("Transcript");

    // content not in logs
    expect(t.logs.join("\n")).not.toContain("hello library content");
    expect(t.logs.join("\n")).not.toContain("OCR text for");

    // list/get/other isolation
    const list = await api(t.app, "GET", "/v1/library/items", owner.token);
    expect(list.json.items.length).toBe(3);
    const other = await registerUser(t.app, "lib-other@example.test");
    expect((await api(t.app, "GET", `/v1/library/items/${item.id}`, other.token)).status).toBe(404);
    expect((await api(t.app, "GET", "/v1/library/items", other.token)).json.items).toEqual([]);
  } finally {
    await t.stop();
  }
});

test("sensitive flag encrypts at rest (DB/files no plaintext canary) and sensitive search still works", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "lib-sensitive@example.test");
    await allowPolicy(t.app, owner.token);
    const canary = "sensitive-canary-account-number-987654321";
    const content = `My statement ${canary} shows balance alpha`;
    const res = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "bank.txt",
      origin: "upload",
      sensitive: true,
      content,
    });
    expect(res.status).toBe(201);
    const item = res.json.item;
    expect(item.sensitive).toBe(true);
    expect(item.encrypted).toBe(true);
    // DB rows carry no plaintext content
    const dbDump = JSON.stringify([
      t.app.db.query("SELECT * FROM library_items").all(),
      t.app.db.query("SELECT * FROM library_chunks").all(),
      t.app.db.query("SELECT * FROM library_derivatives").all(),
    ]);
    expect(dbDump).not.toContain(canary);
    // FTS table has no plaintext
    const ftsDump = JSON.stringify(t.app.db.query("SELECT * FROM library_chunks_fts").all());
    expect(ftsDump).not.toContain(canary);
    // original file bytes encrypted on disk
    const fileRow = t.app.db.query("SELECT path FROM files WHERE id = ?").get(item.fileId) as any;
    const disk = readFileSync(join(t.dir, "files", fileRow.path), "utf8");
    expect(disk).not.toContain(canary);
    expect(t.logs.join("\n")).not.toContain(canary);
    // search still finds via decrypted chunk text
    const search = await api(t.app, "GET", "/v1/library/search?q=alpha", owner.token);
    expect(search.status).toBe(200);
    expect(search.json.results.length).toBeGreaterThan(0);
    expect(search.json.results[0].itemId).toBe(item.id);
  } finally {
    await t.stop();
  }
});

test("delete/purge removes original file/chunks/FTS/embeddings/derivatives/share tokens and pendingDelete retries; purge-by-origin/usage", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "lib-delete@example.test");
    await allowPolicy(t.app, owner.token);
    const a = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "one.txt",
      origin: "email",
      content: "delete canary one content alpha",
    });
    const b = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "two.txt",
      origin: "upload",
      content: "delete canary two content beta",
    });
    expect(a.status).toBe(201);
    expect(b.status).toBe(201);
    const itemId = a.json.item.id;
    const fileId = a.json.item.fileId;
    const share = await api(t.app, "POST", `/v1/library/items/${itemId}/share`, owner.token, { ttlSeconds: 3600 });
    expect(share.status).toBe(201);
    const token = share.json.token;
    const fileRow = t.app.db.query("SELECT path FROM files WHERE id = ?").get(fileId) as any;

    // simulate deletion failure -> pendingDelete, not reported success
    const pending = deleteLibraryItem(t.app.db, t.cfg, owner.userId, itemId, { now: new Date(), failBlobDelete: true });
    expect(pending.deleted).toBe(false);
    expect(pending.pendingDelete).toBe(true);
    const pendingRow = t.app.db.query("SELECT pending_delete, status FROM library_items WHERE id = ?").get(itemId) as any;
    expect(pendingRow.pending_delete).toBe(1);
    expect(existsSync(join(t.dir, "files", fileRow.path))).toBe(true);
    // retry completes and removes everything
    const retried = retryPendingLibraryDeletes(t.app.db, t.cfg, owner.userId, { now: new Date() });
    expect(retried.deleted).toBe(1);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM library_items WHERE id = ?").get(itemId) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM library_chunks WHERE item_id = ?").get(itemId) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM library_chunks_fts WHERE item_id = ?").get(itemId) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM library_derivatives WHERE item_id = ?").get(itemId) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM library_shares WHERE item_id = ?").get(itemId) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM files WHERE id = ?").get(fileId) as any).toHaveProperty("n", 0);
    expect(existsSync(join(t.dir, "files", fileRow.path))).toBe(false);
    expect((await api(t.app, "GET", `/v1/library/content/${token}`)).status).toBe(404);

    // purge-by-origin removes remaining email origin items; upload survives
    const c = await api(t.app, "POST", "/v1/library/items", owner.token, { title: "mail2.txt", origin: "email", content: "another email canary" });
    expect(c.status).toBe(201);
    const purge = await api(t.app, "POST", "/v1/library/purge-by-origin", owner.token, { origin: "email" });
    expect(purge.status).toBe(200);
    expect(purge.json.purged).toBe(1);
    const remaining = await api(t.app, "GET", "/v1/library/items", owner.token);
    expect(remaining.json.items.map((i: any) => i.id)).toEqual([b.json.item.id]);

    // usage endpoint
    const usage = await api(t.app, "GET", "/v1/library/usage", owner.token);
    expect(usage.status).toBe(200);
    expect(usage.json.usage.items).toBe(1);
    expect(usage.json.usage.quotaBytes).toBe(5 * 1024 * 1024 * 1024);
    const ret = await api(t.app, "GET", "/v1/library/retention", owner.token);
    expect(ret.status).toBe(200);
    expect(ret.json.retention.purgeByOrigin).toBe(true);
    const directUsage = libraryUsage(t.app.db, owner.userId);
    expect(directUsage.items).toBe(1);
    void purgeLibraryByOrigin;
  } finally {
    await t.stop();
  }
});

test("job failure/retry state is visible and retry succeeds", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "lib-retry@example.test");
    await allowPolicy(t.app, owner.token);
    const created = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "retry.txt",
      content: "retry content",
      process: false,
    });
    expect(created.status).toBe(201);
    const itemId = created.json.item.id;
    let failOnce = true;
    const failed = await processLibraryItem(t.app.db, t.cfg, owner.userId, itemId, {
      now: new Date(),
      jobFailure: () => {
        if (failOnce) {
          failOnce = false;
          return new Error("ocr_engine_unavailable");
        }
        return null;
      },
    });
    expect(failed.status).toBe("failed");
    expect(failed.error).toContain("ocr_engine_unavailable");
    expect(failed.retries).toBe(1);
    const ready = await processLibraryItem(t.app.db, t.cfg, owner.userId, itemId, { now: new Date() });
    expect(ready.status).toBe("ready");
    expect(ready.chunks).toBeGreaterThanOrEqual(1);
    expect(ready.retries).toBe(1);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM jobs WHERE kind = 'index'").get() as any).toHaveProperty("n", 1);
  } finally {
    await t.stop();
  }
});
