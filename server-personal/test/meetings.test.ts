import { expect, test } from "bun:test";
import { existsSync, mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { api, makeTestApp, registerUser, TEST_SECRET } from "./helpers/app";
import { loadFixture } from "./helpers/fixtures";
import { ingestInboundMail } from "../src/mail/ingest";
import { storeAppDataSnapshot } from "../src/mcp/appData";
import { runRetention } from "../src/observability/retention";
import { createHost } from "../src/host/main";
import { InternalClient } from "../src/jobs/internalClient";
import { createLogger } from "../src/shared/log";
import { passthroughSandboxOptions } from "./helpers/sandbox";

const silentLogger = createLogger({ sink: () => {}, level: "error", service: "test" });

async function hostedMeetingApp(opts: {
  extraEnv?: Record<string, string>;
  deps?: any;
  transcribeAdapter?: any;
  ocrEngine?: any;
  hostEnv?: Record<string, string | undefined>;
  fetchImpl?: typeof fetch;
} = {}) {
  const dir = mkdtempSync(join(tmpdir(), "meet-hosted-"));
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: dir,
    filesDir: join(dir, "files"),
    secret: TEST_SECRET,
    logger: silentLogger,
    transcribeAdapter: opts.transcribeAdapter,
    ocrEngine: opts.ocrEngine,
    env: opts.hostEnv,
    fetchImpl: opts.fetchImpl,
    sandbox: passthroughSandboxOptions(),
  });
  const t = makeTestApp({ ...(opts.extraEnv ?? {}), AGENT_HOST_URL: host.url }, {
    baseDir: dir,
    hostUrl: host.url,
    hostClient: new InternalClient({ baseUrl: host.url, secret: TEST_SECRET }),
    deps: opts.deps,
  });
  const stopApp = t.stop;
  t.stop = async () => {
    await stopApp();
    await host.stop();
  };
  return t;
}

function seedSentinel(owner: string, db: any, now = new Date()) {
  const ts = now.toISOString();
  db.query(
    "INSERT INTO watch_topics (id, user_id, name, objective, sources_json, schedule, filters_json, created_at, updated_at) VALUES (?, ?, ?, ?, '[]', '60', '{}', ?, ?)",
  ).run("wt_meet", owner, "Planning sentinel", "planning", ts, ts);
  const citation = { source: "https://example.test/", url: "https://example.test/", time: ts, sha256: "a".repeat(64), digest: "digest" };
  db.query(
    "INSERT INTO watch_evidence (id, user_id, topic_id, dedupe_key, source_url, content_sha256, changed, relevant, relevance, threshold, citations_json, summary, fired, captured_at, created_at) VALUES (?, ?, ?, ?, ?, ?, 1, 1, 0.9, 0.3, ?, ?, 1, ?, ?)",
  ).run("wev_meet", owner, "wt_meet", "dk1", "https://example.test/", "a".repeat(64), JSON.stringify([citation]), "Planning finding", ts, ts);
}

