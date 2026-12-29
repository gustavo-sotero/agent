import type { Router } from "../shared/http";
import { HttpError, jsonResponse } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { MAX_FILE_BYTES } from "./quota";
import { deleteFile, getFileMeta, listFiles, readFileContent, saveFile, saveFileFromTemp } from "./store";
import { parseMultipartToTemp, streamRequestToTemp } from "./upload";

function contentDisposition(name: string): string {
  const safe = name.replace(/["\\\r\n]/g, "_");
  return `attachment; filename="${safe}"`;
}

export function registerFileRoutes(router: Router): void {
  router.post("/v1/files", async (ctx) => {
    const auth = authenticate(ctx);
    const declared = ctx.req.headers.get("content-length");
    if (declared && Number(declared) > MAX_FILE_BYTES + 1024 * 1024) {
      throw new HttpError(413, "file_too_large", `File exceeds the ${MAX_FILE_BYTES} byte limit`);
    }
    const contentType = (ctx.req.headers.get("content-type") ?? "").toLowerCase();
    let name: unknown;
    let mime: unknown = ctx.req.headers.get("content-type") ?? undefined;
    const saveOpts = { dataDir: ctx.config.dataDir, now: new Date(), metrics: ctx.metrics };
    if (contentType.startsWith("multipart/form-data")) {
      const upload = await parseMultipartToTemp(ctx.req, { maxBytes: MAX_FILE_BYTES, dataDir: ctx.config.dataDir });
      try {
        const file = upload.file;
        if (!file) throw new HttpError(422, "validation_error", "A file part is required");
        name = upload.fields.name ?? file.name;
        if (upload.fields.mime) mime = upload.fields.mime;
        else if (file.mime) mime = file.mime;
        const meta = saveFileFromTemp(
          ctx.db,
          auth.userId,
          { name, mime, tempPath: file.tempPath, sizeBytes: file.sizeBytes, sha256: file.sha256 },
          saveOpts,
        );
        return jsonResponse({ file: meta }, 201);
      } finally {
        upload.cleanup();
      }
    }
    if (contentType.startsWith("application/json")) {
      const parser = await import("../shared/http");
      const body = await parser.readJson<any>(ctx.req, MAX_FILE_BYTES + 1024 * 1024);
      if (!body || typeof body !== "object" || Array.isArray(body)) {
        throw new HttpError(422, "validation_error", "Request body must be a JSON object");
      }
      name = body.name;
      mime = body.mime ?? mime;
      let data: Uint8Array;
      if (typeof body.contentBase64 === "string") data = new Uint8Array(Buffer.from(body.contentBase64, "base64"));
      else if (typeof body.content === "string") data = new TextEncoder().encode(body.content);
      else throw new HttpError(422, "validation_error", "contentBase64 or content is required");
      if (data.byteLength > MAX_FILE_BYTES) throw new HttpError(413, "file_too_large", "File exceeds the size limit");
      const meta = saveFile(ctx.db, auth.userId, { name, mime, data }, saveOpts);
      return jsonResponse({ file: meta }, 201);
    }
    const upload = await streamRequestToTemp(ctx.req, {
      maxBytes: MAX_FILE_BYTES,
      dataDir: ctx.config.dataDir,
      name: ctx.url.searchParams.get("name") ?? ctx.req.headers.get("x-file-name") ?? "",
      mime: typeof mime === "string" ? mime : null,
    });
    try {
      const file = upload.file;
      if (!file) throw new HttpError(422, "validation_error", "A file part is required");
      name = ctx.url.searchParams.get("name") ?? ctx.req.headers.get("x-file-name") ?? "";
      const meta = saveFileFromTemp(
        ctx.db,
        auth.userId,
        { name, mime, tempPath: file.tempPath, sizeBytes: file.sizeBytes, sha256: file.sha256 },
        saveOpts,
      );
      return jsonResponse({ file: meta }, 201);
    } finally {
      upload.cleanup();
    }
  });

  router.get("/v1/files", (ctx) => {
    const auth = authenticate(ctx);
    return jsonResponse({ files: listFiles(ctx.db, auth.userId) });
  });

  router.get("/v1/files/:id", (ctx) => {
    const auth = authenticate(ctx);
    const meta = getFileMeta(ctx.db, auth.userId, ctx.params.id);
    if (!meta) throw new HttpError(404, "file_not_found", "File not found");
    return jsonResponse({ file: meta });
  });

  router.get("/v1/files/:id/content", (ctx) => {
    const auth = authenticate(ctx);
    const content = readFileContent(ctx.db, auth.userId, ctx.params.id, ctx.config.dataDir);
    if (!content) throw new HttpError(404, "file_not_found", "File not found");
    const body = new Uint8Array(content.data.byteLength);
    body.set(content.data);
    return new Response(body, {
      status: 200,
      headers: {
        "content-type": content.meta.mime ?? "application/octet-stream",
        "content-length": String(content.data.byteLength),
        "content-disposition": contentDisposition(content.meta.name),
        "cache-control": "no-store",
        "x-content-type-options": "nosniff",
      },
    });
  });

  router.delete("/v1/files/:id", (ctx) => {
    const auth = authenticate(ctx);
    const res = deleteFile(ctx.db, auth.userId, ctx.params.id, ctx.config.dataDir, {
      now: new Date(),
      metrics: ctx.metrics,
    });
    if (!res) throw new HttpError(404, "file_not_found", "File not found");
    return jsonResponse(res);
  });
}
