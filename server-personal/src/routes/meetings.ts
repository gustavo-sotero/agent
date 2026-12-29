import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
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
}

export function registerMeetingRoutes(router: Router, deps: MeetingRouteDeps = {}): void {
  router.get("/v1/meetings", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ meetings: listMeetings(ctx.db, auth.userId, ctx.config) });
  });

  router.post("/v1/meetings", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 128 * 1024);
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
    const body = await readJson<any>(ctx.req, 128 * 1024);
    const meeting = updateMeeting(ctx.db, ctx.config, auth.userId, ctx.params.id, body ?? {}, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ meeting });
  });

  router.post("/v1/meetings/:id/brief/prepare", async (ctx) => {
    const auth = authenticate(ctx);
    const body = await readJson<any>(ctx.req, 32 * 1024).catch(() => ({}));
    const result = await prepareMeetingBrief(ctx.db, ctx.config, auth.userId, ctx.params.id, {
      now: new Date(),
      metrics: ctx.metrics,
      notifier: ctx.notifier,
      fetchImpl: deps.fetchImpl,
      requestAppData: body?.requestAppData !== false,
    });
    return jsonResponse(result);
  });

  router.post("/v1/meetings/:id/notes", async (ctx) => {
    const auth = authenticate(ctx);
    const contentType = (ctx.req.headers.get("content-type") ?? "").toLowerCase();
    let input: any;
    if (contentType.startsWith("multipart/form-data")) {
      let form: FormData;
      try {
        form = await ctx.req.formData();
      } catch {
        throw new HttpError(400, "invalid_multipart", "Request body must be valid multipart form data");
      }
      const entry = form.get("file") ?? form.get("audio") ?? form.get("notes");
      const consentRaw = form.get("consent");
      const consent = consentRaw === "true" || consentRaw === "1" || consentRaw === "on";
      const consentAt = form.get("consent_at") ?? form.get("consentAt");
      if (!entry || typeof entry === "string") {
        const textField = typeof entry === "string" ? entry : form.get("text") ?? form.get("notes");
        if (typeof textField === "string" && textField.length > 0) {
          input = { consent, consentAt, text: textField, fileName: "notes.txt", mime: "text/plain" };
        } else {
          throw new HttpError(422, "validation_error", "A file (or notes text) part is required");
        }
      } else {
        const file = entry as File;
        const data = new Uint8Array(await file.arrayBuffer());
        if (data.byteLength > 500 * 1024 * 1024) throw new HttpError(413, "file_too_large", "Meeting media exceeds size limit");
        input = {
          consent,
          consentAt,
          data,
          fileName: String(form.get("name") ?? form.get("fileName") ?? file.name ?? "notes.bin"),
          mime: String(form.get("mime") ?? file.type ?? "application/octet-stream"),
          kind: form.get("kind") ?? undefined,
        };
      }
    } else {
      const body = await readJson<any>(ctx.req, 32 * 1024 * 1024);
      if (!body || typeof body !== "object" || Array.isArray(body)) throw new HttpError(422, "validation_error", "Request body must be a JSON object");
      let data: Uint8Array | undefined;
      if (typeof body.contentBase64 === "string") data = Buffer.from(body.contentBase64, "base64");
      else if (typeof body.content === "string") data = Buffer.from(body.content, "utf8");
      else if (typeof body.text === "string") data = Buffer.from(body.text, "utf8");
      input = {
        consent: body.consent,
        consentAt: body.consentAt ?? body.consent_at,
        consent_at: body.consent_at,
        data,
        text: data ? undefined : typeof body.text === "string" ? body.text : undefined,
        fileName: body.fileName ?? body.name,
        mime: body.mime ?? (typeof body.text === "string" ? "text/plain" : undefined),
        kind: body.kind,
        fileId: body.fileId,
      };
    }
    const result: any = await uploadMeetingNotes(ctx.db, ctx.config, auth.userId, ctx.params.id, input, {
      now: new Date(),
      metrics: ctx.metrics,
      transcribeAdapter: deps.transcribeAdapter,
      model: deps.extractModel,
      modelText: deps.modelText,
      fetchImpl: deps.fetchImpl,
      embeddingEngine: deps.embeddingEngine,
      process: true,
    });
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
    await readJson<any>(ctx.req, 16 * 1024).catch(() => ({}));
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