test("meeting CRUD rejects bot/join/auto-record, brief cites app snapshots/mail/library/sentinel, empty brief honest, sync summary fixture", async () => {
  const t = await hostedMeetingApp();
  try {
    const owner = await registerUser(t.app, "meeting-owner@example.test");
    const other = await registerUser(t.app, "meeting-other@example.test");
    // seed data
    await ingestInboundMail(t.app.db, t.cfg, {
      message_id: "meet-mail-1",
      from: "alice@example.test",
      to: "agent@example.test",
      subject: "Planning sync",
      body: "Let's discuss the planning launch checklist for Alice",
    }, { userId: owner.userId });
    await api(t.app, "POST", "/v1/library/items", owner.token, {
      title: "Planning doc",
      content: "planning launch checklist alpha beta",
    });
    storeAppDataSnapshot(t.app.db, owner.userId, "people", { people: [{ id: "p1", name: "Alice", email: "alice@example.test" }] }, { now: new Date() });
    storeAppDataSnapshot(t.app.db, owner.userId, "tasks", { tasks: [{ id: "t1", title: "Planning launch task", status: "open" }] }, { now: new Date() });
    seedSentinel(owner.userId, t.app.db);

    // reject bot/join/autoRecord fields
    for (const bad of [{ bot: true }, { joinUrl: "https://meet.example.test/x" }, { autoRecord: true }]) {
      const res = await api(t.app, "POST", "/v1/meetings", owner.token, { title: "Bad", ...bad });
      expect(res.status).toBe(422);
      expect(res.json.error.code).toBe("forbidden_field");
    }
    const created = await api(t.app, "POST", "/v1/meetings", owner.token, {
      title: "Planning",
      startsAt: "2026-12-18T10:00:00Z",
      endsAt: "2026-12-18T11:00:00Z",
      eventId: "evt-1",
      attendees: [{ name: "Alice", email: "alice@example.test" }],
      retentionDays: 30,
    });
    expect(created.status).toBe(201);
    const meeting = created.json.meeting;
    expect(meeting.title).toBe("Planning");
    expect(meeting.transcriptStatus).toBe("none");
    expect((await api(t.app, "PATCH", `/v1/meetings/${meeting.id}`, owner.token, { join_url: "x" })).status).toBe(422);
    expect((await api(t.app, "PATCH", `/v1/meetings/${meeting.id}`, owner.token, { title: "Planning Updated" })).status).toBe(200);
    // no bot/join/auto-record route exists
    expect((await api(t.app, "POST", `/v1/meetings/${meeting.id}/join`, owner.token, {})).status).toBe(404);
    // cross-user isolation
    expect((await api(t.app, "GET", `/v1/meetings/${meeting.id}`, other.token)).status).toBe(404);
    expect((await api(t.app, "GET", "/v1/meetings", other.token)).json.meetings).toEqual([]);

    const briefRes = await api(t.app, "POST", `/v1/meetings/${meeting.id}/brief/prepare`, owner.token, { requestAppData: false });
    expect(briefRes.status).toBe(200);
    const brief = briefRes.json.brief;
    expect(brief.empty).toBe(false);
    expect(brief.sections.people.length).toBeGreaterThanOrEqual(1);
    expect(brief.sections.tasks.length).toBeGreaterThanOrEqual(1);
    expect(brief.sections.threads.length).toBeGreaterThanOrEqual(1);
    expect(brief.sections.docs.length).toBeGreaterThanOrEqual(1);
    expect(brief.sections.sentinel.length).toBeGreaterThanOrEqual(1);
    for (const section of Object.values(brief.sections) as any[]) {
      for (const item of section) {
        expect(item.citation).toBeTruthy();
        expect(item.citation.source).toBeTruthy();
        expect(item.citation.id).toBeTruthy();
      }
    }
    expect(brief.citationsCount).toBeGreaterThanOrEqual(5);
    expect(brief.retentionDays).toBe(30);
    const handoff = t.app.db.query("SELECT payload FROM sync_changes WHERE user_id = ? AND entity = 'handoff'").all(owner.userId) as any[];
    expect(handoff.some((h) => String(h.payload).includes('"title":"Meeting brief'))).toBe(true);
    const summarySync = t.app.db.query("SELECT payload FROM sync_changes WHERE user_id = ? AND entity = 'meeting_summary'").all(owner.userId) as any[];
    expect(summarySync.length).toBeGreaterThan(0);
    const fixture = loadFixture<any>("meeting_summary");
    const payload = JSON.parse(summarySync[summarySync.length - 1].payload);
    expect(payload).toEqual(expect.objectContaining({ id: meeting.id, title: expect.any(String), consentAt: null, suggestions: expect.objectContaining({ tasks: expect.any(Array), memories: expect.any(Array) }) }));
    expect(typeof fixture.suggestions).toBe("object");
    // no auto-record fields stored
    const cols = (t.app.db.query("PRAGMA table_info(meetings)").all() as any[]).map((c) => c.name);
    expect(cols.join(",")).not.toMatch(/bot|join|record/i);

    // empty brief honest for a user with no data
    const nobody = await registerUser(t.app, "meeting-empty@example.test");
    const emptyMeeting = await api(t.app, "POST", "/v1/meetings", nobody.token, { title: "Nothing" });
    const emptyBrief = await api(t.app, "POST", `/v1/meetings/${emptyMeeting.json.meeting.id}/brief/prepare`, nobody.token, { requestAppData: false });
    expect(emptyBrief.json.brief.empty).toBe(true);
    expect(emptyBrief.json.brief.citationsCount).toBe(0);
    expect(emptyBrief.json.brief.note).toBeTruthy();
    for (const section of Object.values(emptyBrief.json.brief.sections) as any[]) expect(section).toEqual([]);
  } finally {
    await t.stop();
  }
});

