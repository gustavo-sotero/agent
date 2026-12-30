import { expect, test } from "bun:test";
import { existsSync, mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import {
  BrowserProfileKeyError,
  getBrowserProfile,
  migrateBrowserProfileKey,
  saveBrowserProfile,
} from "../src/browser/profiles";
import { cryptoSecretFor, encryptString } from "../src/security/crypto";
import { baseEnv } from "./helpers/app";

function setup() {
  const dir = mkdtempSync(join(tmpdir(), "profile-key-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "u1@example.test",
    "x",
    "2026-12-16T00:00:00Z",
  );
  db.query(
    `INSERT INTO browser_sessions (id, user_id, site, origin, status, ttl_seconds, created_at, updated_at)
     VALUES ('s1', 'u1', 'https://example.test', 'https://example.test', 'active', 3600, ?, ?)`,
  ).run("2026-12-16T00:00:00Z", "2026-12-16T00:00:00Z");
  const keyFile = join(dir, "browser_profile_key");
  writeFileSync(keyFile, "dedicated-browser-profile-key-0123456789\n", { mode: 0o600 });
  return { dir, db, keyFile };
}

test("profile encryption requires dedicated BROWSER_PROFILE_KEY_FILE and never falls back to generic/host keys", () => {
  const { db, keyFile, dir } = setup();
  const missing = loadConfig({ DATA_DIR: dir, ...baseEnv() });
  expect(missing.browserProfileKeyFile).toBeUndefined();
  expect(() => cryptoSecretFor(missing, "browser-profile")).toThrow(/browser_profile_key_unavailable/);
  let err: unknown;
  try {
    saveBrowserProfile(db, missing, "u1", "s1", { cookies: [{ name: "sid", value: "secret" }], storage: {} });
  } catch (e) {
    err = e;
  }
  expect(err).toBeInstanceOf(BrowserProfileKeyError);
  expect(String((err as Error).message)).toContain("browser_profile_key_unavailable");
  expect(db.query("SELECT COUNT(*) AS n FROM browser_profiles").get()).toEqual({ n: 0 });

  const configured = loadConfig({ DATA_DIR: dir, ...baseEnv({ BROWSER_PROFILE_KEY_FILE: keyFile }) });
  expect(configured.browserProfileKeyFile).toBe(keyFile);
  const saved = saveBrowserProfile(db, configured, "u1", "s1", { cookies: [{ name: "sid", value: "secret-cookie" }], storage: {} });
  expect(saved.stored).toBe(true);
  expect(getBrowserProfile(db, configured, "u1", "s1")?.cookies?.[0]?.value).toBe("secret-cookie");

  // Existing profile + missing key fails closed instead of returning an empty profile / overwriting.
  expect(() => getBrowserProfile(db, missing, "u1", "s1")).toThrow(/browser_profile_key_unavailable/);
  expect(() => saveBrowserProfile(db, missing, "u1", "s1", { cookies: [], storage: {} })).toThrow(/browser_profile_key_unavailable/);

  // Unreadable configured file also fails closed.
  const broken = loadConfig({ DATA_DIR: dir, ...baseEnv({ BROWSER_PROFILE_KEY_FILE: keyFile }) });
  (broken as any).browserProfileKeyFile = join(dir, "missing-key-file");
  expect(() => getBrowserProfile(db, broken, "u1", "s1")).toThrow(/browser_profile_key_unavailable/);
  db.close();
});

test("plaintext BROWSER_PROFILE_KEY env is refused and migrateBrowserProfileKey rotates encrypted rows", () => {
  const { db, keyFile, dir } = setup();
  expect(() => loadConfig({ DATA_DIR: dir, ...baseEnv({ BROWSER_PROFILE_KEY: "plaintext-key-0123456789" }) })).toThrow(
    /BROWSER_PROFILE_KEY_FILE/,
  );
  const configured = loadConfig({ DATA_DIR: dir, ...baseEnv({ BROWSER_PROFILE_KEY_FILE: keyFile }) });
  // Seed an old-key row encrypted with a different dedicated key and matching file.
  const oldSecret = "old-browser-profile-key-0123456789";
  const oldCipher = encryptString(JSON.stringify({ cookies: [{ name: "old", value: "old-cookie" }], storage: {} }), oldSecret, "browser-profile");
  db.query(
    "INSERT INTO browser_profiles (session_id, user_id, ciphertext, nonce, updated_at) VALUES ('s1', 'u1', ?, 'server-encrypted', ?)",
  ).run(oldCipher, "2026-12-16T00:00:00Z");
  const profileDir = join(dir, "browser-profiles", "u1", "s1");
  mkdirSync(profileDir, { recursive: true });
  writeFileSync(join(profileDir, "profile.enc"), oldCipher);
  expect(getBrowserProfile(db, configured, "u1", "s1")).toBeNull();
  const rotated = migrateBrowserProfileKey(db, configured, oldSecret);
  expect(rotated.migrated).toBe(1);
  expect(rotated.failed).toBe(0);
  expect(getBrowserProfile(db, configured, "u1", "s1")?.cookies?.[0]?.value).toBe("old-cookie");
  expect((db.query("SELECT ciphertext FROM browser_profiles WHERE session_id = 's1'").get() as any).ciphertext).not.toBe(oldCipher);
  expect(existsSync(join(profileDir, "profile.enc"))).toBe(true);
  db.close();
});
