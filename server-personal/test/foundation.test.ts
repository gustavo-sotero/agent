import { expect, test } from "bun:test";
import { copyFileSync, existsSync, mkdtempSync, readFileSync, readdirSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadConfig } from "../src/shared/config";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import { createServer } from "../src/server/main";
import { createLogger } from "../src/shared/log";
import { Audit } from "../src/observability/audit";
import { Usage } from "../src/observability/usage";

function testConfig(extra: Record<string, string | undefined> = {}) {
  const dir = mkdtempSync(join(tmpdir(), "found-"));
  return {
    dir,
    cfg: loadConfig({
      DATA_DIR: dir,
      HOST_INTERNAL_SECRET: "host-internal-secret-0123456789abcdef",
      SERVER_MODEL_DAILY_LIMIT: "50",
      AUTO_REVIEW_DAILY_LIMIT: "100",
      ...extra,
    }),
  };
}

test("health endpoint returns 200 with db and migrations status", async () => {
  const { cfg } = testConfig();
  const app = createServer(cfg, { port: 0 });
  try {
    const res = await fetch(`http://127.0.0.1:${app.port}/health`);
    expect(res.status).toBe(200);
    const body = await res.json() as any;
    expect(body.status).toBe("ok");
    expect(body.db).toBe("ok");
    expect(body.migrations.ok).toBe(true);
    expect(body.migrations.current).toBe(body.migrations.latest);
    expect(body.migrations.current).toBeGreaterThanOrEqual(1);
  } finally {
    await app.stop();
  }
});

test("logger writes JSON lines and redacts configured canaries", () => {
  const lines: string[] = [];
  const canary = "canary-super-secret-value-123";
  const log = createLogger({ canaries: [canary], sink: (line) => lines.push(line), service: "test" });
  log.info("hello", { nested: { token: canary }, text: `Authorization: Bearer ${canary}`, safe: "visible" });
  log.error("boom", { error: "failed with " + canary });
  expect(lines.length).toBe(2);
  const parsed = JSON.parse(lines[0]);
  expect(parsed.level).toBe("info");
  expect(parsed.msg).toBe("hello");
  expect(parsed.time).toBeTruthy();
  expect(lines.join("\n")).not.toContain(canary);
  expect(lines.join("\n")).toContain("[REDACTED]");
  expect(parsed.safe).toBe("visible");
  expect(parsed.nested.token).toBe("[REDACTED]");
});

test("server journal is constructed with redaction and metrics render Prometheus text", async () => {
  const { cfg } = testConfig();
  const app = createServer(cfg, { port: 0 });
  try {
    await fetch(`http://127.0.0.1:${app.port}/health`);
    await fetch(`http://127.0.0.1:${app.port}/missing`);
    const text = app.metrics.render();
    expect(text).toContain("# TYPE");
    expect(text).toContain("http_requests_total");
    expect(text).toMatch(/http_requests_total\{[^}]*route="\/health"[^}]*status="200"[^}]*\} \d+/);
    expect(text).toContain("counter");
    expect(text).not.toContain(cfg.redactValues[0]);
  } finally {
    await app.stop();
  }
});

test("Audit.record and Usage.record persist rows", () => {
  const dir = mkdtempSync(join(tmpdir(), "observ-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  runMigrations(db, { dir: migrationsDir, dbPath });
  Audit.record(db, { userId: null, event: "test.event", target: "t1", ip: "127.0.0.1", meta: { ok: true } });
  Usage.record(db, { userId: null, kind: "model_call", quantity: 2, meta: { model: "x" } });
  const audit = db.query("SELECT event, target, meta FROM audit").get() as any;
  expect(audit.event).toBe("test.event");
  expect(audit.target).toBe("t1");
  expect(JSON.parse(audit.meta)).toEqual({ ok: true });
  const usage = db.query("SELECT kind, quantity, meta FROM usage").get() as any;
  expect(usage.kind).toBe("model_call");
  expect(usage.quantity).toBe(2);
  expect(JSON.parse(usage.meta)).toEqual({ model: "x" });
  db.close();
});

test("error envelope for unknown route", async () => {
  const { cfg } = testConfig();
  const app = createServer(cfg, { port: 0 });
  try {
    const res = await fetch(`http://127.0.0.1:${app.port}/nope`);
    expect(res.status).toBe(404);
    const body = await res.json() as any;
    expect(body.error.code).toBe("not_found");
    expect(typeof body.error.message).toBe("string");
  } finally {
    await app.stop();
  }
});

test("compose YAML: agent-host has no ports, agent-server has traefik labels, no literal secrets", () => {
  const root = join(import.meta.dir, "..");
  const compose = readFileSync(join(root, "docker-compose.yml"), "utf8");
  const hostIdx = compose.indexOf("agent-host:");
  expect(hostIdx).toBeGreaterThan(-1);
  const rest = compose.slice(hostIdx);
  const nextService = rest.slice(1).search(/^  [a-zA-Z0-9_-]+:\s*$/m);
  const hostBlock = nextService > 0 ? rest.slice(0, nextService + 1) : rest;
  expect(hostBlock).not.toMatch(/^\s*ports:/m);
  expect(compose).toContain("agent-server:");
  expect(compose).toContain("traefik.enable=true");
  expect(compose).toContain("websecure");
  expect(compose).toContain("agent-data:/data");
  expect(compose).toContain("restart: unless-stopped");
  expect(compose).toMatch(/healthcheck:/);
  // env_file present, no literal secret values.
  expect(compose).toContain("env_file");
  expect(compose).not.toMatch(/sk-[a-zA-Z0-9]{10,}/);
  expect(compose).not.toMatch(/SECRET:\s*[A-Za-z0-9_-]{16,}/);
  expect(compose).not.toMatch(/PASSWORD:\s*[A-Za-z0-9_-]{8,}/);
  // server does not publish raw host ports either (Traefik reaches it on the docker network)
  expect(compose).not.toMatch(/^\s*ports:/m);

  const dockerfile = readFileSync(join(root, "Dockerfile"), "utf8");
  expect(dockerfile).toContain("FROM oven/bun");
  expect(dockerfile).toContain("EXPOSE 8080");
  const envExample = readFileSync(join(root, ".env.example"), "utf8");
  expect(envExample).toContain("SERVER_MODEL_DAILY_LIMIT=");
  expect(envExample).toContain("AUTO_REVIEW_DAILY_LIMIT=");
  expect(envExample).toContain("DATA_DIR=");
  expect(envExample).not.toMatch(/sk-[a-zA-Z0-9]{10,}/);
  expect(existsSync(join(root, "README.md"))).toBe(true);
  const readme = readFileSync(join(root, "README.md"), "utf8");
  expect(readme).toMatch(/backup/i);
  expect(readme).toMatch(/restore/i);
});