test("meeting notes require consent; transcribe/redact before model; suggestions stored not created/sent; searchable; delete purges derivatives; retention; not logged", async () => {
  let modelInputText = "";
  const fakeTranscribe = {
    name: "fake_transcriber",
    async transcribe() {
      return {
        text: "Decision: ship v2. Action item: Bob will update docs. What about budget? Call 123-45-6789 card 4111 1111 1111 1111 private note",
        engine: "local",
      };
    },
  };
  const fakeModel = async (input: { prompt: string; text: string }) => {
    modelInputText = input.text;
    return {
      decisions: ["ship v2"],
      commitments: ["Bob will update docs"],
      questions: ["What about budget?"],
      suggestions: {
        tasks: [{ title: "Update docs" }],
        memories: [{ text: "Ship v2 decided" }],
        followupDraft: { to: "alice@example.test", subject: "Follow-up", body: "Summary" },
      },
    };
  };
  const t = await hostedMeetingApp({ transcribeAdapter: fakeTranscribe, deps: { extractModel: fakeModel } });
  try {
    const owner = await registerUser(t.app, "meeting-notes@example.test");
    const meeting = await api(t.app, "POST", "/v1/meetings", owner.token, { title: "Notes meeting" });
    const id = meeting.json.meeting.id;
    // missing consent rejected (multipart)
    const noConsent = new FormData();
    noConsent.set("file", new Blob(["some text notes"], { type: "text/plain" }), "notes.txt");
    const rejected = await api(t.app, "POST", `/v1/meetings/${id}/notes`, owner.token, noConsent);
    expect(rejected.status).toBe(422);
    expect(rejected.json.error.code).toBe("consent_required");
    expect((await api(t.app, "GET", `/v1/meetings/${id}`, owner.token)).json.meeting.consentAt).toBeNull();

    // consent=true still requires an explicit consent_at timestamp
    const noConsentAt = new FormData();
    noConsentAt.set("file", new Blob(["some text notes"], { type: "text/plain" }), "notes.txt");
    noConsentAt.set("consent", "true");
    const missingConsentAt = await api(t.app, "POST", `/v1/meetings/${id}/notes`, owner.token, noConsentAt);
    expect(missingConsentAt.status).toBe(422);
    expect(missingConsentAt.json.error.code).toBe("validation_error");

    // with consent=true and consent_at stored -> runs job
    const consentAt = "2026-12-16T10:00:00.000Z";
    const form = new FormData();
    form.set("file", new Blob(["fake audio bytes"], { type: "audio/mpeg" }), "meeting.mp3");
    form.set("consent", "true");
    form.set("consent_at", consentAt);
    const uploaded = await api(t.app, "POST", `/v1/meetings/${id}/notes`, owner.token, form);
    expect(uploaded.status).toBe(201);
    expect(uploaded.json.media.consentAt).toBe(consentAt);
    expect(uploaded.json.media.engine).toBe("local");
    expect(uploaded.json.media.status).toBe("ready");
    expect(uploaded.json.meeting.consentAt).toBe(consentAt);
    expect(uploaded.json.meeting.transcriptStatus).toBe("ready");

    // redaction before model: fake model receives no SSN/card canary
    expect(modelInputText).toContain("[REDACTED]");
    expect(modelInputText).not.toContain("123-45-6789");
    expect(modelInputText).not.toContain("4111 1111 1111 1111");
    expect(modelInputText).not.toContain("4111111111111111");
    // transcript response is redacted and searchable
    const transcript = await api(t.app, "GET", `/v1/meetings/${id}/transcript`, owner.token);
    expect(transcript.status).toBe(200);
    expect(transcript.json.transcript).toContain("ship v2");
    expect(transcript.json.transcript).not.toContain("123-45-6789");
    const search = await api(t.app, "GET", `/v1/meetings/${id}/transcript?q=ship`, owner.token);
    expect(search.json.matches.length).toBeGreaterThan(0);
    const noMatch = await api(t.app, "GET", `/v1/meetings/${id}/transcript?q=zzzznotfound`, owner.token);
    expect(noMatch.json.matches.length).toBe(0);

    // summary + stored suggestions only; no tasks/memories commands or mail sent
    const summary = await api(t.app, "GET", `/v1/meetings/${id}/summary`, owner.token);
    expect(summary.status).toBe(200);
    expect(summary.json.summary.decisions).toEqual(["ship v2"]);
    expect(summary.json.summary.questions).toEqual(["What about budget?"]);
    const kinds = summary.json.suggestions.map((s: any) => s.kind).sort();
    expect(kinds).toEqual(["followup", "memory", "task"]);
    for (const s of summary.json.suggestions) {
      expect(s.status).toBe("suggested");
      expect(["suggested"]).toContain(s.status);
    }
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM commands WHERE user_id = ?").get(owner.userId) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM mail_messages WHERE user_id = ?").get(owner.userId) as any).toHaveProperty("n", 0);
    const followup = await api(t.app, "POST", `/v1/meetings/${id}/followup-draft`, owner.token, {});
    expect(followup.status).toBe(201);
    expect(followup.json.sent).toBe(false);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM mail_messages WHERE user_id = ?").get(owner.userId) as any).toHaveProperty("n", 0);

    // raw canary not plaintext in DB; transcript/audio not in logs
    const dump = JSON.stringify([
      t.app.db.query("SELECT * FROM meeting_transcripts").all(),
      t.app.db.query("SELECT * FROM meeting_chunks").all(),
      t.app.db.query("SELECT * FROM meeting_suggestions").all(),
    ]);
    expect(dump).not.toContain("123-45-6789");
    expect(t.logs.join("\n")).not.toContain("123-45-6789");
    expect(t.logs.join("\n")).not.toContain("ship v2");
    expect(t.logs.join("\n")).not.toContain("fake audio bytes");
    // sync meeting_summary includes consentAt and suggestions summary (fixture shape)
    const sync = t.app.db.query("SELECT payload FROM sync_changes WHERE user_id = ? AND entity = 'meeting_summary' ORDER BY seq DESC LIMIT 1").get(owner.userId) as any;
    const sp = JSON.parse(sync.payload);
    expect(sp.id).toBe(id);
    expect(sp.consentAt).toBe(consentAt);
    expect(sp.suggestions.tasks.length).toBe(1);
    expect(sp.suggestions.memories.length).toBe(1);
    expect(sp.suggestions.followupDraft).toBeTruthy();
    // media file exists before delete
    const mediaRow = t.app.db.query("SELECT * FROM meeting_media WHERE meeting_id = ?").get(id) as any;
    const fileRow = t.app.db.query("SELECT path FROM files WHERE id = ?").get(mediaRow.file_id) as any;
    expect(existsSync(join(t.dir, "files", fileRow.path))).toBe(true);

    // delete transcript purges media/transcript/chunks/embeddings/suggestions + file
    const del = await api(t.app, "DELETE", `/v1/meetings/${id}/transcript`, owner.token);
    expect(del.status).toBe(200);
    expect(del.json.ok).toBe(true);
    expect(del.json.deleted.media).toBe(1);
    expect(del.json.deleted.transcripts).toBeGreaterThanOrEqual(1);
    expect(del.json.deleted.chunks).toBeGreaterThanOrEqual(1);
    expect(del.json.deleted.suggestions).toBe(3);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM meeting_media WHERE meeting_id = ?").get(id) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM meeting_transcripts WHERE meeting_id = ?").get(id) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM meeting_chunks WHERE meeting_id = ?").get(id) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM meeting_suggestions WHERE meeting_id = ?").get(id) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM files WHERE id = ?").get(mediaRow.file_id) as any).toHaveProperty("n", 0);
    expect(existsSync(join(t.dir, "files", fileRow.path))).toBe(false);
    const afterMeeting = await api(t.app, "GET", `/v1/meetings/${id}`, owner.token);
    expect(afterMeeting.json.meeting.transcriptStatus).toBe("deleted");
    expect(afterMeeting.json.meeting.summary).toBeNull();

    // retention: old meeting media/transcript purged by runRetention
    const m2 = await api(t.app, "POST", "/v1/meetings", owner.token, { title: "Old notes", retentionDays: 30 });
    const id2 = m2.json.meeting.id;
    const form2 = new FormData();
    form2.set("file", new Blob(["text notes old"], { type: "text/plain" }), "old.txt");
    form2.set("consent", "true");
    form2.set("consent_at", consentAt);
    const up2 = await api(t.app, "POST", `/v1/meetings/${id2}/notes`, owner.token, form2);
    expect(up2.status).toBe(201);
    const m2media = t.app.db.query("SELECT * FROM meeting_media WHERE meeting_id = ?").get(id2) as any;
    const old = new Date(Date.now() - 40 * 24 * 3600 * 1000).toISOString();
    t.app.db.query("UPDATE meeting_media SET created_at = ? WHERE meeting_id = ?").run(old, id2);
    t.app.db.query("UPDATE meeting_transcripts SET created_at = ? WHERE meeting_id = ?").run(old, id2);
    t.app.db.query("UPDATE meeting_chunks SET created_at = ? WHERE meeting_id = ?").run(old, id2);
    t.app.db.query("UPDATE meeting_suggestions SET created_at = ? WHERE meeting_id = ?").run(old, id2);
    runRetention(t.app.db, { now: new Date() });
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM meeting_media WHERE meeting_id = ?").get(id2) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM meeting_transcripts WHERE meeting_id = ?").get(id2) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM meeting_chunks WHERE meeting_id = ?").get(id2) as any).toHaveProperty("n", 0);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM meeting_suggestions WHERE meeting_id = ?").get(id2) as any).toHaveProperty("n", 0);
    const m2after = await api(t.app, "GET", `/v1/meetings/${id2}`, owner.token);
    expect(m2after.json.meeting.transcriptStatus).toBe("expired");
  } finally {
    await t.stop();
  }
});

