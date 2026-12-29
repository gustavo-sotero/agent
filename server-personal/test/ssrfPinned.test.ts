import { expect, test } from "bun:test";
import { createServer as createNetServer, connect as netConnect } from "node:net";
import { request as httpRequest } from "node:http";
import { SsrfError, ssrfFetch } from "../src/security/ssrf";
import { runHttpWorker } from "../src/host/workers/http";
import { deliverWebhookWithRetry } from "../src/webhooks/retry";
import { startPinnedProxy } from "../src/browser/pinnedProxy";
import { api, allowPolicy, makeTestApp, registerUser } from "./helpers/app";

function httpGetThroughProxy(proxyPort: number, targetUrl: string, hostHeader: string): Promise<{ status: number; body: string }> {
  return new Promise((resolve, reject) => {
    const req = httpRequest(
      {
        host: "127.0.0.1",
        port: proxyPort,
        method: "GET",
        path: targetUrl,
        headers: { host: hostHeader },
      },
      (res) => {
        const chunks: Buffer[] = [];
        res.on("data", (c) => chunks.push(Buffer.from(c)));
        res.on("end", () => resolve({ status: res.statusCode ?? 0, body: Buffer.concat(chunks).toString("utf8") }));
      },
    );
    req.on("error", reject);
    req.end();
  });
}

test("ssrfFetch pins the first validated IP (no DNS re-resolution), preserves Host/body, aborts, rejects mixed answers", async () => {
  let hits = 0;
  const server = Bun.serve({
    hostname: "127.0.0.1",
    port: 0,
    async fetch(req) {
      hits += 1;
      const url = new URL(req.url);
      if (url.pathname === "/slow") {
        await Bun.sleep(500);
        return new Response("late");
      }
      const body = await req.text();
      return Response.json({
        method: req.method,
        host: req.headers.get("host"),
        xTest: req.headers.get("x-test"),
        body,
      });
    },
  });
  try {
    const port = server.port as number;
    let lookups = 0;
    // First resolution returns loopback (allowed via test escape); any second resolution would
    // return a metadata IP. A correct pinned fetch resolves exactly once and connects to the IP.
    const rebindingLookup = async () => {
      lookups += 1;
      if (lookups === 1) return [{ address: "127.0.0.1", family: 4 }];
      return [{ address: "169.254.169.254", family: 4 }];
    };
    const res = await ssrfFetch(
      `http://rebind.example.test:${port}/echo?x=1`,
      { method: "POST", headers: { "content-type": "text/plain", "x-test": "yes" }, body: "hello body" },
      { allowLoopback: true, allowPorts: [port], lookup: rebindingLookup },
    );
    expect(res.status).toBe(200);
    const data = await res.json();
    expect(lookups).toBe(1);
    expect(hits).toBe(1);
    expect(data.method).toBe("POST");
    expect(data.host).toBe(`rebind.example.test:${port}`);
    expect(data.xTest).toBe("yes");
    expect(data.body).toBe("hello body");

    // Mixed answers are rejected outright (never connects to the public one either).
    const before = hits;
    await expect(
      ssrfFetch(
        `http://mixed.example.test:${port}/echo`,
        {},
        {
          allowLoopback: true,
          allowPorts: [port],
          lookup: async () => [
            { address: "127.0.0.1", family: 4 },
            { address: "10.0.0.5", family: 4 },
          ],
        },
      ),
    ).rejects.toBeInstanceOf(SsrfError);
    expect(hits).toBe(before);

    // Abort signal cancels an in-flight request.
    const ac = new AbortController();
    const started = Date.now();
    setTimeout(() => ac.abort(), 30);
    await expect(
      ssrfFetch(
        `http://rebind.example.test:${port}/slow`,
        { signal: ac.signal },
        { allowLoopback: true, allowPorts: [port], lookup: async () => [{ address: "127.0.0.1", family: 4 }] },
      ),
    ).rejects.toMatchObject({ name: "AbortError" });
    expect(Date.now() - started).toBeLessThan(400);
  } finally {
    server.stop(true);
  }
});

