import { expect, test } from "bun:test";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { api, allowPolicy, makeTestApp, registerUser, TEST_SECRET } from "./helpers/app";
import { createHost } from "../src/host/main";
import { InternalClient } from "../src/jobs/internalClient";
import { createLogger } from "../src/shared/log";
import { ingestInboundMail } from "../src/mail/ingest";
import { storeAppDataSnapshot, getAppDataSnapshot } from "../src/mcp/appData";
import { runRetention } from "../src/observability/retention";
import { ApiTranscribeAdapter } from "../src/host/workers/transcribe";
import { localEmbed } from "../src/host/workers/index";
import { chunkText } from "../src/library/chunks";
import { saveFile } from "../src/files/store";
import { userUsedBytes } from "../src/files/quota";
import { deleteMeetingTranscript } from "../src/meetings/notes";
import { createMeeting } from "../src/meetings/meetings";
import { createOrUpdateSubscription } from "../src/guardian/subscriptions";
import { createObligation } from "../src/guardian/obligations";
import { runRoomTurn } from "../src/rooms/runner";

const DAY = 24 * 60 * 60 * 1000;
const silent = () => createLogger({ sink: () => {}, level: "error" });

function scanDb(db: any, tables: string[]): string {
  return JSON.stringify(tables.map((table) => db.query(`SELECT * FROM ${table}`).all()));
}

test("H4 host OCR/transcribe/index workers accept confined filePath, workspace/timeout/killTree, and reject traversal", async () => {
  const dir = mkdtempSync(join(tmpdir(), "host-h4-"));
  mkdirSync(join(dir, "files", "u1", "f1"), { recursive: true });
  writeFileSync(join(dir, "files", "u1", "f1", "doc.png"), Buffer.from("pngbytes"));
  let ocrData = "";
  let trInput: any = null;
  let trOpts: any = null;
  const fakeOcr = {
    name: "fake_ocr",
    async extract(input: any) {
      ocrData = new TextDecoder().decode(input.data);
      return "ocr ok";
    },
  };
  const fakeTr = {
    name: "fake_tr",
    async transcribe(input: any, opts: any) {
      trInput = input;
      trOpts = opts;
      return { text: "tr ok", engine: "fake" };
    },
  };
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: dir,
    secret: TEST_SECRET,
    logger: silent(),
    ocrEngine: fakeOcr,
    transcribeAdapter: fakeTr,
  });
  try {
    const client = new InternalClient({ baseUrl: host.url, secret: TEST_SECRET });
    const ocr = await client.runJob({
      id: "h4_ocr_1",
      kind: "ocr",
      payload: { filePath: "u1/f1/doc.png", mime: "image/png", fileName: "doc.png", timeoutMs: 1000 },
    });
    expect(ocr.state).toBe("done");
    expect(ocrData).toBe("pngbytes");
    expect((ocr.result as any).text).toBe("ocr ok");

    const tr = await client.runJob({
      id: "h4_tr_1",
      kind: "transcribe",
      payload: { filePath: "u1/f1/doc.png", mime: "audio/wav", fileName: "doc.wav", timeoutMs: 1234 },
    });
    expect(tr.state).toBe("done");
    expect(trInput.filePath).toContain("files");
    expect(trOpts.workspace).toContain("workspaces");
    expect(trOpts.timeoutMs).toBe(1234);
    expect(typeof trOpts.killTree).toBe("function");
    expect((tr.result as any).text).toBe("tr ok");

    const idx = await client.runJob({ id: "h4_index_1", kind: "index", payload: { texts: ["alpha beta"] } });
    expect(idx.state).toBe("done");
    expect((idx.result as any).vectors[0]).toEqual(localEmbed("alpha beta"));

    const escaped = await client.runJob({
      id: "h4_ocr_bad",
      kind: "ocr",
      payload: { filePath: "../data.db", mime: "image/png" },
    });
    expect(escaped.state).toBe("failed");
    expect(String(escaped.error)).toContain("invalid_file_path");
  } finally {
    await host.stop();
    rmSync(dir, { recursive: true, force: true });
  }
});

test("H4 library OCR/transcribe delegate to agent-host jobs with filePath and sensitive staging cleanup", async () => {
  const jobs: any[] = [];
  const fakeHost = {
    async runJob(job: any) {
      jobs.push(job);
      if (job.kind === "ocr") return { state: "done", result: { text: "OCR HOST TEXT alpha", engine: "host_ocr" } };
      if (job.kind === "transcribe") return { state: "done", result: { text: "TRANSCRIBE HOST TEXT beta", engine: "host_whisper" } };
      if (job.kind === "index") {
        const texts = Array.isArray(job.payload?.texts) ? job.payload.texts : [];
        return { state: "done", result: { vectors: texts.map((t: string) => localEmbed(t)), engine: "local" } };
      }
      return { state: "failed", error: "unexpected_kind" };
    },
    async cancelJob() {
      return { ok: true, cancelled: true };
    },
  };
  const t = makeTestApp(undefined, { deps: { hostClient: fakeHost as any } });
  try {
    const owner = await registerUser(t.app, "h4-lib@example.test");
    await allowPolicy(t.app, owner.token);
    const img = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "scan.png",
      mime: "image/png",
      contentBase64: Buffer.from("\x89PNG\r\n\x1a\nfakepngbytes").toString("base64"),
    });
    expect(img.status).toBe(201);
    expect(img.json.item.status).toBe("ready");
    expect(img.json.item.engine).toContain("host_ocr");
    const ocrJob = jobs.find((j) => j.kind === "ocr");
    expect(ocrJob).toBeTruthy();
    expect(typeof ocrJob.payload.filePath).toBe("string");

    const audio = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "memo.mp3",
      mime: "audio/mpeg",
      contentBase64: Buffer.from("ID3fakeaudio").toString("base64"),
    });
    expect(audio.status).toBe(201);
    expect(audio.json.item.engine).toContain("host_whisper");
    const trJob = jobs.find((j) => j.kind === "transcribe");
    expect(trJob).toBeTruthy();
    expect(typeof trJob.payload.filePath).toBe("string");

    const sensitive = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "secret.png",
      mime: "image/png",
      sensitive: true,
      contentBase64: Buffer.from("\x89PNG\r\n\x1a\nsecretbytes").toString("base64"),
    });
    expect(sensitive.status).toBe(201);
    const stagedJob = jobs.filter((j) => j.kind === "ocr").at(-1);
    expect(stagedJob.payload.filePath).toStartWith(".host-staging/");
    // Staging file used to hand decrypted bytes to the host is removed after the job.
    expect(existsSync(join(t.dir, "files", stagedJob.payload.filePath))).toBe(false);
  } finally {
    await t.stop();
  }
});

