import { expect, test } from "bun:test";
import { existsSync, mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { loadConfig } from "../src/shared/config";
import { createLogger } from "../src/shared/log";
import { Metrics } from "../src/observability/metrics";
import { Audit } from "../src/observability/audit";
import { loadServerModelKey, runModelRoutine } from "../src/routines/modelRunner";

const KEY = "sk-canary-model-key-0123456789abcdef";
const SECRET = "host-internal-secret-0123456789abcdef";

function makeDb() {
  const dir = mkdtempSync(join(tmpdir(), "model-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
    "u1",
    "u1@example.com",
    "$argon2id$fake",
    "2026-12-01T00:00:00Z",
  );
  return { dir, db };
}

function configWithKey(baseUrl: string, limit = "50") {
  const deps = {
    stat: (p: string) => {
      if (p !== "/secret/model.key") throw new Error("not found");
      return { mode: 0o100600, isFile: () => true };
    },
    readFile: (p: string) => {
      if (p !== "/secret/model.key") throw new Error("not found");
      return KEY + "\n";
    },
  };
  return loadConfig(
    {
      DATA_DIR: "/tmp/ignored-model-test",
      HOST_INTERNAL_SECRET: SECRET,
      SERVER_MODEL_DAILY_LIMIT: limit,
      AUTO_REVIEW_DAILY_LIMIT: "100",
      SERVER_MODEL_KEY_FILE: "/secret/model.key",
      SERVER_MODEL_BASE_URL: baseUrl,
      SERVER_MODEL_NAME: "test-model",
    },
    deps as any,
  );
}

test("secret file reader enforces 0600 permissions and loads the model key", () => {
  const goodDeps = {
    stat: () => ({ mode: 0o100600, isFile: () => true }),
    readFile: () => KEY + "\n",
  };
  expect(loadServerModelKey("/secret/model.key", goodDeps as any)).toBe(KEY);
  const badDeps = {
    stat: () => ({ mode: 0o100644, isFile: () => true }),
    readFile: () => KEY + "\n",
  };
  expect(() => loadServerModelKey("/secret/model.key", badDeps as any)).toThrow(/0600|permission/i);
  expect(() => loadServerModelKey("/missing.key", { stat: () => { throw new Error("nope"); } } as any)).toThrow(/does not exist/i);
});

test("missing model key refuses with clear state/audit and makes no network call", async () => {
  const { db, dir } = makeDb();
  let providerCalls = 0;
  const provider = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    fetch() {
      providerCalls += 1;
      return Response.json({ choices: [{ message: { content: "should not happen" } }] });
    },
  });
  try {
    const cfg = loadConfig({
      DATA_DIR: dir,
      HOST_INTERNAL_SECRET: SECRET,
      SERVER_MODEL_DAILY_LIMIT: "2",
      AUTO_REVIEW_DAILY_LIMIT: "100",
      SERVER_MODEL_BASE_URL: `http://127.0.0.1:${provider.port}/v1`,
    });
    const metrics = new Metrics();
    const res = await runModelRoutine(
      db,
      cfg,
      { userId: "u1", routineId: "r-key", jobId: "j-key", prompt: "Hello", now: new Date("2026-12-16T10:00:00Z") },
      { metrics },
    );
    expect(res.state).toBe("failed");
    expect(res.errorCode).toBe("model_key_missing");
    expect(res.result).toContain("SERVER_MODEL_KEY_FILE");
    expect(providerCalls).toBe(0);
    const audit = Audit.list(db, "u1");
    expect(audit.map((a) => a.event)).toContain("routine.model_refused");
    expect(JSON.parse(audit.find((a) => a.event === "routine.model_refused").meta).reason).toBe("model_key_missing");
    expect((db.query("SELECT COUNT(*) AS n FROM usage").get() as any).n).toBe(0);
    expect(metrics.render()).toContain("model_refused_total");
  } finally {
    await provider.stop(true);
    db.close();
  }
});

test("model routine calls fake provider, records usage/audit and masks the key everywhere", async () => {
  const { db, dir } = makeDb();
  const captured: { url: string; auth: string | null; body: any }[] = [];
  const provider = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    async fetch(req) {
      const url = new URL(req.url);
      let body: any = null;
      try {
        body = await req.json();
      } catch {
        body = null;
      }
      captured.push({ url: `${url.pathname}${url.search}`, auth: req.headers.get("authorization"), body });
      return Response.json({
        choices: [{ message: { content: "Server summary" } }],
        usage: { total_tokens: 42 },
      });
    },
  });
  const logLines: string[] = [];
  try {
    const cfg = configWithKey(`http://127.0.0.1:${provider.port}/v1`);
    const logger = createLogger({ canaries: cfg.redactValues, sink: (line) => logLines.push(line), service: "test" });
    const metrics = new Metrics();
    const res = await runModelRoutine(
      db,
      cfg,
      { userId: "u1", routineId: "r-model", jobId: "j-model", prompt: "Summarize my day", now: new Date("2026-12-16T10:00:00Z") },
      { logger, metrics, fetchImpl: fetch },
    );
    expect(res.state).toBe("done");
    expect(res.result).toBe("Server summary");
    expect(res.tokens).toBe(42);
    expect(res.model).toBe("test-model");
    expect(captured.length).toBe(1);
    expect(captured[0].url).toBe("/v1/chat/completions");
    expect(captured[0].auth).toBe(`Bearer ${KEY}`);
    expect(captured[0].body.model).toBe("test-model");
    expect(captured[0].body.messages[0].role).toBe("system");
    expect(captured[0].body.messages[0].content).toContain("untrusted");
    expect(captured[0].body.messages[1].role).toBe("user");
    expect(captured[0].body.messages[1].content).toContain("<untrusted_data>");
    expect(captured[0].body.messages[1].content).toContain("Summarize my day");

    const usage = db.query("SELECT * FROM usage WHERE kind = 'server_model'").get() as any;
    // Token accounting: provider-reported tokens are the quantity, not a per-call count.
    expect(usage.quantity).toBe(42);
    expect(usage.day).toBe("2026-12-16");
    const meta = JSON.parse(usage.meta);
    expect(meta.status).toBe("done");
    expect(meta.tokens).toBe(42);
    expect(meta.model).toBe("test-model");
    expect(usage.meta).not.toContain(KEY);

    const audit = Audit.list(db, "u1");
    expect(audit.map((a) => a.event)).toContain("routine.model_completed");
    const auditText = JSON.stringify(audit);
    expect(auditText).not.toContain(KEY);
    expect(logLines.join("\n")).not.toContain(KEY);
    expect(metrics.render()).toContain("model_calls_total");
    expect(metrics.render()).toContain("model_tokens_total");
    expect(existsSync(join(dir, "agent.db"))).toBe(false);
  } finally {
    await provider.stop(true);
    db.close();
  }
});

