import { expect, test } from "bun:test";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadConfig } from "../src/shared/config";
import { Metrics } from "../src/observability/metrics";
import { createLogger } from "../src/shared/log";
import { REQUIRED_COUNTERS, collectGauges, ensureStandardMetrics, renderReport } from "../src/observability/report";
import { collectStatus } from "../src/observability/status";
import { enqueueJob } from "../src/jobs/queue";
import { createServer } from "../src/server/main";

const SECRET = "host-internal-secret-0123456789abcdef";
const silentLogger = createLogger({ sink: () => {}, level: "error", canaries: [SECRET] });

test("/metrics renders Prometheus text with all required counters and gauges, no user content", async () => {
  const dir = mkdtempSync(join(tmpdir(), "observ-"));
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
    SIGNUP_TOKEN: "signup-canary-token-123456",
  });
  const metrics = new Metrics();
  const app = createServer(cfg, { port: 0, logger: silentLogger, metrics });
  try {
    const reg = await fetch(`${app.url}/v1/auth/register`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ email: "metrics@example.com", password: "correct-horse-1" }),
    });
    const user = (await reg.json()) as any;
    const auth = { authorization: `Bearer ${user.token}`, "content-type": "application/json" };
    await fetch(`${app.url}/v1/policies`, {
      method: "PUT",
      headers: auth,
      body: JSON.stringify({ version: 1, rules: [{ id: "allow-all", scope: "global", decision: "allow" }] }),
    });

    const secretText = "user-content-canary-should-never-be-a-metric-label";
    await fetch(`${app.url}/v1/sync/push`, {
      method: "POST",
      headers: auth,
      body: JSON.stringify({ entity: "note", id: "n1", payload: { text: secretText } }),
    });
    await fetch(`${app.url}/v1/jobs`, {
      method: "POST",
      headers: auth,
      body: JSON.stringify({ kind: "script", idempotencyKey: "obs-key", payload: { script: "1" }, dispatch: false }),
    });
    await fetch(`${app.url}/health`);

    // /metrics requires authentication now (static METRICS_TOKEN or device bearer).
    expect((await fetch(`${app.url}/metrics`)).status).toBe(401);
    const res = await fetch(`${app.url}/metrics`, { headers: { authorization: `Bearer ${user.token}` } });
    expect(res.status).toBe(200);
    expect(res.headers.get("content-type")).toContain("text/plain");
    const text = await res.text();
    for (const name of REQUIRED_COUNTERS) {
      expect(text).toContain(`# TYPE ${name} counter`);
    }
    expect(text).toMatch(/http_requests_total\{[^}]*route="\/health"[^}]*\} \d+/);
    expect(text).toContain("sync_changes_pushed_total");
    expect(text).toMatch(/jobs_enqueued_total\{[^}]*kind="script"[^}]*\} 1/);
    expect(text).toContain("# TYPE job_queue_depth gauge");
    expect(text).toContain("db_size_bytes");
    expect(text).toContain("wal_size_bytes");
    expect(text).toContain("scheduler_enabled_schedules");
    expect(text).not.toContain(secretText);
    expect(text.toLowerCase()).not.toContain("metrics@example.com");
    expect(text).not.toContain(SECRET);
    expect(text).not.toContain("signup-canary-token-123456");
  } finally {
    await app.stop();
  }
});