test("H4 meeting transcription routes to host and enforces API transcription daily limit", async () => {
  const hostJobs: any[] = [];
  const fakeHost = {
    async runJob(job: any) {
      hostJobs.push(job);
      if (job.kind === "transcribe") return { state: "done", result: { text: "Decision: approve", engine: "api" } };
      return { state: "failed", error: "unexpected_kind" };
    },
    async cancelJob() {
      return { ok: true, cancelled: true };
    },
  };
  const t = makeTestApp(
    {
      TRANSCRIBE_ENGINE: "api",
      TRANSCRIBE_BASE_URL: "https://transcribe.example.test/v1/transcribe",
      TRANSCRIBE_KEY: "transcribe-key-0123456789",
      TRANSCRIBE_DAILY_LIMIT: "1",
    },
    { deps: { hostClient: fakeHost as any } },
  );
  try {
    const owner = await registerUser(t.app, "h4-meeting-cap@example.test");
    const makeUpload = async (title: string) => {
      const m = await api(t.app, "POST", "/v1/meetings", owner.token, { title });
      const form = new FormData();
      form.set("file", new Blob(["audio bytes"], { type: "audio/wav" }), "call.wav");
      form.set("consent", "true");
      form.set("consent_at", new Date().toISOString());
      return api(t.app, "POST", `/v1/meetings/${m.json.meeting.id}/notes`, owner.token, form);
    };
    const first = await makeUpload("Cap one");
    expect(first.status).toBe(201);
    expect(first.json.media.engine).toBe("api");
    expect(hostJobs.filter((j) => j.kind === "transcribe").length).toBe(1);
    expect(typeof hostJobs[0].payload.filePath).toBe("string");
    const usageRows = t.app.db
      .query("SELECT quantity FROM usage WHERE user_id = ? AND kind = 'transcribe_api'")
      .all(owner.userId) as any[];
    expect(usageRows.length).toBe(1);
    expect(Number(usageRows[0].quantity)).toBe(1);

    const second = await makeUpload("Cap two");
    expect(second.status).toBe(502);
    expect(second.json.error.code).toBe("transcription_failed");
    expect(hostJobs.filter((j) => j.kind === "transcribe").length).toBe(1);

    // Direct adapter reserves usage too and refuses before calling the provider.
    let fetchCalls = 0;
    const adapter = new ApiTranscribeAdapter(t.cfg);
    const res = await adapter
      .transcribe(
        { data: Buffer.from("audio"), mime: "audio/wav", fileName: "a.wav" },
        {
          config: t.cfg,
          db: t.app.db,
          userId: owner.userId,
          fetchImpl: (async () => {
            fetchCalls += 1;
            return new Response(JSON.stringify({ text: "late" }), { status: 200 });
          }) as any,
        },
      )
      .then(() => "ok")
      .catch((err) => String(err));
    expect(res).toContain("transcribe_daily_limit");
    expect(fetchCalls).toBe(0);
  } finally {
    await t.stop();
  }
});

