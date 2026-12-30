import { expect, test } from "bun:test";
import { copyFileSync, mkdirSync, mkdtempSync, readdirSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { api, makeTestApp, registerUser } from "./helpers/app";

test("MCP tokens store only SHA-256 hashes: no plaintext prefix in DB or API responses", async () => {
  const t = makeTestApp();
  try {
    const owner = await registerUser(t.app, "mcp-hash@example.test");
    const client = await api(t.app, "POST", "/v1/mcp/clients", owner.token, { name: "Laptop", scopes: ["read:*", "write:*"] });
    expect(client.status).toBe(201);
    const clientId = client.json.client.id;
    const created = await api(t.app, "POST", `/v1/mcp/clients/${clientId}/tokens`, owner.token, { label: "dev" });
    expect(created.status).toBe(201);
    const plaintext = created.json.token as string;
    expect(plaintext.startsWith("mcp_")).toBe(true);
    const prefix = plaintext.slice(0, 12);
    const row = t.app.db.query("SELECT * FROM mcp_tokens WHERE id = ?").get(created.json.tokenRecord.id) as any;
    expect(row.token_hash).not.toBe(plaintext);
    expect(row.token_prefix).toBeNull();
    expect(JSON.stringify(row)).not.toContain(prefix);
    expect(created.text).not.toContain("tokenPrefix");
    expect(created.text).not.toContain("token_prefix");
    expect(created.text).not.toContain(row.token_hash);
    expect(created.json.tokenRecord).not.toHaveProperty("tokenPrefix");
    expect(created.json.tokenRecord).not.toHaveProperty("token_prefix");

    const list = await api(t.app, "GET", "/v1/mcp/tokens", owner.token);
    expect(list.status).toBe(200);
    expect(list.text).not.toContain(prefix);
    expect(list.text).not.toContain(plaintext);
    expect(list.text).not.toContain(row.token_hash);
    expect(list.json.tokens[0]).not.toHaveProperty("tokenPrefix");
    expect(list.json.tokens[0]).not.toHaveProperty("token_prefix");
  } finally {
    await t.stop();
  }
});

test("migration 015 clears legacy token_prefix values and adds sync idempotency schema", () => {
  const dir = mkdtempSync(join(tmpdir(), "mcp-mig015-"));
  const migDir = join(dir, "migrations");
  mkdirSync(migDir, { recursive: true });
  for (const name of readdirSync(migrationsDir).filter((f) => /^\d+_.+\.sql$/.test(f))) {
    const version = Number(name.split("_")[0]);
    if (version <= 14) copyFileSync(join(migrationsDir, name), join(migDir, name));
  }
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  try {
    runMigrations(db, { dir: migDir, dbPath });
    db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run("u1", "u1@example.test", "x", "2026-12-16T00:00:00Z");
    db.query("INSERT INTO mcp_clients (id, user_id, name, scopes_json, created_at, updated_at) VALUES ('c1', 'u1', 'Legacy', '[\"read:*\"]', ?, ?)").run(
      "2026-12-16T00:00:00Z",
      "2026-12-16T00:00:00Z",
    );
    db.query(
      "INSERT INTO mcp_tokens (id, user_id, client_id, label, token_hash, token_prefix, scopes_json, created_at) VALUES ('t1', 'u1', 'c1', 'old', 'hash', 'mcp_legacy12', '[\"read:*\"]', ?)",
    ).run("2026-12-16T00:00:00Z");
    db.query(
      "INSERT INTO sync_changes (user_id, entity, id, deleted, stamp, payload, created_at) VALUES ('u1', 'note', 'n1', 0, 's', '{}', '2026-12-16T00:00:00Z'), ('u1', 'note', 'n1', 0, 's', '{}', '2026-12-16T00:00:01Z')",
    ).run();

    const res = runMigrations(db, { dir: migrationsDir, dbPath });
    expect(res.applied).toContain(15);
    expect((db.query("SELECT token_prefix FROM mcp_tokens WHERE id = 't1'").get() as any).token_prefix).toBeNull();
    const rows = db.query("SELECT dedupe_key FROM sync_changes ORDER BY seq").all() as any[];
    expect(rows.every((r) => typeof r.dedupe_key === "string" && r.dedupe_key.length > 0)).toBe(true);
    expect(new Set(rows.map((r) => r.dedupe_key)).size).toBe(rows.length);
    const tables = (db.query("SELECT name FROM sqlite_master WHERE type = 'table'").all() as any[]).map((r) => r.name);
    expect(tables).toContain("sync_push_idempotency");
    const cols = (db.query("PRAGMA table_info(sync_changes)").all() as any[]).map((r) => r.name);
    expect(cols).toContain("dedupe_key");
  } finally {
    db.close();
  }
});
