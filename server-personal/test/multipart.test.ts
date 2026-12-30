import { expect, test } from "bun:test";
import { mkdtempSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { parseMultipartStream } from "../src/files/multipart";
import { HttpError } from "../src/shared/http";
import { encryptFileStreamToTemp, decryptFileStreamToBuffer, decryptFileStreamToTemp } from "../src/security/crypto";
import { loadConfig } from "../src/shared/config";
import { baseEnv } from "./helpers/app";

function multipartBody(boundary: string, parts: { headers: string; body: Buffer | string }[]): Buffer {
  const chunks: Buffer[] = [];
  for (const part of parts) {
    chunks.push(Buffer.from(`--${boundary}\r\n${part.headers}\r\n\r\n`, "utf8"));
    chunks.push(Buffer.isBuffer(part.body) ? part.body : Buffer.from(part.body, "utf8"));
    chunks.push(Buffer.from("\r\n", "utf8"));
  }
  chunks.push(Buffer.from(`--${boundary}--\r\n`, "utf8"));
  return Buffer.concat(chunks);
}

function streamedRequest(contentType: string, chunks: Buffer[], opts: { failAfter?: number } = {}): Request {
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      for (let i = 0; i < chunks.length; i += 1) {
        if (opts.failAfter !== undefined && i >= opts.failAfter) {
          controller.error(new Error("upload_aborted"));
          return;
        }
        controller.enqueue(new Uint8Array(chunks[i]));
      }
      controller.close();
    },
  });
  return new Request("http://localhost/upload", {
    method: "POST",
    headers: { "content-type": contentType },
    body: stream,
    duplex: "half",
  } as any);
}

function splitEvery(buf: Buffer, size: number): Buffer[] {
  const out: Buffer[] = [];
  for (let i = 0; i < buf.length; i += size) out.push(buf.subarray(i, Math.min(buf.length, i + size)));
  return out;
}

test("streaming multipart handles boundary split across chunks, fields, file temp write and cleanup", async () => {
  const dir = mkdtempSync(join(tmpdir(), "multipart-"));
  const boundary = "----AgentBoundary7MA4YWxkTrZu0gW";
  const fileContent = Buffer.from("hello multipart file content ".repeat(2000));
  const body = multipartBody(boundary, [
    {
      headers: 'Content-Disposition: form-data; name="title"',
      body: "Report title",
    },
    {
      headers: `Content-Disposition: form-data; name="file"; filename="report.txt"\r\nContent-Type: text/plain`,
      body: fileContent,
    },
    {
      headers: 'Content-Disposition: form-data; name="sensitive"',
      body: "true",
    },
  ]);
  // Split at sizes that slice the \r\n--boundary delimiter across chunk boundaries.
  const chunks = splitEvery(body, 7);
  let seenTemp: string | null = null;
  let seenSize = 0;
  let seenField: string | undefined;
  const result = await parseMultipartStream(
    streamedRequest(`multipart/form-data; boundary="${boundary}"`, chunks),
    { maxBytes: 10 * 1024 * 1024, maxFileBytes: 5 * 1024 * 1024, maxParts: 10, tempDir: dir },
    async (part, ctx) => {
      if (part.type === "file") {
        seenTemp = part.tempPath;
        seenSize = part.size;
        expect(readFileSync(part.tempPath).equals(fileContent)).toBe(true);
        expect(ctx.fields.title).toBe("Report title");
        expect(ctx.fields.sensitive).toBe("true");
      } else if (part.name === "title") {
        seenField = part.value;
      }
    },
  );
  expect(result.fields.title).toBe("Report title");
  expect(result.fields.sensitive).toBe("true");
  expect(result.files).toHaveLength(1);
  expect(result.files[0].filename).toBe("report.txt");
  expect(seenSize).toBe(fileContent.byteLength);
  expect(seenField).toBe("Report title");
  expect(seenTemp).not.toBeNull();
  // Parser removes temp files in finally after callbacks.
  expect(readdirSync(dir)).toEqual([]);
  expect(result.totalBytes).toBe(body.byteLength);
});