test("H5 meeting brief/suggestions/summary/sync/handoff never leak plaintext canaries; delete clears brief and derivatives", async () => {
  const fakeTranscribe = {
    name: "fake",
    async transcribe() {
      return { text: "Decision: SHIP-CANARY-1111. Action item: TASK-CANARY-2222", engine: "local" };
    },
  };
  const fakeModel = async () => ({
    decisions: ["SHIP-CANARY-1111"],
    commitments: ["COMMIT-CANARY-3333"],
    questions: ["QUESTION-CANARY-4444"],
    suggestions: {
      tasks: [{ title: "TASK-CANARY-2222" }],
      memories: [{ text: "MEM-CANARY-5555" }],
      followupDraft: { to: "alice@example.test", subject: "FOLLOW-CANARY-6666", body: "FOLLOWBODY-CANARY-7777" },
    },
  });
  const t = makeTestApp(undefined, { deps: { transcribeAdapter: fakeTranscribe, extractModel: fakeModel } });
  try {
    const owner = await registerUser(t.app, "h5-meeting@example.test");
    await allowPolicy(t.app, owner.token);
    const canaries = [
      "MAIL-CANARY-8888",
      "LIB-CANARY-9999",
      "SENTINEL-CANARY-1010",
      "SHIP-CANARY-1111",
      "TASK-CANARY-2222",
      "COMMIT-CANARY-3333",
      "QUESTION-CANARY-4444",
      "MEM-CANARY-5555",
      "FOLLOW-CANARY-6666",
      "FOLLOWBODY-CANARY-7777",
    ];
    await ingestInboundMail(
      t.app.db,
      t.cfg,
      {
        message_id: "h5-mail-1",
        from: "alice@example.test",
        to: "agent@example.test",
        subject: "Planning sync",
        body: `Planning body ${canaries[0]}`,
      },
      { userId: owner.userId },
    );
    await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "Planning doc",
      content: `planning library ${canaries[1]}`,
    });
    const ts = new Date().toISOString();
    t.app.db
      .query("INSERT INTO watch_topics (id, user_id, name, objective, sources_json, schedule, filters_json, created_at, updated_at) VALUES (?, ?, ?, ?, '[]', '60', '{}', ?, ?)")
      .run("wt_h5", owner.userId, "Planning sentinel", "planning", ts, ts);
    t.app.db
      .query(
        "INSERT INTO watch_evidence (id, user_id, topic_id, dedupe_key, source_url, content_sha256, changed, relevant, relevance, threshold, citations_json, summary, fired, captured_at, created_at) VALUES (?, ?, ?, ?, ?, ?, 1, 1, 0.9, 0.3, ?, ?, 1, ?, ?)",
      )
      .run(
        "wev_h5",
        owner.userId,
        "wt_h5",
        "dk-h5",
        "https://example.test/",
        "a".repeat(64),
        JSON.stringify([{ source: "https://example.test/", url: "https://example.test/" }]),
        `Planning finding ${canaries[2]}`,
        ts,
        ts,
      );
    storeAppDataSnapshot(t.app.db, owner.userId, "people", { people: [{ id: "p1", name: "Alice", email: "alice@example.test" }] }, { now: new Date() });
    storeAppDataSnapshot(
      t.app.db,
      owner.userId,
      "calendar",
      { events: [{ id: "cal1", title: "Planning review", startsAt: "2026-12-29T10:00:00Z" }] },
      { now: new Date() },
    );
    const meeting = await api(t.app, "POST", "/v1/meetings", owner.token, {
      title: "Planning",
      attendees: [{ name: "Alice", email: "alice@example.test" }],
    });
    const id = meeting.json.meeting.id;
    const briefRes = await api(t.app, "POST", `/v1/meetings/${id}/brief/prepare`, owner.token, { requestAppData: false });
    expect(briefRes.status).toBe(200);
    expect(briefRes.json.brief.sections.calendar.length).toBeGreaterThanOrEqual(1);
    expect(briefRes.json.brief.sections.calendar[0].citation.kind).toBe("calendar");
    expect(briefRes.json.brief.sections.threads.length).toBeGreaterThanOrEqual(1);
    expect(briefRes.json.brief.sections.docs.length).toBeGreaterThanOrEqual(1);
    expect(briefRes.json.brief.sections.sentinel.length).toBeGreaterThanOrEqual(1);
    for (const c of canaries.slice(0, 3)) {
      expect(JSON.stringify(briefRes.json.brief)).not.toContain(c);
      expect((t.app.db.query("SELECT brief_json FROM meetings WHERE id = ?").get(id) as any).brief_json).not.toContain(c);
    }
    const storedBrief = (t.app.db.query("SELECT brief_json FROM meetings WHERE id = ?").get(id) as any).brief_json;
    expect(storedBrief).toStartWith("v1:");

    const form = new FormData();
    form.set("file", new Blob(["audio bytes"], { type: "audio/mpeg" }), "meeting.mp3");
    form.set("consent", "true");
    form.set("consent_at", new Date().toISOString());
    const uploaded = await api(t.app, "POST", `/v1/meetings/${id}/notes`, owner.token, form);
    expect(uploaded.status).toBe(201);

    // Authorized API still returns summary/suggestions content.
    const summaryRes = await api(t.app, "GET", `/v1/meetings/${id}/summary`, owner.token);
    expect(summaryRes.status).toBe(200);
    expect(summaryRes.json.summary.decisions[0]).toBe("SHIP-CANARY-1111");
    expect(summaryRes.json.suggestions.length).toBe(3);

    const scanTables = [
      "meetings",
      "meeting_media",
      "meeting_transcripts",
      "meeting_chunks",
      "meeting_suggestions",
      "sync_changes",
      "audit",
      "jobs",
    ];
    const dump = scanDb(t.app.db, scanTables);
    for (const c of canaries) {
      expect(dump).not.toContain(c);
      expect(t.logs.join("\n")).not.toContain(c);
    }
    const latestSync = t.app.db
      .query("SELECT payload FROM sync_changes WHERE user_id = ? AND entity = 'meeting_summary' ORDER BY seq DESC LIMIT 1")
      .get(owner.userId) as any;
    const sp = JSON.parse(latestSync.payload);
    expect(sp.id).toBe(id);
    expect(sp.title).toBe("Planning");
    expect(sp.suggestions.tasks.length).toBe(1);
    expect(sp.suggestions.memories.length).toBe(1);
    expect(sp.suggestions.followupDraft).toBeTruthy();
    expect(Object.keys(sp.suggestions.tasks[0]).sort()).toEqual(["id", "kind", "status"]);
    expect(sp.summary).toBeUndefined();
    const handoff = t.app.db
      .query("SELECT payload FROM sync_changes WHERE user_id = ? AND entity = 'handoff' AND payload LIKE ?")
      .get(owner.userId, `%${id}%`) as any;
    expect(handoff).toBeTruthy();
    for (const c of canaries) expect(handoff.payload).not.toContain(c);

    const del = await api(t.app, "DELETE", `/v1/meetings/${id}/transcript`, owner.token);
    expect(del.status).toBe(200);
    const row = t.app.db.query("SELECT brief_json, summary_ciphertext, extraction_ciphertext FROM meetings WHERE id = ?").get(id) as any;
    expect(row.brief_json).toBeNull();
    expect(row.summary_ciphertext).toBeNull();
    expect(row.extraction_ciphertext).toBeNull();
    const afterDump = scanDb(t.app.db, scanTables);
    for (const c of canaries) expect(afterDump).not.toContain(c);
    const handoffsAfter = t.app.db.query("SELECT payload FROM sync_changes WHERE user_id = ? AND entity = 'handoff'").all(owner.userId) as any[];
    expect(handoffsAfter.some((h) => String(h.payload).includes(id))).toBe(false);
  } finally {
    await t.stop();
  }
});

test("M1 guardian financial merchant/amount canaries never copied into sync/audit/usage/jobs/approvals", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "m1-guardian@example.test");
    const merchantCanary = "MERCHANT-CANARY-4242";
    const ingested = await ingestInboundMail(
      t.app.db,
      t.cfg,
      {
        message_id: "m1-mail-1",
        from: "billing@example.test",
        to: "agent@example.test",
        subject: "Receipt",
        body: `Merchant: ${merchantCanary}\nTotal: R$ 120,00\nDate: 2026-12-16\nMonthly subscription renewal on 2027-01-16`,
      },
      { userId: owner.userId },
    );
    const extracted = await api(t.app, "POST", "/v1/guardian/extract", owner.token, { source: { kind: "mail", id: ingested.message.id } });
    expect(extracted.status).toBe(201);
    expect(extracted.json.receipt.merchant).toBe(merchantCanary);

    const subMerchant = "SUB-CANARY-7373";
    const sub = await api(t.app, "POST", "/v1/subscriptions", owner.token, {
      merchant: subMerchant,
      amountCents: 987654,
      currency: "GBP",
      billingCycle: "monthly",
    });
    expect(sub.status).toBe(201);
    const subId = sub.json.subscription.id;

    // Cancel/dispute requires approval; neither approval nor job payload may copy merchant.
    const blocked = await api(t.app, "POST", `/v1/subscriptions/${subId}/cancel`, owner.token, {});
    expect(blocked.status).toBe(202);
    await api(t.app, "POST", `/v1/approvals/${blocked.json.approvalId}/respond`, owner.token, { decision: "approve" });
    const requested = await api(t.app, "POST", `/v1/subscriptions/${subId}/cancel`, owner.token, {
      grantId: blocked.json.approvalId,
      approvedActionHash: blocked.json.actionHash,
    });
    expect(requested.status).toBe(202);
    const scan = scanDb(t.app.db, ["sync_changes", "audit", "usage", "jobs", "approvals"]);
    expect(scan).not.toContain(merchantCanary);
    expect(scan).not.toContain(subMerchant);
    expect(scan).not.toContain("987654");
    const job = t.app.db.query("SELECT payload FROM jobs WHERE id = ?").get(requested.json.job.id) as any;
    expect(job.payload).not.toContain(subMerchant);
  } finally {
    await t.stop();
  }
});

