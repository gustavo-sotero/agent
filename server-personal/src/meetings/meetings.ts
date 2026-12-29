import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { insertChange } from "../sync/changes";
import { cryptoSecretFor, decryptString, encryptString } from "../security/crypto";

export const MEETING_SUMMARY_CIPHER_PURPOSE = "meeting-summary";

export function encryptMeetingJson(value: unknown, config: Config): string {
  return encryptString(JSON.stringify(value), cryptoSecretFor(config, MEETING_SUMMARY_CIPHER_PURPOSE), MEETING_SUMMARY_CIPHER_PURPOSE);
}

export function decryptMeetingJson(row: any, kind: "summary" | "extraction", config?: Config): any | null {
  const cipher = row?.[`${kind}_ciphertext`];
  if (cipher) {
    if (!config) return null;
    try {
      return JSON.parse(decryptString(cipher, cryptoSecretFor(config, MEETING_SUMMARY_CIPHER_PURPOSE), MEETING_SUMMARY_CIPHER_PURPOSE));
    } catch {
      return null;
    }
  }
  return parseJson(row?.[`${kind}_json`], null);
}

export interface MeetingView {
  id: string;
  title: string;
  startsAt: string | null;
  endsAt: string | null;
  eventId: string | null;
  attendees: any[];
  location: string | null;
  status: string;
  brief: any | null;
  consentAt: string | null;
  summary: any | null;
  transcriptStatus: string;
  extraction: any | null;
  retentionDays: number;
  createdAt: string;
  updatedAt: string;
}

const FORBIDDEN_FIELDS = new Set([
  "bot",
  "botJoin",
  "joinUrl",
  "join_url",
  "autoRecord",
  "auto_record",
  "recording",
  "record",
  "inviteBot",
  "meetingBot",
]);

function parseJson<T>(text: string | null | undefined, fallback: T): T {
  if (!text) return fallback;
  try {
    return JSON.parse(text) as T;
  } catch {
    return fallback;
  }
}

function decryptBrief(row: any, config?: Config): any | null {
  const raw = row?.brief_json;
  if (!raw) return null;
  if (typeof raw === "string" && raw.startsWith("v1:")) {
    if (!config) return null;
    try {
      return JSON.parse(decryptString(raw, cryptoSecretFor(config, MEETING_SUMMARY_CIPHER_PURPOSE), MEETING_SUMMARY_CIPHER_PURPOSE));
    } catch {
      return null;
    }
  }
  return parseJson(raw, null);
}

