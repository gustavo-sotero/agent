import { expect, test } from "bun:test";
import { existsSync, mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { ingestInboundMail } from "../src/mail/ingest";
import { runRetention } from "../src/observability/retention";
import { enqueueJob } from "../src/jobs/queue";
import { insertChange } from "../src/sync/changes";
import { createOrUpdateSubscription } from "../src/guardian/subscriptions";
import { forgetGuardianBySource } from "../src/guardian/confirm";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";

const DAY = 24 * 60 * 60 * 1000;

test("G12 sensitive fields encrypted at rest with AAD: mail bodies/raw, drafts, financial fields, meeting summary/extraction", async () => {
  const fakeTranscribe = { name: "fake", async transcribe() { return { text: "Decision: ship secret-plan-xyz", engine: "local" }; } };
  const fakeModel = async () => ({
    decisions: ["ship secret-plan-xyz"],
    commitments: [],
    questions: [],
    suggestions: { tasks: [], memories: [], followupDraft: { to: "a@example.test", subject: "s", body: "b" } },
  });
  const t = makeTestApp(undefined, { deps: { transcribeAdapter: fakeTranscribe, extractModel: fakeModel } });
  try {
    const owner = await registerUser(t.app, "enc-owner@example.test");
    await allowPolicy(t.app, owner.token);
    // Mail inbound message body encrypted at rest, API still returns plaintext.
    const mailCanary = "mail-body-canary-123456789";
    const { storeInboundMail } = await import("../src/mail/inbound");
    storeInboundMail(t.app.db, t.cfg, {
      message_id: "enc-mail-1",
      from: "alice@example.test",
      to: "owner@example.test",
      subject: "Enc",
      body: mailCanary,
    }, { userId: owner.userId });
    const ingested = await ingestInboundMail(t.app.db, t.cfg, {
      message_id: "enc-mail-1",
      from: "alice@example.test",
      to: "owner@example.test",
      subject: "Enc",
      body: mailCanary,
    }, { userId: owner.userId });
    expect(ingested.message.body).toBe(mailCanary);
    const mailRow = t.app.db.query("SELECT * FROM mail_messages WHERE id = ?").get(ingested.message.id) as any;
    expect(mailRow.body_text).toBeNull();
    expect(mailRow.body_ciphertext).toStartWith("v1:");
    expect(mailRow.body_ciphertext).not.toContain(mailCanary);
    const inboundRow = t.app.db.query("SELECT * FROM mail_inbound_messages WHERE user_id = ? AND message_id = 'enc-mail-1'").get(owner.userId) as any;
    expect(inboundRow.raw_json).toBe("{}");
    expect(inboundRow.body_preview).toBeNull();
    expect(inboundRow.raw_ciphertext).toStartWith("v1:");
    expect(inboundRow.raw_ciphertext).not.toContain(mailCanary);
    expect(inboundRow.body_preview_ciphertext).toStartWith("v1:");
    expect(inboundRow.body_preview_ciphertext).not.toContain(mailCanary);
    const thread = await api(t.app, "GET", `/v1/mail/threads/${ingested.thread.id}`, owner.token);
    expect(thread.status).toBe(200);
    expect(thread.json.thread.messages[0].body).toBe(mailCanary);

    // Draft body encrypted at rest.
    const draftCanary = "draft-body-canary-987654321";
    const draft = await api(t.app, "POST", "/v1/mail/drafts", owner.token, { to: "bob@example.test", subject: "Draft", body: draftCanary });
    expect(draft.status).toBe(201);
    expect(draft.json.draft.body).toBe(draftCanary);
    const draftRow = t.app.db.query("SELECT * FROM mail_drafts WHERE id = ?").get(draft.json.draft.id) as any;
    expect(draftRow.body_text).toBe("");
    expect(draftRow.body_ciphertext).toStartWith("v1:");
    expect(draftRow.body_ciphertext).not.toContain(draftCanary);
    const drafts = await api(t.app, "GET", "/v1/mail/drafts", owner.token);
    expect(drafts.json.drafts[0].body).toBe(draftCanary);

    // Financial fields encrypted at rest; API + forecast still compute.
    const sub = await api(t.app, "POST", "/v1/subscriptions", owner.token, { merchant: "SecretMerchant", amountCents: 1250, currency: "BRL", billingCycle: "monthly" });
    expect(sub.status).toBe(201);
    expect(sub.json.subscription.amountCents).toBe(1250);
    expect(sub.json.subscription.currency).toBe("BRL");
    const subRow = t.app.db.query("SELECT * FROM subscriptions WHERE id = ?").get(sub.json.subscription.id) as any;
    expect(subRow.amount_cents).toBe(0);
    expect(subRow.currency).toBe("USD");
    expect(subRow.amount_ciphertext).toStartWith("v1:");
    expect(subRow.currency_ciphertext).toStartWith("v1:");
    expect(subRow.price_history_ciphertext).toStartWith("v1:");
    expect(subRow.amount_ciphertext).not.toContain("1250");
    expect(subRow.currency_ciphertext).not.toContain("BRL");
    expect(subRow.price_history_ciphertext).not.toContain("1250");
    const forecast = await api(t.app, "GET", "/v1/guardian/forecast", owner.token);
    expect(forecast.status).toBe(200);
    expect(forecast.json.forecast.totalByCurrency.BRL.cents).toBe(1250);
    const patched = await api(t.app, "PATCH", `/v1/subscriptions/${sub.json.subscription.id}`, owner.token, { amountCents: 1500 });
    expect(patched.json.subscription.priceHistory.map((h: any) => h.amountCents)).toEqual([1250, 1500]);

    // Meeting summary/extraction encrypted at rest; API decrypts.
    const meeting = await api(t.app, "POST", "/v1/meetings", owner.token, { title: "Enc meeting" });
    const meetingId = meeting.json.meeting.id;
    const form = new FormData();
    form.set("file", new Blob(["fake audio"], { type: "audio/mpeg" }), "m.mp3");
    form.set("consent", "true");
    form.set("consent_at", new Date().toISOString());
    const uploaded = await api(t.app, "POST", `/v1/meetings/${meetingId}/notes`, owner.token, form);
    expect(uploaded.status).toBe(201);
    const mRow = t.app.db.query("SELECT * FROM meetings WHERE id = ?").get(meetingId) as any;
    expect(mRow.summary_json).toBeNull();
    expect(mRow.extraction_json).toBeNull();
    expect(mRow.summary_ciphertext).toStartWith("v1:");
    expect(mRow.extraction_ciphertext).toStartWith("v1:");
    expect(mRow.summary_ciphertext).not.toContain("secret-plan-xyz");
    const summary = await api(t.app, "GET", `/v1/meetings/${meetingId}/summary`, owner.token);
    expect(summary.status).toBe(200);
    expect(summary.json.summary.decisions).toEqual(["ship secret-plan-xyz"]);
    const meetingGet = await api(t.app, "GET", `/v1/meetings/${meetingId}`, owner.token);
    expect(meetingGet.json.meeting.summary.decisions).toEqual(["ship secret-plan-xyz"]);
  } finally {
    await t.stop();
  }
});

test("G8 retention removes job/room workspaces, mail attachments/inbound files, watch snapshots and guardian derivatives", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "ret-owner@example.test");
    await allowPolicy(t.app, owner.token);
    const now = new Date("2026-12-17T12:00:00Z");
    const old = (days: number) => new Date(now.getTime() - days * DAY);
    // Old job workspace with screenshot.
    const oldJob = enqueueJob(t.app.db, { userId: owner.userId, kind: "script", idempotencyKey: "old-job-ret", now: old(91) });
    const jobWs = join(t.dir, "workspaces", oldJob.job.id);
    mkdirSync(join(jobWs, "output"), { recursive: true });
    writeFileSync(join(jobWs, "output", "shot.png"), "png");
    // Old mail message with attachment file/library item and inbound body file.
    const { insertMessage } = await import("../src/mail/messages");
    const { createMailThread } = await import("../src/mail/threads");
    const { saveFile } = await import("../src/files/store");
    const thread = createMailThread(t.app.db, owner.userId, { subject: "Old" }, old(200));
    const attFile = saveFile(t.app.db, owner.userId, { name: "att.txt", mime: "text/plain", data: Buffer.from("attachment canary") }, { dataDir: t.dir, now: old(200) });
    const lib = await api(t.app, "POST", "/v1/library/items", owner.token, { title: "old att", content: "attachment canary", process: false });
    const libItemId = lib.json.item.id;
    const libFileId = lib.json.item.fileId;
    const libPath = (t.app.db.query("SELECT path FROM files WHERE id = ?").get(libFileId) as any).path;
    const inboundRel = `files/${owner.userId}/mail-old/body.txt`;
    mkdirSync(join(t.dir, "files", owner.userId, "mail-old"), { recursive: true });
    writeFileSync(join(t.dir, inboundRel), "old inbound body");
    t.app.db.query("INSERT INTO mail_inbound_messages (user_id, message_id, from_addr, to_addr, subject, body_preview, body_file, body_chars, raw_json, untrusted, created_at) VALUES (?, 'old-msg', 'a@b.c', 'd@e.f', 's', 'p', ?, 5, '{}', 1, ?)").run(owner.userId, inboundRel, old(200).toISOString());
    insertMessage(t.app.db, {
      userId: owner.userId,
      threadId: thread.id,
      messageId: "old-msg",
      subject: "Old",
      body: "old body",
      attachments: [{ fileId: attFile.id, libraryItemId: libItemId }],
      now: old(200),
      config: t.cfg,
    });
    const attPath = (t.app.db.query("SELECT path FROM files WHERE id = ?").get(attFile.id) as any).path;
    // Old watch evidence snapshot file.
    t.app.db.query("INSERT INTO watch_topics (id, user_id, name, objective, sources_json, schedule, filters_json, created_at, updated_at) VALUES ('wt_old', ?, 'T', 'o', '[]', '60', '{}', ?, ?)").run(owner.userId, old(200).toISOString(), old(200).toISOString());
    const snapRel = "watch/wt_old/snapshots/old.txt";
    mkdirSync(join(t.dir, "watch", "wt_old", "snapshots"), { recursive: true });
    writeFileSync(join(t.dir, snapRel), "snapshot");
    t.app.db.query("INSERT INTO watch_evidence (id, user_id, topic_id, dedupe_key, source_url, content_sha256, changed, relevant, relevance, threshold, snapshot_path, citations_json, summary, fired, captured_at, created_at) VALUES ('ev_old', ?, 'wt_old', 'dk', 'https://e.test/', ?, 0, 0, 0, 0, ?, '[]', 's', 0, ?, ?)").run(owner.userId, "a".repeat(64), snapRel, old(91).toISOString(), old(91).toISOString());
    // Room workspace orphan and old closed room workspace.
    mkdirSync(join(t.dir, "rooms", "orphan_room", "shared"), { recursive: true });
    writeFileSync(join(t.dir, "rooms", "orphan_room", "shared", "f.txt"), "x");
    t.app.db.query("INSERT INTO rooms (id, user_id, title, objective, status, max_agents, created_at, updated_at) VALUES ('closed_old', ?, 'R', 'o', 'closed', 3, ?, ?)").run(owner.userId, old(100).toISOString(), old(100).toISOString());
    mkdirSync(join(t.dir, "rooms", "closed_old", "shared"), { recursive: true });
    writeFileSync(join(t.dir, "rooms", "closed_old", "shared", "f.txt"), "x");

    const result = runRetention(t.app.db, { now, config: t.cfg });
    expect(result.failures).toEqual([]);
    expect(existsSync(jobWs)).toBe(false);
    expect(existsSync(join(t.dir, "files", libPath))).toBe(false);
    expect(existsSync(join(t.dir, "files", attPath))).toBe(false);
    expect(existsSync(join(t.dir, inboundRel))).toBe(false);
    expect(existsSync(join(t.dir, snapRel))).toBe(false);
    expect(existsSync(join(t.dir, "rooms", "orphan_room"))).toBe(false);
    expect(existsSync(join(t.dir, "rooms", "closed_old"))).toBe(false);
    expect(t.app.db.query("SELECT id FROM library_items WHERE id = ?").get(libItemId)).toBeNull();
    expect(t.app.db.query("SELECT id FROM mail_inbound_messages WHERE message_id = 'old-msg'").get()).toBeNull();

    // Guardian forget removes sync/handoff/notification derivatives.
    const ts = now.toISOString();
    const subX = createOrUpdateSubscription(t.app.db, t.cfg, owner.userId, { merchant: "GuardianX", amountCents: 100, currency: "BRL", receiptId: "rcp_x" });
    insertChange(t.app.db, owner.userId, { entity: "receipt", id: "rcp_x", deleted: false, stamp: ts, payload: { id: "rcp_x" } }, now);
    insertChange(t.app.db, owner.userId, { entity: "handoff", id: "handoff_rcp_x", deleted: false, stamp: ts, payload: { result: "receipt rcp_x" } }, now);
    insertChange(t.app.db, owner.userId, { entity: "notification", id: "notif_rcp_x", deleted: false, stamp: ts, payload: { body: "rcp_x reminder" } }, now);
    forgetGuardianBySource(t.app.db, owner.userId, "mail", "rcp_x", now);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE user_id = ? AND entity IN ('receipt','subscription')").get(owner.userId) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE user_id = ? AND entity IN ('handoff','notification') AND payload LIKE '%rcp_x%'").get(owner.userId) as any).toHaveProperty("n", 0);
    void subX;
    t.app.db.query("DELETE FROM sync_changes WHERE user_id = ? AND entity IN ('receipt','subscription')").run(owner.userId);

    // Library delete removes handoff/notification/non-deleted sync derivatives.
    const item = await api(t.app, "POST", "/v1/library/items", owner.token, { title: "Del", content: "delete derivative canary" });
    const itemId = item.json.item.id;
    insertChange(t.app.db, owner.userId, { entity: "handoff", id: "handoff_lib", deleted: false, stamp: ts, payload: { result: `library ${itemId}` } }, now);
    insertChange(t.app.db, owner.userId, { entity: "notification", id: "notif_lib", deleted: false, stamp: ts, payload: { body: `item ${itemId}` } }, now);
    const del = await api(t.app, "DELETE", `/v1/library/items/${itemId}`, owner.token);
    expect(del.status).toBe(200);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE user_id = ? AND entity IN ('handoff','notification') AND payload LIKE ?").get(owner.userId, `%${itemId}%`) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE user_id = ? AND entity = 'library_item' AND id = ? AND deleted = 0").get(owner.userId, itemId) as any).toHaveProperty("n", 0);
  } finally {
    await t.stop();
  }
});

