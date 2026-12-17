import { expect, test } from "bun:test";
import { existsSync, mkdtempSync, readdirSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { Audit } from "../src/observability/audit";
import { saveFile, deleteFile } from "../src/files/store";
import { api, makeTestApp, registerUser } from "./helpers/app";

function setupDb() {
  const dir = mkdtempSync(join(tmpdir(), "files-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "f1@example.test", "x", "2026-12-16T00:00:00Z");
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u2", "f2@example.test", "x", "2026-12-16T00:00:00Z");
  return { dir, db };
}

function walkFiles(root: string, prefix = ""): string[] {
  if (!existsSync(root)) return [];
  const out: string[] = [];
  for (const entry of readdirSync(root, { withFileTypes: true })) {
    const rel = prefix ? `${prefix}/${entry.name}` : entry.name;
    if (entry.isDirectory()) out.push(...walkFiles(join(root, entry.name), rel));
    else out.push(rel);
  }
  return out;
}

test("file upload raw + multipart, sha256, download owner-only, list, delete", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "files-owner@example.test");
    const other = await registerUser(t.app, "files-other@example.test");
    const canary = "file-content-canary-should-not-be-logged-123";
    expect((await api(t.app, "POST", "/v1/files?name=a.txt", undefined, canary)).status).toBe(401);

    const up = await api(t.app, "POST", "/v1/files?name=hello.txt", owner.token, canary, {
      "content-type": "text/plain",
    });
    expect(up.status).toBe(201);
    const meta = up.json.file;
    expect(meta.name).toBe("hello.txt");
    expect(meta.sizeBytes).toBe(Buffer.byteLength(canary));
    expect(meta.sha256).toMatch(/^[0-9a-f]{64}$/);
    // Layout <user>/<id>/<name>
    const row = t.app.db.query("SELECT path FROM files WHERE id = ?").get(meta.id) as any;
    expect(row.path).toContain(`${owner.userId}/${meta.id}/hello.txt`);
    expect(existsSync(join(t.dir, "files", row.path))).toBe(true);

    const dl = await fetch(`${t.app.url}/v1/files/${meta.id}/content`, {
      headers: { authorization: `Bearer ${owner.token}` },
    });
    expect(dl.status).toBe(200);
    expect(await dl.text()).toBe(canary);
    expect(dl.headers.get("cache-control")).toBe("no-store");
    // Owner-only: other account cannot see metadata or content.
    expect((await api(t.app, "GET", `/v1/files/${meta.id}`, other.token)).status).toBe(404);
    expect((await api(t.app, "GET", `/v1/files/${meta.id}/content`, other.token)).status).toBe(404);
    expect((await api(t.app, "GET", "/v1/files", other.token)).json.files).toEqual([]);
    expect((await api(t.app, "GET", "/v1/files", owner.token)).json.files.length).toBe(1);

    // Multipart upload.
    const form = new FormData();
    form.set("name", "multipart.txt");
    form.set("file", new File(["multipart body"], "ignored.txt", { type: "text/plain" }));
    const mp = await fetch(`${t.app.url}/v1/files`, {
      method: "POST",
      headers: { authorization: `Bearer ${owner.token}` },
      body: form,
    });
    expect(mp.status).toBe(201);
    const mpJson = (await mp.json()) as any;
    expect(mpJson.file.name).toBe("multipart.txt");

    // Content never logged; audit minimal.
    const logText = t.logs.join("\n") + JSON.stringify(Audit.list(t.app.db));
    expect(logText).not.toContain(canary);
    expect(Audit.list(t.app.db, owner.userId).map((e) => e.event)).toContain("file.uploaded");

    // Delete metadata + blob.
    const del = await api(t.app, "DELETE", `/v1/files/${meta.id}`, owner.token);
    expect(del.status).toBe(200);
    expect(del.json.blobRemoved).toBe(true);
    expect(existsSync(join(t.dir, "files", row.path))).toBe(false);
    expect((await api(t.app, "GET", `/v1/files/${meta.id}`, owner.token)).status).toBe(404);
    expect(Audit.list(t.app.db, owner.userId).map((e) => e.event)).toContain("file.deleted");

    // Leftover temp files are never present.
    expect(walkFiles(join(t.dir, "files")).filter((f) => f.includes(".tmp-"))).toEqual([]);
  } finally {
    await t.stop();
  }
});

