import { createCipheriv, createDecipheriv, createHash, randomBytes } from "node:crypto";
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
