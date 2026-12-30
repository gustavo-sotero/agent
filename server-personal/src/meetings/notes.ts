import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { saveFile, saveFileFromTemp, deleteFile, readFileContent, getFileRow, hashFileStreaming, fileStoragePath } from "../files/store";
import { sha256Bytes } from "../files/hash";
import { cryptoSecretFor, encryptString, decryptString } from "../security/crypto";
import { chunkText } from "../library/chunks";
import { embedTexts, vectorToBlob } from "../host/workers/index";
import { hostClientForConfig, type HostJobClient } from "../jobs/internalClient";
import { randomBytes } from "node:crypto";
import { writeHandoffResult } from "../jobs/handoffResult";
import {
  getMeetingRow,
  meetingView,
  recordMeetingSummarySync,
  encryptMeetingJson,
  decryptMeetingJson,
  type MeetingView,
} from "./meetings";
import { transcribeMeetingMedia, isTextNotes, type TranscribeResult } from "./transcribe";
import { extractMeetingInsights, type MeetingModel, type MeetingExtraction } from "./extract";

export interface MeetingMediaView {
  id: string;
  meetingId: string;
  kind: string;
  fileId: string | null;
  fileName: string | null;
  mime: string | null;
  sizeBytes: number;
  sha256: string | null;
  consentAt: string;
  engine: string | null;
  status: string;
  error: string | null;
  createdAt: string;
  updatedAt: string;
}

function parseJson<T>(text: string | null | undefined, fallback: T): T {
  if (!text) return fallback;
  try {
    return JSON.parse(text) as T;
  } catch {
    return fallback;
  }
}

