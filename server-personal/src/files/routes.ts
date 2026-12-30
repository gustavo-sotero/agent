import type { Router } from "../shared/http";
import { HttpError, jsonResponse } from "../shared/http";
import { authenticate } from "../auth/tokens";
import { MAX_FILE_BYTES } from "./quota";
import { deleteFile, getFileMeta, listFiles, readFileContent, saveFileFromTemp } from "./store";
import { parseMultipartStream, readRequestBodyCapped, streamRequestBodyToTemp } from "./multipart";
import { unlinkSync } from "node:fs";

const MAX_JSON_UPLOAD_BYTES = 16 * 1024 * 1024;

function contentDisposition(name: string): string {
  const safe = name.replace(/["\\\r\n]/g, "_");
  return `attachment; filename="${safe}"`;
}

function unlinkQuiet(path: string | null | undefined): void {
  if (!path) return;
  try {
    unlinkSync(path);
  } catch {
    // ignore cleanup errors
  }
}

export function registerFileRoutes(router: Router): void {
  router.post("/v1/files", async (ctx) => {
    const auth = authenticate(ctx);
    const declared = ctx.req.headers.get("content-length");
    if (declared && Number(declared) > MAX_FILE_BYTES + 4 * 1024 * 1024) {
      throw new HttpError(413, "file_too_large", `File exceeds the ${MAX_FILE_BYTES} byte limit`);
    }
    const contentType = (ctx.req.headers.get("content-type") ?? "").toLowerCase();
    let meta;
    if (contentType.startsWith("multipart/form-data")) {
      const fields: Record<string, string> = {};
      let saved = false;
      await parseMultipartStream(
        ctx.req,
        {
          maxBytes: MAX_FILE_BYTES + 4 * 1024 * 1024,
          maxFileBytes: MAX_FILE_BYTES,
          maxParts: 16,
        },
        async (part, parsed) => {
          if (part.type === "field") {
            fields[part.name] = part.value;
            return;
          }
          if (saved) return;
          const name = parsed.fields.name ?? parsed.fields.fileName ?? part.filename;
          const mime = parsed.fields.mime ?? part.contentType ?? ctx.req.headers.get("content-type") ?? undefined;
          meta = saveFileFromTemp(
            ctx.db,
            auth.userId,
            { name, mime, tempPath: part.tempPath, sizeBytes: part.size },
            { dataDir: ctx.config.dataDir, now: new Date(), metrics: ctx.metrics },
          );
          saved = true;
        },
      );
      if (!meta) throw new HttpError(422, "validation_error", "A file part is required");
    } else if (contentType.startsWith("application/json")) {
      const raw = await readRequestBodyCapped(ctx.req, MAX_JSON_UPLOAD_BYTES + 2 * 1024 * 1024);
      let parsed: any;
      try {
        parsed = JSON.parse(raw.toString("utf8"));
      } catch {
        throw new HttpError(400, "invalid_json", "Request body must be valid JSON");
      }
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
        throw new HttpError(422, "validation_error", "Request body must be a JSON object");
      }
      const name = parsed.name ?? ctx.url.searchParams.get("name") ?? ctx.req.headers.get("x-file-name") ?? "";
      const mime = parsed.mime ?? ctx.req.headers.get("content-type") ?? undefined;
      let data: Buffer;
      if (typeof parsed.contentBase64 === "string") {
        data = Buffer.from(parsed.contentBase64, "base64");
      } else if (typeof parsed.content === "string") {
        data = Buffer.from(parsed.content, "utf8");
      } else {
        throw new HttpError(422, "validation_error", "contentBase64 or content is required");
      }
      if (data.byteLength > MAX_JSON_UPLOAD_BYTES) throw new HttpError(413, "file_too_large", "JSON file uploads are limited to 16 MiB; use multipart for larger files");
      const temp = await (async () => {
        const { mkdtempSync, writeFileSync } = await import("node:fs");
        const { tmpdir } = await import("node:os");
        const dir = mkdtempSync(`${tmpdir()}/agent-file-json-`);
        const path = `${dir}/body.bin`;
        writeFileSync(path, data, { mode: 0o600 });
        return { dir, path };
      })();
      try {
        meta = saveFileFromTemp(
          ctx.db,
          auth.userId,
          { name, mime, tempPath: temp.path, sizeBytes: data.byteLength },
          { dataDir: ctx.config.dataDir, now: new Date(), metrics: ctx.metrics },
        );
      } finally {
        unlinkQuiet(temp.path);
        try {
          const { rmSync } = await import("node:fs");
          rmSync(temp.dir, { recursive: true, force: true });
        } catch {
          // ignore
        }
      }
    } else {
      const name = ctx.url.searchParams.get("name") ?? ctx.req.headers.get("x-file-name") ?? "";
      const mime = ctx.req.headers.get("content-type") ?? undefined;
      let tempPath: string | null = null;
      try {
        const streamed = await streamRequestBodyToTemp(ctx.req, {
          maxBytes: MAX_FILE_BYTES,
          prefix: "agent-file-raw",
        });
        tempPath = streamed.tempPath;
        meta = saveFileFromTemp(
          ctx.db,
          auth.userId,
          { name, mime, tempPath, sizeBytes: streamed.size, sha256: streamed.sha256 },
          { dataDir: ctx.config.dataDir, now: new Date(), metrics: ctx.metrics },
        );
      } finally {
        unlinkQuiet(tempPath);
      }
    }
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
