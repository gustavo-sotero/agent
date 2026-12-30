import { expect, test } from "bun:test";
import { InternalClient } from "../src/jobs/internalClient";
import { SsrfError } from "../src/security/ssrf";

const SECRET = "host-internal-secret-0123456789abcdef";

test("InternalClient defaults outbound fetch to pinnedFetch for loopback internal host (health and run)", async () => {
  const seen: { method: string; path: string; signed: boolean }[] = [];
  const server = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    async fetch(req) {
      const url = new URL(req.url);
      seen.push({
        method: req.method,
        path: url.pathname,
        signed: Boolean(req.headers.get("x-agent-signature")),
      });
      if (req.method === "GET" && url.pathname === "/health") {
        return Response.json({ status: "ok", service: "agent-host", ok: true });
      }
      if (req.method === "POST" && url.pathname === "/internal/run") {
        return Response.json({ ok: true, state: "done", kind: "index", result: { vectors: [[1, 0]], engine: "local" } });
      }
      return Response.json({ error: { code: "not_found", message: "not found" } }, { status: 404 });
    },
  });
  try {
    const client = new InternalClient({ baseUrl: `http://127.0.0.1:${server.port}`, secret: SECRET });
    const health = await client.health();
    expect(health.status).toBe("ok");
    const job = await client.runJob({ id: "job_1", kind: "index", payload: { texts: ["alpha"] } });
    expect(job.state).toBe("done");
    expect(job.result).toEqual({ vectors: [[1, 0]], engine: "local" });
    expect(seen).toEqual([
      { method: "GET", path: "/health", signed: false },
      { method: "POST", path: "/internal/run", signed: true },
    ]);
  } finally {
    await server.stop(true);
  }
});

test("InternalClient fails closed on private non-loopback internal host literals and private DNS answers", async () => {
  const privateLiteral = new InternalClient({ baseUrl: "http://10.0.0.5:8081", secret: SECRET });
  await expect(privateLiteral.health()).rejects.toThrow(SsrfError);
  const metadataLiteral = new InternalClient({ baseUrl: "http://169.254.169.254:8081", secret: SECRET });
  await expect(metadataLiteral.health()).rejects.toThrow(SsrfError);

  const privateResolved = new InternalClient({
    baseUrl: "http://internal.test:8081",
    secret: SECRET,
    lookup: async () => [{ address: "10.0.0.9", family: 4 }],
  });
  await expect(privateResolved.health()).rejects.toThrow(SsrfError);
});

test("InternalClient supports injected lookup/resolver options and keeps injected fetchImpl behavior unchanged", async () => {
  const server = Bun.serve({
    port: 0,
    hostname: "127.0.0.1",
    fetch(req) {
      const url = new URL(req.url);
      if (url.pathname === "/health") return Response.json({ status: "ok", service: "agent-host" });
      return new Response("missing", { status: 404 });
    },
  });
  try {
    let lookedUp = "";
    const client = new InternalClient({
      baseUrl: `http://pinned-internal.test:${server.port}`,
      secret: SECRET,
      allowLoopback: true,
      lookup: async (host) => {
        lookedUp = host;
        return [{ address: "127.0.0.1", family: 4 }];
      },
    });
    const health = await client.health();
    expect(health.status).toBe("ok");
    expect(lookedUp).toBe("pinned-internal.test");
  } finally {
    await server.stop(true);
  }

  let fetchCalls = 0;
  const injected = new InternalClient({
    baseUrl: "http://10.0.0.5:8081",
    secret: SECRET,
    fetchImpl: (async () => {
      fetchCalls += 1;
      return Response.json({ status: "ok", service: "agent-host" });
    }) as unknown as typeof fetch,
  });
  const health = await injected.health();
  expect(health.status).toBe("ok");
  expect(fetchCalls).toBe(1);
});
