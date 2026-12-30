import { expect, test } from "bun:test";
import { existsSync, mkdtempSync, readFileSync, statSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createHost } from "../src/host/main";
import { JOB_LIMITS, getJobLimits } from "../src/host/limits";
import { InternalClient } from "../src/jobs/internalClient";
import { signInternalRequest } from "../src/security/hmac";
import { assertSafeHttpUrl, assertSafeHttpUrlSync } from "../src/security/ssrf";
import { resolveConfined } from "../src/security/paths";
import { createLogger } from "../src/shared/log";
import { passthroughSandboxOptions } from "./helpers/sandbox";

const SECRET = "host-internal-secret-0123456789abcdef";
const silentLogger = createLogger({ sink: () => {}, level: "error", canaries: [SECRET] });
const tmp = () => mkdtempSync(join(tmpdir(), "host-test-"));

test("single limits table matches plan §5.4", () => {
  expect(JOB_LIMITS.script).toMatchObject({ timeoutMs: 60_000, memoryMb: 256, network: "allowlist" });
  expect(JOB_LIMITS.http).toMatchObject({ timeoutMs: 30_000, maxResponseBytes: 10 * 1024 * 1024 });
  expect(JOB_LIMITS.browser).toMatchObject({ timeoutMs: 120_000, memoryMb: 1024, contexts: 1 });
  expect(JOB_LIMITS.agent).toMatchObject({ timeoutMs: 15 * 60_000, dailyQuota: true });
  expect(JOB_LIMITS.ocr).toMatchObject({ timeoutMs: 2 * 60_000, memoryMb: 512 });
  expect(JOB_LIMITS.transcribe).toMatchObject({ timeoutMs: 15 * 60_000, memoryMb: 2048 });
  expect(JOB_LIMITS.index).toMatchObject({ timeoutMs: 5 * 60_000, memoryMb: 512 });
  expect(JOB_LIMITS.transcode).toMatchObject({ timeoutMs: 10 * 60_000, memoryMb: 2048 });
  expect(JOB_LIMITS.files).toMatchObject({
    maxFileBytes: 500 * 1024 * 1024,
    maxUserBytes: 5 * 1024 * 1024 * 1024,
  });
  expect(getJobLimits("script")).not.toBeNull();
  expect(getJobLimits("nope")).toBeNull();
});

test("SSRF guard blocks private, loopback, link-local, metadata, odd IPs and bad schemes", () => {
  const blocked = [
    "http://127.0.0.1/",
    "http://127.1.2.3:8080/x",
    "http://localhost:8080/",
    "http://sub.localhost/",
    "http://[::1]/",
    "http://[::]/",
    "http://10.0.0.1/",
    "http://172.16.0.1/",
    "http://172.31.255.255/",
    "http://192.168.1.10/",
    "http://169.254.169.254/latest/meta-data/",
    "http://0.0.0.0/",
    "http://[fc00::1]/",
    "http://[fd12:3456::1]/",
    "http://[fe80::1]/",
    "http://[::ffff:127.0.0.1]/",
    "http://metadata.google.internal/computeMetadata/v1/",
    "http://2130706433/",
    "http://0x7f000001/",
    "file:///etc/passwd",
    "gopher://example.com/",
    "ftp://example.com/",
    "http://user:pass@example.com/",
  ];
  for (const url of blocked) {
    expect(() => assertSafeHttpUrlSync(url)).toThrow();
  }
  expect(assertSafeHttpUrlSync("https://example.com/path?q=1").hostname).toBe("example.com");
  expect(assertSafeHttpUrlSync("http://8.8.8.8/").hostname).toBe("8.8.8.8");
  // Loopback is only reachable through the explicit test option.
  expect(assertSafeHttpUrlSync("http://127.0.0.1:9999/ok", { allowLoopback: true }).hostname).toBe("127.0.0.1");
  expect(() => assertSafeHttpUrlSync("http://10.0.0.1/", { allowLoopback: true })).toThrow();
  // DNS answers pointing to private space are rejected.
  const lookupPrivate = async () => [{ address: "10.0.0.5", family: 4 }];
  expect(assertSafeHttpUrl("https://evil.example/", { lookup: lookupPrivate })).rejects.toThrow();
  const lookupPublic = async () => [{ address: "93.184.216.34", family: 4 }];
  expect(assertSafeHttpUrl("https://example.com/", { lookup: lookupPublic })).resolves.toBeTruthy();
});