test("ssrfFetch returns redirects manually; runHttpWorker revalidates redirect targets and uses pinned fetch by default", async () => {
  let hits = 0;
  const server = Bun.serve({
    hostname: "127.0.0.1",
    port: 0,
    fetch(req) {
      hits += 1;
      const url = new URL(req.url);
      if (url.pathname === "/redirect-private") {
        return new Response("", { status: 302, headers: { location: "http://169.254.169.254/latest/meta-data/" } });
      }
      if (url.pathname === "/redirect-ok") {
        return new Response("", { status: 302, headers: { location: "/final" } });
      }
      if (url.pathname === "/final") return new Response("<html>final</html>", { status: 200 });
      return new Response("nope", { status: 404 });
    },
  });
  try {
    const port = server.port as number;
    const lookup = async () => [{ address: "127.0.0.1", family: 4 }];
    const ssrf = { allowLoopback: true, allowPorts: [port], lookup };

    // Redirects are not followed by ssrfFetch itself.
    const manual = await ssrfFetch(`http://rebind.example.test:${port}/redirect-private`, {}, ssrf);
    expect(manual.status).toBe(302);
    expect(manual.headers.get("location")).toContain("169.254.169.254");
    await manual.body?.cancel();

    const makeCtx = (path: string) => ({
      jobId: "job_http_ssrf",
      payload: { url: `http://rebind.example.test:${port}${path}` },
      limits: { timeoutMs: 5000, memoryMb: 128, maxResponseBytes: 1024 * 1024 },
      timeoutMs: 5000,
      signal: new AbortController().signal,
      allowLoopback: true,
      allowPorts: [port],
      lookup,
      nowMs: () => Date.now(),
    });
    const hitsBeforeBlocked = hits;
    const blocked = await runHttpWorker(makeCtx("/redirect-private"));
    expect(blocked.state).toBe("failed");
    expect(String(blocked.error)).toContain("ssrf_blocked");
    expect(hits).toBe(hitsBeforeBlocked + 1); // only the first hop hit the local server; redirect was blocked

    const ok = await runHttpWorker(makeCtx("/redirect-ok"));
    expect(ok.state).toBe("done");
    expect((ok.result as any).status).toBe(200);
    expect((ok.result as any).body).toContain("final");
    expect((ok.result as any).finalUrl).toContain(`http://rebind.example.test:${port}/final`);
    expect(hits).toBeGreaterThanOrEqual(4);
  } finally {
    server.stop(true);
  }
});

test("deliverWebhookWithRetry default fetch is SSRF-safe and retries local receiver with backoff", async () => {
  let hits = 0;
  const server = Bun.serve({
    hostname: "127.0.0.1",
    port: 0,
    fetch() {
      hits += 1;
      return new Response("outcome", { status: hits === 1 ? 503 : 200 });
    },
  });
  try {
    const port = server.port as number;
    const sleeps: number[] = [];
    const res = await deliverWebhookWithRetry(
      {
        url: `http://rebind.example.test:${port}/hook`,
        payload: { event_type: "change" },
        secret: "whsec_test",
        deliveryId: "d-default-fetch",
        maxAttempts: 4,
        ssrf: { allowLoopback: true, allowPorts: [port], lookup: async () => [{ address: "127.0.0.1", family: 4 }] },
      },
      {
        sleep: async (ms) => {
          sleeps.push(ms);
        },
      },
    );
    expect(res.ok).toBe(true);
    expect(res.attempts).toBe(2);
    expect(sleeps).toEqual([1000]);
    expect(hits).toBe(2);

    // Private DNS answer is blocked by the default fetch path without touching the server.
    const blocked = await deliverWebhookWithRetry({
      url: "https://private.example.test/hook",
      payload: {},
      maxAttempts: 2,
      ssrf: { lookup: async () => [{ address: "10.0.0.5", family: 4 }] },
    });
    expect(blocked.ok).toBe(false);
    expect(blocked.ssrfBlocked).toBe(true);
    expect(blocked.attempts).toBe(1);
  } finally {
    server.stop(true);
  }
});

test("sentinel collect default fetch uses SSRF-pinned fetch (custom lookup reaches local server)", async () => {
  let hits = 0;
  const server = Bun.serve({
    hostname: "127.0.0.1",
    port: 0,
    fetch(req) {
      const url = new URL(req.url);
      if (url.pathname === "/robots.txt") return new Response("User-agent: *\nAllow: /", { status: 200 });
      hits += 1;
      return new Response("<html><body>Sentinel pinned fetch content</body></html>", {
        status: 200,
        headers: { "content-type": "text/html" },
      });
    },
  });
  const t = makeTestApp(undefined, {
    deps: {
      lookup: async () => [{ address: "127.0.0.1", family: 4 }],
      allowLoopback: true,
      allowPorts: [server.port as number],
    },
  });
  try {
    const owner = await registerUser(t.app, "sentinel-pinned@example.test");
    await allowPolicy(t.app, owner.token);
    const created = await api(t.app, "POST", "/v1/watch-topics", owner.token, {
      name: "Pinned watch",
      objective: "security",
      sources: [{ url: `http://rebind.example.test:${server.port}/page` }],
      schedule: "60",
    });
    expect(created.status).toBe(201);
    const topicId = created.json.topic.id;
    const result = await api(t.app, "POST", `/v1/watch-topics/${topicId}/collect`, owner.token, {});
    expect(result.status).toBe(200);
    expect(result.json.result.status).toBe("ok");
    expect(hits).toBe(1);
  } finally {
    await t.stop();
    server.stop(true);
  }
});