test("M2 retention aligns cleanup with rule columns, honors per-meeting retention_days with blobs/derivatives, expires snapshots", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "m2-retention@example.test");
    const now = new Date("2026-12-20T12:00:00Z");
    const old = new Date(now.getTime() - 800 * DAY);
    // Receipt created_at old but issued_at recent -> still expired by rule created_at.
    t.app.db
      .query(
        "INSERT INTO receipts (id, user_id, source_kind, source_id, source_hash, payload_ciphertext, confidence, status, issued_at, created_at, updated_at) VALUES (?, ?, 'mail', 'src', 'h', 'v1:x', 0.9, 'confirmed', ?, ?, ?)",
      )
      .run("rcp_old_created", owner.userId, now.toISOString(), old.toISOString(), old.toISOString());
    // Receipt created_at recent but issued_at old -> must survive.
    t.app.db
      .query(
        "INSERT INTO receipts (id, user_id, source_kind, source_id, source_hash, payload_ciphertext, confidence, status, issued_at, created_at, updated_at) VALUES (?, ?, 'mail', 'src2', 'h2', 'v1:x', 0.9, 'confirmed', ?, ?, ?)",
      )
      .run("rcp_new_created", owner.userId, old.toISOString(), now.toISOString(), now.toISOString());
    const oldSub = createOrUpdateSubscription(
      t.app.db,
      t.cfg,
      owner.userId,
      { merchant: "OldSub", amountCents: 100, currency: "USD", renewalAt: new Date(now.getTime() + 30 * DAY).toISOString(), receiptId: null },
      { now: old },
    );
    createObligation(
      t.app.db,
      owner.userId,
      { kind: "renewal", title: "Renewal", dueAt: new Date(now.getTime() + 30 * DAY).toISOString(), subscriptionId: oldSub.subscription.id },
      old,
    );

    // Expired app snapshot is deleted on read.
    storeAppDataSnapshot(t.app.db, owner.userId, "tasks", { tasks: [{ id: "t1", title: "x" }] }, { now, ttlSeconds: 1 });
    const stale = getAppDataSnapshot(t.app.db, owner.userId, "tasks", { now: new Date(now.getTime() + 2000) });
    expect(stale.available).toBe(false);
    expect(stale.stale).toBe(true);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM app_data_snapshots WHERE user_id = ?").get(owner.userId) as any).n).toBe(0);
    storeAppDataSnapshot(t.app.db, owner.userId, "tasks", { tasks: [] }, { now: new Date(now.getTime() - 8 * DAY), ttlSeconds: 3600 });

    // Per-meeting retention: 90d meeting keeps 40d-old transcript/media; 10d meeting purges blobs/brief.
    const mLong = await api(t.app, "POST", "/v1/meetings", owner.token, { title: "Long retention", retentionDays: 90 });
    const mShort = await api(t.app, "POST", "/v1/meetings", owner.token, { title: "Short retention", retentionDays: 10 });
    for (const [i, m] of [mLong, mShort].entries()) {
      const form = new FormData();
      form.set("file", new Blob([`text notes ${i}`], { type: "text/plain" }), `old-${i}.txt`);
      form.set("consent", "true");
      form.set("consent_at", "2026-12-16T10:00:00.000Z");
      const up = await api(t.app, "POST", `/v1/meetings/${m.json.meeting.id}/notes`, owner.token, form);
      expect(up.status).toBe(201);
      await api(t.app, "POST", `/v1/meetings/${m.json.meeting.id}/brief/prepare`, owner.token, { requestAppData: false });
    }
    const longId = mLong.json.meeting.id;
    const shortId = mShort.json.meeting.id;
    const fortyDaysAgo = new Date(now.getTime() - 40 * DAY).toISOString();
    const twentyDaysAgo = new Date(now.getTime() - 20 * DAY).toISOString();
    for (const table of ["meeting_media", "meeting_transcripts", "meeting_chunks", "meeting_suggestions"]) {
      t.app.db.query(`UPDATE ${table} SET created_at = ? WHERE meeting_id = ?`).run(fortyDaysAgo, longId);
      t.app.db.query(`UPDATE ${table} SET created_at = ? WHERE meeting_id = ?`).run(twentyDaysAgo, shortId);
    }
    const shortMedia = t.app.db.query("SELECT * FROM meeting_media WHERE meeting_id = ?").get(shortId) as any;
    const shortFile = t.app.db.query("SELECT path FROM files WHERE id = ?").get(shortMedia.file_id) as any;
    expect(existsSync(join(t.dir, "files", shortFile.path))).toBe(true);

    const result = runRetention(t.app.db, { now, config: t.cfg });
    expect(result.failures).toEqual([]);
    expect(t.app.db.query("SELECT id FROM receipts WHERE id = 'rcp_old_created'").get()).toBeNull();
    expect(t.app.db.query("SELECT id FROM receipts WHERE id = 'rcp_new_created'").get()).toBeTruthy();
    expect(t.app.db.query("SELECT id FROM subscriptions WHERE id = ?").get(oldSub.subscription.id)).toBeNull();
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM obligations WHERE subscription_id = ?").get(oldSub.subscription.id) as any).toHaveProperty("n", 0);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM app_data_snapshots WHERE user_id = ?").get(owner.userId) as any).n).toBe(0);

    expect((t.app.db.query("SELECT COUNT(*) AS n FROM meeting_media WHERE meeting_id = ?").get(longId) as any).n).toBe(1);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM meeting_transcripts WHERE meeting_id = ?").get(longId) as any).n).toBe(1);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM meeting_media WHERE meeting_id = ?").get(shortId) as any).n).toBe(0);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM meeting_transcripts WHERE meeting_id = ?").get(shortId) as any).n).toBe(0);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM meeting_chunks WHERE meeting_id = ?").get(shortId) as any).n).toBe(0);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM meeting_suggestions WHERE meeting_id = ?").get(shortId) as any).n).toBe(0);
    expect(existsSync(join(t.dir, "files", shortFile.path))).toBe(false);
    const shortRow = t.app.db.query("SELECT brief_json, summary_ciphertext, transcript_status FROM meetings WHERE id = ?").get(shortId) as any;
    expect(shortRow.brief_json).toBeNull();
    expect(shortRow.summary_ciphertext).toBeNull();
    expect(shortRow.transcript_status).toBe("expired");
  } finally {
    await t.stop();
  }
});