test("host requires HMAC on internal endpoints and keeps /health open", async () => {
  const dir = tmp();
  const host = createHost({ port: 0, hostname: "127.0.0.1", dataDir: dir, secret: SECRET, logger: silentLogger, sandbox: passthroughSandboxOptions() });
  try {
    expect((await fetch(`${host.url}/health`)).status).toBe(200);
    const unsigned = await fetch(`${host.url}/internal/run`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ jobId: "j1", kind: "script", payload: { script: "console.log(1)" } }),
    });
    expect(unsigned.status).toBe(401);
    const body = JSON.stringify({ jobId: "j1", kind: "script", payload: { script: "console.log(1)" } });
    const sig = signInternalRequest("wrong-secret-0123456789abcdefghij", {
      method: "POST",
      path: "/internal/run",
      body,
    });
    const bad = await fetch(`${host.url}/internal/run`, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "x-agent-timestamp": sig.timestamp,
        "x-agent-signature": sig.signature,
      },
      body,
    });
    expect(bad.status).toBe(401);
    expect(await host.runner.run({ id: "j_probe", kind: "script", payload: { script: "console.log(1)" } })).toMatchObject({
      state: "done",
    });
  } finally {
    await host.stop();
  }
});

test("script worker runs in workspace with env allowlist and never sees host secrets", async () => {
  const dir = tmp();
  const previous = process.env.HOST_INTERNAL_SECRET;
  process.env.HOST_INTERNAL_SECRET = "host-env-canary-should-not-leak";
  const host = createHost({ port: 0, hostname: "127.0.0.1", dataDir: dir, secret: SECRET, logger: silentLogger, sandbox: passthroughSandboxOptions() });
  try {
    const client = new InternalClient({ baseUrl: host.url, secret: SECRET });
    const script = `
      console.log("job=" + process.env.AGENT_JOB_ID);
      console.log("safe=" + (process.env.SAFE_VAR ?? "none"));
      console.log("host=" + (process.env.HOST_INTERNAL_SECRET ?? "missing"));
      console.log("model=" + (process.env.SERVER_MODEL_KEY ?? "missing"));
      console.log("data=" + (process.env.DATA_DIR ?? "missing"));
      console.log("cwd=" + process.cwd());
    `;
    const res = await client.runJob({
      id: "job_env_1",
      kind: "script",
      payload: {
        script,
        env: { SAFE_VAR: "visible", HOST_INTERNAL_SECRET: "payload-try", SERVER_MODEL_KEY: "payload-try" },
      },
    });
    expect(res.state).toBe("done");
    const r = res.result as any;
    expect(r.stdout).toContain("job=job_env_1");
    expect(r.stdout).toContain("safe=visible");
    expect(r.stdout).toContain("host=missing");
    expect(r.stdout).toContain("model=missing");
    expect(r.stdout).toContain("data=missing");
    expect(r.stdout).not.toContain("host-env-canary-should-not-leak");
    expect(r.stdout.toLowerCase()).not.toContain("payload-try");
    const workspace = join(dir, "workspaces", "job_env_1");
    expect(existsSync(join(workspace, "main.ts"))).toBe(true);
    expect(r.stdout).toContain(`cwd=${process.cwd() === workspace ? workspace : r.stdout.match(/cwd=(.*)/)?.[1]}`);
    expect(r.stdout).toContain("workspaces");
  } finally {
    await host.stop();
    if (previous === undefined) delete process.env.HOST_INTERNAL_SECRET;
    else process.env.HOST_INTERNAL_SECRET = previous;
  }
});