test("multipart enforces total, file and part limits before buffering the whole upload", async () => {
  const dir = mkdtempSync(join(tmpdir(), "multipart-limit-"));
  const boundary = "limitboundary";
  const header = Buffer.from(
    `--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="big.bin"\r\nContent-Type: application/octet-stream\r\n\r\n`,
    "utf8",
  );
  let pulls = 0;
  let cancelled = false;
  const stream = new ReadableStream<Uint8Array>({
    pull(controller) {
      pulls += 1;
      if (pulls === 1) {
        controller.enqueue(new Uint8Array(header));
        return;
      }
      if (pulls > 1000) {
        controller.close();
        return;
      }
      controller.enqueue(new Uint8Array(64 * 1024).fill(97));
    },
    cancel() {
      cancelled = true;
    },
  });
  const req = new Request("http://localhost/upload", {
    method: "POST",
    headers: { "content-type": `multipart/form-data; boundary=${boundary}` },
    body: stream,
    duplex: "half",
  } as any);
  // Small simulated cap (~>500MB semantics) must reject early, not after reading all data.
  await expect(
    parseMultipartStream(req, { maxBytes: 2 * 1024 * 1024, maxFileBytes: 1024 * 1024, maxParts: 4, tempDir: dir }),
  ).rejects.toMatchObject({ status: 413 });
  expect(pulls).toBeLessThan(120);
  expect(cancelled).toBe(true);
  expect(readdirSync(dir)).toEqual([]);

  // Per-file cap smaller than total cap.
  const fileBody = multipartBody(boundary, [
    {
      headers: `Content-Disposition: form-data; name="file"; filename="small-limit.bin"`,
      body: Buffer.alloc(2048, 98),
    },
  ]);
  await expect(
    parseMultipartStream(streamedRequest(`multipart/form-data; boundary=${boundary}`, [fileBody]), {
      maxBytes: 10 * 1024 * 1024,
      maxFileBytes: 1024,
      maxParts: 4,
      tempDir: dir,
    }),
  ).rejects.toMatchObject({ status: 413, code: "file_too_large" });
  expect(readdirSync(dir)).toEqual([]);

  // Too many parts.
  const multi = multipartBody(
    boundary,
    Array.from({ length: 4 }, (_, i) => ({
      headers: `Content-Disposition: form-data; name="f${i}"`,
      body: "v",
    })),
  );
  await expect(
    parseMultipartStream(streamedRequest(`multipart/form-data; boundary=${boundary}`, [multi]), {
      maxBytes: 1024 * 1024,
      maxFileBytes: 1024 * 1024,
      maxParts: 3,
      tempDir: dir,
    }),
  ).rejects.toMatchObject({ status: 413, code: "too_many_parts" });
});

test("multipart aborted mid-upload cleans active and created temp files", async () => {
  const dir = mkdtempSync(join(tmpdir(), "multipart-abort-"));
  const boundary = "abortboundary";
  const prefix = Buffer.from(
    `--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="a.bin"\r\n\r\npartial-data`,
    "utf8",
  );
  const chunks = [prefix, Buffer.from("more-data")];
  const req = streamedRequest(`multipart/form-data; boundary=${boundary}`, chunks, { failAfter: 1 });
  await expect(
    parseMultipartStream(req, { maxBytes: 1024 * 1024, maxFileBytes: 1024 * 1024, maxParts: 4, tempDir: dir }),
  ).rejects.toThrow("upload_aborted");
  expect(readdirSync(dir)).toEqual([]);
});

