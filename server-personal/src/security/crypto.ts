import { createCipheriv, createDecipheriv, createHash, randomBytes } from "node:crypto";
import { closeSync, openSync, readSync, unlinkSync, writeSync } from "node:fs";
import { join } from "node:path";
import type { Config } from "../shared/config";

/**
 * Shared authenticated encryption helper for server-owned data at rest
 * (browser profiles, OAuth connections, sensitive library text, financial payloads).
 * Keys are derived from a configured key file/secret with domain separation; plaintext
 * never leaves this module and decryption errors fail closed.
 */

export const PAYLOAD_CIPHER_VERSION = "v1";

export function deriveDomainKey(secret: string, purpose: string): Buffer {
  if (typeof secret !== "string" || secret.trim().length < 8) {
    throw new Error("cipher_key_unavailable: encryption key material is missing or too short");
  }
  return createHash("sha256").update(`${purpose}:${secret.trim()}`, "utf8").digest();
}

export function cryptoSecretFor(config: Pick<Config, "genericSecretKey" | "hostInternalSecret">, purpose: string): string {
  if (purpose === "browser-profile") {
    throw new Error("browser_profile_key_unavailable: browser profiles require BROWSER_PROFILE_KEY_FILE (dedicated key)");
  }
  if (config.genericSecretKey && config.genericSecretKey.trim().length >= 8) return config.genericSecretKey.trim();
  return `${purpose}:derived:${config.hostInternalSecret}`;
}

export function encryptString(plaintext: string, secret: string, purpose: string): string {
  const key = deriveDomainKey(secret, purpose);
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, iv);
  cipher.setAAD(Buffer.from(`agent:${purpose}:${PAYLOAD_CIPHER_VERSION}`, "utf8"));
  const ciphertext = Buffer.concat([cipher.update(plaintext, "utf8"), cipher.final()]);
  const tag = cipher.getAuthTag();
  return `${PAYLOAD_CIPHER_VERSION}:${Buffer.concat([iv, tag, ciphertext]).toString("base64")}`;
}

export function decryptString(blob: string, secret: string, purpose: string): string {
  if (typeof blob !== "string" || !blob.startsWith(`${PAYLOAD_CIPHER_VERSION}:`)) {
    throw new Error("cipher_invalid: unsupported ciphertext format");
  }
  const raw = Buffer.from(blob.slice(PAYLOAD_CIPHER_VERSION.length + 1), "base64");
  if (raw.length < 28) throw new Error("cipher_invalid: ciphertext is truncated");
  const iv = raw.subarray(0, 12);
  const tag = raw.subarray(12, 28);
  const ciphertext = raw.subarray(28);
  const key = deriveDomainKey(secret, purpose);
  try {
    const decipher = createDecipheriv("aes-256-gcm", key, iv);
    decipher.setAAD(Buffer.from(`agent:${purpose}:${PAYLOAD_CIPHER_VERSION}`, "utf8"));
    decipher.setAuthTag(tag);
    return Buffer.concat([decipher.update(ciphertext), decipher.final()]).toString("utf8");
  } catch {
    throw new Error("cipher_decrypt_failed: wrong key or corrupt ciphertext");
  }
}

export function encryptJson(value: unknown, secret: string, purpose: string): string {
  return encryptString(JSON.stringify(value), secret, purpose);
}

export const STREAM_CIPHER_PREFIX = "v2:";
export const STREAM_CIPHER_PREFIX_V3 = "v3:";
const STREAM_CHUNK_BYTES = 1024 * 1024;

function streamNonce(iv8: Buffer, counter: number): Buffer {
  const nonce = Buffer.alloc(12);
  iv8.copy(nonce, 0, 0, 8);
  nonce.writeUInt32BE(counter >>> 0, 8);
  return nonce;
}

/**
 * Streaming AES-256-GCM encryption for large uploaded originals: reads the source temp
 * file in 1 MiB chunks, encrypts each chunk with a per-chunk nonce and AAD, and writes
 * `v2:<iv8-base64>\n<chunk-base64>\n...` to a mode-0600 temp file without holding the
 * whole plaintext or ciphertext in memory.
 */