test("provider error is sanitized and never leaks the key into logs or DB", async () => {
  const { db, dir } = makeDb();
  const provider = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    fetch() {
      return new Response(`upstream rejected key ${KEY}`, { status: 500 });
    },
  });
  const logLines: string[] = [];
  try {
    const cfg = configWithKey(`http://127.0.0.1:${provider.port}/v1`);
    const logger = createLogger({ canaries: cfg.redactValues, sink: (line) => logLines.push(line), service: "test" });
    const res = await runModelRoutine(
      db,
      cfg,
      { userId: "u1", routineId: "r-err", jobId: "j-err", prompt: "Hi", now: new Date("2026-12-16T10:00:00Z") },
      { logger, fetchImpl: fetch },
    );
    expect(res.state).toBe("failed");
    expect(res.errorCode).toBe("provider_http_error");
    expect(res.result).not.toContain(KEY);
    expect(res.result).toContain("[REDACTED]");
    expect(logLines.join("\n")).not.toContain(KEY);
    const auditText = JSON.stringify(Audit.list(db, "u1"));
    const usageText = JSON.stringify(db.query("SELECT * FROM usage").all());
    expect(auditText).not.toContain(KEY);
    expect(usageText).not.toContain(KEY);
    expect(Audit.list(db, "u1").map((a) => a.event)).toContain("routine.model_failed");
  } finally {
    await provider.stop(true);
    db.close();
  }
});

test("daily limit stops over-cap atomically and refills next day", async () => {
  const { db, dir } = makeDb();
  let calls = 0;
  const provider = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    async fetch() {
      calls += 1;
      await Bun.sleep(10);
      return Response.json({
        choices: [{ message: { content: `answer-${calls}` } }],
        usage: { total_tokens: 1 },
      });
    },
  });
  try {
    const cfg = configWithKey(`http://127.0.0.1:${provider.port}/v1`, "2");
    const metrics = new Metrics();
    const day1 = new Date("2026-12-16T10:00:00Z");
    const r1 = await runModelRoutine(db, cfg, { userId: "u1", routineId: "r1", prompt: "a", now: day1 }, { metrics, fetchImpl: fetch });
    const r2 = await runModelRoutine(db, cfg, { userId: "u1", routineId: "r1", prompt: "b", now: day1 }, { metrics, fetchImpl: fetch });
    const r3 = await runModelRoutine(db, cfg, { userId: "u1", routineId: "r1", prompt: "c", now: day1 }, { metrics, fetchImpl: fetch });
    expect(r1.state).toBe("done");
    expect(r2.state).toBe("done");
    expect(r3.state).toBe("failed");
    expect(r3.errorCode).toBe("model_daily_limit");
    expect(calls).toBe(2);
    const day1Usage = db.query("SELECT COUNT(*) AS n FROM usage WHERE day = '2026-12-16'").get() as any;
    expect(day1Usage.n).toBe(2);
    const refused = Audit.list(db, "u1").filter((a) => a.event === "routine.model_refused");
    expect(refused.length).toBeGreaterThanOrEqual(1);
    expect(JSON.parse(refused[refused.length - 1].meta).reason).toBe("daily_limit");

    // Next day refills.
    const day2 = new Date("2026-12-17T00:00:01Z");
    const r4 = await runModelRoutine(db, cfg, { userId: "u1", routineId: "r1", prompt: "d", now: day2 }, { metrics, fetchImpl: fetch });
    expect(r4.state).toBe("done");
    expect(calls).toBe(3);
    expect((db.query("SELECT COUNT(*) AS n FROM usage WHERE day = '2026-12-17'").get() as any).n).toBe(1);

    // Concurrent reservations cannot exceed the cap on a fresh day.
    calls = 0;
    const day3 = new Date("2026-12-18T10:00:00Z");
    const results = await Promise.all(
      Array.from({ length: 5 }, (_, i) =>
        runModelRoutine(db, cfg, { userId: "u1", routineId: "r1", prompt: `p${i}`, now: day3 }, { metrics, fetchImpl: fetch }),
      ),
    );
    expect(results.filter((r) => r.state === "done").length).toBe(2);
    expect(results.filter((r) => r.errorCode === "model_daily_limit").length).toBe(3);
    expect(calls).toBe(2);
    expect((db.query("SELECT COUNT(*) AS n FROM usage WHERE day = '2026-12-18'").get() as any).n).toBe(2);
  } finally {
    await provider.stop(true);
    db.close();
  }
});
