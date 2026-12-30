import http from "node:http";
import net from "node:net";
import { promises as dnsPromises } from "node:dns";
import { existsSync, mkdirSync, rmSync } from "node:fs";
import { dirname } from "node:path";
import { assertSafeResolvedAddress, SsrfError, DEFAULT_SAFE_PORTS } from "../security/ssrf";
import { HostProxyPolicy } from "./sandbox";

export interface HostProxyOptions {
  /** Unix socket path (production). When omitted a loopback TCP listener is used (tests). */
  socketPath?: string;
  allowHosts: unknown;
  allowLoopback?: boolean;
  allowPorts?: number[];
  lookup?: (hostname: string) => Promise<{ address: string; family?: number }[]>;
}

export interface HostProxyServer {
  /** URL for guests that can reach the listener directly (loopback TCP). */
  url?: string;
  socketPath?: string;
  port?: number;
  close: () => Promise<void>;
}

const HOP_BY_HOP = new Set([
  "connection",
  "proxy-connection",
  "keep-alive",
  "proxy-authenticate",
  "proxy-authorization",
  "te",
  "trailer",
  "transfer-encoding",
  "upgrade",
]);

function normalizeHost(hostname: string): string {
  return hostname.trim().toLowerCase().replace(/^\[|\]$/g, "").replace(/\.+$/, "");
}

function isIpLiteral(host: string): boolean {
  return /^\d{1,3}(\.\d{1,3}){3}$/.test(host) || host.includes(":");
}

async function resolvePinned(host: string, opts: HostProxyOptions): Promise<string> {
  if (isIpLiteral(host)) {
    assertSafeResolvedAddress(host, { allowLoopback: opts.allowLoopback });
    return normalizeHost(host);
  }
  let addrs: { address: string; family?: number }[];
  try {
    addrs = opts.lookup
      ? await opts.lookup(host)
      : await dnsPromises.lookup(host, { all: true });
  } catch {
    throw new SsrfError("dns_lookup_failed", `Could not resolve host ${host}`);
  }
  if (!addrs || addrs.length === 0) throw new SsrfError("dns_lookup_failed", `Host ${host} has no addresses`);
  for (const addr of addrs) {
    if (!addr || typeof addr.address !== "string") throw new SsrfError("ssrf_blocked", `Host ${host} resolved to an invalid address`);
    assertSafeResolvedAddress(addr.address, { allowLoopback: opts.allowLoopback });
  }
  return normalizeHost(addrs[0].address);
}

function parseHostPort(authority: string, defaultPort: number): { host: string; port: number } | null {
  let host = "";
  let port = defaultPort;
  if (authority.startsWith("[")) {
    const end = authority.indexOf("]");
    if (end < 0) return null;
    host = authority.slice(1, end);
    const rest = authority.slice(end + 1);
    if (rest) {
      if (!rest.startsWith(":")) return null;
      port = Number(rest.slice(1));
    }
  } else {
    const idx = authority.lastIndexOf(":");
    if (idx >= 0 && authority.indexOf(":") === idx) {
      host = authority.slice(0, idx);
      port = Number(authority.slice(idx + 1));
    } else {
      host = authority;
    }
  }
  host = normalizeHost(host);
  if (!host || !Number.isInteger(port) || port < 1 || port > 65535) return null;
  return { host, port };
}

function portAllowed(port: number, opts: HostProxyOptions): boolean {
  if (DEFAULT_SAFE_PORTS.includes(port)) return true;
  return Array.isArray(opts.allowPorts) && opts.allowPorts.includes(port);
}

function sendProxyError(socket: net.Socket, status: number, reason: string): void {
  try {
    if (socket.writable) socket.end(`HTTP/1.1 ${status} ${reason}\r\nConnection: close\r\nContent-Length: 0\r\n\r\n`);
  } catch {
    // ignore
  }
}

function filterHeaders(raw: http.IncomingHttpHeaders, keepProxyAuth: boolean): http.OutgoingHttpHeaders {
  const out: http.OutgoingHttpHeaders = {};
  for (const [key, value] of Object.entries(raw)) {
    if (value === undefined) continue;
    const lower = key.toLowerCase();
    if (HOP_BY_HOP.has(lower)) continue;
    if (!keepProxyAuth && lower.startsWith("proxy-")) continue;
    out[key] = value;
  }
  return out;
}

/**
 * Host-local allowlisted HTTP proxy for sandboxed jobs. It accepts plain HTTP absolute-form
 * requests and CONNECT tunnels, enforces the per-job host allowlist, resolves DNS once on
 * the host, rejects private/loopback/metadata answers unless explicitly allowed by test
 * options, and pins the upstream socket to the validated address.
 */