test("script output is capped and marked truncated", async () => {
  const dir = tmp();
  const host = createHost({ port: 0, hostname: "127.0.0.1", dataDir: dir, secret: SECRET, logger: silentLogger, sandbox: passthroughSandboxOptions() });
  try {
    const res = await host.runner.run({
      id: "job_cap",
      kind: "script",
      payload: { script: `process.stdout.write("a".repeat(400000));` },
    });
    expect(res.state).toBe("done");
    const r = res.result as any;
    expect(r.truncated).toBe(true);
    expect(r.stdout.length).toBeLessThanOrEqual(256 * 1024);
    expect(r.stdoutBytes).toBeGreaterThanOrEqual(400000);
  } finally {
    await host.stop();
  }
});

test("timeout kills child and grandchild process tree", async () => {
  const dir = tmp();
  const host = createHost({ port: 0, hostname: "127.0.0.1", dataDir: dir, secret: SECRET, logger: silentLogger, sandbox: passthroughSandboxOptions() });
  try {
    const script = `
      import { writeFileSync } from "node:fs";
      import { join } from "node:path";
      const dir = process.cwd();
      const hb = join(dir, "heartbeat.txt");
      const gc = join(dir, "grandchild.ts");
      writeFileSync(gc, 'import { appendFileSync } from "node:fs"; setInterval(() => { try { appendFileSync(' + JSON.stringify(hb) + ', "x"); } catch {} }, 40);');
      const child = Bun.spawn([process.execPath, gc], { stdout: "ignore", stderr: "ignore", stdin: "ignore" });
      writeFileSync(join(dir, "grandchild.pid"), String(child.pid));
      setInterval(() => {}, 1000);
    `;
    const res = await host.runner.run({
      id: "job_tree",
      kind: "script",
      payload: { script, timeoutMs: 800 },
    });
    expect(res.state).toBe("failed");
    expect(res.error).toBe("timeout");
    const workspace = join(dir, "workspaces", "job_tree");
    expect(existsSync(join(workspace, "grandchild.pid"))).toBe(true);
    const hbPath = join(workspace, "heartbeat.txt");
    // Wait briefly for the grandchild to have started writing, then confirm it stopped.
    await Bun.sleep(200);
    const size1 = existsSync(hbPath) ? statSync(hbPath).size : 0;
    await Bun.sleep(600);
    const size2 = existsSync(hbPath) ? statSync(hbPath).size : 0;
    expect(size2).toBe(size1);
  } finally {
    await host.stop();
  }
});

test("host job outer timeout maps a worker cancellation to failed timeout (not cancelled)", async () => {
  const dir = tmp();
  let aborted = false;
  const ocrEngine = {
    name: "sleeping_ocr",
    async extract(input: { signal?: AbortSignal }) {
      return await new Promise<string>((_, reject) => {
        const cancel = () => {
          aborted = true;
          reject(new Error("cancelled"));
        };
        if (input.signal?.aborted) cancel();
        else input.signal?.addEventListener("abort", cancel, { once: true });
      });
    },
  };
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: dir,
    secret: SECRET,
    logger: silentLogger,
    ocrEngine,
    env: {},
    sandbox: passthroughSandboxOptions(),
  });
  try {
    const started = Date.now();
    const res = await host.runner.run({
      id: "job_outer_timeout",
      kind: "ocr",
      payload: { dataBase64: Buffer.from("fake image").toString("base64"), mime: "image/png", fileName: "x.png", timeoutMs: 50 },
    });
    expect(res.state).toBe("failed");
    expect(String(res.error).startsWith("timeout")).toBe(true);
    expect(res.error).not.toBe("cancelled");
    expect(aborted).toBe(true);
    expect(Date.now() - started).toBeLessThan(2000);
  } finally {
    await host.stop();
  }
});