test("multipart parser rejects malformed/empty bodies with 400", async () => {
  const dir = mkdtempSync(join(tmpdir(), "multipart-bad-"));
  await expect(
    parseMultipartStream(
      new Request("http://localhost/upload", { method: "POST", headers: { "content-type": "text/plain" }, body: "x" }),
      { maxBytes: 1024, maxFileBytes: 1024, maxParts: 2, tempDir: dir },
    ),
  ).rejects.toBeInstanceOf(HttpError);
  await expect(
    parseMultipartStream(
      new Request("http://localhost/upload", {
        method: "POST",
        headers: { "content-type": "multipart/form-data; boundary=xyz" },
        body: "--xyz\r\nContent-Disposition: form-data; name=\"a\"\r\n\r\nvalue",
      }),
      { maxBytes: 1024, maxFileBytes: 1024, maxParts: 2, tempDir: dir },
    ),
  ).rejects.toMatchObject({ status: 400, code: "invalid_multipart" });
});

test("streaming AES-GCM encryption keeps canary off ciphertext and decrypts to original", () => {
  const dir = mkdtempSync(join(tmpdir(), "stream-enc-"));
  const plainPath = join(dir, "plain.bin");
  const canary = "streaming-sensitive-canary-0123456789";
  const payload = Buffer.concat([
    Buffer.from(`header ${canary} `, "utf8"),
    Buffer.alloc(2.5 * 1024 * 1024, 65),
    Buffer.from(` tail ${canary}`, "utf8"),
  ]);
  writeFileSync(plainPath, payload);
  const secret = "streaming-secret-key-0123456789abcdef";
  const encryptedPath = encryptFileStreamToTemp(plainPath, secret, "library-original", { tempDir: dir, prefix: "enc" });
  const ciphertext = readFileSync(encryptedPath);
  expect(ciphertext.subarray(0, 3).toString("utf8")).toBe("v3:");
  expect(ciphertext.toString("utf8")).not.toContain(canary);
  const decrypted = decryptFileStreamToBuffer(encryptedPath, secret, "library-original");
  expect(decrypted.equals(payload)).toBe(true);
  expect(() => decryptFileStreamToBuffer(encryptedPath, "wrong-secret-key-0123456789abcdef", "library-original")).toThrow(/cipher_decrypt_failed|cipher_invalid/);
  // Truncating authenticated chunks or the final authenticated marker must fail closed.
  const lines = ciphertext.toString("utf8").split("\n").filter((l) => l.length > 0);
  const truncatedChunk = join(dir, "truncated-chunk.enc");
  writeFileSync(truncatedChunk, lines.slice(0, lines.length - 2).concat(lines[lines.length - 1]).join("\n") + "\n");
  expect(() => decryptFileStreamToBuffer(truncatedChunk, secret, "library-original")).toThrow(/cipher_invalid|cipher_decrypt_failed/);
  const truncatedEnd = join(dir, "truncated-end.enc");
  writeFileSync(truncatedEnd, lines.slice(0, lines.length - 1).join("\n") + "\n");
  expect(() => decryptFileStreamToBuffer(truncatedEnd, secret, "library-original")).toThrow(/cipher_invalid/);
  // Streamed temp decryption writes the same plaintext without buffering it all.
  const tempPath = decryptFileStreamToTemp(encryptedPath, secret, "library-original", { tempDir: dir, prefix: "dec" });
  expect(readFileSync(tempPath).equals(payload)).toBe(true);
});

test("meeting upload limit defaults to 2 GiB and is configurable", () => {
  const dir = mkdtempSync(join(tmpdir(), "cfg-meeting-"));
  const cfg = loadConfig({ ...baseEnv(), DATA_DIR: dir });
  expect(cfg.meetingMaxBytes).toBe(2 * 1024 * 1024 * 1024);
  const small = loadConfig({ ...baseEnv(), DATA_DIR: dir, MEETING_MAX_BYTES: "1048576" });
  expect(small.meetingMaxBytes).toBe(1048576);
  expect(() => loadConfig({ ...baseEnv(), DATA_DIR: dir, MEETING_MAX_BYTES: "0" })).toThrow();
});