function mediaView(row: any): MeetingMediaView {
  return {
    id: row.id,
    meetingId: row.meeting_id,
    kind: row.kind,
    fileId: row.file_id ?? null,
    fileName: row.file_name ?? null,
    mime: row.mime ?? null,
    sizeBytes: Number(row.size_bytes ?? 0),
    sha256: row.sha256 ?? null,
    consentAt: row.consent_at,
    engine: row.engine ?? null,
    status: row.status,
    error: row.error ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export interface UploadNotesInput {
  consent?: unknown;
  consentAt?: unknown;
  consent_at?: unknown;
  data?: Uint8Array;
  tempFilePath?: string;
  fileSize?: number;
  sha256?: string;
  text?: string;
  fileName?: string;
  name?: string;
  mime?: string;
  kind?: string;
  fileId?: string;
}

export interface UploadNotesOptions {
  now?: Date;
  metrics?: Metrics;
  transcribeAdapter?: any;
  hostClient?: HostJobClient;
  model?: MeetingModel;
  modelText?: (redacted: string) => Promise<string> | string;
  fetchImpl?: typeof fetch;
  embeddingEngine?: string;
  process?: boolean;
  maxBytes?: number;
}

export async function uploadMeetingNotes(
  db: Database,
  config: Config,
  userId: string,
  meetingId: string,
  input: UploadNotesInput,
  opts: UploadNotesOptions = {},
): Promise<{ media: MeetingMediaView; meeting: MeetingView; processed?: any }> {
  const now = opts.now ?? new Date();
  const meetingRow = getMeetingRow(db, userId, meetingId);
  if (!meetingRow) throw new HttpError(404, "meeting_not_found", "Meeting not found");
  const consent = input.consent === true || input.consent === "true" || input.consent === "1" || input.consent === 1;
  if (!consent) throw new HttpError(422, "consent_required", "Explicit consent=true is required before uploading meeting notes/audio");
  const consentRaw = input.consentAt ?? input.consent_at;
  if (consentRaw === undefined || consentRaw === null || consentRaw === "") {
    throw new HttpError(422, "validation_error", "consent_at is required");
  }
  const parsed = new Date(consentRaw as any);
  if (Number.isNaN(parsed.getTime())) throw new HttpError(422, "validation_error", "consent_at must be a valid timestamp");
  if (parsed.getTime() > now.getTime() + 60_000) throw new HttpError(422, "validation_error", "consent_at cannot be in the future");
  const consentAt = parsed.toISOString();
  let data: Uint8Array | null = input.data ?? null;
  let sourceFileId: string | null = null;
  let hashedTemp: { size: number; sha256: string } | null = null;
  if (!data && input.tempFilePath) {
    hashedTemp =
      input.fileSize !== undefined && input.sha256
        ? { size: input.fileSize, sha256: input.sha256 }
        : hashFileStreaming(input.tempFilePath);
  }
  if (!data && !input.tempFilePath && typeof input.fileId === "string" && input.fileId.trim()) {
    const content = readFileContent(db, userId, input.fileId.trim(), config.dataDir);
    if (!content) throw new HttpError(404, "file_not_found", "File not found");
    data = content.data;
    sourceFileId = input.fileId.trim();
  }
  if (!data && !input.tempFilePath && typeof input.text === "string") {
    data = Buffer.from(input.text, "utf8");
  }
  if (!data && !input.tempFilePath) throw new HttpError(422, "validation_error", "Meeting notes or audio data is required");
  const sizeBytes = data ? data.byteLength : hashedTemp!.size;
  if (sizeBytes === 0) throw new HttpError(422, "validation_error", "Meeting notes or audio data is required");
  if (sizeBytes > (opts.maxBytes ?? config.meetingMaxBytes ?? 2 * 1024 * 1024 * 1024)) {
    throw new HttpError(413, "file_too_large", "Meeting media exceeds size limit");
  }

  const fileNameRaw = input.fileName ?? input.name ?? (input.text !== undefined && !input.data && !input.tempFilePath ? "notes.txt" : "notes.bin");
  const safeName = String(fileNameRaw).replace(/[^A-Za-z0-9_.-]+/g, "_").replace(/^[._]+/, "").slice(0, 120) || "notes.bin";
  const mime = (input.mime ?? (input.text !== undefined && !input.data && !input.tempFilePath ? "text/plain" : "application/octet-stream")).slice(0, 128);
  const kind = input.kind === "audio" || mime.startsWith("audio/") || mime.startsWith("video/") ? "audio" : "notes";
  const sha256 = data ? sha256Bytes(data) : hashedTemp!.sha256;
  const existing = db
    .query(
      "SELECT * FROM meeting_media WHERE user_id = ? AND meeting_id = ? AND sha256 = ? AND kind = ? ORDER BY created_at ASC LIMIT 1",
    )
    .get(userId, meetingId, sha256, kind) as any;
  if (existing) {
    const freshMeeting = meetingView(db.query("SELECT * FROM meetings WHERE id = ?").get(meetingId), config);
    return { media: mediaView(existing), meeting: freshMeeting, duplicate: true } as any;
  }
  let fileId = sourceFileId;
  if (!fileId) {
    const storedName = safeName.includes(".") ? safeName : `${safeName}.${kind === "audio" ? "audio" : "txt"}`;
    const saved = input.tempFilePath && hashedTemp
      ? saveFileFromTemp(
          db,
          userId,
          {
            name: storedName,
            mime,
            tempPath: input.tempFilePath,
            sizeBytes: sizeBytes,
            sha256: hashedTemp.sha256,
          },
          { dataDir: config.dataDir, now, metrics: opts.metrics, maxFileBytes: 2 * 1024 * 1024 * 1024, maxUserBytes: 5 * 1024 * 1024 * 1024 },
        )
      : saveFile(
          db,
          userId,
          { name: storedName, mime, data: data! },
          { dataDir: config.dataDir, now, metrics: opts.metrics, maxFileBytes: 2 * 1024 * 1024 * 1024, maxUserBytes: 5 * 1024 * 1024 * 1024 },
        );
    fileId = saved.id;
  }
  const mediaId = newId("mm");
  const ts = now.toISOString();
  db.query(
    `INSERT INTO meeting_media (id, user_id, meeting_id, kind, file_id, file_name, mime, size_bytes, sha256, consent_at, status, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'uploaded', ?, ?)`,
  ).run(mediaId, userId, meetingId, kind, fileId, safeName, mime, sizeBytes, sha256, consentAt, ts, ts);
  db.query("UPDATE meetings SET consent_at = ?, transcript_status = 'pending', media_file_id = ?, updated_at = ? WHERE id = ? AND user_id = ?").run(
    consentAt,
    fileId,
    ts,
    meetingId,
    userId,
  );
  Audit.record(
    db,
    { userId, event: "meeting.notes_uploaded", target: meetingId, meta: { mediaId, kind, sizeBytes, consentAt } },
    now,
  );
  opts.metrics?.inc("meeting_notes_uploaded_total", { kind });
  let processed: any;
  if (opts.process !== false) {
    processed = await processMeetingMedia(db, config, userId, meetingId, mediaId, opts);
  }
  const mediaRow = db.query("SELECT * FROM meeting_media WHERE id = ?").get(mediaId) as any;
  const freshMeeting = meetingView(db.query("SELECT * FROM meetings WHERE id = ?").get(meetingId), config);
  return { media: mediaView(mediaRow), meeting: freshMeeting, processed };
}

export async function processMeetingMedia(
  db: Database,
  config: Config,
  userId: string,
  meetingId: string,
  mediaId: string,
  opts: UploadNotesOptions = {},
): Promise<{
  meeting: MeetingView;
  media: MeetingMediaView;
  transcript: { id: string; engine: string; text: string; redacted: string; redactionCount: number };
  summary: {
    summary: string;
    decisions: string[];
    commitments: string[];
    questions: string[];
    suggestions: MeetingExtraction["suggestions"];
    redactionCount: number;
    engine: string;
  };
}> {
  const now = opts.now ?? new Date();
  const meetingRow = getMeetingRow(db, userId, meetingId);
  if (!meetingRow) throw new HttpError(404, "meeting_not_found", "Meeting not found");
  const mediaRow = db.query("SELECT * FROM meeting_media WHERE id = ? AND user_id = ? AND meeting_id = ?").get(mediaId, userId, meetingId) as any;
  if (!mediaRow) throw new HttpError(404, "meeting_media_not_found", "Meeting media not found");
  try {
    db.query("UPDATE meeting_media SET status = 'processing', updated_at = ? WHERE id = ?").run(now.toISOString(), mediaId);
    if (!mediaRow.file_id) throw new Error("meeting_media_content_missing");
    const fileRow = getFileRow(db, userId, mediaRow.file_id);
    if (!fileRow) throw new Error("meeting_media_content_missing");
    const relativePath = fileRow.storage_key ?? fileRow.path;
    let transcribed: TranscribeResult;
    try {
      const textOnlyData = isTextNotes(mediaRow.mime, mediaRow.file_name) ? readFileContent(db, userId, mediaRow.file_id, config.dataDir)?.data : undefined;
      transcribed = await transcribeMeetingMedia(
        { data: textOnlyData, filePath: relativePath, mime: mediaRow.mime, fileName: mediaRow.file_name },
        { config, hostClient: opts.hostClient, fetchImpl: opts.fetchImpl, userId },
      );
    } catch (err) {
      const message = err instanceof Error ? err.message : String(err);
      db.query("UPDATE meeting_media SET status = 'failed', error = ?, updated_at = ? WHERE id = ?").run(message.slice(0, 200), now.toISOString(), mediaId);
      db.query("UPDATE meetings SET transcript_status = 'failed', updated_at = ? WHERE id = ?").run(now.toISOString(), meetingId);
      throw new HttpError(502, "transcription_failed", message.slice(0, 200));
    }
    const extracted = await extractMeetingInsights(transcribed.text, { model: opts.model, modelText: opts.modelText });
    const { extraction, redacted, redactionCount, redactionKinds } = extracted;
    const secret = cryptoSecretFor(config, "meeting-transcript");
    const originalCipher = encryptString(transcribed.text, secret, "meeting-transcript");
    const redactedCipher = encryptString(redacted, secret, "meeting-transcript");

    // Replace prior transcript derivatives for this meeting to keep deletion/purge complete.
    db.query("DELETE FROM meeting_chunks WHERE user_id = ? AND meeting_id = ?").run(userId, meetingId);
    db.query("DELETE FROM meeting_transcripts WHERE user_id = ? AND meeting_id = ?").run(userId, meetingId);
    db.query("DELETE FROM meeting_suggestions WHERE user_id = ? AND meeting_id = ?").run(userId, meetingId);

    const summaryText = [
      extraction.decisions.length ? `Decisions: ${extraction.decisions.join("; ")}` : "",
      extraction.commitments.length ? `Commitments: ${extraction.commitments.join("; ")}` : "",
      extraction.questions.length ? `Questions: ${extraction.questions.join("; ")}` : "",
    ]
      .filter(Boolean)
      .join("\n")
      .slice(0, 4000) || redacted.slice(0, 1000);
    const summaryObj = {
      summary: summaryText,
      decisions: extraction.decisions,
      commitments: extraction.commitments,
      questions: extraction.questions,
      suggestions: extraction.suggestions,
      redactionCount,
      redactionKinds,
      engine: transcribed.engine,
      generatedAt: now.toISOString(),
    };
    const transcriptId = newId("mtr");
    const ts = now.toISOString();
    db.query(
      `INSERT INTO meeting_transcripts (id, user_id, meeting_id, media_id, engine, text_ciphertext, redacted_ciphertext, summary_ciphertext, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    ).run(
      transcriptId,
      userId,
      meetingId,
      mediaId,
      transcribed.engine,
      originalCipher,
      redactedCipher,
      encryptString(JSON.stringify(summaryObj), secret, "meeting-transcript"),
      ts,
      ts,
    );
    const pieces = chunkText(redacted, 800);
    let embeddings: { vector: number[]; engine: string }[] = [];
    if (pieces.length) {
      try {
        const embeddingMode = (opts.embeddingEngine ?? config.embeddingEngine ?? "local").toLowerCase();
        if (embeddingMode === "api") {
          embeddings = await embedTexts(
            pieces.map((p) => p.text),
            { config, userId, db, now, fetchImpl: opts.fetchImpl, engine: opts.embeddingEngine },
          );
        } else {
          const client = opts.hostClient ?? hostClientForConfig(config, { fetchImpl: opts.fetchImpl });
          const jobId = `meeting_idx_${randomBytes(8).toString("hex")}`;
          const res = await client.runJob({
            id: jobId,
            jobId,
            workspaceId: jobId,
            userId,
            kind: "index",
            network: { mode: "none" },
            payload: { texts: pieces.map((p) => p.text) },
          });
          if (res.state === "done" && Array.isArray((res.result as any)?.vectors)) {
            const vectors = (res.result as any).vectors;
            const engine = typeof (res.result as any).engine === "string" ? (res.result as any).engine : "local";
            embeddings = vectors.map((vector: any) => ({ vector: Array.isArray(vector) ? vector.map(Number) : [], engine }));
          }
        }
      } catch {
        embeddings = [];
      }
    }
    for (let i = 0; i < pieces.length; i++) {
      db.query(
        `INSERT INTO meeting_chunks (id, user_id, meeting_id, transcript_id, chunk_index, text_ciphertext, embedding, embedding_engine, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      ).run(
        newId("mch"),
        userId,
        meetingId,
        transcriptId,
        i,
        encryptString(pieces[i].text, secret, "meeting-transcript"),
        embeddings[i]?.vector ? vectorToBlob(embeddings[i].vector) : null,
        embeddings[i]?.engine ?? null,
        ts,
      );
    }
    // Suggestions are stored only; never auto-create tasks/memories, never send follow-up.
    for (const task of extraction.suggestions.tasks) {
      db.query(
        "INSERT INTO meeting_suggestions (id, user_id, meeting_id, kind, key, payload_ciphertext, status, created_at, updated_at) VALUES (?, ?, ?, 'task', ?, ?, 'suggested', ?, ?)",
      ).run(newId("msg"), userId, meetingId, task.title.slice(0, 128), encryptString(JSON.stringify(task), secret, "meeting-transcript"), ts, ts);
    }
    for (const mem of extraction.suggestions.memories) {
      db.query(
        "INSERT INTO meeting_suggestions (id, user_id, meeting_id, kind, key, payload_ciphertext, status, created_at, updated_at) VALUES (?, ?, ?, 'memory', ?, ?, 'suggested', ?, ?)",
      ).run(newId("msg"), userId, meetingId, mem.text.slice(0, 128), encryptString(JSON.stringify(mem), secret, "meeting-transcript"), ts, ts);
    }
    if (extraction.suggestions.followupDraft) {
      db.query(
        "INSERT INTO meeting_suggestions (id, user_id, meeting_id, kind, key, payload_ciphertext, status, created_at, updated_at) VALUES (?, ?, ?, 'followup', 'followup', ?, 'suggested', ?, ?)",
      ).run(newId("msg"), userId, meetingId, encryptString(JSON.stringify({ ...extraction.suggestions.followupDraft, sent: false }), secret, "meeting-transcript"), ts, ts);
    }
    db.query("UPDATE meeting_media SET status = 'ready', engine = ?, error = NULL, updated_at = ? WHERE id = ?").run(
      transcribed.engine,
      ts,
      mediaId,
    );
    db.query(
      `UPDATE meetings SET transcript_status = 'ready', summary_json = NULL, extraction_json = NULL,
         summary_ciphertext = ?, extraction_ciphertext = ?, retention_days = COALESCE(retention_days, ?), updated_at = ?
       WHERE id = ? AND user_id = ?`,
    ).run(encryptMeetingJson(summaryObj, config), encryptMeetingJson(extraction, config), config.meetingRetentionDays ?? 30, ts, meetingId, userId);
    const fresh = db.query("SELECT * FROM meetings WHERE id = ?").get(meetingId) as any;
    recordMeetingSummarySync(db, userId, fresh, now, { config });
    writeHandoffResult(
      db,
      userId,
      {
        jobId: `meeting_summary_${meetingId}_${now.getTime()}`,
        ref: meetingId,
        title: `Meeting summary: ${fresh.title}`,
        state: "done",
        result: JSON.stringify({ meetingId, title: fresh.title, summary: summaryObj, suggestionsStoredOnly: true }),
        host: "server",
        endedAt: now,
      },
      { metrics: opts.metrics, now },
    );
    Audit.record(
      db,
      {
        userId,
        event: "meeting.notes_processed",
        target: meetingId,
        meta: {
          mediaId,
          engine: transcribed.engine,
          redactionCount,
          decisions: extraction.decisions.length,
          suggestions: extraction.suggestions.tasks.length + extraction.suggestions.memories.length + (extraction.suggestions.followupDraft ? 1 : 0),
        },
      },
      now,
    );
    opts.metrics?.inc("meeting_transcriptions_total", { engine: transcribed.engine });
    return {
      meeting: meetingView(fresh, config),
      media: mediaView(db.query("SELECT * FROM meeting_media WHERE id = ?").get(mediaId)),
      transcript: { id: transcriptId, engine: transcribed.engine, text: redacted, redacted, redactionCount },
      summary: summaryObj,
    };
  } catch (err) {
    if (err instanceof HttpError) throw err;
    const message = err instanceof Error ? err.message : String(err);
    db.query("UPDATE meeting_media SET status = 'failed', error = ?, updated_at = ? WHERE id = ?").run(message.slice(0, 200), now.toISOString(), mediaId);
    db.query("UPDATE meetings SET transcript_status = 'failed', updated_at = ? WHERE id = ? AND user_id = ?").run(now.toISOString(), meetingId, userId);
    throw new HttpError(500, "meeting_processing_failed", message.slice(0, 200));
  }
}

export interface MeetingSuggestionView {
  id: string;
  kind: string;
  key: string;
  payload: any;
  status: string;
  createdAt: string;
}

export function listMeetingSuggestions(db: Database, config: Config, userId: string, meetingId: string): MeetingSuggestionView[] {
  const secret = cryptoSecretFor(config, "meeting-transcript");
  return (db
    .query("SELECT * FROM meeting_suggestions WHERE user_id = ? AND meeting_id = ? ORDER BY created_at ASC, id ASC")
    .all(userId, meetingId) as any[]).map((row) => {
    let payload: any = {};
    try {
      payload = JSON.parse(decryptString(row.payload_ciphertext, secret, "meeting-transcript"));
    } catch {
      payload = {};
    }
    return { id: row.id, kind: row.kind, key: row.key, payload, status: row.status, createdAt: row.created_at };
  });
}

export function getMeetingTranscript(
  db: Database,
  config: Config,
  userId: string,
  meetingId: string,
  opts: { q?: string } = {},
): {
  meetingId: string;
  transcriptStatus: string;
  transcript: string | null;
  redacted: string | null;
  engine: string | null;
  redactionCount: number;
  matches: { chunkIndex: number; excerpt: string; score?: number }[];
} {
  const meeting = getMeetingRow(db, userId, meetingId);
  if (!meeting) throw new HttpError(404, "meeting_not_found", "Meeting not found");
  const secret = cryptoSecretFor(config, "meeting-transcript");
  const row = db.query("SELECT * FROM meeting_transcripts WHERE user_id = ? AND meeting_id = ? ORDER BY created_at DESC LIMIT 1").get(userId, meetingId) as any;
  if (!row) {
    return { meetingId, transcriptStatus: meeting.transcript_status, transcript: null, redacted: null, engine: null, redactionCount: 0, matches: [] };
  }
  let redacted = "";
  let original = "";
  try {
    redacted = row.redacted_ciphertext ? decryptString(row.redacted_ciphertext, secret, "meeting-transcript") : "";
    original = row.text_ciphertext ? decryptString(row.text_ciphertext, secret, "meeting-transcript") : redacted;
  } catch {
    redacted = "";
    original = "";
  }
  const q = (opts.q ?? "").trim().toLowerCase();
  const matches: { chunkIndex: number; excerpt: string }[] = [];
  if (q) {
    const chunks = db.query("SELECT * FROM meeting_chunks WHERE user_id = ? AND meeting_id = ? ORDER BY chunk_index ASC").all(userId, meetingId) as any[];
    for (const c of chunks) {
      let text = "";
      try {
        text = decryptString(c.text_ciphertext, secret, "meeting-transcript");
      } catch {
        text = "";
      }
      const at = text.toLowerCase().indexOf(q);
      if (at >= 0) {
        const start = Math.max(0, at - 60);
        matches.push({ chunkIndex: Number(c.chunk_index ?? 0), excerpt: text.slice(start, start + 220) });
      }
    }
    if (matches.length === 0 && redacted.toLowerCase().includes(q)) {
      const at = redacted.toLowerCase().indexOf(q);
      matches.push({ chunkIndex: 0, excerpt: redacted.slice(Math.max(0, at - 60), at + 220) });
    }
  }
  let summary: any = null;
  try {
    summary = row.summary_ciphertext ? JSON.parse(decryptString(row.summary_ciphertext, secret, "meeting-transcript")) : null;
  } catch {
    summary = null;
  }
  return {
    meetingId,
    transcriptStatus: meeting.transcript_status,
    transcript: redacted,
    redacted,
    engine: row.engine,
    redactionCount: Number(summary?.redactionCount ?? 0),
    matches,
  };
}

export function getMeetingSummaryView(
  db: Database,
  config: Config,
  userId: string,
  meetingId: string,
): { meetingId: string; summary: any | null; extraction: any | null; suggestions: MeetingSuggestionView[] } {
  const meeting = getMeetingRow(db, userId, meetingId);
  if (!meeting) throw new HttpError(404, "meeting_not_found", "Meeting not found");
  let summary: any = null;
  let extraction: any = null;
  try {
    summary = decryptMeetingJson(meeting, "summary", config);
  } catch {
    summary = null;
  }
  try {
    extraction = decryptMeetingJson(meeting, "extraction", config);
  } catch {
    extraction = null;
  }
  return { meetingId, summary, extraction, suggestions: listMeetingSuggestions(db, config, userId, meetingId) };
}

export function createFollowupDraft(
  db: Database,
  config: Config,
  userId: string,
  meetingId: string,
  opts: { now?: Date } = {},
): { suggestion: MeetingSuggestionView; sent: false } {
  const now = opts.now ?? new Date();
  const meeting = getMeetingRow(db, userId, meetingId);
  if (!meeting) throw new HttpError(404, "meeting_not_found", "Meeting not found");
  const existing = db.query("SELECT * FROM meeting_suggestions WHERE user_id = ? AND meeting_id = ? AND kind = 'followup' LIMIT 1").get(userId, meetingId) as any;
  if (existing) {
    const views = listMeetingSuggestions(db, config, userId, meetingId);
    return { suggestion: views.find((s) => s.id === existing.id)!, sent: false };
  }
  let summary: any = {};
  try {
    summary = decryptMeetingJson(meeting, "summary", config) ?? {};
  } catch {
    summary = {};
  }
  const draft = summary?.suggestions?.followupDraft ?? {
    subject: `Follow-up: ${meeting.title}`,
    body: [summary?.summary ?? "", (summary?.decisions ?? []).map((d: string) => `- ${d}`).join("\n")].join("\n\n").trim() || `Follow-up notes for ${meeting.title}`,
  };
  const secret = cryptoSecretFor(config, "meeting-transcript");
  const id = newId("msg");
  const ts = now.toISOString();
  db.query(
    "INSERT INTO meeting_suggestions (id, user_id, meeting_id, kind, key, payload_ciphertext, status, created_at, updated_at) VALUES (?, ?, ?, 'followup', 'followup', ?, 'suggested', ?, ?)",
  ).run(id, userId, meetingId, encryptString(JSON.stringify({ ...draft, sent: false }), secret, "meeting-transcript"), ts, ts);
  const view = listMeetingSuggestions(db, config, userId, meetingId).find((s) => s.id === id)!;
  return { suggestion: view, sent: false };
}

export function deleteMeetingTranscript(
  db: Database,
  config: Config,
  userId: string,
  meetingId: string,
  opts: { now?: Date; metrics?: Metrics; failBlobDelete?: boolean } = {},
): {
  ok: boolean;
  meetingId: string;
  deleted: { media: number; transcripts: number; chunks: number; suggestions: number; files: number };
  pendingDelete?: boolean;
} {
  const now = opts.now ?? new Date();
  const meeting = getMeetingRow(db, userId, meetingId);
  if (!meeting) throw new HttpError(404, "meeting_not_found", "Meeting not found");
  const mediaRows = db.query("SELECT * FROM meeting_media WHERE user_id = ? AND meeting_id = ?").all(userId, meetingId) as any[];
  const transcripts = db.query("DELETE FROM meeting_transcripts WHERE user_id = ? AND meeting_id = ?").run(userId, meetingId).changes;
  const chunks = db.query("DELETE FROM meeting_chunks WHERE user_id = ? AND meeting_id = ?").run(userId, meetingId).changes;
  const suggestions = db.query("DELETE FROM meeting_suggestions WHERE user_id = ? AND meeting_id = ?").run(userId, meetingId).changes;
  let files = 0;
  let pendingDelete = false;
  if (opts.failBlobDelete) {
    pendingDelete = true;
  } else {
    for (const media of mediaRows) {
      if (media.file_id) {
        try {
          const res = deleteFile(db, userId, media.file_id, config.dataDir, { now, metrics: opts.metrics });
          if (res) files += 1;
        } catch {
          pendingDelete = true;
        }
      }
    }
  }
  if (!pendingDelete) {
    db.query("DELETE FROM meeting_media WHERE user_id = ? AND meeting_id = ?").run(userId, meetingId);
    db.query("UPDATE meetings SET media_file_id = NULL, summary_json = NULL, extraction_json = NULL, summary_ciphertext = NULL, extraction_ciphertext = NULL, transcript_status = 'deleted', updated_at = ? WHERE id = ? AND user_id = ?").run(
      now.toISOString(),
      meetingId,
      userId,
    );
  } else {
    db.query("UPDATE meetings SET transcript_status = 'pending_delete', updated_at = ? WHERE id = ? AND user_id = ?").run(
      now.toISOString(),
      meetingId,
      userId,
    );
  }
  const fresh = db.query("SELECT * FROM meetings WHERE id = ?").get(meetingId) as any;
  try {
    const { purgeDerivativesForTargets } = require("../sync/derivatives");
    purgeDerivativesForTargets(db, userId, [{ entity: "meeting_summary", id: meetingId }]);
  } catch {
    // derivative cleanup best-effort
  }
  recordMeetingSummarySync(db, userId, fresh, now, { config });
  Audit.record(
    db,
    {
      userId,
      event: pendingDelete ? "meeting.transcript_delete_pending" : "meeting.transcript_deleted",
      target: meetingId,
      meta: { media: mediaRows.length, transcripts, chunks, suggestions, files, pendingDelete },
    },
    now,
  );
  opts.metrics?.inc("meeting_transcript_deletes_total", { outcome: pendingDelete ? "pending" : "deleted" });
  return {
    ok: !pendingDelete,
    meetingId,
    deleted: { media: pendingDelete ? 0 : mediaRows.length, transcripts, chunks, suggestions, files },
    ...(pendingDelete ? { pendingDelete: true } : {}),
  };
}

/** Retention pass: purges media/transcript/chunks/suggestions/files for meetings past retention. */
export function purgeExpiredMeetingData(
  db: Database,
  opts: { dataDir?: string; now?: Date; config?: Config; metrics?: Metrics } = {},
): { meetings: number; files: number; rows: number } {
  const now = opts.now ?? new Date();
  const meetings = db.query("SELECT * FROM meetings").all() as any[];
  let purgedMeetings = 0;
  let files = 0;
  let rows = 0;
  const dataDir = opts.dataDir;
  for (const m of meetings) {
    const rawRetention = Number(m.retention_days ?? 30);
    const retentionDays = Number.isFinite(rawRetention) ? Math.min(365, Math.max(1, Math.trunc(rawRetention))) : 30;
    const cutoff = now.getTime() - retentionDays * 24 * 3600 * 1000;
    const media = db.query("SELECT * FROM meeting_media WHERE meeting_id = ?").all(m.id) as any[];
    const transcripts = db.query("SELECT * FROM meeting_transcripts WHERE meeting_id = ?").all(m.id) as any[];
    const oldMedia = media.filter((x) => Date.parse(x.created_at) < cutoff);
    const oldTranscripts = transcripts.filter((x) => Date.parse(x.created_at) < cutoff);
    if (oldMedia.length === 0 && oldTranscripts.length === 0) continue;
    purgedMeetings += 1;
    for (const mediaRow of oldMedia) {
      if (mediaRow.file_id && dataDir) {
        try {
          const { deleteFile } = require("../files/store");
          if (deleteFile(db, mediaRow.user_id, mediaRow.file_id, dataDir, { now })) files += 1;
        } catch {
          // ignore
        }
      }
      db.query("DELETE FROM meeting_media WHERE id = ?").run(mediaRow.id);
      rows += 1;
    }
    if (oldMedia.length > 0 || oldTranscripts.length > 0) {
      rows += db.query("DELETE FROM meeting_transcripts WHERE meeting_id = ?").run(m.id).changes;
      rows += db.query("DELETE FROM meeting_chunks WHERE meeting_id = ?").run(m.id).changes;
      rows += db.query("DELETE FROM meeting_suggestions WHERE meeting_id = ?").run(m.id).changes;
      db.query("UPDATE meetings SET media_file_id = NULL, summary_json = NULL, extraction_json = NULL, summary_ciphertext = NULL, extraction_ciphertext = NULL, transcript_status = 'expired', updated_at = ? WHERE id = ?").run(
        now.toISOString(),
        m.id,
      );
    }
  }
  if (purgedMeetings > 0 && opts.metrics) opts.metrics.inc("meeting_retention_purges_total", {}, purgedMeetings);
  return { meetings: purgedMeetings, files, rows };
}
