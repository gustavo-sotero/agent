import { createHash, randomBytes } from "node:crypto";
import { closeSync, mkdirSync, openSync, unlinkSync, writeSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { HttpError } from "../shared/http";

/**
 * Streaming multipart/form-data parser (Task 4 / B-F6.1).
 *
 * Reads the request body in bounded chunks, never buffers a whole upload in memory,
 * writes file parts directly to mode-0600 temp files and enforces total/file/part caps
 * before writing beyond the limit. Every temp file is removed in `finally` (success or
 * abort). Callers receive each completed part through `onPart` before cleanup.
 */

export interface MultipartLimits {
  /** Total raw request body cap (multipart framing included). */
  maxBytes: number;
  /** Per-file-part cap. */
  maxFileBytes: number;
  /** Maximum number of parts accepted. */
  maxParts: number;
  /** Per-field cap (defaults to 1 MiB, bounded by maxFileBytes). */
  maxFieldBytes?: number;
  /** Temp directory for file parts (defaults to os.tmpdir()). */
  tempDir?: string;
}

export interface MultipartFieldPart {
  type: "field";
  name: string;
  value: string;
  headers: Record<string, string>;
  size: number;
}

export interface MultipartFilePart {
  type: "file";
  name: string;
  filename: string;
  contentType: string | null;
  headers: Record<string, string>;
  size: number;
  tempPath: string;
}

export type MultipartPart = MultipartFieldPart | MultipartFilePart;

export interface MultipartResult {
  fields: Record<string, string>;
  files: MultipartFilePart[];
  parts: MultipartPart[];
  totalBytes: number;
}

const CRLF = Buffer.from("\r\n");
const HEADER_END = Buffer.from("\r\n\r\n");
const MAX_HEADER_BYTES = 32 * 1024;

function invalid(message = "Request body must be valid multipart form data"): HttpError {
  return new HttpError(400, "invalid_multipart", message);
}

export function parseMultipartBoundary(contentType: string | null | undefined): string {
  const header = String(contentType ?? "");
  if (!/^multipart\/form-data/i.test(header)) throw invalid("Content-Type must be multipart/form-data");
  const match = /(?:^|;)\s*boundary=(?:"([^"]+)"|([^;]+))/i.exec(header);
  const boundary = (match?.[1] ?? match?.[2] ?? "").trim();
  if (!boundary || boundary.length > 200 || /[\r\n]/.test(boundary)) throw invalid();
  return boundary;
}

function parseHeaders(raw: string): Record<string, string> {
  const headers: Record<string, string> = {};
  for (const line of raw.split("\r\n")) {
    if (!line) continue;
    const idx = line.indexOf(":");
    if (idx <= 0) throw invalid("Malformed multipart header");
    const key = line.slice(0, idx).trim().toLowerCase();
    const value = line.slice(idx + 1).trim();
    if (!key || key.length > 128 || value.length > 4096) throw invalid("Multipart header too large");
    headers[key] = value;
  }
  return headers;
}

