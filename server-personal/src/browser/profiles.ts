import type { Database } from "bun:sqlite";
import { chmodSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import type { Config } from "../shared/config";
import { resolveConfined } from "../security/paths";
import { sha256Hex } from "../shared/ids";
import { decryptString, encryptString } from "../security/crypto";
import { HttpError } from "../shared/http";
import { readSecretFile } from "../security/secrets";

export class BrowserProfileKeyError extends HttpError {
  constructor(detail = "BROWSER_PROFILE_KEY_FILE is not configured or unreadable") {
    super(503, "browser_profile_key_unavailable", `browser_profile_key_unavailable: ${detail}`);
    this.name = "BrowserProfileKeyError";
  }
}

export const MAX_BROWSER_PROFILE_BYTES = 512 * 1024;

export interface BrowserProfileData {
  cookies: any[];
  storage: Record<string, unknown>;
  [key: string]: unknown;
}

function profileRoot(dataDir: string): string {
  return join(dataDir, "browser-profiles");
}

function safeUserKey(userId: string): string {
  return /^[A-Za-z0-9_-]{1,128}$/.test(userId) ? userId : sha256Hex(userId).slice(0, 32);
}

function profileDir(dataDir: string, userId: string, sessionId: string): string {
  return join(profileRoot(dataDir), safeUserKey(userId), sessionId);
}

function profileFile(dataDir: string, userId: string, sessionId: string): string {
  return resolveConfined(profileRoot(dataDir), join(safeUserKey(userId), sessionId, "profile.enc"));
}

export function browserProfileKeyStatus(config?: Pick<Config, "browserProfileKeyFile">): "configured" | "missing" {
  const file = typeof config?.browserProfileKeyFile === "string" ? config.browserProfileKeyFile.trim() : "";
  if (!file) return "missing";
  try {
    readSecretFile(file, "BROWSER_PROFILE_KEY_FILE");
    return "configured";
  } catch {
    return "missing";
  }
}

function profileSecret(config: Pick<Config, "browserProfileKeyFile">): string {
  const file = typeof config.browserProfileKeyFile === "string" ? config.browserProfileKeyFile.trim() : "";
  if (!file) throw new BrowserProfileKeyError("BROWSER_PROFILE_KEY_FILE is not set");
  try {
    return readSecretFile(file, "BROWSER_PROFILE_KEY_FILE");
  } catch (err) {
    throw new BrowserProfileKeyError(err instanceof Error ? err.message : "BROWSER_PROFILE_KEY_FILE could not be read");
  }
}

export function saveBrowserProfile(
  db: Database,
  config: Config,
  userId: string,
  sessionId: string,
  data: BrowserProfileData,
  now: Date = new Date(),
): { stored: true; bytes: number } {
  const secret = profileSecret(config);
  const plaintext = JSON.stringify(data);
  if (Buffer.byteLength(plaintext, "utf8") > MAX_BROWSER_PROFILE_BYTES) {
    throw new HttpError(413, "profile_too_large", "Browser profile exceeds the size limit");
  }
  const ciphertext = encryptString(plaintext, secret, "browser-profile");
  const ts = now.toISOString();
  db.query(
    `INSERT INTO browser_profiles (session_id, user_id, ciphertext, nonce, updated_at) VALUES (?, ?, ?, ?, ?)
     ON CONFLICT(session_id) DO UPDATE SET ciphertext = excluded.ciphertext, nonce = excluded.nonce, updated_at = excluded.updated_at`,
  ).run(sessionId, userId, ciphertext, "server-encrypted", ts);
  const dir = profileDir(config.dataDir, userId, sessionId);
  mkdirSync(dir, { recursive: true, mode: 0o700 });
  const file = profileFile(config.dataDir, userId, sessionId);
  writeFileSync(file, ciphertext, { encoding: "utf8", mode: 0o600 });
  try {
    chmodSync(file, 0o600);
  } catch {
    // Windows / non-POSIX
  }
  return { stored: true, bytes: Buffer.byteLength(ciphertext) };
}

/** Internal job-only helper: decrypts profile data for a browser engine; never exposed by API. */
export function getBrowserProfile(db: Database, config: Config, userId: string, sessionId: string): BrowserProfileData | null {
  const row = db.query("SELECT * FROM browser_profiles WHERE session_id = ? AND user_id = ?").get(sessionId, userId) as any;
  if (!row) return null;
  const secret = profileSecret(config);
  try {
    return JSON.parse(decryptString(row.ciphertext, secret, "browser-profile")) as BrowserProfileData;
  } catch {
    return null;
  }
}

/**
 * Operational key rotation helper: re-encrypts existing browser profiles from the old
 * key material to the current dedicated BROWSER_PROFILE_KEY_FILE before switching keys.
 */
export function migrateBrowserProfileKey(
  db: Database,
  config: Config,
  oldSecret: string,
  opts: { now?: Date } = {},
): { migrated: number; failed: number } {
  const nextSecret = profileSecret(config);
  const rows = db.query("SELECT session_id, user_id, ciphertext FROM browser_profiles").all() as any[];
  let migrated = 0;
  let failed = 0;
  const now = opts.now ?? new Date();
  for (const row of rows) {
    try {
      const plaintext = decryptString(row.ciphertext, oldSecret, "browser-profile");
      const ciphertext = encryptString(plaintext, nextSecret, "browser-profile");
      db.query("UPDATE browser_profiles SET ciphertext = ?, updated_at = ? WHERE session_id = ? AND user_id = ?").run(
        ciphertext,
        now.toISOString(),
        row.session_id,
        row.user_id,
      );
      const file = profileFile(config.dataDir, row.user_id, row.session_id);
      if (existsSync(file)) writeFileSync(file, ciphertext, { encoding: "utf8", mode: 0o600 });
      migrated += 1;
    } catch {
      failed += 1;
    }
  }
  return { migrated, failed };
}

export function wipeBrowserProfile(db: Database, config: Config, userId: string, sessionId: string): { dbRemoved: number; fileRemoved: boolean } {
  const dbRes = db.query("DELETE FROM browser_profiles WHERE session_id = ? AND user_id = ?").run(sessionId, userId);
  let fileRemoved = false;
  try {
    const dir = profileDir(config.dataDir, userId, sessionId);
    if (existsSync(dir)) {
      rmSync(dir, { recursive: true, force: true });
      fileRemoved = true;
    }
    // Remove the per-user container if it is now empty (best effort).
    try {
      const parent = join(profileRoot(config.dataDir), safeUserKey(userId));
      if (existsSync(parent)) {
        const { readdirSync, rmdirSync } = require("node:fs");
        if (readdirSync(parent).length === 0) rmdirSync(parent);
      }
    } catch {
      // ignore
    }
  } catch {
    // wipe is idempotent
  }
  return { dbRemoved: dbRes.changes, fileRemoved };
}

export function readProfileCiphertextFile(config: Config, userId: string, sessionId: string): string | null {
  try {
    const file = profileFile(config.dataDir, userId, sessionId);
    if (!existsSync(file)) return null;
    return readFileSync(file, "utf8");
  } catch {
    return null;
  }
}
