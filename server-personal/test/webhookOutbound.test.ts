import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { putPolicy } from "../src/policy/store";
import { createWebhook } from "../src/webhooks/store";
import { pushChanges } from "../src/sync/push";
import { Dispatcher } from "../src/jobs/dispatcher";
import { getJob } from "../src/jobs/queue";
import { Audit } from "../src/observability/audit";
import { createLogger } from "../src/shared/log";
import { baseEnv } from "./helpers/app";

const silentLogger = createLogger({ sink: () => {}, level: "error" });

function setup(withWebhook = true) {
  const dir = mkdtempSync(join(tmpdir(), "webhook-outbound-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "u1@example.test",
    "x",
    "2026-12-16T00:00:00Z",
  );
  const cfg = loadConfig({ DATA_DIR: dir, ...baseEnv() });
  putPolicy(db, "u1", { version: 1, rules: [{ id: "allow-all", scope: "global", decision: "allow" }] });
  const webhook = withWebhook
    ? createWebhook(
        db,
        "u1",
        { name: "Outbound", destinationUrl: "https://public.example.test/hook", filter: { event_type: "sync.push" } },
        cfg,
        { now: new Date("2026-12-16T10:00:00Z") },
      )
    : null;
  return { dir, db, cfg, webhook };
}

test("production sync event enqueues webhook_outbound and dispatcher retries 5xx/429 with persisted backoff then stops on 2xx", async () => {
  const { db, cfg, webhook } = setup();
  try {
    const now = new Date("2026-12-16T10:00:00Z");
    pushChanges(db, "u1", { entity: "note", id: "n1", payload: { text: "hello" } }, undefined, now);
    const jobRow = db.query("SELECT * FROM jobs WHERE kind = 'webhook_outbound'").get() as any;
    expect(jobRow).toBeTruthy();
    expect(jobRow.idempotency_key).toContain(webhook!.webhook.id);
    const payload = JSON.parse(jobRow.payload);
    expect(payload.webhookId).toBe(webhook!.webhook.id);
    expect(payload.eventType).toBe("sync.push");
    expect(payload.deliveryId).toBeTruthy();
    expect(Audit.list(db, "u1").map((e) => e.event)).toContain("webhook.outbound_enqueued");

    const statuses = [500, 429, 200];
    let calls = 0;
    const requests: any[] = [];
    const fakeFetch = (async (url: any, init: any) => {
      calls += 1;
      requests.push({ url: String(url), headers: init.headers, body: init.body });
      return new Response("x", { status: statuses[calls - 1] });
    }) as any;
    let nowMs = now.getTime();
    const dispatcher = new Dispatcher({
      db,
      config: cfg,
      logger: silentLogger,
      now: () => new Date(nowMs),
      retryBackoffBaseMs: 5000,
      webhookRetryBaseMs: 1000,
      fetchImpl: fakeFetch,
    });

    // Attempt 1: 500 -> queued with 1000ms backoff and persisted result/attempt.
    const first = await dispatcher.runDueJobs();
    expect(first.processed).toBe(1);
    expect(calls).toBe(1);
    expect(requests[0].url).toBe("https://public.example.test/hook");
    expect(requests[0].headers["webhook-signature"]).toStartWith("sha256=");
    expect(JSON.parse(requests[0].body).event_type).toBe("sync.push");
    const after1 = getJob(db, jobRow.id)!;
    expect(after1.state).toBe("queued");
    expect(after1.attempts).toBe(1);
    expect(after1.notBefore).toBe(new Date(nowMs + 1000).toISOString());
    expect(after1.error).toContain("500");
    expect(after1.result).toMatchObject({ ok: false, status: 500, attempt: 1, retryable: true });

    // Not due before the backoff window.
    const early = await dispatcher.runDueJobs();
    expect(early.processed).toBe(0);
    expect(calls).toBe(1);

    // Attempt 2: 429 -> 2000ms backoff.
    nowMs += 1000;
    const second = await dispatcher.runDueJobs();
    expect(second.processed).toBe(1);
    expect(calls).toBe(2);
    const after2 = getJob(db, jobRow.id)!;
    expect(after2.state).toBe("queued");
    expect(after2.attempts).toBe(2);
    expect(after2.notBefore).toBe(new Date(nowMs + 2000).toISOString());
    expect(after2.error).toContain("429");
    expect(after2.result).toMatchObject({ ok: false, status: 429, attempt: 2, retryable: true });

    // Attempt 3: 200 -> done and stops.
    nowMs += 2000;
    const third = await dispatcher.runDueJobs();
    expect(third.processed).toBe(1);
    expect(calls).toBe(3);
    const done = getJob(db, jobRow.id)!;
    expect(done.state).toBe("done");
    expect(done.attempts).toBe(3);
    expect(done.result).toMatchObject({ ok: true, status: 200, attempt: 3 });
    const noMore = await dispatcher.runDueJobs();
    expect(noMore.processed).toBe(0);
    expect(calls).toBe(3);
    expect(db.query("SELECT COUNT(*) AS n FROM jobs WHERE kind = 'webhook_outbound'").get()).toEqual({ n: 1 });
  } finally {
    db.close();
  }
});

test("outbound webhook 4xx fails without retry and disabled/deleted destinations fail closed", async () => {
  const { db, cfg } = setup();
  try {
    let nowMs = new Date("2026-12-16T10:00:00Z").getTime();
    let calls = 0;
    const dispatcher = new Dispatcher({
      db,
      config: cfg,
      logger: silentLogger,
      now: () => new Date(nowMs),
      fetchImpl: (async () => {
        calls += 1;
        return new Response("bad", { status: 400 });
      }) as any,
    });
    pushChanges(db, "u1", { entity: "note", id: "n-bad", payload: {} }, undefined, new Date(nowMs));
    const job = db.query("SELECT * FROM jobs WHERE kind = 'webhook_outbound'").get() as any;
    const res = await dispatcher.runDueJobs();
    expect(res.processed).toBe(1);
    expect(calls).toBe(1);
    const failed = getJob(db, job.id)!;
    expect(failed.state).toBe("failed");
    expect(failed.attempts).toBe(1);
    expect(failed.notBefore).toBeNull();
    expect(failed.error).toContain("400");
    nowMs += 60_000;
    expect((await dispatcher.runDueJobs()).processed).toBe(0);
    expect(calls).toBe(1);

    // A second event with destination deleted before dispatch fails non-retryably without network.
    pushChanges(db, "u1", { entity: "note", id: "n-gone", payload: {} }, undefined, new Date(nowMs));
    const secondJob = db.query("SELECT * FROM jobs WHERE kind = 'webhook_outbound' AND state = 'queued'").get() as any;
    expect(secondJob).toBeTruthy();
    db.query("DELETE FROM webhooks").run();
    const gone = await dispatcher.dispatchJob(secondJob.id);
    expect(gone?.state).toBe("failed");
    expect(gone?.error).toContain("webhook_not_found");
    expect(calls).toBe(1);
  } finally {
    db.close();
  }
});