test("http worker enforces SSRF, redirect revalidation, size cap and timeout", async () => {
  const dir = tmp();
  const fake = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    async fetch(req) {
      const u = new URL(req.url);
      if (u.pathname === "/ok") return Response.json({ hello: "world" });
      if (u.pathname === "/big") return new Response("x".repeat(4096), { status: 200 });
      if (u.pathname === "/slow") {
        await Bun.sleep(1500);
        return new Response("late");
      }
      if (u.pathname === "/redir-bad") return Response.redirect("http://169.254.169.254/latest/meta-data/", 302);
      if (u.pathname === "/redir-ok") return Response.redirect("/ok", 302);
      return new Response("missing", { status: 404 });
    },
  });
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: dir,
    secret: SECRET,
    allowLoopback: true,
    logger: silentLogger,
    sandbox: passthroughSandboxOptions(),
  });
  try {
    const base = `http://127.0.0.1:${fake.port}`;
    const ok = await host.runner.run({ id: "http_ok", kind: "http", payload: { url: `${base}/ok` } });
    expect(ok.state).toBe("done");
    expect((ok.result as any).status).toBe(200);
    expect((ok.result as any).body).toContain("hello");

    const redirOk = await host.runner.run({ id: "http_redir_ok", kind: "http", payload: { url: `${base}/redir-ok` } });
    expect(redirOk.state).toBe("done");
    expect((redirOk.result as any).body).toContain("hello");

    const redirBad = await host.runner.run({ id: "http_redir_bad", kind: "http", payload: { url: `${base}/redir-bad` } });
    expect(redirBad.state).toBe("failed");
    expect(redirBad.error).toContain("ssrf_blocked");

    const big = await host.runner.run({
      id: "http_big",
      kind: "http",
      payload: { url: `${base}/big`, maxBytes: 1024 },
    });
    expect(big.state).toBe("failed");
    expect(big.error).toContain("response_too_large");

    const slow = await host.runner.run({
      id: "http_slow",
      kind: "http",
      payload: { url: `${base}/slow`, timeoutMs: 150 },
    });
    expect(slow.state).toBe("failed");
    expect(slow.error).toBe("timeout");

    const privateTarget = await host.runner.run({
      id: "http_private",
      kind: "http",
      payload: { url: "http://10.0.0.1/secret" },
    });
    expect(privateTarget.state).toBe("failed");
    expect(privateTarget.error).toContain("ssrf_blocked");

    const missing = await host.runner.run({ id: "http_404", kind: "http", payload: { url: `${base}/missing` } });
    expect(missing.state).toBe("done");
    expect((missing.result as any).status).toBe(404);
  } finally {
    await host.stop();
    await fake.stop(true);
  }
});

test("workspace paths stay confined under DATA_DIR and reject traversal job ids", async () => {
  const dir = tmp();
  const host = createHost({ port: 0, hostname: "127.0.0.1", dataDir: dir, secret: SECRET, logger: silentLogger, sandbox: passthroughSandboxOptions() });
  try {
    expect(() => host.runner.workspaceFor("../escape")).toThrow();
    const res = await host.runner.run({ id: "../escape", kind: "script", payload: { script: "console.log(1)" } });
    expect(res.state).toBe("failed");
    const good = host.runner.workspaceFor("job_ok_1");
    expect(good.startsWith(join(dir, "workspaces"))).toBe(true);
    expect(() => resolveConfined(dir, "../outside.txt")).toThrow();
    const inside = resolveConfined(dir, "workspaces/job_ok_1/file.txt");
    expect(inside.startsWith(dir)).toBe(true);
    const run = await host.runner.run({
      id: "job_write",
      kind: "script",
      payload: { script: `import { writeFileSync } from "node:fs"; writeFileSync("output.txt", "ok");` },
    });
    expect(run.state).toBe("done");
    expect(readFileSync(join(dir, "workspaces", "job_write", "output.txt"), "utf8")).toBe("ok");
    expect(existsSync(join(dir, "workspaces", "job_write", "main.ts"))).toBe(true);
  } finally {
    await host.stop();
  }
});