test("file safe name validation rejects traversal, separators and hidden names", async () => {
  const { dir, db } = setupDb();
  try {
    for (const bad of ["../evil.txt", "a/b.txt", "a\\b.txt", "..", ".hidden", "x..y", "bad\u0000.txt", "", "   "]) {
      expect(() => saveFile(db, "u1", { name: bad, data: new TextEncoder().encode("x") }, { dataDir: dir })).toThrow();
    }
    expect(() => saveFile(db, "u1", { name: 123, data: new Uint8Array(1) }, { dataDir: dir })).toThrow();
    const ok = saveFile(db, "u1", { name: "safe-name.txt", data: new TextEncoder().encode("ok") }, { dataDir: dir });
    expect(ok.name).toBe("safe-name.txt");
    void db.close();
  } finally {
    db.close();
  }
});

test("file sha256 dedupe within user and refcount/blob delete on last reference", async () => {
  const { dir, db } = setupDb();
  try {
    const content = new TextEncoder().encode("duplicate-content");
    const first = saveFile(db, "u1", { name: "a.txt", data: content }, { dataDir: dir });
    const second = saveFile(db, "u1", { name: "b.txt", data: content }, { dataDir: dir });
    expect(first.deduped).toBe(false);
    expect(second.deduped).toBe(true);
    expect(second.sha256).toBe(first.sha256);
    expect(second.id).not.toBe(first.id);
    // Another user gets their own blob (dedupe only within user).
    const other = saveFile(db, "u2", { name: "a.txt", data: content }, { dataDir: dir });
    expect(other.deduped).toBe(false);
    const rows = db.query("SELECT id, path FROM files ORDER BY id").all() as any[];
    const firstRow = rows.find((r) => r.id === first.id)!;
    const secondRow = rows.find((r) => r.id === second.id)!;
    expect(secondRow.path).toBe(firstRow.path);
    const abs = join(dir, "files", firstRow.path);
    expect(existsSync(abs)).toBe(true);

    // Deleting one reference keeps the blob.
    const d1 = deleteFile(db, "u1", first.id, dir)!;
    expect(d1.blobRemoved).toBe(false);
    expect(existsSync(abs)).toBe(true);
    // Deleting last reference removes the blob.
    const d2 = deleteFile(db, "u1", second.id, dir)!;
    expect(d2.blobRemoved).toBe(true);
    expect(existsSync(abs)).toBe(false);
    // Other user's blob unaffected.
    expect(existsSync(join(dir, "files", (db.query("SELECT path FROM files WHERE id = ?").get(other.id) as any).path))).toBe(true);
  } finally {
    db.close();
  }
});

test("file size and per-user quota limits return 413", () => {
  const { dir, db } = setupDb();
  try {
    expect(() =>
      saveFile(db, "u1", { name: "big.bin", data: new Uint8Array(11) }, { dataDir: dir, maxFileBytes: 10 }),
    ).toThrow(/exceeds/i);
    try {
      saveFile(db, "u1", { name: "big.bin", data: new Uint8Array(11) }, { dataDir: dir, maxFileBytes: 10 });
    } catch (err: any) {
      expect(err.status).toBe(413);
      expect(err.code).toBe("file_too_large");
    }
    saveFile(db, "u1", { name: "one.bin", data: new Uint8Array(10) }, { dataDir: dir, maxFileBytes: 100, maxUserBytes: 15 });
    try {
      saveFile(db, "u1", { name: "two.bin", data: new Uint8Array(6) }, { dataDir: dir, maxFileBytes: 100, maxUserBytes: 15 });
      throw new Error("expected quota");
    } catch (err: any) {
      expect(err.status).toBe(413);
      expect(err.code).toBe("quota_exceeded");
    }
    // Deleting frees quota.
    const saved = db.query("SELECT id FROM files WHERE user_id = 'u1'").get() as any;
    deleteFile(db, "u1", saved.id, dir);
    expect(() => saveFile(db, "u1", { name: "three.bin", data: new Uint8Array(6) }, { dataDir: dir, maxFileBytes: 100, maxUserBytes: 15 })).not.toThrow();
  } finally {
    db.close();
  }
});

test("file routes reject invalid file names with 422", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "files-bad@example.test");
    const res = await api(t.app, "POST", "/v1/files?name=..%2Fevil.txt", user.token, "data", { "content-type": "text/plain" });
    expect(res.status).toBe(422);
    expect(res.json.error.code).toBe("invalid_filename");
    void readFileSync;
  } finally {
    await t.stop();
  }
});