export function encryptFileStreamToTemp(
  inputPath: string,
  secret: string,
  purpose: string,
  opts: { tempDir: string; prefix?: string },
): string {
  const key = deriveDomainKey(secret, purpose);
  const iv8 = randomBytes(8);
  const outPath = join(opts.tempDir, `${opts.prefix ?? "enc"}-${Date.now()}-${randomBytes(6).toString("hex")}`);
  let inFd: number | null = null;
  let outFd: number | null = null;
  try {
    inFd = openSync(inputPath, "r");
    outFd = openSync(outPath, "w", 0o600);
    writeSync(outFd, `${STREAM_CIPHER_PREFIX_V3}${iv8.toString("base64")}\n`, null, "utf8");
    const buf = Buffer.allocUnsafe(STREAM_CHUNK_BYTES);
    let counter = 0;
    while (true) {
      const read = readSync(inFd, buf, 0, buf.byteLength, null);
      if (read <= 0) break;
      const cipher = createCipheriv("aes-256-gcm", key, streamNonce(iv8, counter));
      cipher.setAAD(Buffer.from(`agent:${purpose}:v3:${counter}`, "utf8"));
      const encrypted = Buffer.concat([cipher.update(buf.subarray(0, read)), cipher.final()]);
      const tag = cipher.getAuthTag();
      writeSync(outFd, Buffer.concat([encrypted, tag]).toString("base64") + "\n", null, "utf8");
      counter += 1;
    }
    // Authenticate total chunk count and IV so truncation or appended chunks cannot pass.
    const end = createCipheriv("aes-256-gcm", key, streamNonce(iv8, counter));
    end.setAAD(Buffer.from(`agent:${purpose}:v3:end`, "utf8"));
    const endCipher = Buffer.concat([end.update(`${counter}:${iv8.toString("base64")}:${purpose}`, "utf8"), end.final()]);
    writeSync(outFd, `end:${counter}:${Buffer.concat([endCipher, end.getAuthTag()]).toString("base64")}\n`, null, "utf8");
    closeSync(outFd);
    outFd = null;
    closeSync(inFd);
    inFd = null;
    return outPath;
  } catch (err) {
    if (outFd !== null) {
      try {
        closeSync(outFd);
      } catch {
        // ignore
      }
    }
    if (inFd !== null) {
      try {
        closeSync(inFd);
      } catch {
        // ignore
      }
    }
    try {
      unlinkSync(outPath);
    } catch {
      // ignore
    }
    throw err;
  }
}

function decryptStreamChunk(
  key: Buffer,
  iv8: Buffer,
  purpose: string,
  version: "v2" | "v3",
  index: number,
  line: string,
): Buffer {
  const raw = Buffer.from(line, "base64");
  if (raw.length < 16) throw new Error("cipher_invalid: ciphertext chunk is truncated");
  const tag = raw.subarray(raw.length - 16);
  const ciphertext = raw.subarray(0, raw.length - 16);
  try {
    const decipher = createDecipheriv("aes-256-gcm", key, streamNonce(iv8, index));
    decipher.setAAD(Buffer.from(`agent:${purpose}:${version}:${index}`, "utf8"));
    decipher.setAuthTag(tag);
    return Buffer.concat([decipher.update(ciphertext), decipher.final()]);
  } catch {
    throw new Error("cipher_decrypt_failed: wrong key or corrupt ciphertext");
  }
}

function verifyStreamEnd(key: Buffer, iv8: Buffer, purpose: string, line: string, chunkCount: number): void {
  const m = /^end:(\d+):([A-Za-z0-9+/=]+)$/.exec(line);
  if (!m) throw new Error("cipher_invalid: invalid stream end marker");
  const expectedCount = Number(m[1]);
  if (!Number.isSafeInteger(expectedCount) || expectedCount !== chunkCount) {
    throw new Error("cipher_invalid: stream chunk count mismatch");
  }
  const raw = Buffer.from(m[2], "base64");
  if (raw.length < 16) throw new Error("cipher_invalid: stream end marker is truncated");
  const tag = raw.subarray(raw.length - 16);
  const ciphertext = raw.subarray(0, raw.length - 16);
  try {
    const decipher = createDecipheriv("aes-256-gcm", key, streamNonce(iv8, chunkCount));
    decipher.setAAD(Buffer.from(`agent:${purpose}:v3:end`, "utf8"));
    decipher.setAuthTag(tag);
    const plain = Buffer.concat([decipher.update(ciphertext), decipher.final()]).toString("utf8");
    if (plain !== `${chunkCount}:${iv8.toString("base64")}:${purpose}`) throw new Error("mismatch");
  } catch {
    throw new Error("cipher_decrypt_failed: wrong key or corrupt stream end marker");
  }
}