test("meeting transcription api engine recorded via fake HTTPS provider", async () => {
  const calls: any[] = [];
  const fakeFetch = (async (url: any, init: any) => {
    calls.push({ url: String(url), headers: init.headers });
    return new Response(JSON.stringify({ text: "api transcript decision: approve" }), { status: 200, headers: { "content-type": "application/json" } });
  }) as any;
  const t = await hostedMeetingApp({
    hostEnv: {
      TRANSCRIBE_ENGINE: "api",
      TRANSCRIBE_BASE_URL: "https://transcribe.example.test/v1/transcribe",
      TRANSCRIBE_KEY: "transcribe-key-0123456789",
      TRANSCRIBE_MODEL: "whisper-large",
    },
    fetchImpl: fakeFetch,
    deps: { fetchImpl: fakeFetch },
  });
  try {
    const owner = await registerUser(t.app, "meeting-api@example.test");
    const m = await api(t.app, "POST", "/v1/meetings", owner.token, { title: "API notes" });
    const form = new FormData();
    form.set("file", new Blob(["audio bytes"], { type: "audio/wav" }), "call.wav");
    form.set("consent", "true");
    form.set("consent_at", new Date().toISOString());
    const res = await api(t.app, "POST", `/v1/meetings/${m.json.meeting.id}/notes`, owner.token, form);
    expect(res.status).toBe(201);
    expect(res.json.media.engine).toBe("api");
    expect(res.json.summary.engine).toBe("api");
    expect(calls.length).toBe(1);
    expect(new URL(calls[0].url).protocol).toBe("https:");
    expect(calls[0].headers.authorization).toBe("Bearer transcribe-key-0123456789");
    expect(t.logs.join("\n")).not.toContain("transcribe-key-0123456789");
  } finally {
    await t.stop();
  }
});