function parseDisposition(value: string | undefined): { name: string; filename?: string; filenameStar?: string } {
  const input = value ?? "";
  const name = /(?:^|;)\s*name="((?:[^"\\]|\\.)*)"/i.exec(input)?.[1] ?? /(?:^|;)\s*name=([^;]+)/i.exec(input)?.[1]?.trim() ?? "";
  const filename = /(?:^|;)\s*filename="((?:[^"\\]|\\.)*)"/i.exec(input)?.[1] ?? /(?:^|;)\s*filename=([^;]+)/i.exec(input)?.[1]?.trim();
  const filenameStar = /(?:^|;)\s*filename\*=([^;]+)/i.exec(input)?.[1]?.trim();
  let decodedStar: string | undefined;
  if (filenameStar) {
    const raw = filenameStar.replace(/^[^']*'[^']*'/, "");
    try {
      decodedStar = decodeURIComponent(raw);
    } catch {
      decodedStar = raw;
    }
  }
  const unescape = (s: string | undefined) => (s === undefined ? undefined : s.replace(/\\(.)/g, "$1"));
  return { name: unescape(name) ?? "", filename: unescape(filename), filenameStar: decodedStar };
}

interface ChunkReader {
  next(): Promise<{ done: boolean; value?: Uint8Array }>;
  cancel(): Promise<void>;
  release(): void;
}

function requestChunkReader(req: Request): ChunkReader {
  const body: any = (req as any).body;
  if (body && typeof body.getReader === "function") {
    const reader = body.getReader();
    return {
      async next() {
        const r = await reader.read();
        return { done: Boolean(r.done), value: r.value as Uint8Array | undefined };
      },
      async cancel() {
        try {
          await reader.cancel();
        } catch {
          // ignore
        }
      },
      release() {
        try {
          reader.releaseLock();
        } catch {
          // ignore
        }
      },
    };
  }
  if (body && typeof body[Symbol.asyncIterator] === "function") {
    const it = body[Symbol.asyncIterator]();
    return {
      async next() {
        const r = await it.next();
        return { done: Boolean(r.done), value: r.value as Uint8Array | undefined };
      },
      async cancel() {
        try {
          await it.return?.();
        } catch {
          // ignore
        }
      },
      release() {},
    };
  }
  return {
    async next() {
      return { done: true };
    },
    async cancel() {},
    release() {},
  };
}

interface ActivePart {
  name: string;
  filename?: string;
  contentType: string | null;
  headers: Record<string, string>;
  file: boolean;
  fd: number | null;
  tempPath: string | null;
  size: number;
  chunks: Buffer[];
  fieldSize: number;
}

export async function parseMultipartStream(
  req: Request,
  limits: MultipartLimits,
  onPart?: (part: MultipartPart, ctx: { fields: Record<string, string> }) => Promise<void> | void,
): Promise<MultipartResult> {
  const contentType = req.headers.get("content-type") ?? "";
  const boundary = parseMultipartBoundary(contentType);
  const maxBytes = Math.max(1, Math.trunc(limits.maxBytes));
  const maxFileBytes = Math.max(0, Math.trunc(limits.maxFileBytes));
  const maxParts = Math.max(1, Math.trunc(limits.maxParts));
  const maxFieldBytes = Math.max(1, Math.min(limits.maxFieldBytes ?? 1024 * 1024, maxFileBytes || 1024 * 1024));
  const tempDir = limits.tempDir ?? tmpdir();
  mkdirSync(tempDir, { recursive: true });

  const declared = req.headers.get("content-length");
  if (declared && Number.isFinite(Number(declared)) && Number(declared) > maxBytes) {
    throw new HttpError(413, "payload_too_large", `Request body exceeds the ${maxBytes} byte limit`);
  }

  const boundaryBuf = Buffer.from(`--${boundary}`, "utf8");
  const bodyDelimiter = Buffer.concat([CRLF, boundaryBuf]);
  const reader = requestChunkReader(req);
  const createdTemps: string[] = [];
  const parts: MultipartPart[] = [];
  const fields: Record<string, string> = {};
  const files: MultipartFilePart[] = [];

  let buf: Buffer = Buffer.alloc(0);
  let totalBytes = 0;
  let state: "preamble" | "headers" | "body" | "boundary_tail" | "done" = "preamble";
  let partCount = 0;
  let active: ActivePart | null = null;
  let aborted = false;

  const cleanup = () => {
    if (active) {
      if (active.fd !== null) {
        try {
          closeSync(active.fd);
        } catch {
          // ignore
        }
        active.fd = null;
      }
      active = null;
    }
    for (const path of createdTemps) {
      try {
        unlinkSync(path);
      } catch {
        // ignore cleanup errors
      }
    }
    createdTemps.length = 0;
  };

  const openPart = (headers: Record<string, string>) => {
    partCount += 1;
    if (partCount > maxParts) throw new HttpError(413, "too_many_parts", `Multipart request exceeds ${maxParts} parts`);
    const disp = parseDisposition(headers["content-disposition"]);
    if (!disp.name) throw invalid("Multipart part is missing a name");
    const filename = disp.filenameStar ?? disp.filename;
    const isFile = filename !== undefined;
    let fd: number | null = null;
    let tempPath: string | null = null;
    if (isFile) {
      tempPath = join(tempDir, `upload-${Date.now()}-${randomBytes(6).toString("hex")}-${parts.length}`);
      fd = openSync(tempPath, "w", 0o600);
      createdTemps.push(tempPath);
    }
    active = {
      name: disp.name,
      filename: filename ?? undefined,
      contentType: isFile ? headers["content-type"] ?? null : null,
      headers,
      file: isFile,
      fd,
      tempPath,
      size: 0,
      chunks: [],
      fieldSize: 0,
    };
  };

  const writeActive = (chunk: Buffer) => {
    if (!active || chunk.length === 0) return;
    if (active.file) {
      if (active.size + chunk.length > maxFileBytes) {
        throw new HttpError(413, "file_too_large", `File exceeds the ${maxFileBytes} byte limit`);
      }
      if (active.fd === null) throw invalid();
      writeSync(active.fd, chunk);
      active.size += chunk.length;
    } else {
      active.fieldSize += chunk.length;
      if (active.fieldSize > maxFieldBytes) {
        throw new HttpError(413, "payload_too_large", `Form field exceeds the ${maxFieldBytes} byte limit`);
      }
      active.chunks.push(Buffer.from(chunk));
      active.size += chunk.length;
    }
  };

  const finishActive = async () => {
    const part = active;
    active = null;
    if (!part) return;
    let publicPart: MultipartPart;
    if (part.file) {
      if (part.fd !== null) {
        try {
          closeSync(part.fd);
        } catch {
          // ignore
        }
        part.fd = null;
      }
      publicPart = {
        type: "file",
        name: part.name,
        filename: part.filename ?? "upload.bin",
        contentType: part.contentType,
        headers: part.headers,
        size: part.size,
        tempPath: part.tempPath!,
      };
      files.push(publicPart);
    } else {
      const value = Buffer.concat(part.chunks).toString("utf8");
      publicPart = {
        type: "field",
        name: part.name,
        value,
        headers: part.headers,
        size: part.size,
      };
      fields[part.name] = value;
    }
    parts.push(publicPart);
  };

  try {
    while (state !== "done") {
      const next = await reader.next();
      if (next.done) {
        if (state === "body" && buf.length > 0) {
          // Missing closing boundary: write remaining? Better reject truncated multipart.
          throw invalid("Multipart body ended unexpectedly");
        }
        if (state === "headers" || state === "body" || state === "boundary_tail") {
          throw invalid("Multipart body ended unexpectedly");
        }
        break;
      }
      if (!next.value || next.value.byteLength === 0) continue;
      totalBytes += next.value.byteLength;
      if (totalBytes > maxBytes) {
        throw new HttpError(413, "payload_too_large", `Request body exceeds the ${maxBytes} byte limit`);
      }
      buf = buf.length === 0 ? Buffer.from(next.value) : Buffer.concat([buf, Buffer.from(next.value)]);

      let progressed = true;
      while (progressed && state !== "done") {
        progressed = false;
        if (state === "preamble") {
          const idx = buf.indexOf(boundaryBuf);
          if (idx < 0) {
            if (buf.length > boundaryBuf.length + 1024) {
              // Keep only a possible partial boundary prefix; discard preamble.
              buf = buf.subarray(buf.length - (boundaryBuf.length - 1));
            }
            break;
          }
          if (buf.length < idx + boundaryBuf.length + 2) break;
          const after = buf.subarray(idx + boundaryBuf.length, idx + boundaryBuf.length + 2);
          if (after.equals(Buffer.from("--"))) {
            state = "done";
            buf = Buffer.alloc(0);
            break;
          }
          if (!after.equals(CRLF)) throw invalid("Malformed multipart boundary");
          buf = buf.subarray(idx + boundaryBuf.length + 2);
          state = "headers";
          progressed = true;
        } else if (state === "headers") {
          const idx = buf.indexOf(HEADER_END);
          if (idx < 0) {
            if (buf.length > MAX_HEADER_BYTES) throw invalid("Multipart headers too large");
            break;
          }
          if (idx > MAX_HEADER_BYTES) throw invalid("Multipart headers too large");
          const rawHeaders = buf.subarray(0, idx).toString("utf8");
          buf = buf.subarray(idx + HEADER_END.length);
          openPart(parseHeaders(rawHeaders));
          state = "body";
          progressed = true;
        } else if (state === "body") {
          const idx = buf.indexOf(bodyDelimiter);
          if (idx >= 0) {
            if (idx > 0) {
              writeActive(buf.subarray(0, idx));
            }
            buf = buf.subarray(idx + bodyDelimiter.length);
            state = "boundary_tail";
            progressed = true;
          } else {
            const keep = bodyDelimiter.length - 1;
            const writable = buf.length > keep ? buf.length - keep : 0;
            if (writable > 0) {
              writeActive(buf.subarray(0, writable));
              buf = buf.subarray(writable);
            }
            break;
          }
        } else if (state === "boundary_tail") {
          if (buf.length < 2) break;
          const two = buf.subarray(0, 2);
          if (two.equals(Buffer.from("--"))) {
            await finishActive();
            state = "done";
            buf = Buffer.alloc(0);
            break;
          }
          if (two.equals(CRLF)) {
            buf = buf.subarray(2);
            await finishActive();
            state = "headers";
            progressed = true;
          } else {
            throw invalid("Malformed multipart boundary");
          }
        }
      }
    }
    if (state !== "done") throw invalid("Multipart closing boundary is missing");
    // Deliver parts once the body is complete so fields may appear after the file part;
    // temp files still exist during callbacks and are removed in finally afterwards.
    if (onPart) {
      for (const part of parts) await onPart(part, { fields });
    }
    return { fields, files, parts, totalBytes };
  } catch (err) {
    aborted = true;
    try {
      await reader.cancel();
    } catch {
      // ignore
    }
    throw err;
  } finally {
    reader.release();
    cleanup();
    void aborted;
  }
}

/**
 * Streams a raw request body to a mode-0600 temp file while enforcing the byte cap and
 * computing sha256. Returns the temp path; the caller (or parser) must remove it.
 */
export async function streamRequestBodyToTemp(
  req: Request,
  opts: { maxBytes: number; tempDir?: string; prefix?: string },
): Promise<{ tempPath: string; size: number; sha256: string }> {
  const maxBytes = Math.max(0, Math.trunc(opts.maxBytes));
  const declared = req.headers.get("content-length");
  if (declared && Number.isFinite(Number(declared)) && Number(declared) > maxBytes) {
    throw new HttpError(413, "file_too_large", `File exceeds the ${maxBytes} byte limit`);
  }
  const tempDir = opts.tempDir ?? tmpdir();
  mkdirSync(tempDir, { recursive: true });
  const tempPath = join(tempDir, `${opts.prefix ?? "body"}-${Date.now()}-${randomBytes(6).toString("hex")}`);
  let fd: number | null = null;
  const reader = requestChunkReader(req);
  const hash = createHash("sha256");
  let size = 0;
  try {
    fd = openSync(tempPath, "w", 0o600);
    while (true) {
      const next = await reader.next();
      if (next.done) break;
      if (!next.value || next.value.byteLength === 0) continue;
      size += next.value.byteLength;
      if (size > maxBytes) {
        throw new HttpError(413, "file_too_large", `File exceeds the ${maxBytes} byte limit`);
      }
      writeSync(fd, next.value);
      hash.update(next.value);
    }
    closeSync(fd);
    fd = null;
    return { tempPath, size, sha256: hash.digest("hex") };
  } catch (err) {
    if (fd !== null) {
      try {
        closeSync(fd);
      } catch {
        // ignore
      }
    }
    if (!(err instanceof HttpError && err.code === "file_too_large" && declared && Number(declared) > maxBytes)) {
      try {
        unlinkSync(tempPath);
      } catch {
        // ignore
      }
    } else {
      try {
        unlinkSync(tempPath);
      } catch {
        // ignore
      }
    }
    try {
      await reader.cancel();
    } catch {
      // ignore
    }
    throw err;
  } finally {
    reader.release();
  }
}

/** Streams a bounded request body into memory for JSON/raw routes without arrayBuffer(). */
export async function readRequestBodyCapped(req: Request, maxBytes: number, errorCode = "payload_too_large"): Promise<Buffer> {
  const cap = Math.max(0, Math.trunc(maxBytes));
  const declared = req.headers.get("content-length");
  if (declared && Number.isFinite(Number(declared)) && Number(declared) > cap) {
    throw new HttpError(413, errorCode, `Request body exceeds ${cap} bytes`);
  }
  const reader = requestChunkReader(req);
  const chunks: Buffer[] = [];
  let size = 0;
  try {
    while (true) {
      const next = await reader.next();
      if (next.done) break;
      if (!next.value || next.value.byteLength === 0) continue;
      size += next.value.byteLength;
      if (size > cap) throw new HttpError(413, errorCode, `Request body exceeds ${cap} bytes`);
      chunks.push(Buffer.from(next.value));
    }
    return Buffer.concat(chunks);
  } catch (err) {
    try {
      await reader.cancel();
    } catch {
      // ignore
    }
    throw err;
  } finally {
    reader.release();
  }
}

export async function readJsonStream<T = any>(req: Request, maxBytes: number): Promise<T> {
  const buf = await readRequestBodyCapped(req, maxBytes);
  if (buf.byteLength === 0) return {} as T;
  try {
    return JSON.parse(buf.toString("utf8")) as T;
  } catch {
    throw new HttpError(400, "invalid_json", "Request body must be valid JSON");
  }
}
