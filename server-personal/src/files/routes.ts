import type { Router } from "../shared/http";
import { HttpError, jsonResponse } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { MAX_FILE_BYTES } from "./quota";
import { deleteFile, getFileMeta, listFiles, readFileContent, saveFile } from "./store";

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
    let data: Uint8Array;
    if (contentType.startsWith("multipart/form-data")) {
      let form: FormData;
      try {
        form = await ctx.req.formData();
      } catch {
        throw new HttpError(400, "invalid_multipart", "Request body must be valid multipart form data");
      }
      const entry = form.get("file") ?? [...form.values()].find((v) => typeof v !== "string" && typeof (v as any).arrayBuffer === "function");
      if (!entry || typeof entry === "string" || typeof (entry as any).arrayBuffer !== "function") {
        throw new HttpError(422, "validation_error", "A file part is required");
      }
      const file = entry as File;
      name = form.get("name") ?? file.name;
      if (form.get("mime")) mime = form.get("mime");
      else if (file.type) mime = file.type;
      const buf = new Uint8Array(await file.arrayBuffer());
      if (buf.byteLength > MAX_FILE_BYTES) throw new HttpError(413, "file_too_large", "File exceeds the size limit");
      data = buf;
    } else {
      const buf = new Uint8Array(await ctx.req.arrayBuffer());
      if (buf.byteLength > MAX_FILE_BYTES) throw new HttpError(413, "file_too_large", "File exceeds the size limit");
      name = ctx.url.searchParams.get("name") ?? ctx.req.headers.get("x-file-name") ?? "";
      if (!name && contentType.startsWith("application/json")) {
        try {
          const parsed = JSON.parse(new TextDecoder().decode(buf));
          if (parsed && typeof parsed === "object") {
            name = parsed.name;
            mime = parsed.mime ?? mime;
            if (typeof parsed.contentBase64 === "string") {
              const decoded = Buffer.from(parsed.contentBase64, "base64");
              data = new Uint8Array(decoded);
            } else if (typeof parsed.content === "string") {
              data = new TextEncoder().encode(parsed.content);
            } else {
              throw new HttpError(422, "validation_error", "contentBase64 or content is required");
            }
          } else throw new HttpError(422, "validation_error", "Request body must be a JSON object");
        } catch (err) {
          if (err instanceof HttpError) throw err;
          throw new HttpError(400, "invalid_json", "Request body must be valid JSON");
        }
      } else {
        data = buf;
      }
    }
    const meta = saveFile(ctx.db, auth.userId, { name, mime, data }, { dataDir: ctx.config.dataDir, now: new Date(), metrics: ctx.metrics });
    return jsonResponse({ file: meta }, 201);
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