test("POST /v1/meetings with eventId is idempotent per user and updates the existing meeting", async () => {
  const t = await hostedMeetingApp();
  try {
    const owner = await registerUser(t.app, "meeting-idem@example.test");
    const other = await registerUser(t.app, "meeting-idem-other@example.test");
    const first = await api(t.app, "POST", "/v1/meetings", owner.token, {
      eventId: "evt-idem-1",
      title: "Planning one",
      startsAt: "2026-12-20T10:00:00Z",
      endsAt: "2026-12-20T11:00:00Z",
      attendees: [{ name: "Alice" }],
      location: "Room A",
    });
    expect(first.status).toBe(201);
    expect(first.json.existing).toBe(false);
    const id = first.json.meeting.id;
    const again = await api(t.app, "POST", "/v1/meetings", owner.token, {
      eventId: "evt-idem-1",
      title: "Planning updated",
      startsAt: "2026-12-20T12:00:00Z",
      endsAt: "2026-12-20T13:00:00Z",
      attendees: [{ name: "Alice" }, { name: "Bob" }],
      location: "Room B",
    });
    expect(again.status).toBe(200);
    expect(again.json.existing).toBe(true);
    expect(again.json.meeting.id).toBe(id);
    expect(again.json.meeting.title).toBe("Planning updated");
    expect(again.json.meeting.location).toBe("Room B");
    expect(again.json.meeting.attendees.length).toBe(2);
    // Leading/trailing whitespace in eventId is normalized before lookup and storage, so retries stay idempotent.
    const spaced = await api(t.app, "POST", "/v1/meetings", owner.token, {
      eventId: "  evt-idem-1  ",
      title: "Planning spaced",
      startsAt: "2026-12-20T12:00:00Z",
      endsAt: "2026-12-20T13:00:00Z",
    });
    expect(spaced.status).toBe(200);
    expect(spaced.json.existing).toBe(true);
    expect(spaced.json.meeting.id).toBe(id);
    expect(spaced.json.meeting.title).toBe("Planning spaced");
    expect((await api(t.app, "GET", "/v1/meetings", owner.token)).json.meetings.length).toBe(1);
    const otherUser = await api(t.app, "POST", "/v1/meetings", other.token, {
      eventId: "evt-idem-1",
      title: "Other user's meeting",
      startsAt: "2026-12-20T10:00:00Z",
      endsAt: "2026-12-20T11:00:00Z",
    });
    expect(otherUser.status).toBe(201);
    expect(otherUser.json.existing).toBe(false);
    expect(otherUser.json.meeting.id).not.toBe(id);
    const noEvent = await api(t.app, "POST", "/v1/meetings", owner.token, { title: "No event" });
    expect(noEvent.status).toBe(201);
    expect(noEvent.json.meeting.id).toBeTruthy();
    expect(noEvent.json.existing).toBeUndefined();

    // Validation also covers idempotent updates and blank eventIds never persist as empty strings.
    const badTitle = await api(t.app, "POST", "/v1/meetings", owner.token, {
      eventId: "evt-idem-1", title: 123,
    });
    expect(badTitle.status).toBe(422);
    const badRange = await api(t.app, "POST", "/v1/meetings", owner.token, {
      eventId: "evt-idem-1",
      startsAt: "2026-12-20T15:00:00Z",
      endsAt: "2026-12-20T14:00:00Z",
    });
    expect(badRange.status).toBe(422);
    const blankEvent = await api(t.app, "POST", "/v1/meetings", owner.token, {
      eventId: "   ", title: "Blank event id",
    });
    expect(blankEvent.status).toBe(201);
    const stored = t.app.db.query("SELECT event_id FROM meetings WHERE id = ?").get(blankEvent.json.meeting.id) as any;
    expect(stored.event_id).toBeNull();
  } finally { await t.stop(); }
});

