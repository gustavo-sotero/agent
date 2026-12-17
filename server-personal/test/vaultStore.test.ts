import { expect, test } from "bun:test";
import { mkdtempSync, readdirSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { createBackup, decryptBackup, parseArchive } from "../src/observability/backup";
import { Audit } from "../src/observability/audit";
import { api, makeTestApp, registerUser } from "./helpers/app";
import { loadFixture } from "./helpers/fixtures";
import { validateVaultItemInput } from "../src/vault/envelope";

const CIPHER = Buffer.from("ciphertext-canary-value-0123456789abcdef").toString("base64");
const NONCE = Buffer.from("nonce-123456789012").toString("base64");

test("vault_fill_grant fixture metadata contract and envelope-only validation", () => {
  const fixture = loadFixture<any>("vault_fill_grant");
  expect(fixture.grantId).toBe("vg-1");
  expect(fixture.userId).toBe("user-1");
  expect(fixture.deviceId).toBe("dev-1");
  expect(fixture.browserSessionId).toBe("bs-1");
  expect(fixture.origin).toBe("https://example.test");
  expect(fixture.selector).toBe("#password");
  expect(fixture.ttlSeconds).toBe(60);
  const envelope = validateVaultItemInput({
    id: "vault-1",
    label: "example login",
    origin: fixture.origin,
    ciphertext: CIPHER,
    nonce: NONCE,
    algorithm: "aes-256-gcm",
  });
  expect(envelope.origin).toBe("https://example.test");
  expect(envelope.ciphertext).toBe(CIPHER);
  // Plaintext/secret-shaped fields for the same metadata are rejected.
  for (const field of [{ password: "x" }, { value: "x" }, { code: "123" }, { cvv: "123" }, { pan: "4111" }, { plaintext: "x" }]) {
    expect(() => validateVaultItemInput({ ...envelope, ...field })).toThrow();
  }
});

test("vault API: store/list/get/delete ciphertext metadata, owner isolation, reject plaintext fields", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "vault-owner@example.test");
    const other = await registerUser(t.app, "vault-other@example.test");
    expect((await api(t.app, "POST", "/v1/vault/items", undefined, {})).status).toBe(401);

    const body = {
      id: "vault-1",
      label: "Mail login",
      origin: "https://example.test",
      ciphertext: CIPHER,
      nonce: NONCE,
      algorithm: "aes-256-gcm",
      createdAt: "2026-12-16T10:00:00Z",
    };
    const created = await api(t.app, "POST", "/v1/vault/items", owner.token, body);
    expect(created.status).toBe(201);
    expect(created.json.item).toEqual({
      id: "vault-1",
      label: "Mail login",
      origin: "https://example.test",
      algorithm: "aes-256-gcm",
      createdAt: "2026-12-16T10:00:00Z",
      updatedAt: expect.any(String),
    });
    // List returns metadata only (no ciphertext/nonce).
    const list = await api(t.app, "GET", "/v1/vault/items", owner.token);
    expect(list.status).toBe(200);
    expect(list.json.items.length).toBe(1);
    expect(list.json.items[0].ciphertext).toBeUndefined();
    expect(list.json.items[0].nonce).toBeUndefined();
    expect(list.text).not.toContain(CIPHER);
    // Get returns envelope for owner only.
    const got = await api(t.app, "GET", "/v1/vault/items/vault-1", owner.token);
    expect(got.status).toBe(200);
    expect(got.json.item.ciphertext).toBe(CIPHER);
    expect(got.json.item.nonce).toBe(NONCE);
    expect((await api(t.app, "GET", "/v1/vault/items/vault-1", other.token)).status).toBe(404);
    expect((await api(t.app, "GET", "/v1/vault/items", other.token)).json.items).toEqual([]);
    expect((await api(t.app, "DELETE", "/v1/vault/items/vault-1", other.token)).status).toBe(404);
    // Duplicate id conflict.
    expect((await api(t.app, "POST", "/v1/vault/items", owner.token, body)).status).toBe(409);

    // Reject plaintext/secret-shaped fields before storage.
    const rejects: any[] = [
      { ...body, id: "v2", password: "plain" },
      { ...body, id: "v2", value: "plain" },
      { ...body, id: "v2", code: "123456" },
      { ...body, id: "v2", cvv: "123" },
      { ...body, id: "v2", pan: "4111111111111111" },
      { ...body, id: "v2", plaintext: "hello" },
      { ...body, id: "v2", secret: "s" },
      { ...body, id: "v2", token: "t" },
      { ...body, id: "v2", nested: { password: "x" } },
      { ...body, id: "v2", ciphertext: "short" },
      { ...body, id: "v2", algorithm: "plaintext" },
    ];
    for (const bad of rejects) {
      const res = await api(t.app, "POST", "/v1/vault/items", owner.token, bad);
      expect(res.status).toBe(422);
    }
    expect((await api(t.app, "GET", "/v1/vault/items", owner.token)).json.items.length).toBe(1);

    // Delete removes ciphertext row.
    const del = await api(t.app, "DELETE", "/v1/vault/items/vault-1", owner.token);
    expect(del.status).toBe(200);
    expect((await api(t.app, "GET", "/v1/vault/items/vault-1", owner.token)).status).toBe(404);
    expect(t.app.db.query("SELECT * FROM vault_items").all()).toEqual([]);
    expect(Audit.list(t.app.db, owner.userId).map((e) => e.event)).toContain("vault.item_stored");
  } finally {
    await t.stop();
  }
});

