import { expect, test } from "bun:test";
import { api, makeTestApp, registerUser } from "./helpers/app";
import { embedViaHost, HostEmbeddingError } from "../src/jobs/hostEmbeddings";
import { insertChunk } from "../src/library/chunks";
import { searchLibrary } from "../src/library/search";

const PUBLIC_LOOKUP = async () => [{ address: "93.184.216.34", family: 4 }];

test("embedViaHost runs index job with network none and validates structured results", async () => {
  const jobs: any[] = [];
  const client = {
    async runJob(job: any, timeoutMs?: number) {
      jobs.push({ job, timeoutMs });
      if (job.payload?.texts?.[0] === "fail") return { state: "failed", error: "host_boom" };
      if (job.payload?.texts?.[0] === "bad") return { state: "done", result: { vectors: [] } };
      return { state: "done", result: { vectors: job.payload.texts.map(() => [1, 0]), engine: "local" } };
    },
  };
  const res = await embedViaHost(client, ["alpha", "beta"], { userId: "u1", jobId: "unit", timeoutMs: 1234 });
  expect(res).toEqual({ vectors: [[1, 0], [1, 0]], engine: "local" });
  expect(jobs.length).toBe(1);
  expect(jobs[0].job).toEqual(
    expect.objectContaining({
      kind: "index",
      userId: "u1",
      network: { mode: "none" },
      payload: { texts: ["alpha", "beta"] },
    }),
  );
  expect(jobs[0].job.jobId).toMatch(/^unit_[0-9a-f]{16}$/);
  expect(jobs[0].timeoutMs).toBe(1234);

  expect((await embedViaHost(client, [])).vectors).toEqual([]);
  await expect(embedViaHost(undefined, ["alpha"])).rejects.toBeInstanceOf(HostEmbeddingError);
  await expect(embedViaHost(client, ["fail"])).rejects.toMatchObject({ code: "host_embedding_failed" });
  await expect(embedViaHost(client, ["bad"])).rejects.toMatchObject({ code: "host_embedding_invalid" });
});

test("library search embeds the query via agent-host index job and uses returned vectors", async () => {
  const indexCalls: any[] = [];
  const hostClient = {
    async runJob(job: any) {
      indexCalls.push(job);
      if (job.kind === "index") {
        return { state: "done", result: { vectors: job.payload.texts.map(() => [1, 0]), engine: "local" } };
      }
      return { state: "failed", error: "unexpected_kind" };
    },
    async cancelJob() {
      return { ok: true, cancelled: true };
    },
  };
  const t = makeTestApp(undefined, { hostClient: hostClient as any });
  try {
    const owner = await registerUser(t.app, "search-host-embed@example.test");
    const now = new Date();
    const ts = now.toISOString();
    const docId = "lib_host_embed_doc";
    t.app.db
      .query(
        `INSERT INTO library_items (id, user_id, title, origin, mime, size_bytes, sha256, file_id, sensitive, encrypted, status, retries, chunks_count, pending_delete, created_at, updated_at)
         VALUES (?, ?, 'Host Embed Doc', 'upload', 'text/plain', 24, ?, NULL, 0, 0, 'ready', 0, 1, 0, ?, ?)`,
      )
      .run(docId, owner.userId, "c".repeat(64), ts, ts);
    insertChunk(t.app.db, t.cfg, owner.userId, {
      itemId: docId,
      chunkIndex: 0,
      text: "unrelated words for lexical mismatch",
      tokenCount: 5,
      embedding: [1, 0],
      embeddingEngine: "local",
      sensitive: false,
      now,
    });

    const res = await api(t.app, "GET", "/v1/library/search?q=quantum%20query&mode=cosine", owner.token);
    expect(res.status).toBe(200);
    expect(res.json.results.length).toBe(1);
    expect(res.json.results[0].itemId).toBe(docId);
    expect(res.json.results[0].score).toBeCloseTo(1, 5);
    expect(indexCalls.length).toBe(1);
    expect(indexCalls[0].kind).toBe("index");
    expect(indexCalls[0].network).toEqual({ mode: "none" });
    expect(indexCalls[0].payload).toEqual({ texts: ["quantum query"] });
    expect(indexCalls[0].userId).toBe(owner.userId);

    // Without a host client or injected embed, local mode refuses to compute localEmbed in server.
    await expect(
      searchLibrary(t.app.db, t.cfg, owner.userId, "quantum query", { mode: "cosine" }),
    ).rejects.toMatchObject({ code: "host_unavailable" });
  } finally {
    await t.stop();
  }
});