test("M3 shared mail attachment library item/file survives first thread delete and retention; meeting media clones file reference", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "m3-shared@example.test");
    await allowPolicy(t.app, owner.token);
    const bytes = Buffer.from("shared attachment canary content");
    const m1 = await ingestInboundMail(
      t.app.db,
      t.cfg,
      {
        message_id: "m3-mail-1",
        from: "a@example.test",
        to: "agent@example.test",
        subject: "First",
        body: "first body",
        attachments: [{ filename: "note.txt", content_type: "text/plain", content_base64: bytes.toString("base64") }],
      },
      { userId: owner.userId },
    );
    const m2 = await ingestInboundMail(
      t.app.db,
      t.cfg,
      {
        message_id: "m3-mail-2",
        from: "a@example.test",
        to: "agent@example.test",
        subject: "Second",
        body: "second body",
        attachments: [{ filename: "note.txt", content_type: "text/plain", content_base64: bytes.toString("base64") }],
      },
      { userId: owner.userId },
    );
    const att1 = m1.message.attachments[0];
    const att2 = m2.message.attachments[0];
    expect(att1.libraryItemId).toBe(att2.libraryItemId);
    const libId = att1.libraryItemId;
    const fileId = att1.fileId;
    const fileRow = t.app.db.query("SELECT path FROM files WHERE id = ?").get(fileId) as any;
    const blobPath = join(t.dir, "files", fileRow.path);
    expect(existsSync(blobPath)).toBe(true);

    const del1 = await api(t.app, "DELETE", `/v1/mail/threads/${m1.thread.id}`, owner.token);
    expect(del1.status).toBe(200);
    expect((await api(t.app, "GET", `/v1/mail/threads/${m2.thread.id}`, owner.token)).status).toBe(200);
    expect((await api(t.app, "GET", `/v1/library/items/${libId}`, owner.token)).status).toBe(200);
    expect(t.app.db.query("SELECT id FROM files WHERE id = ?").get(fileId)).toBeTruthy();
    expect(existsSync(blobPath)).toBe(true);

    const del2 = await api(t.app, "DELETE", `/v1/mail/threads/${m2.thread.id}`, owner.token);
    expect(del2.status).toBe(200);
    expect(t.app.db.query("SELECT id FROM library_items WHERE id = ?").get(libId)).toBeNull();
    expect(t.app.db.query("SELECT id FROM files WHERE id = ?").get(fileId)).toBeNull();
    expect(existsSync(blobPath)).toBe(false);

    // A library item first uploaded (not mail-owned) survives deleting a mail thread
    // whose attachment deduped onto it.
    const uploadBytes = Buffer.from("upload owned shared attachment content");
    const uploaded = await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "upload-owned.txt",
      origin: "upload",
      contentBase64: uploadBytes.toString("base64"),
    });
    expect(uploaded.status).toBe(201);
    const uploadItemId = uploaded.json.item.id;
    const mailOnUpload = await ingestInboundMail(
      t.app.db,
      t.cfg,
      {
        message_id: "m3-mail-on-upload",
        from: "a@example.test",
        to: "agent@example.test",
        subject: "Reuses upload",
        body: "body",
        attachments: [{ filename: "upload-owned.txt", content_type: "text/plain", content_base64: uploadBytes.toString("base64") }],
      },
      { userId: owner.userId },
    );
    expect(mailOnUpload.message.attachments[0].libraryItemId).toBe(uploadItemId);
    await api(t.app, "DELETE", `/v1/mail/threads/${mailOnUpload.thread.id}`, owner.token);
    expect((await api(t.app, "GET", `/v1/library/items/${uploadItemId}`, owner.token)).status).toBe(200);

    // Retention of an old message that shares an attachment with a newer message keeps it.
    const shared2 = Buffer.from("shared retention attachment unique");
    const oldMail = await ingestInboundMail(
      t.app.db,
      t.cfg,
      {
        message_id: "m3-ret-old",
        from: "a@example.test",
        to: "agent@example.test",
        subject: "Old",
        body: "old body",
        attachments: [{ filename: "ret.txt", content_type: "text/plain", content_base64: shared2.toString("base64") }],
      },
      { userId: owner.userId, now: new Date("2026-01-01T00:00:00Z") },
    );
    const newMail = await ingestInboundMail(
      t.app.db,
      t.cfg,
      {
        message_id: "m3-ret-new",
        from: "a@example.test",
        to: "agent@example.test",
        subject: "New",
        body: "new body",
        attachments: [{ filename: "ret.txt", content_type: "text/plain", content_base64: shared2.toString("base64") }],
      },
      { userId: owner.userId, now: new Date("2026-12-20T00:00:00Z") },
    );
    const oldLibId = oldMail.message.attachments[0].libraryItemId;
    expect(oldLibId).toBe(newMail.message.attachments[0].libraryItemId);
    t.app.db.query("UPDATE mail_messages SET created_at = ? WHERE id = ?").run("2026-01-01T00:00:00Z", oldMail.message.id);
    runRetention(t.app.db, { now: new Date("2026-12-20T00:00:00Z"), config: t.cfg });
    expect(t.app.db.query("SELECT id FROM mail_messages WHERE id = ?").get(oldMail.message.id)).toBeNull();
    expect(t.app.db.query("SELECT id FROM library_items WHERE id = ?").get(oldLibId)).toBeTruthy();
    expect((await api(t.app, "GET", `/v1/mail/threads/${newMail.thread.id}`, owner.token)).status).toBe(200);
    await api(t.app, "DELETE", `/v1/mail/threads/${newMail.thread.id}`, owner.token);
    expect(t.app.db.query("SELECT id FROM library_items WHERE id = ?").get(oldLibId)).toBeNull();

    // Meeting media attached from an existing file gets its own reference row; deleting
    // transcript keeps the user's original file.
    const original = await api(t.app, "POST", "/v1/files?name=orig.txt", owner.token, "original shared file", { "content-type": "text/plain" });
    expect(original.status).toBe(201);
    const originalId = original.json.file.id;
    const mt = await api(t.app, "POST", "/v1/meetings", owner.token, { title: "File attach" });
    const mtId = mt.json.meeting.id;
    const up = await api(t.app, "POST", `/v1/meetings/${mtId}/notes`, owner.token, {
      consent: true,
      consent_at: "2026-12-16T10:00:00.000Z",
      fileId: originalId,
      fileName: "orig.txt",
      mime: "text/plain",
    });
    expect(up.status).toBe(201);
    expect(up.json.media.fileId).not.toBe(originalId);
    const mediaFileId = up.json.media.fileId;
    const del = await api(t.app, "DELETE", `/v1/meetings/${mtId}/transcript`, owner.token);
    expect(del.status).toBe(200);
    expect(t.app.db.query("SELECT id FROM files WHERE id = ?").get(mediaFileId)).toBeNull();
    const dl = await fetch(`${t.app.url}/v1/files/${originalId}/content`, { headers: { authorization: `Bearer ${owner.token}` } });
    expect(dl.status).toBe(200);
    expect(await dl.text()).toBe("original shared file");
  } finally {
    await t.stop();
  }
});

