import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import type { ChangeNotifier } from "../shared/http";
import { HttpError } from "../shared/http";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { sha256Hex } from "../shared/ids";
import { writeHandoffResult } from "../jobs/handoffResult";
import { getMeetingRow, meetingView, recordMeetingSummarySync, type MeetingView } from "./meetings";
import { getAppDataSnapshot, requestAppDataCommand } from "../mcp/appData";
import { searchLibrary } from "../library/search";
import type { HostEmbeddingClient } from "../jobs/hostEmbeddings";
import { messageView } from "../mail/messages";

export interface BriefCitation {
  source: string;
  kind: string;
  id: string;
  title: string;
  url?: string;
  updatedAt?: string;
}

export interface BriefSectionItem {
  id?: string;
  title?: string;
  text?: string;
  status?: string;
  citation: BriefCitation;
}

export interface MeetingBrief {
  meetingId: string;
  title: string;
  preparedAt: string;
  inputHash?: string;
  sections: {
    people: BriefSectionItem[];
    threads: BriefSectionItem[];
    docs: BriefSectionItem[];
    tasks: BriefSectionItem[];
    calendar: BriefSectionItem[];
    sentinel: BriefSectionItem[];
  };
  citationsCount: number;
  empty: boolean;
  note?: string;
  pendingSources?: string[];
  retentionDays: number;
}

export interface PrepareBriefOptions {
  now?: Date;
  metrics?: Metrics;
  notifier?: ChangeNotifier;
  fetchImpl?: typeof fetch;
  hostClient?: HostEmbeddingClient;
  /** Queue app-data read commands when fresh snapshots are missing (default true). */
  requestAppData?: boolean;
  /** Automatic event-driven preparation skips when the meeting fingerprint is unchanged. */
  skipIfFresh?: boolean;
}

export function meetingBriefInputHash(meeting: Pick<MeetingView, "title" | "startsAt" | "endsAt" | "eventId" | "attendees" | "location">): string {
  return sha256Hex(
    JSON.stringify({
      title: meeting.title,
      startsAt: meeting.startsAt,
      endsAt: meeting.endsAt,
      eventId: meeting.eventId,
      attendees: meeting.attendees,
      location: meeting.location,
    }),
  );
}

function attendeeTokens(attendees: any[]): { names: string[]; emails: string[] } {
  const names: string[] = [];
  const emails: string[] = [];
  for (const a of attendees ?? []) {
    if (typeof a === "string") {
      if (a.includes("@")) emails.push(a.toLowerCase());
      else names.push(a.toLowerCase());
    } else if (a && typeof a === "object") {
      if (typeof a.email === "string") emails.push(a.email.toLowerCase());
      if (typeof a.name === "string") names.push(a.name.toLowerCase());
    }
  }
  return { names, emails };
}

function matchTerms(corpus: string, terms: string[]): boolean {
  if (terms.length === 0) return false;
  const lower = corpus.toLowerCase();
  return terms.some((t) => t.length >= 3 && lower.includes(t));
}

function flattenItems(payload: any, keys: string[]): any[] {
  if (Array.isArray(payload)) return payload;
  if (payload && typeof payload === "object") {
    for (const key of keys) {
      if (Array.isArray((payload as any)[key])) return (payload as any)[key];
    }
  }
  return [];
}