export function meetingView(row: any, config?: Config): MeetingView {
  return {
    id: row.id,
    title: row.title,
    startsAt: row.starts_at ?? null,
    endsAt: row.ends_at ?? null,
    eventId: row.event_id ?? null,
    attendees: parseJson<any[]>(row.attendees_json, []),
    location: row.location ?? null,
    status: row.status,
    brief: decryptBrief(row, config),
    consentAt: row.consent_at ?? null,
    summary: decryptMeetingJson(row, "summary", config),
    transcriptStatus: row.transcript_status,
    extraction: decryptMeetingJson(row, "extraction", config),
    retentionDays: Number(row.retention_days ?? 30),
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function recordMeetingSummarySync(
  db: Database,
  userId: string,
  row: any,
  now: Date,
  opts: { deleted?: boolean; suggestions?: { tasks: any[]; memories: any[]; followup?: any }; config?: Config } = {},
): void {
  try {
    const summary = opts.config ? decryptMeetingJson(row, "summary", opts.config) ?? {} : {};
    // Sync/handoff summaries carry identifiers/counts/titles only; meeting content stays
    // encrypted in meeting_transcripts/meeting_suggestions/meetings.*_ciphertext and is
    // served behind the authenticated meeting endpoints.
    const suggestionRows = db
      .query("SELECT id, kind, status FROM meeting_suggestions WHERE user_id = ? AND meeting_id = ? ORDER BY created_at ASC, id ASC")
      .all(userId, row.id) as { id: string; kind: string; status: string }[];
    const fallbackTasks = Array.isArray(opts.suggestions?.tasks) ? opts.suggestions!.tasks.length : 0;
    const fallbackMemories = Array.isArray(opts.suggestions?.memories) ? opts.suggestions!.memories.length : 0;
    const fallbackFollowup = Boolean(opts.suggestions?.followup);
    const tasks = suggestionRows.filter((s) => s.kind === "task").map((s) => ({ id: s.id, kind: "task", status: s.status }));
    const memories = suggestionRows.filter((s) => s.kind === "memory").map((s) => ({ id: s.id, kind: "memory", status: s.status }));
    const followup = suggestionRows.find((s) => s.kind === "followup");
    while (tasks.length < fallbackTasks) tasks.push({ id: `task_${tasks.length}`, kind: "task", status: "suggested" });
    while (memories.length < fallbackMemories) memories.push({ id: `memory_${memories.length}`, kind: "memory", status: "suggested" });
    const followupDescriptor = followup
      ? { id: followup.id, kind: "followup", status: followup.status }
      : fallbackFollowup
        ? { id: "followup", kind: "followup", status: "suggested" }
        : null;
    insertChange(
      db,
      userId,
      {
        entity: "meeting_summary",
        id: row.id,
        deleted: Boolean(opts.deleted),
        stamp: now.toISOString(),
        payload: opts.deleted
          ? { id: row.id, deleted: true, updatedAt: now.toISOString() }
          : {
              id: row.id,
              title: row.title,
              consentAt: row.consent_at ?? null,
              status: row.status,
              transcriptStatus: row.transcript_status,
              suggestions: {
                tasks,
                memories,
                ...(followupDescriptor ? { followupDraft: followupDescriptor } : {}),
              },
              hasSummary: Boolean(summary?.summary),
              updatedAt: now.toISOString(),
            },
      },
      now,
    );
  } catch {
    // sync summary best-effort
  }
}

function validateAttendees(raw: unknown): any[] {
  if (raw === undefined || raw === null) return [];
  if (!Array.isArray(raw)) throw new HttpError(422, "validation_error", "attendees must be an array");
  if (raw.length > 100) throw new HttpError(422, "validation_error", "too many attendees");
  const out: any[] = [];
  for (const item of raw) {
    if (typeof item === "string") {
      const s = item.trim().slice(0, 256);
      if (s) out.push(s);
    } else if (item && typeof item === "object" && !Array.isArray(item)) {
      const obj = item as any;
      if (FORBIDDEN_FIELDS.has(Object.keys(obj)[0] ?? "")) continue;
      out.push({
        ...(typeof obj.name === "string" ? { name: obj.name.slice(0, 128) } : {}),
        ...(typeof obj.email === "string" ? { email: obj.email.slice(0, 256) } : {}),
      });
    } else {
      throw new HttpError(422, "validation_error", "attendee entry is invalid");
    }
  }
  return out;
}

function assertNoMeetingBotFields(obj: any): void {
  for (const key of Object.keys(obj ?? {})) {
    if (FORBIDDEN_FIELDS.has(key)) throw new HttpError(422, "forbidden_field", `Field "${key}" is not supported: meetings never join calls or auto-record`);
  }
}

function parseIsoOptional(value: unknown, label: string): string | null {
  if (value === undefined || value === null || value === "") return null;
  if (typeof value !== "string" && typeof value !== "number") throw new HttpError(422, "validation_error", `${label} must be an ISO timestamp`);
  const d = new Date(value);
  if (Number.isNaN(d.getTime())) throw new HttpError(422, "validation_error", `${label} must be a valid ISO timestamp`);
  return d.toISOString();
}

export function createMeeting(
  db: Database,
  config: Config,
  userId: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics } = {},
): MeetingView {
  if (!input || typeof input !== "object" || Array.isArray(input)) throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  assertNoMeetingBotFields(input);
  const now = opts.now ?? new Date();
  const title = typeof input.title === "string" ? input.title.trim().slice(0, 256) : "";
  if (!title) throw new HttpError(422, "validation_error", "title is required");
  const startsAt = parseIsoOptional(input.startsAt ?? input.starts_at, "startsAt");
  const endsAt = parseIsoOptional(input.endsAt ?? input.ends_at, "endsAt");
  if (startsAt && endsAt && Date.parse(endsAt) < Date.parse(startsAt)) throw new HttpError(422, "validation_error", "endsAt must be after startsAt");
  const attendees = validateAttendees(input.attendees);
  let retentionDays = config.meetingRetentionDays ?? 30;
  if (input.retentionDays !== undefined) {
    const n = Number(input.retentionDays);
    if (!Number.isInteger(n) || n < 1 || n > 3650) throw new HttpError(422, "validation_error", "retentionDays must be a positive integer");
    retentionDays = n;
  }
  const id = newId("mt");
  const ts = now.toISOString();
  db.query(
    `INSERT INTO meetings (id, user_id, title, starts_at, ends_at, event_id, attendees_json, location, status, retention_days, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'scheduled', ?, ?, ?)`,
  ).run(
    id,
    userId,
    title,
    startsAt,
    endsAt,
    typeof input.eventId === "string" ? input.eventId.slice(0, 256) : typeof input.event_id === "string" ? input.event_id.slice(0, 256) : null,
    JSON.stringify(attendees),
    typeof input.location === "string" ? input.location.slice(0, 512) : null,
    retentionDays,
    ts,
    ts,
  );
  const row = db.query("SELECT * FROM meetings WHERE id = ?").get(id) as any;
  Audit.record(db, { userId, event: "meeting.created", target: id, meta: { attendees: attendees.length, hasCalendarEvent: Boolean(row.event_id) } }, now);
  opts.metrics?.inc("meetings_created_total");
  recordMeetingSummarySync(db, userId, row, now, { config });
  return meetingView(row, config);
}

export function updateMeeting(
  db: Database,
  config: Config,
  userId: string,
  id: string,
  input: any,
  opts: { now?: Date; metrics?: Metrics } = {},
): MeetingView {
  const row = db.query("SELECT * FROM meetings WHERE id = ? AND user_id = ?").get(id, userId) as any;
  if (!row) throw new HttpError(404, "meeting_not_found", "Meeting not found");
  if (!input || typeof input !== "object") throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  assertNoMeetingBotFields(input);
  const now = opts.now ?? new Date();
  const current = meetingView(row, config);
  const title = input.title !== undefined ? String(input.title).trim().slice(0, 256) : current.title;
  if (!title) throw new HttpError(422, "validation_error", "title is required");
  const startsAt = input.startsAt !== undefined || input.starts_at !== undefined ? parseIsoOptional(input.startsAt ?? input.starts_at, "startsAt") : current.startsAt;
  const endsAt = input.endsAt !== undefined || input.ends_at !== undefined ? parseIsoOptional(input.endsAt ?? input.ends_at, "endsAt") : current.endsAt;
  const attendees = input.attendees !== undefined ? validateAttendees(input.attendees) : current.attendees;
  const location = input.location !== undefined ? (typeof input.location === "string" ? input.location.slice(0, 512) : null) : current.location;
  const eventId = input.eventId !== undefined ? (typeof input.eventId === "string" ? input.eventId.slice(0, 256) : null) : current.eventId;
  const status = input.status !== undefined && ["scheduled", "completed", "cancelled"].includes(String(input.status)) ? String(input.status) : current.status;
  let retentionDays = current.retentionDays;
  const retentionInput = input.retentionDays ?? input.retention_days;
  if (retentionInput !== undefined) {
    const n = Number(retentionInput);
    if (!Number.isInteger(n) || n < 1 || n > 3650) throw new HttpError(422, "validation_error", "retentionDays must be a positive integer");
    retentionDays = n;
  }
  db.query(
    `UPDATE meetings SET title = ?, starts_at = ?, ends_at = ?, event_id = ?, attendees_json = ?, location = ?, status = ?, retention_days = ?, updated_at = ?
     WHERE id = ? AND user_id = ?`,
  ).run(title, startsAt, endsAt, eventId, JSON.stringify(attendees), location, status, retentionDays, now.toISOString(), id, userId);
  const fresh = db.query("SELECT * FROM meetings WHERE id = ?").get(id) as any;
  Audit.record(db, { userId, event: "meeting.updated", target: id, meta: { attendees: attendees.length } }, now);
  recordMeetingSummarySync(db, userId, fresh, now, { config });
  return meetingView(fresh, config);
}

export function listMeetings(db: Database, userId: string, config?: Config): MeetingView[] {
  return (db.query("SELECT * FROM meetings WHERE user_id = ? ORDER BY COALESCE(starts_at, created_at) DESC, id DESC").all(userId) as any[]).map((row) =>
    meetingView(row, config),
  );
}

export function getMeetingRow(db: Database, userId: string, id: string): any | null {
  return (db.query("SELECT * FROM meetings WHERE id = ? AND user_id = ?").get(id, userId) as any) ?? null;
}

export function getMeeting(db: Database, config: Config, userId: string, id: string): MeetingView | null {
  void config;
  const row = getMeetingRow(db, userId, id);
  return row ? meetingView(row, config) : null;
}

export function deleteMeeting(
  db: Database,
  config: Config,
  userId: string,
  id: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): { ok: true; id: string; deleted: { media: number; transcripts: number; chunks: number; suggestions: number; files: number } } | null {
  const row = getMeetingRow(db, userId, id);
  if (!row) return null;
  const now = opts.now ?? new Date();
  const mediaRows = db.query("SELECT * FROM meeting_media WHERE user_id = ? AND meeting_id = ?").all(userId, id) as any[];
  const transcripts = db.query("DELETE FROM meeting_transcripts WHERE user_id = ? AND meeting_id = ?").run(userId, id).changes;
  const chunks = db.query("DELETE FROM meeting_chunks WHERE user_id = ? AND meeting_id = ?").run(userId, id).changes;
  const suggestions = db.query("DELETE FROM meeting_suggestions WHERE user_id = ? AND meeting_id = ?").run(userId, id).changes;
  let files = 0;
  for (const media of mediaRows) {
    if (!media.file_id) continue;
    try {
      const { isFileReferencedElsewhere } = require("../files/refs");
      if (isFileReferencedElsewhere(db, userId, media.file_id, { excludeMeetingId: id })) continue;
      const { deleteFile } = require("../files/store");
      const res = deleteFile(db, userId, media.file_id, config.dataDir, { now, metrics: opts.metrics });
      if (res) files += 1;
    } catch {
      // A referenced or already-missing blob must not block deleting the meeting rows.
    }
  }
  const media = db.query("DELETE FROM meeting_media WHERE user_id = ? AND meeting_id = ?").run(userId, id).changes;
  db.query("DELETE FROM meetings WHERE id = ? AND user_id = ?").run(id, userId);
  recordMeetingSummarySync(db, userId, row, now, { deleted: true, config });
  try {
    const { purgeDerivativesForTargets } = require("../sync/derivatives");
    purgeDerivativesForTargets(db, userId, [{ entity: "meeting_summary", id }]);
  } catch {
    // derivative cleanup best-effort
  }
  Audit.record(
    db,
    { userId, event: "meeting.deleted", target: id, meta: { media, transcripts, chunks, suggestions, files } },
    now,
  );
  opts.metrics?.inc("meetings_deleted_total");
  return { ok: true, id, deleted: { media, transcripts, chunks, suggestions, files } };
}