test("M5 room turns propagate abort signals, enforce per-call caps, and track durable jobs", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "m5-room@example.test");
    await allowPolicy(t.app, owner.token);

    // Route turn creates a durable job record; success finishes done.
    const routeT = makeTestApp(undefined, {
      deps: {
        roomModelProvider: async (req: any) => {
          if (req.role === "leader") return { text: "decompose", tasks: [{ title: "T", owner: req.agent.name }], usage: { tokens: 1, costCents: 1 } };
          if (req.role === "specialist") return { text: "done", usage: { tokens: 1, costCents: 1 } };
          return { text: "final", usage: { tokens: 1, costCents: 1 } };
        },
      } as any,
    });
    try {
      const u = await registerUser(routeT.app, "m5-route@example.test");
      await allowPolicy(routeT.app, u.token);
      const room = await api(routeT.app, "POST", "/v1/rooms", u.token, { title: "Route job", maxAgents: 3 });
      const rid = room.json.room.id;
      await api(routeT.app, "POST", `/v1/rooms/${rid}/agents`, u.token, { name: "Leader", role: "leader" });
      const run = await api(routeT.app, "POST", `/v1/rooms/${rid}/turn`, u.token, { prompt: "go" });
      expect(run.status).toBe(200);
      expect(run.json.jobId).toBeTruthy();
      const job = routeT.app.db.query("SELECT state, payload FROM jobs WHERE id = ?").get(run.json.jobId) as any;
      expect(job.state).toBe("done");
      expect(JSON.parse(job.payload).roomId).toBe(rid);
    } finally {
      await routeT.stop();
    }

    // Pause mid-turn aborts the provider's signal and cancels the durable turn job.
    let capturedSignal: AbortSignal | null = null;
    let started = false;
    const hangingProvider = (req: any) => {
      capturedSignal = req.signal;
      started = true;
      return new Promise<any>((resolve) => {
        req.signal?.addEventListener("abort", () => resolve({ text: "late", usage: { tokens: 1, costCents: 1 } }), { once: true });
        setTimeout(() => resolve({ text: "late timeout", usage: { tokens: 1, costCents: 1 } }), 3000);
      });
    };
    const abortT = makeTestApp(undefined, { deps: { roomModelProvider: hangingProvider as any } });
    try {
      const abortUser = await registerUser(abortT.app, "m5-abort@example.test");
      await allowPolicy(abortT.app, abortUser.token);
      const room = await api(abortT.app, "POST", "/v1/rooms", abortUser.token, { title: "Abort", maxAgents: 3 });
      const roomId = room.json.room.id;
      const lead = await api(abortT.app, "POST", `/v1/rooms/${roomId}/agents`, abortUser.token, { name: "Leader", role: "leader" });
      await api(abortT.app, "POST", `/v1/rooms/${roomId}/agents`, abortUser.token, { name: "Spec", role: "specialist" });
      const turnPromise = api(abortT.app, "POST", `/v1/rooms/${roomId}/turn`, abortUser.token, { prompt: "long task" });
      for (let i = 0; i < 200 && !started; i++) await Bun.sleep(10);
      expect(started).toBe(true);
      const pause = await api(abortT.app, "POST", `/v1/rooms/${roomId}/pause`, abortUser.token, {});
      expect(pause.status).toBe(200);
      const turnRes = await turnPromise;
      expect(turnRes.status).toBe(409);
      expect(capturedSignal!.aborted).toBe(true);
      const cancelledJob = abortT.app.db.query("SELECT state FROM jobs WHERE id = ?").get(turnRes.json.jobId) as any;
      expect(cancelledJob.state).toBe("cancelled");
      void lead;
    } finally {
      await abortT.stop();
    }

    // Direct turn: per-call budget after leader stops before specialist/review.
    const budgetRoom = await api(t.app, "POST", "/v1/rooms", owner.token, { title: "Budget per call", maxAgents: 3, budgetCents: 5 });
    const brId = budgetRoom.json.room.id;
    await api(t.app, "POST", `/v1/rooms/${brId}/agents`, owner.token, { name: "Lead", role: "leader" });
    await api(t.app, "POST", `/v1/rooms/${brId}/agents`, owner.token, { name: "Spec", role: "specialist" });
    let budgetCalls = 0;
    const expensive = async (req: any) => {
      budgetCalls += 1;
      if (req.role === "leader") return { text: "decompose", tasks: [{ title: "T", owner: req.agent.name }], usage: { tokens: 1, costCents: 8 } };
      return { text: "more", usage: { tokens: 1, costCents: 8 } };
    };
    const budgetRes = await runRoomTurn(t.app.db, t.cfg, owner.userId, brId, { prompt: "go", modelProvider: expensive }, { now: new Date() });
    expect(budgetRes.ok).toBe(false);
    expect(budgetRes.error).toBe("budget_exceeded");
    expect(budgetCalls).toBe(1);
    expect(budgetRes.modelCalls).toBe(1);

    // Per-call maxTurns stops after leader.
    const turnRoom = await api(t.app, "POST", "/v1/rooms", owner.token, { title: "Turn cap", maxAgents: 3, maxTurns: 1 });
    const trId = turnRoom.json.room.id;
    await api(t.app, "POST", `/v1/rooms/${trId}/agents`, owner.token, { name: "Lead", role: "leader" });
    await api(t.app, "POST", `/v1/rooms/${trId}/agents`, owner.token, { name: "Spec", role: "specialist" });
    let turnCalls = 0;
    const capProvider = async (req: any) => {
      turnCalls += 1;
      if (req.role === "leader") return { text: "decompose", tasks: [{ title: "T", owner: req.agent.name }], usage: { tokens: 1, costCents: 1 } };
      return { text: "more", usage: { tokens: 1, costCents: 1 } };
    };
    const turnRes2 = await runRoomTurn(t.app.db, t.cfg, owner.userId, trId, { prompt: "go", modelProvider: capProvider }, { now: new Date() });
    expect(turnRes2.ok).toBe(false);
    expect(turnRes2.error).toBe("turn_cap_exceeded");
    expect(turnCalls).toBe(1);

    // Per-call time limit: started_at ages during the leader call -> blocked before specialist.
    const timeRoom = await api(t.app, "POST", "/v1/rooms", owner.token, { title: "Time cap", maxAgents: 3, timeLimitMs: 1000 });
    const tmId = timeRoom.json.room.id;
    await api(t.app, "POST", `/v1/rooms/${tmId}/agents`, owner.token, { name: "Lead", role: "leader" });
    await api(t.app, "POST", `/v1/rooms/${tmId}/agents`, owner.token, { name: "Spec", role: "specialist" });
    let timeCalls = 0;
    const slowProvider = async (req: any) => {
      timeCalls += 1;
      t.app.db.query("UPDATE rooms SET started_at = ? WHERE id = ?").run(new Date(Date.now() - 10_000).toISOString(), tmId);
      if (req.role === "leader") return { text: "decompose", tasks: [{ title: "T", owner: req.agent.name }], usage: { tokens: 1, costCents: 1 } };
      return { text: "more", usage: { tokens: 1, costCents: 1 } };
    };
    const timeRes = await runRoomTurn(t.app.db, t.cfg, owner.userId, tmId, { prompt: "go", modelProvider: slowProvider }, { now: new Date() });
    expect(timeRes.ok).toBe(false);
    expect(timeRes.error).toBe("time_limit_exceeded");
    expect(timeCalls).toBe(1);

    // Per-agent budget persisted (migration 014) and enforced before leader review.
    const agentRoom = await api(t.app, "POST", "/v1/rooms", owner.token, { title: "Agent budget", maxAgents: 3 });
    const arId = agentRoom.json.room.id;
    const leadAgent = await api(t.app, "POST", `/v1/rooms/${arId}/agents`, owner.token, { name: "Lead", role: "leader", budgetCents: 5 });
    expect(leadAgent.json.agent.budgetCents).toBe(5);
    let agentCalls = 0;
    const agentProvider = async (req: any) => {
      agentCalls += 1;
      if (req.role === "leader") return { text: "decompose", tasks: [{ title: "T", owner: req.agent.name }], usage: { tokens: 1, costCents: 8 } };
      return { text: "more", usage: { tokens: 1, costCents: 1 } };
    };
    const agentRes = await runRoomTurn(t.app.db, t.cfg, owner.userId, arId, { prompt: "go", modelProvider: agentProvider }, { now: new Date() });
    expect(agentRes.ok).toBe(false);
    expect(agentRes.error).toBe("agent_budget_exceeded");
    expect(agentCalls).toBe(1);

    // Scope expansion update requires approval even under allow policy (forceApproval).
    const patch = await api(t.app, "PATCH", `/v1/rooms/${arId}/agents/${leadAgent.json.agent.id}`, owner.token, { budgetCents: 50 });
    expect(patch.status).toBe(202);
    expect(patch.json.approvalRequired).toBe(true);
  } finally {
    await t.stop();
  }
});