test("meeting notes upload is idempotent per user/meeting/content, different content creates new media, delete retries", async () => {
  const fakeTranscribe = {
    name: "fake_transcriber",
    async transcribe() {
      return { text: "Notes content for idempotency check", engine: "local" };
    },
  };
  const fakeModel = async () => ({
    decisions: [],
    commitments: [],
    questions: [],
    suggestions: { tasks: [], memories: [] },
  });
  const t = await hostedMeetingApp({ transcribeAdapter: fakeTranscribe, deps: { extractModel: fakeModel } });
  try {
    const owner = await registerUser(t.app, "meeting-idem-notes@example.test");
    const meeting = await api(t.app, "POST", "/v1/meetings", owner.token, { title: "Idempotent notes" });
    const id = meeting.json.meeting.id as string;
    const consentAt = new Date().toISOString();
    const upload = async (content: string, fileName = "notes.txt") => {
      const form = new FormData();
      form.set("file", new Blob([content], { type: "text/plain" }), fileName);
      form.set("consent", "true");
      form.set("consent_at", consentAt);
      return api(t.app, "POST", `/v1/meetings/${id}/notes`, owner.token, form);
    };
    const countMedia = () =>
      (t.app.db.query("SELECT COUNT(*) AS n FROM meeting_media WHERE user_id = ? AND meeting_id = ?").get(owner.userId, id) as any).n as number;
    const countFiles = () =>
      (t.app.db.query("SELECT COUNT(*) AS n FROM files WHERE user_id = ?").get(owner.userId) as any).n as number;

    const first = await upload("same notes content");
    expect(first.status).toBe(201);
    const firstMediaId = first.json.media.id as string;
    expect(firstMediaId).toBeTruthy();
    expect(first.json.duplicate).toBeUndefined();
    expect(countMedia()).toBe(1);
    expect(countFiles()).toBe(1);
    const firstRow = t.app.db.query("SELECT file_id FROM meeting_media WHERE id = ?").get(firstMediaId) as any;
    const firstFile = t.app.db.query("SELECT path FROM files WHERE id = ?").get(firstRow.file_id) as any;
    expect(existsSync(join(t.dir, "files", firstFile.path))).toBe(true);

    const second = await upload("same notes content", "renamed-notes.txt");
    expect(second.status).toBe(200);
    expect(second.json.duplicate).toBe(true);
    expect(second.json.media.id).toBe(firstMediaId);
    expect(second.json.media.fileName).toBe(first.json.media.fileName);
    expect(countMedia()).toBe(1);
    expect(countFiles()).toBe(1);
    expect(t.app.db.query("SELECT COUNT(*) AS n FROM meeting_transcripts WHERE meeting_id = ?").get(id)).toEqual({ n: 1 });

    const third = await upload("different notes content");
    expect(third.status).toBe(201);
    expect(third.json.media.id).not.toBe(firstMediaId);
    expect(third.json.duplicate).toBeUndefined();
    expect(countMedia()).toBe(2);
    expect(countFiles()).toBe(2);

    const del1 = await api(t.app, "DELETE", `/v1/meetings/${id}/transcript`, owner.token);
    expect(del1.status).toBe(200);
    expect(del1.json.ok).toBe(true);
    expect(del1.json.deleted.media).toBe(2);
    expect(countMedia()).toBe(0);
    expect(countFiles()).toBe(0);
    expect(existsSync(join(t.dir, "files", firstFile.path))).toBe(false);

    const del2 = await api(t.app, "DELETE", `/v1/meetings/${id}/transcript`, owner.token);
    expect(del2.status).toBe(200);
    expect(del2.json.ok).toBe(true);
    expect(del2.json.deleted.media).toBe(0);
    expect(del2.json.deleted.files).toBe(0);
    expect((await api(t.app, "GET", `/v1/meetings/${id}`, owner.token)).json.meeting.transcriptStatus).toBe("deleted");
  } finally {
    await t.stop();
  }
});