export async function prepareMeetingBrief(
  db: Database,
  config: Config,
  userId: string,
  meetingId: string,
  opts: PrepareBriefOptions = {},
): Promise<{ meeting: MeetingView; brief: MeetingBrief }> {
  const now = opts.now ?? new Date();
  const row = getMeetingRow(db, userId, meetingId);
  if (!row) throw new HttpError(404, "meeting_not_found", "Meeting not found");
  const meeting = meetingView(row, config);
  const inputHash = meetingBriefInputHash(meeting);
  if (opts.skipIfFresh && meeting.brief && typeof meeting.brief === "object" && (meeting.brief as any).inputHash === inputHash) {
    const existing = meeting.brief as MeetingBrief;
    return { meeting, brief: existing };
  }
  const { names, emails } = attendeeTokens(meeting.attendees);
  const titleTerms = meeting.title.toLowerCase().split(/[^a-z0-9]+/).filter((t) => t.length >= 3);
  const allTerms = [...new Set([...names, ...emails, ...titleTerms])];

  const people: BriefSectionItem[] = [];
  const threads: BriefSectionItem[] = [];
  const docs: BriefSectionItem[] = [];
  const tasks: BriefSectionItem[] = [];
  const calendar: BriefSectionItem[] = [];
  const sentinel: BriefSectionItem[] = [];
  const pendingSources: string[] = [];
  let citationsCount = 0;

  // App-data snapshots (people/tasks/calendar): use unexpired snapshots, queue commands if absent.
  const snapPeople = getAppDataSnapshot(db, userId, "people", { now });
  if (snapPeople.available) {
    const list = flattenItems(snapPeople.payload, ["people", "items"]);
    for (const p of list) {
      const label = `${p?.name ?? p?.title ?? ""} ${p?.email ?? ""}`.trim();
      if (!label) continue;
      if (allTerms.length > 0 && !matchTerms(label, allTerms)) continue;
      const id = String(p?.id ?? label);
      people.push({ id, title: label, citation: { source: "app", kind: "people", id, title: label, updatedAt: snapPeople.createdAt } });
      citationsCount += 1;
    }
  } else {
    pendingSources.push("people");
    if (opts.requestAppData !== false) {
      try {
        await requestAppDataCommand(db, config, userId, "people", { now, metrics: opts.metrics });
      } catch {
        // command queue optional
      }
    }
  }

  const snapTasks = getAppDataSnapshot(db, userId, "tasks", { now });
  if (snapTasks.available) {
    const list = flattenItems(snapTasks.payload, ["tasks", "items"]);
    for (const t of list) {
      if (!t || typeof t !== "object") continue;
      const status = String(t.status ?? "open");
      if (["done", "completed", "cancelled"].includes(status)) continue;
      const title = String(t.title ?? t.text ?? t.name ?? "").slice(0, 256);
      if (!title) continue;
      if (allTerms.length > 0 && !matchTerms(`${title} ${t.notes ?? ""}`, allTerms)) continue;
      const id = String(t.id ?? title);
      tasks.push({ id, title, status, citation: { source: "app", kind: "tasks", id, title, updatedAt: snapTasks.createdAt } });
      citationsCount += 1;
    }
  } else {
    pendingSources.push("tasks");
    if (opts.requestAppData !== false) {
      try {
        await requestAppDataCommand(db, config, userId, "tasks", { now, metrics: opts.metrics });
      } catch {
        // optional
      }
    }
  }

  const snapCalendar = getAppDataSnapshot(db, userId, "calendar", { now });
  if (snapCalendar.available) {
    const list = flattenItems(snapCalendar.payload, ["events", "calendar", "items"]);
    for (const ev of list) {
      if (!ev || typeof ev !== "object") continue;
      const title = String(ev.title ?? ev.summary ?? ev.name ?? "").slice(0, 256);
      const attendeesText = Array.isArray(ev.attendees)
        ? ev.attendees.map((a: any) => (typeof a === "string" ? a : `${a?.name ?? ""} ${a?.email ?? ""}`)).join(" ")
        : "";
      const corpus = `${title} ${ev.description ?? ""} ${ev.location ?? ""} ${attendeesText}`;
      if (allTerms.length > 0 && !matchTerms(corpus, allTerms) && String(ev.id ?? "") !== meeting.eventId) continue;
      const id = String(ev.id ?? (title || "calendar"));
      calendar.push({
        id,
        title,
        text: String(ev.startsAt ?? ev.starts_at ?? "").slice(0, 64),
        citation: { source: "app", kind: "calendar", id, title, updatedAt: snapCalendar.createdAt },
      });
      citationsCount += 1;
    }
  } else {
    pendingSources.push("calendar");
    if (opts.requestAppData !== false) {
      try {
        await requestAppDataCommand(db, config, userId, "calendar", { now, metrics: opts.metrics });
      } catch {
        // optional
      }
    }
  }

  // Mail threads matching attendee emails/names/title.
  if (allTerms.length > 0) {
    const threadRows = db
      .query("SELECT * FROM mail_threads WHERE user_id = ? ORDER BY COALESCE(last_message_at, updated_at) DESC LIMIT 100")
      .all(userId) as any[];
    for (const th of threadRows) {
      const latest = db.query("SELECT * FROM mail_messages WHERE user_id = ? AND thread_id = ? ORDER BY COALESCE(sent_at, created_at) DESC LIMIT 1").get(userId, th.id) as any;
      const latestBody = latest ? String(messageView(latest, config).body ?? "") : "";
      const corpus = `${th.subject ?? ""} ${latestBody} ${latest?.from_addr ?? ""}`;
      if (!matchTerms(corpus, allTerms)) continue;
      const id = th.id;
      const title = th.subject || "(no subject)";
      threads.push({
        id,
        title,
        text: latestBody.slice(0, 240),
        citation: { source: "mail", kind: "thread", id, title, updatedAt: th.updated_at },
      });
      citationsCount += 1;
      if (threads.length >= 8) break;
    }
  }

  // Library docs via hybrid search.
  if (allTerms.length > 0) {
    try {
      const results = await searchLibrary(db, config, userId, allTerms.join(" "), {
        mode: "hybrid",
        topK: 5,
        fetchImpl: opts.fetchImpl,
        hostClient: opts.hostClient,
      });
      for (const hit of results.results) {
        if (!docs.some((d) => d.id === hit.itemId)) {
          docs.push({
            id: hit.itemId,
            title: hit.source.title,
            text: hit.excerpt,
            citation: {
              source: "library",
              kind: "doc",
              id: hit.itemId,
              title: hit.source.title,
              url: `/v1/library/items/${hit.itemId}`,
            },
          });
          citationsCount += 1;
        }
      }
    } catch {
      // library search failure keeps other sections
    }
  }

  const sentinelRows = db
    .query(
      `SELECT e.id, e.citations_json, e.summary, e.captured_at, t.name AS topic_name, t.id AS topic_id
       FROM watch_evidence e JOIN watch_topics t ON t.id = e.topic_id
       WHERE e.user_id = ? AND e.relevant = 1 AND e.fired = 1 ORDER BY e.captured_at DESC LIMIT 5`,
    )
    .all(userId) as any[];
  for (const ev of sentinelRows) {
    let citations: any[] = [];
    try {
      citations = JSON.parse(ev.citations_json ?? "[]");
    } catch {
      citations = [];
    }
    const c = Array.isArray(citations) ? citations[0] : null;
    if (!c) continue;
    sentinel.push({
      id: ev.id,
      title: `Sentinel: ${ev.topic_name}`,
      text: String(ev.summary ?? "").slice(0, 200),
      citation: { source: "sentinel", kind: "finding", id: ev.id, title: ev.topic_name, url: c.url ?? c.source, updatedAt: ev.captured_at },
    });
    citationsCount += 1;
  }

  const totalItems = people.length + threads.length + docs.length + tasks.length + calendar.length + sentinel.length;
  const brief: MeetingBrief = {
    meetingId,
    title: meeting.title,
    preparedAt: now.toISOString(),
    inputHash,
    sections: { people, threads, docs, tasks, calendar, sentinel },
    citationsCount,
    empty: totalItems === 0,
    ...(totalItems === 0 ? { note: "No matching data available; brief is empty rather than fabricated." } : {}),
    ...(pendingSources.length ? { pendingSources } : {}),
    retentionDays: meeting.retentionDays,
  };
  db.query("UPDATE meetings SET brief_json = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(
    JSON.stringify(brief),
    now.toISOString(),
    meetingId,
    userId,
  );
  const fresh = db.query("SELECT * FROM meetings WHERE id = ?").get(meetingId) as any;
  writeHandoffResult(
    db,
    userId,
    {
      jobId: `meeting_brief_${meetingId}_${now.getTime()}`,
      ref: meetingId,
      title: `Meeting brief: ${meeting.title}`,
      state: "done",
      result: JSON.stringify(brief),
      host: "server",
      endedAt: now,
    },
    { notifier: opts.notifier, metrics: opts.metrics, now },
  );
  recordMeetingSummarySync(db, userId, fresh, now, { config });
  Audit.record(
    db,
    { userId, event: "meeting.brief_prepared", target: meetingId, meta: { citationsCount, empty: brief.empty, pendingSources } },
    now,
  );
  opts.metrics?.inc("meeting_briefs_prepared_total");
  return { meeting: meetingView(fresh, config), brief };
}
