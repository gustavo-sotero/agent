import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { api, makeTestApp, registerUser } from "./helpers/app";
import { Audit } from "../src/observability/audit";

test("migration 015 applies ledger schema, unique dedupe index and deterministic backfill", () => {
  const dir = mkdtempSync(join(tmpdir(), "mig015-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  try {
    const res = runMigrations(db, { dir: migrationsDir, dbPath });
    expect(res.currentVersion).toBeGreaterThanOrEqual(15);
    const tables = (db.query("SELECT name FROM sqlite_master WHERE type='table'").all() as any[]).map((r) => r.name);
    expect(tables).toContain("sync_push_idempotency");
    const indexes = (db.query("SELECT name, sql FROM sqlite_master WHERE type='index'").all() as any[]).filter((r) => r.name === "idx_sync_changes_dedupe");
    expect(indexes.length).toBe(1);
    expect(String(indexes[0].sql).toLowerCase()).toContain("unique");
  } finally {
    db.close();
  }
});

test("sync push Idempotency-Key replays original result without new seq/rows and conflicts on different payload", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "sync-idem@example.test");
    const body = {
      device: "phone",
      changes: [
        { entity: "note", id: "n1", deleted: false, stamp: "2026-12-16T10:00:00Z", payload: { text: "first" } },
        { entity: "note", id: "n2", deleted: false, stamp: "2026-12-16T10:00:00Z", payload: { text: "second" } },
      ],
    };
    const first = await api(t.app, "POST", "/v1/sync/push", user.token, body, { "Idempotency-Key": "push-key-1" });
    expect(first.status).toBe(200);
    expect(first.json.replayed).toBe(false);
    expect(first.json.changes.map((c: any) => c.seq)).toEqual([1, 2]);
    expect(first.json.applied.map((c: any) => c.seq)).toEqual([1, 2]);
    expect(first.json.cursor).toBe(2);

    const replay = await api(t.app, "POST", "/v1/sync/push", user.token, body, { "Idempotency-Key": "push-key-1" });
    expect(replay.status).toBe(200);
    expect(replay.json.replayed).toBe(true);
    expect(replay.json.cursor).toBe(2);
    expect(replay.json.changes.map((c: any) => c.seq)).toEqual([1, 2]);
    expect(replay.json.applied.map((c: any) => c.seq)).toEqual([1, 2]);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes").get() as any).n).toBe(2);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM sync_push_idempotency").get() as any).n).toBe(1);

    const conflict = await api(t.app, "POST", "/v1/sync/push", user.token, {
      device: "phone",
      changes: [{ entity: "note", id: "n1", deleted: false, stamp: "2026-12-16T10:00:00Z", payload: { text: "changed" } }],
    }, { "Idempotency-Key": "push-key-1" });
    expect(conflict.status).toBe(409);
    expect(conflict.json.error.code).toBe("idempotency_conflict");
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes").get() as any).n).toBe(2);

    expect(Audit.list(t.app.db, user.userId).map((e) => e.event)).toContain("sync.replay");
    expect(t.app.metrics.render()).toContain("sync_replays_total");
  } finally {
    await t.stop();
  }
});

test("duplicate change ids in one batch collapse and per-change dedupeKey replays or conflicts", async () => {
  const t = makeTestApp();
  try {
    const user = await registerUser(t.app, "sync-dedupe@example.test");
    const collapsed = await api(t.app, "POST", "/v1/sync/push", user.token, {
      changes: [
        { entity: "note", id: "same", stamp: "2026-12-16T10:00:00Z", payload: { v: 1 } },
        { entity: "note", id: "same", stamp: "2026-12-16T10:00:00Z", payload: { v: 2 } },
      ],
    });
    expect(collapsed.status).toBe(200);
    expect(collapsed.json.changes.length).toBe(1);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE id = 'same'").get() as any).n).toBe(1);
    const pulled = await api(t.app, "GET", "/v1/sync/pull?since=0&entity=note", user.token);
    expect(pulled.json.changes[0].payload).toEqual({ v: 2 });

    // Same change pushed later (fallback dedupe key) replays without assigning a new seq.
    const retryBody = {
      entity: "note",
      id: "same",
      stamp: "2026-12-16T10:00:00Z",
      payload: { v: 2 },
    };
    const retried = await api(t.app, "POST", "/v1/sync/push", user.token, retryBody);
    expect(retried.status).toBe(200);
    expect(retried.json.replayed).toBe(true);
    expect(retried.json.changes[0].seq).toBe(1);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE id = 'same'").get() as any).n).toBe(1);

    const explicit = await api(t.app, "POST", "/v1/sync/push", user.token, {
      entity: "note",
      id: "d1",
      dedupeKey: "caller-dedupe-1",
      stamp: "2026-12-16T10:01:00Z",
      payload: { text: "one" },
    });
    expect(explicit.status).toBe(200);
    const dedupeSeq = explicit.json.changes[0].seq;
    const explicitReplay = await api(t.app, "POST", "/v1/sync/push", user.token, {
      entity: "note",
      id: "d1",
      dedupeKey: "caller-dedupe-1",
      stamp: "2026-12-16T10:01:00Z",
      payload: { text: "one" },
    });
    expect(explicitReplay.status).toBe(200);
    expect(explicitReplay.json.replayed).toBe(true);
    expect(explicitReplay.json.changes[0].seq).toBe(dedupeSeq);
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE id = 'd1'").get() as any).n).toBe(1);

    const explicitConflict = await api(t.app, "POST", "/v1/sync/push", user.token, {
      entity: "note",
      id: "d2",
      dedupeKey: "caller-dedupe-1",
      stamp: "2026-12-16T10:02:00Z",
      payload: { text: "different" },
    });
    expect(explicitConflict.status).toBe(409);
    expect(explicitConflict.json.error.code).toBe("idempotency_conflict");
    expect((t.app.db.query("SELECT COUNT(*) AS n FROM sync_changes WHERE id = 'd2'").get() as any).n).toBe(0);
  } finally {
    await t.stop();
  }
});
