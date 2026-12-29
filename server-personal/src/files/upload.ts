import { createHash } from "node:crypto";
import { closeSync, mkdirSync, mkdtempSync, openSync, rmSync, writeSync } from "node:fs";
import { join } from "node:path";
import { HttpError } from "../shared/http";

const MAX_HEADER_BYTES = 16 * 1024;
const MAX_FIELD_BYTES = 64 * 1024;
const MAX_FIELDS_BYTES = 256 * 1024;
const MAX_WIRE_OVERHEAD = 4 * 1024 * 1024;

export interface UploadTempFile {
  name: string;
  mime: string | null;
  tempPath: string;
  sizeBytes: number;
  sha256: string;
}

export interface UploadTempResult {
  file: UploadTempFile | null;
  fields: Record<string, string>;
  tempDir: string;
  cleanup: () => void;
}

function makeCleanup(tempDir: string): () => void {
  return () => {
    try {
      rmSync(tempDir, { recursive: true, force: true });
    } catch {
      // best effort cleanup
    }
  };
}

export async function streamRequestToTemp(
  req: Request,
  opts: { maxBytes: number; dataDir: string; name?: string; mime?: string | null },
): Promise<UploadTempResult> {
  if (!opts.dataDir) throw new HttpError(500, "storage_unconfigured", "File storage directory is not configured");
  const tmpRoot = join(opts.dataDir, "tmp");
  mkdirSync(tmpRoot, { recursive: true, mode: 0o700 });
  const tempDir = mkdtempSync(join(tmpRoot, "upload-"));
  const cleanup = makeCleanup(tempDir);
  if (!req.body) {
    cleanup();
    throw new HttpError(400, "invalid_request", "Request body is required");
  }
  const tempPath = join(tempDir, "upload.bin");
  let fd: number | null = null;
  try {
    fd = openSync(tempPath, "w", 0o600);
    const hash = createHash("sha256");
    let size = 0;
    const reader = req.body.getReader();
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value || value.byteLength === 0) continue;
      size += value.byteLength;
      if (size > opts.maxBytes) {
        throw new HttpError(413, "file_too_large", "File exceeds the size limit");
      }
      const chunk = Buffer.from(value.buffer, value.byteOffset, value.byteLength);
      hash.update(chunk);
      writeSync(fd, chunk);
    }
    closeSync(fd);
    fd = null;
    const file: UploadTempFile = {
      name: opts.name || "upload.bin",
      mime: opts.mime ?? null,
      tempPath,
      sizeBytes: size,
      sha256: hash.digest("hex"),
    };
    return { file, fields: {}, tempDir, cleanup };
  } catch (err) {
    if (fd !== null) {
      try {
        closeSync(fd);
      } catch {
        // ignore
      }
    }
    cleanup();
    throw err;
  }
}

function boundaryFromContentType(contentType: string): string | null {
  const match = /boundary\s*=\s*(?:"([^"]{1,128})"|([^;\s]{1,128}))/i.exec(contentType);
  return match ? (match[1] ?? match[2] ?? null) : null;
}