test("sentinel collect embeds prev/next through agent-host index job and falls back conservatively on host failure", async () => {
  const pages: Record<string, string> = {
    "https://example.test/s": "alpha baseline security note",
  };
  const fetchImpl = (async (url: any) => {
    const u = String(url);
    if (u.endsWith("/robots.txt")) {
      return new Response("User-agent: *\nAllow: /", { status: 200, headers: { "content-type": "text/plain" } });
    }
    if (u in pages) return new Response(pages[u], { status: 200, headers: { "content-type": "text/html" } });
    return new Response("not found", { status: 404 });
  }) as any;
  const indexCalls: any[] = [];
  let failIndex = false;
  const hostClient = {
    async runJob(job: any) {
      indexCalls.push(job);
      if (job.kind !== "index") return { state: "failed", error: "unexpected_kind" };
      if (failIndex) return { state: "failed", error: "host_unavailable" };
      return { state: "done", result: { vectors: job.payload.texts.map(() => [1, 0]), engine: "local" } };
    },
    async cancelJob() {
      return { ok: true, cancelled: true };
    },
  };
  const t = makeTestApp(undefined, {
    hostClient: hostClient as any,
    deps: { fetchImpl, lookup: PUBLIC_LOOKUP },
  });
  try {
    const owner = await registerUser(t.app, "sentinel-host-embed@example.test");
    const created = await api(t.app, "POST", "/v1/watch-topics", owner.token, {
      name: "Host embed watch",
      objective: "security vulnerability",
      sources: [{ url: "https://example.test/s" }],
      schedule: "60",
      filters: { threshold: 0.1 },
      budget: 20, maxPerDay: 10, quietHours: { start: "22:00", end: "07:00", timezone: "UTC" },
    });
    expect(created.status).toBe(201);
    const topicId = created.json.topic.id;

    const baseline = await api(t.app, "POST", `/v1/watch-topics/${topicId}/collect`, owner.token, {});
    expect(baseline.json.result.status).toBe("ok");
    expect(indexCalls.length).toBe(0);

    pages["https://example.test/s"] = "alpha baseline security vulnerability critical advisory";
    const changed = await api(t.app, "POST", `/v1/watch-topics/${topicId}/collect`, owner.token, {});
    expect(changed.json.result.status).toBe("ok");
    expect(changed.json.result.collected).toBe(1);
    expect(indexCalls.length).toBe(1);
    expect(indexCalls[0].kind).toBe("index");
    expect(indexCalls[0].network).toEqual({ mode: "none" });
    expect(indexCalls[0].payload.texts.length).toBe(2);
    expect(indexCalls[0].payload.texts[0]).toContain("alpha baseline security note");
    expect(indexCalls[0].payload.texts[1]).toContain("critical advisory");
    expect(indexCalls[0].userId).toBe(owner.userId);

    // Host embedding failure does not crash collection; lexical change magnitude is used conservatively.
    failIndex = true;
    pages["https://example.test/s"] = "alpha baseline security vulnerability critical advisory patched";
    const fallback = await api(t.app, "POST", `/v1/watch-topics/${topicId}/collect`, owner.token, {});
    expect(fallback.json.result.status).toBe("ok");
    expect(fallback.json.result.collected).toBe(1);
    expect(indexCalls.length).toBe(2);
  } finally {
    await t.stop();
  }
});