test("browser pinned proxy connects only to the resolved pinned IP and blocks SSRF targets (HTTP + CONNECT)", async () => {
  let hits = 0;
  const target = Bun.serve({
    hostname: "127.0.0.1",
    port: 0,
    fetch(req) {
      hits += 1;
      return Response.json({ host: req.headers.get("host"), url: req.url });
    },
  });
  const targetPort = target.port as number;
  const proxy = await startPinnedProxy({
    allowLoopback: true,
    allowPorts: [targetPort],
    lookup: async () => [{ address: "127.0.0.1", family: 4 }],
  });
  const blockingProxy = await startPinnedProxy({
    lookup: async () => [{ address: "10.0.0.5", family: 4 }],
  });
  try {
    const proxied = await httpGetThroughProxy(
      proxy.port,
      `http://rebind.example.test:${targetPort}/via-proxy`,
      `rebind.example.test:${targetPort}`,
    );
    expect(proxied.status).toBe(200);
    expect(hits).toBe(1);
    const body = JSON.parse(proxied.body);
    expect(body.host).toBe(`rebind.example.test:${targetPort}`);
    expect(body.url).toContain("/via-proxy");

    const blocked = await httpGetThroughProxy(
      blockingProxy.port,
      "http://private.example.test:80/hook",
      "private.example.test",
    );
    expect(blocked.status).toBe(403);
    expect(blocked.body).toContain("ssrf_blocked");
    expect(hits).toBe(1);
  } finally {
    await proxy.close();
    await blockingProxy.close();
    target.stop(true);
  }

  // CONNECT tunnel: validates authority + connects pinned IP, then pipes bytes (TLS stays end-to-end).
  let connectHits = 0;
  const echo = createNetServer((socket) => {
    connectHits += 1;
    socket.on("data", (chunk) => socket.write(chunk));
  });
  await new Promise<void>((resolve) => echo.listen(0, "127.0.0.1", () => resolve()));
  const echoPort = (echo.address() as any).port as number;
  const connectProxy = await startPinnedProxy({
    allowLoopback: true,
    allowPorts: [echoPort],
    lookup: async () => [{ address: "127.0.0.1", family: 4 }],
  });
  const blockedConnectProxy = await startPinnedProxy({
    lookup: async () => [{ address: "10.0.0.5", family: 4 }],
  });
  try {
    const tunneled = await new Promise<string>((resolve, reject) => {
      const socket = netConnect({ host: "127.0.0.1", port: connectProxy.port });
      let stage: "headers" | "echo" = "headers";
      let buffer = "";
      const timer = setTimeout(() => reject(new Error("connect_timeout")), 3000);
      socket.on("connect", () => {
        socket.write(`CONNECT tunnel.example.test:${echoPort} HTTP/1.1\r\nHost: tunnel.example.test:${echoPort}\r\n\r\n`);
      });
      socket.on("data", (chunk) => {
        buffer += chunk.toString("utf8");
        if (stage === "headers" && buffer.includes("\r\n\r\n")) {
          stage = "echo";
          buffer = buffer.slice(buffer.indexOf("\r\n\r\n") + 4);
          socket.write("ping-through-tunnel");
        } else if (stage === "echo" && buffer.includes("ping-through-tunnel")) {
          clearTimeout(timer);
          socket.destroy();
          resolve(buffer);
        }
      });
      socket.on("error", (err) => {
        clearTimeout(timer);
        reject(err);
      });
    });
    expect(tunneled).toContain("ping-through-tunnel");
    expect(connectHits).toBe(1);

    const blocked = await new Promise<number>((resolve) => {
      const socket = netConnect({ host: "127.0.0.1", port: blockedConnectProxy.port });
      let buffer = "";
      socket.on("connect", () => {
        socket.write("CONNECT private.example.test:443 HTTP/1.1\r\nHost: private.example.test:443\r\n\r\n");
      });
      socket.on("data", (chunk) => {
        buffer += chunk.toString("utf8");
        if (buffer.includes("\r\n")) {
          socket.destroy();
          const status = Number(buffer.split(" ")[1] ?? 0);
          resolve(status);
        }
      });
      socket.on("error", () => resolve(0));
      socket.on("close", () => resolve(Number(buffer.split(" ")[1] ?? 0)));
    });
    expect(blocked).toBe(403);
    expect(connectHits).toBe(1);
  } finally {
    await connectProxy.close();
    await blockedConnectProxy.close();
    await new Promise<void>((resolve) => echo.close(() => resolve()));
  }
});