function parseDisposition(header: string): Record<string, string> {
  const out: Record<string, string> = {};
  const semi = header.indexOf(";");
  if (semi < 0) return out;
  const rest = header.slice(semi + 1);
  const re = /([!#$%&'*+.^_`|~0-9A-Za-z-]+)\s*=\s*(?:"((?:\\.|[^"])*)"|([^;]*))/g;
  let m: RegExpExecArray | null;
  while ((m = re.exec(rest)) !== null) {
    const key = m[1].toLowerCase();
    let value = m[2] !== undefined ? m[2].replace(/\\(.)/g, "$1") : (m[3] ?? "").trim();
    if (key === "filename*" || key === "name*") {
      const ext = /^UTF-8''(.*)$/i.exec(value);
      if (ext) {
        try {
          value = decodeURIComponent(ext[1]);
        } catch {
          // keep raw value
        }
      }
    }
    out[key] = value;
  }
  return out;
}

/**
 * Streaming multipart parser: writes the file part to a temp file while hashing
 * sha256 incrementally, keeps only small text fields in memory and enforces
 * size limits as bytes arrive. Caller must call cleanup().
 */
export async function parseMultipartToTemp(
  req: Request,
  opts: { maxBytes: number; dataDir: string },
): Promise<UploadTempResult> {
  const contentType = req.headers.get("content-type") ?? "";
  const boundary = boundaryFromContentType(contentType);
  if (!boundary) throw new HttpError(400, "invalid_multipart", "Request body must be valid multipart form data");
  if (!opts.dataDir) throw new HttpError(500, "storage_unconfigured", "File storage directory is not configured");
  if (!req.body) throw new HttpError(400, "invalid_multipart", "Request body must be valid multipart form data");
  const tmpRoot = join(opts.dataDir, "tmp");
  mkdirSync(tmpRoot, { recursive: true, mode: 0o700 });
  const tempDir = mkdtempSync(join(tmpRoot, "upload-"));
  const cleanup = makeCleanup(tempDir);
  const delimiter = Buffer.from(`--${boundary}`, "latin1");
  const bodySuffix = Buffer.from(`\r\n--${boundary}`, "latin1");
  const maxWireBytes = opts.maxBytes + MAX_WIRE_OVERHEAD;
  const fields: Record<string, string> = {};
  let fieldsBytes = 0;
  let file: UploadTempFile | null = null;
  let fileSeq = 0;

  type CurrentPart =
    | { kind: "field"; name: string; chunks: Buffer[]; size: number }
    | {
        kind: "file";
        name: string;
        filename: string;
        mime: string | null;
        tempPath: string;
        fd: number;
        hash: ReturnType<typeof createHash>;
        size: number;
      }
    | null;
  let part: CurrentPart = null;
  let state: "preamble" | "afterBoundary" | "headers" | "body" | "done" = "preamble";
  let pending = Buffer.alloc(0);
  let totalWire = 0;
  const reader = req.body.getReader();

  const finalizePart = () => {
    if (!part) return;
    if (part.kind === "field") {
      const value = Buffer.concat(part.chunks, part.size).toString("utf8");
      fields[part.name] = value;
      fieldsBytes += Buffer.byteLength(value, "utf8");
      if (fieldsBytes > MAX_FIELDS_BYTES) throw new HttpError(413, "file_too_large", "Form fields exceed the size limit");
      part = null;
      return;
    }
    closeSync(part.fd);
    const info: UploadTempFile = {
      name: part.filename || part.name || "upload.bin",
      mime: part.mime,
      tempPath: part.tempPath,
      sizeBytes: part.size,
      sha256: part.hash.digest("hex"),
    };
    if (!file) {
      file = info;
    } else {
      // Additional file parts are ignored but removed with the temp dir.
      try {
        rmSync(part.tempPath, { force: true });
      } catch {
        // ignore
      }
    }
    part = null;
  };

  const writeBodyBytes = (chunk: Buffer) => {
    if (chunk.byteLength === 0) return;
    if (!part) throw new HttpError(400, "invalid_multipart", "Request body must be valid multipart form data");
    if (part.kind === "field") {
      part.size += chunk.byteLength;
      if (part.size > MAX_FIELD_BYTES) throw new HttpError(413, "file_too_large", "Form field exceeds the size limit");
      part.chunks.push(Buffer.from(chunk));
      return;
    }
    part.size += chunk.byteLength;
    if (part.size > opts.maxBytes) throw new HttpError(413, "file_too_large", "File exceeds the size limit");
    part.hash.update(chunk);
    writeSync(part.fd, chunk);
  };

  const startPart = (headersText: string) => {
    if (headersText.length > MAX_HEADER_BYTES) throw new HttpError(400, "invalid_multipart", "Multipart headers are too large");
    const headerLines = headersText.split("\r\n");
    let disposition = "";
    let partMime: string | null = null;
    for (const line of headerLines) {
      const colon = line.indexOf(":");
      if (colon <= 0) continue;
      const key = line.slice(0, colon).trim().toLowerCase();
      const value = line.slice(colon + 1).trim();
      if (key === "content-disposition") disposition = value;
      else if (key === "content-type") partMime = value.split(";")[0]?.trim().slice(0, 128) || null;
    }
    const params = parseDisposition(disposition);
    const name = params.name ?? "";
    const hasFilename = Object.prototype.hasOwnProperty.call(params, "filename") || Object.prototype.hasOwnProperty.call(params, "filename*");
    if (!name && !hasFilename) throw new HttpError(400, "invalid_multipart", "Multipart part has no name");
    if (hasFilename) {
      fileSeq += 1;
      const filename = (params["filename*"] ?? params.filename ?? params.name ?? "upload.bin").trim() || "upload.bin";
      const tempPath = join(tempDir, `part-${fileSeq}.bin`);
      const fd = openSync(tempPath, "w", 0o600);
      part = { kind: "file", name, filename, mime: partMime, tempPath, fd, hash: createHash("sha256"), size: 0 };
    } else {
      part = { kind: "field", name, chunks: [], size: 0 };
    }
  };

  try {
    while (state !== "done") {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value || value.byteLength === 0) continue;
      totalWire += value.byteLength;
      if (totalWire > maxWireBytes) throw new HttpError(413, "file_too_large", "Request body exceeds the size limit");
      pending = pending.length === 0 ? Buffer.from(value) : Buffer.concat([pending, Buffer.from(value)]);
      let progressed = true;
      while (progressed && state !== "done") {
        progressed = false;
        if (state === "preamble") {
          const idx = pending.indexOf(delimiter);
          if (idx >= 0) {
            pending = pending.subarray(idx + delimiter.length);
            state = "afterBoundary";
            progressed = true;
          } else if (pending.length > delimiter.length - 1) {
            // Keep only a possible boundary overlap; discard unbounded preamble data.
            pending = pending.subarray(pending.length - (delimiter.length - 1));
          }
        } else if (state === "afterBoundary") {
          if (pending.length < 2) break;
          if (pending[0] === 0x2d && pending[1] === 0x2d) {
            pending = pending.subarray(2);
            state = "done";
            progressed = true;
          } else if (pending[0] === 0x0d && pending[1] === 0x0a) {
            pending = pending.subarray(2);
            state = "headers";
            progressed = true;
          } else {
            throw new HttpError(400, "invalid_multipart", "Request body must be valid multipart form data");
          }
        } else if (state === "headers") {
          const headerEnd = pending.indexOf("\r\n\r\n");
          if (headerEnd >= 0) {
            const headersText = pending.subarray(0, headerEnd).toString("latin1");
            pending = pending.subarray(headerEnd + 4);
            startPart(headersText);
            state = "body";
            progressed = true;
          } else if (pending.length > MAX_HEADER_BYTES + 4) {
            throw new HttpError(400, "invalid_multipart", "Multipart headers are too large");
          }
        } else if (state === "body") {
          const idx = pending.indexOf(bodySuffix);
          if (idx >= 0) {
            writeBodyBytes(pending.subarray(0, idx));
            finalizePart();
            pending = pending.subarray(idx + bodySuffix.length);
            state = "afterBoundary";
            progressed = true;
          } else {
            const keep = bodySuffix.length - 1;
            if (pending.length > keep) {
              writeBodyBytes(pending.subarray(0, pending.length - keep));
              pending = pending.subarray(pending.length - keep);
            }
            break;
          }
        }
      }
    }
    if (state !== "done") {
      // Some clients omit the final CRLF before the closing delimiter.
      if (state === "body" && pending.length >= 2 && pending.subarray(pending.length - 2).equals(Buffer.from("\r\n"))) {
        writeBodyBytes(pending.subarray(0, pending.length - 2));
        finalizePart();
        state = "done";
      } else {
        throw new HttpError(400, "invalid_multipart", "Request body must be valid multipart form data");
      }
    }
    try {
      await reader.cancel();
    } catch {
      // ignore close errors
    }
    return { file, fields, tempDir, cleanup };
  } catch (err) {
    if (part && part.kind === "file") {
      try {
        closeSync(part.fd);
      } catch {
        // ignore
      }
    }
    cleanup();
    throw err;
  }
}
