import type { Router } from "../shared/http";
import { HttpError, jsonResponse, readJson } from "../shared/http";
import { authenticate } from "../auth/tokens";
import {
  createMeeting,
  deleteMeeting,
  getMeeting,
  getMeetingRow,
  listMeetings,
  updateMeeting,
} from "../meetings/meetings";
import type { HostJobClient } from "../host/workers/remote";
import { prepareMeetingBrief } from "../meetings/brief";
import {
  createFollowupDraft,
  deleteMeetingTranscript,
  getMeetingSummaryView,
  getMeetingTranscript,
  uploadMeetingNotes,
} from "../meetings/notes";
import { deleteFile, saveFileFromTemp } from "../files/store";
import { parseMultipartToTemp } from "../files/upload";

export interface MeetingRouteDeps {
  fetchImpl?: typeof fetch;
  transcribeAdapter?: any;
  hostClient?: HostJobClient;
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
    const meeting = createMeeting(ctx.db, ctx.config, auth.userId, body ?? {}, { now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ meeting }, 201);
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

  router.delete("/v1/meetings/:id", (ctx) => {
    const auth = authenticate(ctx);
    const result = deleteMeeting(ctx.db, ctx.config, auth.userId, ctx.params.id, { now: new Date(), metrics: ctx.metrics });
    if (!result) throw new HttpError(404, "meeting_not_found", "Meeting not found");
    return jsonResponse(result);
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
    let savedFileId: string | undefined;
    if (contentType.startsWith("multipart/form-data")) {
      const upload = await parseMultipartToTemp(ctx.req, { maxBytes: 2 * 1024 * 1024 * 1024, dataDir: ctx.config.dataDir });
      try {
        const fields = upload.fields;
        const consentRaw = fields.consent;
        const consent = consentRaw === "true" || consentRaw === "1" || consentRaw === "on";
        const consentAt = fields.consent_at ?? fields.consentAt;
        if (!consent) {
          throw new HttpError(422, "consent_required", "Meeting consent is required before saving media");
        }
        if (!consentAt) {
          throw new HttpError(422, "validation_error", "Meeting consentAt is required");
        }
        if (!upload.file) {
          const textField = fields.text ?? fields.notes ?? fields.file ?? fields.audio;
          if (typeof textField === "string" && textField.length > 0) {
            input = { consent, consentAt, text: textField, fileName: "notes.txt", mime: "text/plain" };
          } else {
            throw new HttpError(422, "validation_error", "A file (or notes text) part is required");
          }
        } else {
          const file = upload.file;
          const fileName = String(fields.name ?? fields.fileName ?? file.name ?? "notes.bin");
          const mime = String(fields.mime ?? file.mime ?? "application/octet-stream");
          const saved = saveFileFromTemp(
            ctx.db,
            auth.userId,
            { name: fileName, mime, tempPath: file.tempPath, sizeBytes: file.sizeBytes, sha256: file.sha256 },
            { dataDir: ctx.config.dataDir, now: new Date(), metrics: ctx.metrics, maxFileBytes: 2 * 1024 * 1024 * 1024 },
          );
          savedFileId = saved.id;
          input = {
            consent,
            consentAt,
            fileId: saved.id,
            sourceFileOwned: true,
            fileName,
            mime,
            kind: fields.kind ?? undefined,
          };
        }
      } finally {
        upload.cleanup();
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
    let result: Awaited<ReturnType<typeof uploadMeetingNotes>>;
    try {
      result = await uploadMeetingNotes(ctx.db, ctx.config, auth.userId, ctx.params.id, input, {
        now: new Date(),
        metrics: ctx.metrics,
        transcribeAdapter: deps.transcribeAdapter,
        hostClient: deps.hostClient,
        model: deps.extractModel,
        modelText: deps.modelText,
        fetchImpl: deps.fetchImpl,
        embeddingEngine: deps.embeddingEngine,
        process: true,
      });
    } catch (err) {
      if (savedFileId) {
        try {
          deleteFile(ctx.db, auth.userId, savedFileId, ctx.config.dataDir, { now: new Date(), metrics: ctx.metrics });
        } catch {
          // original error wins; cleanup is best effort
        }
      }
      throw err;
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
      201,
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