test("M9 meeting DELETE cleans all rows/files/derivatives; PATCH retentionDays persists; brief snapshot calendar", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "m9-meeting@example.test");
    const created = await api(t.app, "POST", "/v1/meetings", owner.token, { title: "Delete me" });
    const id = created.json.meeting.id;
    const patch = await api(t.app, "PATCH", `/v1/meetings/${id}`, owner.token, { retentionDays: 7 });
    expect(patch.status).toBe(200);
    expect(patch.json.meeting.retentionDays).toBe(7);
    expect((await api(t.app, "PATCH", `/v1/meetings/${id}`, owner.token, { retentionDays: 0 })).status).toBe(422);
    const form = new FormData();
    form.set("file", new Blob(["meeting notes to delete"], { type: "text/plain" }), "notes.txt");
    form.set("consent", "true");
    form.set("consent_at", "2026-12-16T10:00:00.000Z");
    const up = await api(t.app, "POST", `/v1/meetings/${id}/notes`, owner.token, form);
    expect(up.status).toBe(201);
    await api(t.app, "POST", `/v1/meetings/${id}/brief/prepare`, owner.token, { requestAppData: false });
    const media = t.app.db.query("SELECT * FROM meeting_media WHERE meeting_id = ?").get(id) as any;
    const fileRow = t.app.db.query("SELECT path FROM files WHERE id = ?").get(media.file_id) as any;
    expect(existsSync(join(t.dir, "files", fileRow.path))).toBe(true);
    expect((await api(t.app, "DELETE", `/v1/meetings/${id}`, owner.token)).status).toBe(200);
    expect((await api(t.app, "GET", `/v1/meetings/${id}`, owner.token)).status).toBe(404);
    expect(t.app.db.query("SELECT id FROM meetings WHERE id = ?").get(id)).toBeNull();
    for (const table of ["meeting_media", "meeting_transcripts", "meeting_chunks", "meeting_suggestions"]) {
      expect((t.app.db.query(`SELECT COUNT(*) AS n FROM ${table} WHERE meeting_id = ?`).get(id) as any).n).toBe(0);
    }
    expect(t.app.db.query("SELECT id FROM files WHERE id = ?").get(media.file_id)).toBeNull();
    expect(existsSync(join(t.dir, "files", fileRow.path))).toBe(false);
    const leftovers = t.app.db.query("SELECT entity, deleted, payload FROM sync_changes WHERE user_id = ? AND entity IN ('handoff','meeting_summary')").all(owner.userId) as any[];
    expect(leftovers.some((r) => String(r.payload).includes(id) && (r.entity !== "meeting_summary" || !r.deleted))).toBe(false);
    expect(leftovers.some((r) => r.entity === "handoff" && String(r.payload).includes(id))).toBe(false);
  } finally {
    await t.stop();
  }
});