export async function startHostProxy(opts: HostProxyOptions): Promise<HostProxyServer> {
  const policy = new HostProxyPolicy(opts.allowHosts);
  const sockets = new Set<net.Socket>();

  const track = <T extends net.Socket>(socket: T): T => {
    sockets.add(socket);
    socket.once("close", () => sockets.delete(socket));
    return socket;
  };

  const server = http.createServer((req, res) => {
    const rawUrl = req.url ?? "";
    let target: URL;
    try {
      target = new URL(rawUrl);
    } catch {
      res.writeHead(400, { "content-type": "text/plain" });
      res.end("bad_request");
      return;
    }
    if (target.protocol !== "http:" && target.protocol !== "https:") {
      res.writeHead(403, { "content-type": "text/plain" });
      res.end("host_not_allowlisted");
      return;
    }
    const host = normalizeHost(target.hostname);
    if (!policy.allow(host)) {
      res.writeHead(403, { "content-type": "text/plain" });
      res.end("host_not_allowlisted");
      return;
    }
    const port = target.port ? Number(target.port) : target.protocol === "https:" ? 443 : 80;
    if (!portAllowed(port, opts)) {
      res.writeHead(403, { "content-type": "text/plain" });
      res.end("port_blocked");
      return;
    }
    void (async () => {
      let pinned: string;
      try {
        pinned = await resolvePinned(host, opts);
      } catch (err) {
        const code = err instanceof SsrfError ? err.code : "proxy_failed";
        res.writeHead(403, { "content-type": "text/plain" });
        res.end(code);
        return;
      }
      const headers = filterHeaders(req.headers, false);
      headers.host = target.host;
      const upstream = http.request(
        {
          host: pinned,
          port,
          method: req.method,
          path: `${target.pathname}${target.search}`,
          headers,
          setHost: false,
        },
        (upRes) => {
          res.writeHead(upRes.statusCode ?? 502, filterHeaders(upRes.headers, false));
          upRes.pipe(res);
          upRes.on("error", () => res.destroy());
        },
      );
      upstream.on("error", () => {
        if (!res.headersSent) res.writeHead(502, { "content-type": "text/plain" });
        res.end("bad_gateway");
      });
      req.on("aborted", () => upstream.destroy());
      req.pipe(upstream);
    })();
  });

  server.on("connect", (req, clientSocket, head) => {
    track(clientSocket);
    const parsed = parseHostPort(req.url ?? "", 443);
    if (!parsed) {
      sendProxyError(clientSocket, 400, "Bad Request");
      return;
    }
    const { host, port } = parsed;
    if (!policy.allow(host)) {
      sendProxyError(clientSocket, 403, "Forbidden");
      return;
    }
    if (!portAllowed(port, opts)) {
      sendProxyError(clientSocket, 403, "Forbidden");
      return;
    }
    void (async () => {
      let pinned: string;
      try {
        pinned = await resolvePinned(host, opts);
      } catch (err) {
        const code = err instanceof SsrfError ? err.code : "proxy_failed";
        sendProxyError(clientSocket, 403, code === "dns_lookup_failed" ? "Bad Gateway" : "Forbidden");
        return;
      }
      const upstream = net.connect({ host: pinned, port });
      track(upstream);
      let responded = false;
      upstream.once("connect", () => {
        responded = true;
        try {
          clientSocket.write("HTTP/1.1 200 Connection Established\r\n\r\n");
          if (head && head.length > 0) upstream.write(head);
          upstream.pipe(clientSocket);
          clientSocket.pipe(upstream);
        } catch {
          upstream.destroy();
          clientSocket.destroy();
        }
      });
      upstream.once("error", () => {
        if (!responded) sendProxyError(clientSocket, 502, "Bad Gateway");
        else clientSocket.destroy();
      });
      clientSocket.once("error", () => upstream.destroy());
      clientSocket.once("close", () => upstream.destroy());
    })();
  });

  server.on("clientError", (_err, socket) => {
    try {
      socket.end("HTTP/1.1 400 Bad Request\r\n\r\n");
    } catch {
      // ignore
    }
  });

  const socketPath = opts.socketPath;
  if (socketPath) {
    mkdirSync(dirname(socketPath), { recursive: true });
    try {
      if (existsSync(socketPath)) rmSync(socketPath, { force: true });
    } catch {
      // best effort
    }
    await new Promise<void>((resolvePromise, rejectPromise) => {
      server.once("error", rejectPromise);
      server.listen(socketPath, () => {
        server.off("error", rejectPromise);
        resolvePromise();
      });
    });
    return {
      socketPath,
      close: () =>
        new Promise<void>((resolvePromise) => {
          for (const socket of sockets) {
            try {
              socket.destroy();
            } catch {
              // ignore
            }
          }
          server.close(() => {
            try {
              if (existsSync(socketPath)) rmSync(socketPath, { force: true });
            } catch {
              // ignore
            }
            resolvePromise();
          });
        }),
    };
  }

  await new Promise<void>((resolvePromise, rejectPromise) => {
    server.once("error", rejectPromise);
    server.listen(0, "127.0.0.1", () => {
      server.off("error", rejectPromise);
      resolvePromise();
    });
  });
  const address = server.address();
  const port = typeof address === "object" && address ? address.port : 0;
  return {
    url: `http://127.0.0.1:${port}`,
    port,
    close: () =>
      new Promise<void>((resolvePromise) => {
        for (const socket of sockets) {
          try {
            socket.destroy();
          } catch {
            // ignore
          }
        }
        server.close(() => resolvePromise());
      }),
  };
}