test("/v1/status is app-facing authenticated health/queue/last job shape", async () => {
  const dir = mkdtempSync(join(tmpdir(), "status-"));
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
  });
  const app = createServer(cfg, { port: 0, logger: silentLogger, metrics: new Metrics() });
  try {
    expect((await fetch(`${app.url}/v1/status`)).status).toBe(401);
    const reg = await fetch(`${app.url}/v1/auth/register`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ email: "status@example.com", password: "correct-horse-1" }),
    });
    const user = (await reg.json()) as any;
    const auth = { authorization: `Bearer ${user.token}`, "content-type": "application/json" };

    const emptyRes = await fetch(`${app.url}/v1/status`, { headers: auth });
    expect(emptyRes.status).toBe(200);
    const empty = (await emptyRes.json()) as any;
    expect(empty.status).toBe("ok");
    expect(typeof empty.version).toBe("string");
    expect(empty.serverVersion).toBe(empty.version);
    expect(empty.queue).toMatchObject({ queued: 0, running: 0, failed: 0, deadLetter: 0 });
    expect(empty.lastJob).toBeNull();
    expect(empty.health.db).toBe("ok");
    expect(empty.health.migrations.ok).toBe(true);
    expect(empty.health.migrations.current).toBe(empty.health.migrations.latest);
    expect(empty.health.backup).toEqual({ lastSuccessAt: null, lastRestoreTestAt: null });
    expect(typeof empty.health.mail).toBe("string");
    expect(typeof empty.health.browser).toBe("string");
    expect(typeof empty.health.index).toBe("string");
    expect(empty.capabilities).toMatchObject({
      fcm: { configured: false },
      ocr: { engine: "local", ready: false },
      transcribe: { engine: "local", ready: false },
      browserStream: { ready: false },
      mail: false,
      mailInbound: false,
      browserSessions: true,
      vaultFill: true,
      vaultPayment: false,
      oauth: false,
      serverModel: false,
      autoReview: false,
      backup: false,
    });
    expect(empty.health.capabilities).toEqual(empty.capabilities);
    for (const flag of Object.values(empty.capabilities)) expect(flag).toBeDefined();

    const { job } = enqueueJob(app.db, {
      userId: user.userId,
      kind: "script",
      idempotencyKey: "status-job",
      payload: { script: "1" },
      now: new Date("2026-12-16T10:00:00Z"),
    });
    const after = (await (await fetch(`${app.url}/v1/status`, { headers: auth })).json()) as any;
    expect(after.queue.queued).toBe(1);
    expect(after.queue.oldestAgeSeconds).toBeGreaterThanOrEqual(0);
    expect(after.lastJob.id).toBe(job.id);
    expect(after.lastJob.kind).toBe("script");
    expect(after.lastJob.state).toBe("queued");

    // Backup/restore timestamps surface from kv_state.
    app.db
      .query("INSERT INTO kv_state (key, value, updated_at) VALUES (?, ?, ?)")
      .run("backup.last_success", JSON.stringify({ createdAt: "2026-12-16T03:00:00.000Z" }), "2026-12-16T03:00:00.000Z");
    app.db
      .query("INSERT INTO kv_state (key, value, updated_at) VALUES (?, ?, ?)")
      .run("backup.last_restore_test", JSON.stringify({ checkedAt: "2026-12-16T04:00:00.000Z" }), "2026-12-16T04:00:00.000Z");
    const withBackup = (await (await fetch(`${app.url}/v1/status`, { headers: auth })).json()) as any;
    expect(withBackup.health.backup).toEqual({
      lastSuccessAt: "2026-12-16T03:00:00.000Z",
      lastRestoreTestAt: "2026-12-16T04:00:00.000Z",
    });
  } finally {
    await app.stop();
  }
});

test("collectGauges and renderReport include queue/db gauges without throwing", () => {
  const dir = mkdtempSync(join(tmpdir(), "report-"));
  const cfg = loadConfig({
    DATA_DIR: dir,
    HOST_INTERNAL_SECRET: SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
  });
  const app = createServer(cfg, { port: 0, logger: silentLogger, metrics: new Metrics() });
  try {
    app.db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
      "u1",
      "u1@example.com",
      "$argon2id$fake",
      "2026-12-01T00:00:00Z",
    );
    enqueueJob(app.db, { userId: "u1", kind: "script", idempotencyKey: "g1", now: new Date("2026-12-16T10:00:00Z") });
    const metrics = new Metrics();
    ensureStandardMetrics(metrics);
    collectGauges(app.db, metrics, { dataDir: dir, now: new Date("2026-12-16T10:00:30Z") });
    const text = renderReport(app.db, metrics, { dataDir: dir, now: new Date("2026-12-16T10:00:30Z") });
    expect(text).toMatch(/job_queue_depth 1/);
    expect(text).toMatch(/job_queue_oldest_age_seconds 30/);
    expect(text).toMatch(/db_size_bytes \d+/);
    expect(text).toContain("scheduler_enabled_schedules 0");

    const status = collectStatus(app.db, cfg, new Date("2026-12-16T10:00:30Z"), {
      hostReachable: true,
      tools: { ffmpeg: true, tesseract: true, pdftotext: true, pdftoppm: true, whisper: true },
      browserStream: true,
    });
    expect(status.queue.queued).toBe(1);
    expect(status.queue.oldestAgeSeconds).toBe(30);
    expect(status.lastJob?.kind).toBe("script");
    expect(status.capabilities.browserStream).toEqual({ ready: true });
    expect(status.capabilities.ocr).toEqual({ engine: "local", ready: true });
    expect(status.capabilities.transcribe).toEqual({ engine: "local", ready: true });
    expect(status.capabilities.vaultFill).toBe(true);
    expect(status.capabilities.fcm).toEqual({ configured: false });
  } finally {
    app.stop();
  }
});

test("logger masks configured canaries and secret-shaped fields", () => {
  const lines: string[] = [];
  const log = createLogger({ canaries: [SECRET], sink: (line) => lines.push(line), service: "test" });
  log.info("model call", { authorization: `Bearer ${SECRET}`, nested: { api_key: "raw-key-value", note: `uses ${SECRET}` } });
  const raw = lines.join("\n");
  expect(raw).not.toContain(SECRET);
  expect(raw).not.toContain("raw-key-value");
  expect(raw).toContain("[REDACTED]");
});
