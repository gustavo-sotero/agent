import type { Router } from "../shared/http";
import { HttpError, jsonResponse } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { parseMultipartStream, readJsonStream } from "../files/multipart";
import { hostClientForConfig, type HostJobClient } from "../jobs/internalClient";
import {
  createMeeting,
  getMeeting,
  getMeetingRow,
  listMeetings,
  updateMeeting,
} from "../meetings/meetings";
import { prepareMeetingBrief } from "../meetings/brief";
import { withTransaction } from "../db/Db";
import {
  createFollowupDraft,
  deleteMeetingTranscript,
  getMeetingSummaryView,
  getMeetingTranscript,
  uploadMeetingNotes,
} from "../meetings/notes";

export interface MeetingRouteDeps {
  fetchImpl?: typeof fetch;
  transcribeAdapter?: any;
  extractModel?: any;
  modelText?: any;
  embeddingEngine?: string;
  hostClient?: HostJobClient;
}

const AUTO_BRIEF_WINDOW_MS = 7 * 24 * 60 * 60 * 1000;

function eventWithinBriefWindow(startsAt: string | null, now: Date): boolean {
  if (!startsAt) return true;
  const at = Date.parse(startsAt);
  if (!Number.isFinite(at)) return false;
  // Upcoming events within 7 days (plus a small grace for just-started events).
  return at >= now.getTime() - 24 * 60 * 60 * 1000 && at <= now.getTime() + AUTO_BRIEF_WINDOW_MS;
}

async function autoPrepareEventBrief(
  ctx: any,
  userId: string,
  meeting: any,
  deps: MeetingRouteDeps,
  now: Date,
): Promise<void> {
  if (!meeting?.eventId || !eventWithinBriefWindow(meeting.startsAt ?? null, now)) return;
  try {
    await prepareMeetingBrief(ctx.db, ctx.config, userId, meeting.id, {
      now,
      metrics: ctx.metrics,
      notifier: ctx.notifier,
      fetchImpl: deps.fetchImpl,
      hostClient: deps.hostClient ?? hostClientForConfig(ctx.config, { fetchImpl: deps.fetchImpl }),
      requestAppData: false,
      skipIfFresh: true,
    });
  } catch {
    // Automatic brief preparation is additive; meeting create/update still succeeds honestly.
  }
}

