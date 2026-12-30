import { expect, test } from "bun:test";
import { api, registerUser } from "./helpers/app";
import { makeHostedApp } from "./helpers/hostedApp";
import { ingestInboundMail } from "../src/mail/ingest";
import { storeAppDataSnapshot } from "../src/mcp/appData";
import { insertChunk } from "../src/library/chunks";

function seedSentinel(owner: string, db: any, now = new Date()) {
  const ts = now.toISOString();
  db.query(
    "INSERT INTO watch_topics (id, user_id, name, objective, sources_json, schedule, filters_json, created_at, updated_at) VALUES (?, ?, ?, ?, '[]', '60', '{}', ?, ?)",
  ).run("wt_brief", owner, "Planning sentinel", "planning", ts, ts);
  const citation = { source: "https://example.test/", url: "https://example.test/", time: ts, sha256: "a".repeat(64), digest: "digest" };
  db.query(
    "INSERT INTO watch_evidence (id, user_id, topic_id, dedupe_key, source_url, content_sha256, changed, relevant, relevance, threshold, citations_json, summary, fired, captured_at, created_at) VALUES (?, ?, ?, ?, ?, ?, 1, 1, 0.9, 0.3, ?, ?, 1, ?, ?)",
  ).run("wev_brief", owner, "wt_brief", "dk-brief", "https://example.test/", "a".repeat(64), JSON.stringify([citation]), "Planning finding", ts, ts);
}

test("meeting brief includes calendar events and auto-enqueues idempotently on event create/update within 7 days", async () => {
  const t = await makeHostedApp();
  try {
    const owner = await registerUser(t.app, "meeting-brief-owner@example.test");
    const now = new Date();
    const soon = new Date(now.getTime() + 60 * 60 * 1000).toISOString();
    const end = new Date(now.getTime() + 2 * 60 * 60 * 1000).toISOString();

    await ingestInboundMail(t.app.db, t.cfg, {
      message_id: "brief-mail-1",
      from: "alice@example.test",
      to: "agent@example.test",
      subject: "Planning sync",
      body: "Let's discuss the planning launch checklist for Alice",
    }, { userId: owner.userId });
    const docId = "lib_brief_doc";
    const ts = now.toISOString();
    t.app.db.query(
      `INSERT INTO library_items (id, user_id, title, origin, mime, size_bytes, sha256, file_id, sensitive, encrypted, status, retries, chunks_count, pending_delete, created_at, updated_at)
       VALUES (?, ?, ?, 'upload', 'text/plain', 47, ?, NULL, 0, 0, 'ready', 0, 1, 0, ?, ?)`,
    ).run(docId, owner.userId, "Planning doc", "b".repeat(64), ts, ts);
    insertChunk(t.app.db, t.cfg, owner.userId, {
      itemId: docId,
      chunkIndex: 0,
      text: "planning sync alice launch checklist alpha beta",
      tokenCount: 10,
      sensitive: false,
      now,
    });
    storeAppDataSnapshot(t.app.db, owner.userId, "people", { people: [{ id: "p1", name: "Alice", email: "alice@example.test" }] }, { now });
    storeAppDataSnapshot(t.app.db, owner.userId, "tasks", { tasks: [{ id: "t1", title: "Planning launch task", status: "open" }] }, { now });
    storeAppDataSnapshot(
      t.app.db,
      owner.userId,
      "calendar",
      {
        events: [
          { id: "evt-brief-1", title: "Planning sync", startsAt: soon, attendees: [{ name: "Alice", email: "alice@example.test" }] },
          { id: "evt-other", title: "Unrelated dentist", startsAt: soon },
        ],
      },
      { now },
    );
    seedSentinel(owner.userId, t.app.db, now);

    // Event create within 7 days automatically prepares a calendar-aware brief.
    const created = await api(t.app, "POST", "/v1/meetings", owner.token, {
      eventId: "evt-brief-1",
      title: "Planning sync",
      startsAt: soon,
      endsAt: end,
      attendees: [{ name: "Alice", email: "alice@example.test" }],
      retentionDays: 30,
    });
    expect(created.status).toBe(201);
    const meetingId = created.json.meeting.id;
    const fetched = await api(t.app, "GET", `/v1/meetings/${meetingId}`, owner.token);
    expect(fetched.status).toBe(200);
    const brief = fetched.json.meeting.brief;
    expect(brief).toBeTruthy();
    expect(brief.sections.calendar.length).toBeGreaterThanOrEqual(1);
    expect(brief.sections.calendar.map((c: any) => c.id)).toContain("evt-brief-1");
    expect(brief.sections.calendar.map((c: any) => c.id)).not.toContain("evt-other");
    expect(brief.sections.calendar[0].citation).toEqual(expect.objectContaining({ source: "app", kind: "calendar", id: "evt-brief-1" }));
    expect(brief.sections.people.length).toBeGreaterThanOrEqual(1);
    expect(brief.sections.tasks.length).toBeGreaterThanOrEqual(1);
    expect(brief.sections.threads.length).toBeGreaterThanOrEqual(1);
    expect(brief.sections.docs.length).toBeGreaterThanOrEqual(1);
    expect(brief.sections.sentinel.length).toBeGreaterThanOrEqual(1);
    for (const section of Object.values(brief.sections) as any[]) {
      for (const item of section) expect(item.citation).toBeTruthy();
    }
    expect(brief.inputHash).toBeTruthy();
    const firstPreparedAt = brief.preparedAt;
    const handoffsBefore = (t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE user_id = ? AND entity = 'handoff'").get(owner.userId) as any).n as number;

    // Retrying the same event create is idempotent and does not duplicate the automatic brief handoff.
    const again = await api(t.app, "POST", "/v1/meetings", owner.token, {
      eventId: "evt-brief-1",
      title: "Planning sync",
      startsAt: soon,
      endsAt: end,
      attendees: [{ name: "Alice", email: "alice@example.test" }],
      retentionDays: 30,
    });
    expect(again.status).toBe(200);
    const refetched = await api(t.app, "GET", `/v1/meetings/${meetingId}`, owner.token);
    expect(refetched.json.meeting.brief.preparedAt).toBe(firstPreparedAt);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE user_id = ? AND entity = 'handoff'").get(owner.userId) as any).n).toBe(handoffsBefore);

    // Updating the event refreshes the brief once (new input hash).
    const patched = await api(t.app, "PATCH", `/v1/meetings/${meetingId}`, owner.token, { title: "Planning sync updated" });
    expect(patched.status).toBe(200);
    const afterPatch = await api(t.app, "GET", `/v1/meetings/${meetingId}`, owner.token);
    expect(afterPatch.json.meeting.brief.title).toBe("Planning sync updated");
    expect(afterPatch.json.meeting.brief.preparedAt).not.toBe(firstPreparedAt);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE user_id = ? AND entity = 'handoff'").get(owner.userId) as any).n).toBe(handoffsBefore + 1);

    // Events beyond the 7-day window do not auto-prepare.
    const far = new Date(now.getTime() + 9 * 24 * 60 * 60 * 1000).toISOString();
    const farMeeting = await api(t.app, "POST", "/v1/meetings", owner.token, {
      eventId: "evt-far",
      title: "Far future planning",
      startsAt: far,
      endsAt: new Date(now.getTime() + 9 * 24 * 60 * 60 * 1000 + 3600 * 1000).toISOString(),
    });
    expect(farMeeting.status).toBe(201);
    const farFetched = await api(t.app, "GET", `/v1/meetings/${farMeeting.json.meeting.id}`, owner.token);
    expect(farFetched.json.meeting.brief).toBeNull();
  } finally {
    await t.stop();
  }
});