test("vault canary: plaintext never logged, audited or in backup; backup carries ciphertext only; no server decryption", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "vault-canary@example.test");
    const plaintextCanary = "plaintext-canary-never-store-987654";
    const cipherCanary = Buffer.from("ciphertext-backup-canary-1234567890").toString("base64");
    const rejected = await api(t.app, "POST", "/v1/vault/items", owner.token, {
      id: "bad",
      label: "bad",
      origin: "https://example.test",
      ciphertext: cipherCanary,
      nonce: NONCE,
      algorithm: "aes-256-gcm",
      password: plaintextCanary,
    });
    expect(rejected.status).toBe(422);
    const ok = await api(t.app, "POST", "/v1/vault/items", owner.token, {
      id: "good",
      label: "good",
      origin: "https://example.test",
      ciphertext: cipherCanary,
      nonce: NONCE,
      algorithm: "aes-256-gcm",
    });
    expect(ok.status).toBe(201);
    const dbDump = JSON.stringify(t.app.db.query("SELECT * FROM vault_items").all());
    expect(dbDump).toContain(cipherCanary);
    expect(dbDump).not.toContain(plaintextCanary);
    const logsAndAudit = t.logs.join("\n") + JSON.stringify(Audit.list(t.app.db));
    expect(logsAndAudit).not.toContain(plaintextCanary);
    expect(logsAndAudit).not.toContain(cipherCanary);

    const key = "backup-encryption-key-0123456789";
    const backup = createBackup(t.app.db, { dataDir: t.dir, key });
    const decrypted = decryptBackup(readFileSync(backup.path), key);
    const archive = parseArchive(decrypted);
    // Backup contains ciphertext (opaque) and never the rejected plaintext.
    const snapshot = new (require("bun:sqlite").Database)(":memory:");
    void snapshot;
    expect(decrypted.toString("latin1")).toContain(cipherCanary);
    expect(decrypted.toString("latin1")).not.toContain(plaintextCanary);
    expect(archive.manifest.rowCounts.vault_items).toBe(1);

    // No server decryption code in the vault module.
    const vaultDir = join(import.meta.dir, "..", "src", "vault");
    for (const f of readdirSync(vaultDir)) {
      const src = readFileSync(join(vaultDir, f), "utf8");
      expect(src).not.toMatch(/createDecipheriv|decipher\.update|\.decipher/i);
    }
  } finally {
    await t.stop();
  }
});