export function registerMeetingRoutes(router: Router, deps: MeetingRouteDeps = {}): void {
  router.get("/v1/meetings", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ meetings: listMeetings(ctx.db, auth.userId, ctx.config) });
  });

  router.post("/v1/meetings", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJsonStream<any>(ctx.req, 128 * 1024);
    const eventId =
      typeof body?.eventId === "string"
        ? body.eventId.trim().slice(0, 256)
        : typeof body?.event_id === "string"
          ? body.event_id.trim().slice(0, 256)
          : "";
    const result = withTransaction(ctx.db, () => {
      if (eventId) {
        const existingRow = ctx.db
          .query("SELECT * FROM meetings WHERE user_id = ? AND event_id = ? ORDER BY created_at ASC LIMIT 1")
          .get(auth.userId, eventId) as any;
        if (existingRow) {
          const meeting = updateMeeting(ctx.db, ctx.config, auth.userId, existingRow.id, body ?? {}, {
            now: new Date(),
            metrics: ctx.metrics,
          });
          return { meeting, existing: true };
        }
      }
      const meeting = createMeeting(ctx.db, ctx.config, auth.userId, body ?? {}, {
        now: new Date(),
        metrics: ctx.metrics,
      });
      return { meeting, existing: false };
    });
    await autoPrepareEventBrief(ctx, auth.userId, result.meeting, deps, new Date());
    return jsonResponse(eventId ? result : { meeting: result.meeting }, result.existing ? 200 : 201);
  });

  router.get("/v1/meetings/:id", (ctx) => {
    const auth = authenticate(ctx);
    const meeting = getMeeting(ctx.db, ctx.config, auth.userId, ctx.params.id);
    if (!meeting) throw new HttpError(404, "meeting_not_found", "Meeting not found");
    return jsonResponse({ meeting });
  });

  router.patch("/v1/meetings/:id", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJsonStream<any>(ctx.req, 128 * 1024);
    const now = new Date();
    const meeting = updateMeeting(ctx.db, ctx.config, auth.userId, ctx.params.id, body ?? {}, { now, metrics: ctx.metrics });
    await autoPrepareEventBrief(ctx, auth.userId, meeting, deps, now);
    return jsonResponse({ meeting });
  });

  router.post("/v1/meetings/:id/brief/prepare", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJsonStream<any>(ctx.req, 32 * 1024).catch(() => ({}));
    const result = await prepareMeetingBrief(ctx.db, ctx.config, auth.userId, ctx.params.id, {
      now: new Date(),
      metrics: ctx.metrics,
      notifier: ctx.notifier,
      fetchImpl: deps.fetchImpl,
      hostClient: deps.hostClient ?? hostClientForConfig(ctx.config, { fetchImpl: deps.fetchImpl }),
      requestAppData: body?.requestAppData !== false,
    });
    return jsonResponse(result);
  });

  router.post("/v1/meetings/:id/notes", async (ctx) => {
    const auth = authenticate(ctx);
    const contentType = (ctx.req.headers.get("content-type") ?? "").toLowerCase();
    const maxBytes = ctx.config.meetingMaxBytes ?? 2 * 1024 * 1024 * 1024;
    const now = new Date();
    const hostClient = deps.hostClient ?? hostClientForConfig(ctx.config);
    const runUpload = (input: any) =>
      uploadMeetingNotes(ctx.db, ctx.config, auth.userId, ctx.params.id, input, {
        now,
        metrics: ctx.metrics,
        transcribeAdapter: deps.transcribeAdapter,
        hostClient,
        model: deps.extractModel,
        modelText: deps.modelText,
        fetchImpl: deps.fetchImpl,
        embeddingEngine: deps.embeddingEngine,
        process: true,
        maxBytes,
      });
    let result: any = null;
    if (contentType.startsWith("multipart/form-data")) {
      let seenFile = false;
      const parsed = await parseMultipartStream(
        ctx.req,
        {
          maxBytes: maxBytes + 16 * 1024 * 1024,
          maxFileBytes: maxBytes,
          maxParts: 32,
        },
        async (part, parsedSoFar) => {
          if (part.type !== "file" || seenFile) return;
          seenFile = true;
          const form = parsedSoFar.fields;
          const consentRaw = form.consent;
          const consent = consentRaw === "true" || consentRaw === "1" || consentRaw === "on";
          const consentAt = form.consent_at ?? form.consentAt;
          result = await runUpload({
            consent,
            consentAt,
            tempFilePath: part.tempPath,
            fileSize: part.size,
            fileName: String(form.name ?? form.fileName ?? part.filename ?? "notes.bin"),
            mime: String(form.mime ?? part.contentType ?? "application/octet-stream"),
            kind: form.kind ?? undefined,
          });
        },
      );
      if (!seenFile) {
        const form = parsed.fields;
        const consentRaw = form.consent;
        const consent = consentRaw === "true" || consentRaw === "1" || consentRaw === "on";
        const consentAt = form.consent_at ?? form.consentAt;
        const textField = form.file ?? form.audio ?? form.notes ?? form.text;
        if (typeof textField === "string" && textField.length > 0) {
          result = await runUpload({ consent, consentAt, text: textField, fileName: "notes.txt", mime: "text/plain" });
        } else {
          throw new HttpError(422, "validation_error", "A file (or notes text) part is required");
        }
      }
    } else {
      const body = await readJsonStream<any>(ctx.req, 32 * 1024 * 1024);
      if (!body || typeof body !== "object" || Array.isArray(body)) throw new HttpError(422, "validation_error", "Request body must be a JSON object");
      let data: Uint8Array | undefined;
      if (typeof body.contentBase64 === "string") data = Buffer.from(body.contentBase64, "base64");
      else if (typeof body.content === "string") data = Buffer.from(body.content, "utf8");
      else if (typeof body.text === "string") data = Buffer.from(body.text, "utf8");
      result = await runUpload({
        consent: body.consent,
        consentAt: body.consentAt ?? body.consent_at,
        consent_at: body.consent_at,
        data,
        text: data ? undefined : typeof body.text === "string" ? body.text : undefined,
        fileName: body.fileName ?? body.name,
        mime: body.mime ?? (typeof body.text === "string" ? "text/plain" : undefined),
        kind: body.kind,
        fileId: body.fileId,
      });
    }
    return jsonResponse(
      {
        ...result,
        ...(result.processed
          ? {
              transcript: result.processed.transcript,
              summary: result.processed.summary,
            }
          : {}),
      },
      result.duplicate ? 200 : 201,
    );
  });

  router.get("/v1/meetings/:id/transcript", (ctx) => {
    const auth = authenticate(ctx);
    const q = ctx.url.searchParams.get("q") ?? undefined;
    const result = getMeetingTranscript(ctx.db, ctx.config, auth.userId, ctx.params.id, { q });
    return jsonResponse(result);
  });

  router.get("/v1/meetings/:id/summary", (ctx) => {
    const auth = authenticate(ctx);
    const result = getMeetingSummaryView(ctx.db, ctx.config, auth.userId, ctx.params.id);
    return jsonResponse(result);
  });

  router.post("/v1/meetings/:id/followup-draft", async (ctx) => {
    const auth = authenticate(ctx);
    await readJsonStream<any>(ctx.req, 16 * 1024).catch(() => ({}));
    const result = createFollowupDraft(ctx.db, ctx.config, auth.userId, ctx.params.id, { now: new Date() });
    return jsonResponse({ suggestion: result.suggestion, sent: false }, 201);
  });

  router.delete("/v1/meetings/:id/transcript", (ctx) => {
    const auth = authenticate(ctx);
    const row = getMeetingRow(ctx.db, auth.userId, ctx.params.id);
    if (!row) throw new HttpError(404, "meeting_not_found", "Meeting not found");
    const result = deleteMeetingTranscript(ctx.db, ctx.config, auth.userId, ctx.params.id, {
      now: new Date(),
      metrics: ctx.metrics,
    });
    return jsonResponse(result, result.pendingDelete ? 202 : 200);
  });
}