test("G9 library heavy/async upload returns 202 with real index job worker and status endpoint", async () => {
  const { localEmbed } = await import("../src/host/workers/index");
  let appRef: any = null;
  const hostKinds: string[] = [];
  const fakeHost = {
    async runJob(job: any) {
      hostKinds.push(job.kind);
      if (job.kind === "index") {
        const texts = Array.isArray(job.payload?.texts) ? job.payload.texts.map((t: any) => String(t)) : [];
        return { state: "done", result: { vectors: texts.map((t: string) => localEmbed(t)), engine: "local" } };
      }
      return { state: "failed", error: "unexpected_kind" };
    },
    async cancelJob() {
      return { ok: true, cancelled: true };
    },
  };
  const t = makeTestApp(undefined, { deps: { hostClient: fakeHost as any } });
  appRef = t;
  try {
    const owner = await registerUser(t.app, "g9-owner@example.test");
    await allowPolicy(t.app, owner.token);
    const created = await api(t.app, "POST", "/v1/library/items?async=1", owner.token, { title: "Async doc", content: "async library content alpha beta" });
    expect(created.status).toBe(202);
    expect(created.json.queued).toBe(true);
    expect(created.json.jobId).toBeTruthy();
    const itemId = created.json.item.id;
    expect(created.json.item.status).toBe("pending");
    // No false queued job left behind; real index worker completes through dispatcher.
    let job = await t.app.dispatcher.dispatchJob(created.json.jobId);
    for (let i = 0; i < 50 && job?.state === "running"; i++) {
      await Bun.sleep(10);
      job = t.app.db.query("SELECT * FROM jobs WHERE id = ?").get(created.json.jobId) as any;
      job = { ...(job as any), state: (job as any).state };
    }
    expect(job?.state).toBe("done");
    expect(hostKinds).toContain("index");
    const item = await api(t.app, "GET", `/v1/library/items/${itemId}`, owner.token);
    expect(item.status).toBe(200);
    expect(item.json.item.status).toBe("ready");
    expect(item.json.item.chunks).toBeGreaterThanOrEqual(1);
    const search = await api(t.app, "GET", "/v1/library/search?q=alpha", owner.token);
    expect(search.json.results.length).toBeGreaterThan(0);
  } finally {
    await t.stop();
  }
});