test("LOW guardian obligation reminder is claimed atomically and creates one handoff/notification", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "low-reminder@example.test");
    const sub = await api(t.app, "POST", "/v1/subscriptions", owner.token, {
      merchant: "LowReminder",
      amountCents: 100,
      currency: "USD",
      billingCycle: "monthly",
      renewalAt: new Date(Date.now() + 24 * 3600 * 1000).toISOString(),
    });
    expect(sub.status).toBe(201);
    const first = await api(t.app, "POST", "/v1/obligations/reminders/dispatch", owner.token, {});
    expect(first.json.reminded.length).toBeGreaterThanOrEqual(1);
    const second = await api(t.app, "POST", "/v1/obligations/reminders/dispatch", owner.token, {});
    expect(second.json.reminded.length).toBe(0);
    const obligationId = first.json.reminded[0];
    const handoffs = t.app.db
      .query("SELECT id FROM sync_changes WHERE user_id = ? AND entity = 'handoff' AND id = ?")
      .all(owner.userId, `handoff_obligation_${obligationId}`) as any[];
    expect(handoffs.length).toBe(1);
    const notifications = t.app.db
      .query("SELECT id FROM sync_changes WHERE user_id = ? AND entity = 'notification' AND id = ?")
      .all(owner.userId, `obligation_notify_${obligationId}`) as any[];
    expect(notifications.length).toBe(1);
    const row = t.app.db.query("SELECT reminded_at FROM obligations WHERE id = ?").get(obligationId) as any;
    expect(row.reminded_at).toBeTruthy();
  } finally {
    await t.stop();
  }
});

test("M10 chunkText preserves long paragraphs; file quota does not double-charge dedupe; pendingDelete clears meeting summary derivatives", async () => {
  const longPara = `HEAD-${"x".repeat(5000)}-TAIL`;
  const chunks = chunkText(`short intro\n\n${longPara}`, 100);
  const combined = chunks.map((c) => c.text).join("");
  expect(combined).toContain("HEAD-");
  expect(combined).toContain("-TAIL");
  expect(combined).toContain("short intro");
  for (const c of chunks) expect(c.text.length).toBeLessThanOrEqual(400);
  const single = chunkText("y".repeat(5000), 100);
  expect(single.map((c) => c.text).join("")).toBe("y".repeat(5000));

  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "m10-owner@example.test");
    const f1 = saveFile(t.app.db, owner.userId, { name: "a.txt", data: new TextEncoder().encode("0123456789") }, { dataDir: t.dir, maxUserBytes: 10 });
    const f2 = saveFile(t.app.db, owner.userId, { name: "b.txt", data: new TextEncoder().encode("0123456789") }, { dataDir: t.dir, maxUserBytes: 10 });
    expect(f2.deduped).toBe(true);
    expect(userUsedBytes(t.app.db, owner.userId)).toBe(10);
    void f1;

    const fakeModel = async () => ({
      decisions: ["PENDING-DELETE-CANARY-111"],
      commitments: ["PENDING-COMMIT-CANARY-222"],
      questions: [],
      suggestions: { tasks: [{ title: "PENDING-TASK-CANARY-333" }], memories: [], followupDraft: null },
    });
    const fakeTranscribe = { name: "fake", async transcribe() { return { text: "Decision: PENDING-DELETE-CANARY-111", engine: "local" }; } };
    const mt = makeTestApp(undefined, { deps: { transcribeAdapter: fakeTranscribe, extractModel: fakeModel } });
    try {
      const u = await registerUser(mt.app, "m10-meeting@example.test");
      const meeting = await api(mt.app, "POST", "/v1/meetings", u.token, { title: "Pending delete" });
      const id = meeting.json.meeting.id;
      const form = new FormData();
      form.set("file", new Blob(["audio bytes"], { type: "audio/mpeg" }), "meeting.mp3");
      form.set("consent", "true");
      form.set("consent_at", new Date().toISOString());
      expect((await api(mt.app, "POST", `/v1/meetings/${id}/notes`, u.token, form)).status).toBe(201);
      await api(mt.app, "POST", `/v1/meetings/${id}/brief/prepare`, u.token, { requestAppData: false });
      const media = mt.app.db.query("SELECT * FROM meeting_media WHERE meeting_id = ?").get(id) as any;
      const fileRow = mt.app.db.query("SELECT path FROM files WHERE id = ?").get(media.file_id) as any;
      const pending = deleteMeetingTranscript(mt.app.db, mt.cfg, u.userId, id, { now: new Date(), failBlobDelete: true });
      expect(pending.pendingDelete).toBe(true);
      const row = mt.app.db.query("SELECT brief_json, summary_ciphertext, extraction_ciphertext, transcript_status FROM meetings WHERE id = ?").get(id) as any;
      expect(row.brief_json).toBeNull();
      expect(row.summary_ciphertext).toBeNull();
      expect(row.extraction_ciphertext).toBeNull();
      expect(row.transcript_status).toBe("pending_delete");
      const syncDump = JSON.stringify(mt.app.db.query("SELECT payload FROM sync_changes WHERE user_id = ?").all(u.userId));
      expect(syncDump).not.toContain("PENDING-DELETE-CANARY-111");
      expect(syncDump).not.toContain("PENDING-COMMIT-CANARY-222");
      expect(syncDump).not.toContain("PENDING-TASK-CANARY-333");
      expect(existsSync(join(mt.dir, "files", fileRow.path))).toBe(true);
      const retried = deleteMeetingTranscript(mt.app.db, mt.cfg, u.userId, id, { now: new Date() });
      expect(retried.pendingDelete).toBeUndefined();
      expect(existsSync(join(mt.dir, "files", fileRow.path))).toBe(false);
    } finally {
      await mt.stop();
    }
  } finally {
    await t.stop();
  }
});