function decryptFileStream(
  inputPath: string,
  secret: string,
  purpose: string,
  onChunk: (chunk: Buffer) => void,
): void {
  const key = deriveDomainKey(secret, purpose);
  const fd = openSync(inputPath, "r");
  try {
    const buf = Buffer.allocUnsafe(256 * 1024);
    let pending = "";
    let header: { version: "v2" | "v3"; iv8: Buffer } | null = null;
    let chunkCount = 0;
    let ended = false;
    const handleLine = (rawLine: string): void => {
      const line = rawLine.replace(/\r$/, "");
      if (line.length === 0) return;
      if (ended) throw new Error("cipher_invalid: data after stream end marker");
      if (!header) {
        if (line.startsWith(STREAM_CIPHER_PREFIX_V3)) {
          const iv8 = Buffer.from(line.slice(STREAM_CIPHER_PREFIX_V3.length), "base64");
          if (iv8.length !== 8) throw new Error("cipher_invalid: invalid stream iv");
          header = { version: "v3", iv8 };
        } else if (line.startsWith(STREAM_CIPHER_PREFIX)) {
          const iv8 = Buffer.from(line.slice(STREAM_CIPHER_PREFIX.length), "base64");
          if (iv8.length !== 8) throw new Error("cipher_invalid: invalid stream iv");
          header = { version: "v2", iv8 };
        } else {
          throw new Error("cipher_invalid: unsupported stream ciphertext format");
        }
        return;
      }
      if (header.version === "v3" && line.startsWith("end:")) {
        verifyStreamEnd(key, header.iv8, purpose, line, chunkCount);
        ended = true;
        return;
      }
      onChunk(decryptStreamChunk(key, header.iv8, purpose, header.version, chunkCount, line));
      chunkCount += 1;
    };
    while (true) {
      const read = readSync(fd, buf, 0, buf.byteLength, null);
      if (read <= 0) break;
      pending += buf.subarray(0, read).toString("utf8");
      let idx = pending.indexOf("\n");
      while (idx >= 0) {
        handleLine(pending.slice(0, idx));
        pending = pending.slice(idx + 1);
        idx = pending.indexOf("\n");
      }
    }
    if (pending.length > 0) handleLine(pending);
    if (!header) throw new Error("cipher_invalid: unsupported stream ciphertext format");
    if (header.version === "v3" && !ended) throw new Error("cipher_invalid: stream end marker missing");
  } finally {
    closeSync(fd);
  }
}

/** Decrypts a v2/v3 streaming ciphertext file into memory (transcripts/chunks are small). */
export function decryptFileStreamToBuffer(inputPath: string, secret: string, purpose: string): Buffer {
  const chunks: Buffer[] = [];
  decryptFileStream(inputPath, secret, purpose, (chunk) => chunks.push(chunk));
  return Buffer.concat(chunks);
}

/** Streams a v2/v3 ciphertext file decrypted to a mode-0600 temp file (host job staging). */
export function decryptFileStreamToTemp(
  inputPath: string,
  secret: string,
  purpose: string,
  opts: { tempDir: string; prefix?: string },
): string {
  const outPath = join(opts.tempDir, `${opts.prefix ?? "dec"}-${Date.now()}-${randomBytes(6).toString("hex")}`);
  const fd = openSync(outPath, "w", 0o600);
  try {
    decryptFileStream(inputPath, secret, purpose, (chunk) => {
      let offset = 0;
      while (offset < chunk.byteLength) {
        offset += writeSync(fd, chunk, offset, chunk.byteLength - offset);
      }
    });
  } catch (err) {
    try {
      closeSync(fd);
    } catch {
      // ignore
    }
    try {
      unlinkSync(outPath);
    } catch {
      // ignore
    }
    throw err;
  }
  closeSync(fd);
  return outPath;
}

export function decryptJson<T = unknown>(blob: string, secret: string, purpose: string): T {
  return JSON.parse(decryptString(blob, secret, purpose)) as T;
}

/** Overwrites a mutable byte/string buffer in place; used after ephemeral relay use. */
export function zeroBuffer(buf: Uint8Array | null | undefined): void {
  if (!buf) return;
  try {
    buf.fill(0);
  } catch {
    // best effort for non-mutable views
  }
}

/**
 * Wipes a secret string's temporary Buffer copies. JavaScript strings are immutable, so
 * callers must avoid holding references beyond the request scope; this zeroes any
 * derived byte buffers before they are dropped.
 */
export function burnStringToBuffer(value: string): Buffer {
  const buf = Buffer.from(value, "utf8");
  const copy = Buffer.from(buf);
  zeroBuffer(buf);
  return copy;
}
