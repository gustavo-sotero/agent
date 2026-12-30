import { expect, test } from "bun:test";
import http from "node:http";
import net from "node:net";
import { startHostProxy } from "../src/host/proxy";

function listen(server: http.Server | net.Server): Promise<number> {
  return new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(0, "127.0.0.1", () => resolve((server.address() as net.AddressInfo).port));
  });
}

function request(port: number, path: string, method = "GET"): Promise<{ status: number; body: string }> {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: "127.0.0.1", port, method, path, headers: { host: "example.test" } }, (res) => {
      const chunks: Buffer[] = [];
      res.on("data", (c) => chunks.push(Buffer.from(c)));
      res.on("end", () => resolve({ status: res.statusCode ?? 0, body: Buffer.concat(chunks).toString() }));
    });
    req.on("error", reject);
    req.end();
  });
}

test("host proxy forwards allowlisted HTTP and CONNECT, enforces host and SSRF policy", async () => {
  const upstream = http.createServer((req, res) => res.end(`ok:${req.url}:${req.headers.host}`));
  const upstreamPort = await listen(upstream);
  const proxy = await startHostProxy({
    allowHosts: ["127.0.0.1"],
    allowLoopback: true,
    allowPorts: [upstreamPort],
  });
  try {
    const direct = await request(proxy.port!, `http://127.0.0.1:${upstreamPort}/hello`);
    expect(direct.status).toBe(200);
    expect(direct.body).toBe("ok:/hello:127.0.0.1:" + upstreamPort);

    const denied = await request(proxy.port!, "http://blocked.example/");
    expect(denied.status).toBe(403);

    const tunnel = await new Promise<{ status: number; body: string }>((resolve, reject) => {
      const req = http.request({
        host: "127.0.0.1",
        port: proxy.port!,
        method: "CONNECT",
        path: `127.0.0.1:${upstreamPort}`,
      });
      req.on("connect", (res, socket) => {
        if (res.statusCode !== 200) { socket.destroy(); reject(new Error(`connect ${res.statusCode}`)); return; }
        socket.write(`GET /tunnel HTTP/1.1\r\nHost: 127.0.0.1:${upstreamPort}\r\nConnection: close\r\n\r\n`);
        let data = "";
        socket.on("data", (c) => { data += c.toString(); });
        socket.on("end", () => resolve({ status: 200, body: data }));
      });
      req.on("error", reject);
      req.end();
    });
    expect(tunnel.body).toContain("ok:/tunnel:");
  } finally {
    await proxy.close();
    await new Promise<void>((resolve) => upstream.close(() => resolve()));
  }
});

test("host proxy refuses DNS answers that resolve to private addresses even when allowlisted", async () => {
  const proxy = await startHostProxy({
    allowHosts: ["public.example"],
    allowLoopback: false,
    lookup: async () => [{ address: "127.0.0.1", family: 4 }],
  });
  try {
    const res = await request(proxy.port!, "http://public.example/");
    expect(res.status).toBe(403);
  } finally {
    await proxy.close();
  }
});
