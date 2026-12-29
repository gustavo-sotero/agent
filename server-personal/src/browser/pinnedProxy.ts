import { createServer, request as httpRequest, type Server } from "node:http";
import { request as httpsRequest } from "node:https";
import { connect as netConnect, type Socket } from "node:net";
import { pinnedLookup, resolveSafeHttpTarget, SsrfError, type SsrfOptions } from "../security/ssrf";

/**
 * Local loopback HTTP/CONNECT proxy that pins every browser connection to the address
 * validated by the SSRF guard. Chromium cannot be told to use a per-request pinned IP via
 * CDP, so the browser is launched with `--proxy-server=http://127.0.0.1:<port>` (and loopback
 * proxying forced on); the proxy resolves+validates once and connects only to that pinned
 * address. TLS remains end-to-end (CONNECT tunnel), so Chromium still validates the origin
 * certificate against the requested hostname/SNI.
 */
export interface PinnedProxyOptions extends SsrfOptions {
  /** Per-connection timeout for resolving/connecting (not the tunnel lifetime). */
  connectTimeoutMs?: number;
}

export interface PinnedProxy {
  url: string;
  port: number;
  close(): Promise<void>;
}

export async function startPinnedProxy(opts: PinnedProxyOptions = {}): Promise<PinnedProxy> {
  const sockets = new Set<Socket>();
  const track = (socket: Socket) => {
    sockets.add(socket);
    socket.once("close", () => sockets.delete(socket));
    socket.on("error", () => {
      try {
        socket.destroy();
      } catch {
        // ignore
      }
    });
  };

  const server: Server = createServer();
  server.on("request", (req, res) => {
    void (async () => {
      try {
        const rawTarget = req.url ?? "";
        let targetUrl: URL;
        try {
          targetUrl = new URL(rawTarget);
        } catch {
          res.writeHead(400, { "content-type": "text/plain" });
          res.end("bad_request");
          return;
        }
        if (targetUrl.protocol !== "http:" && targetUrl.protocol !== "https:") {
          throw new SsrfError("invalid_scheme", `Blocked URL scheme ${targetUrl.protocol}`);
        }
        const target = await resolveSafeHttpTarget(targetUrl.toString(), opts);
        const isHttps = target.url.protocol === "https:";
        const port = target.url.port === "" ? (isHttps ? 443 : 80) : Number(target.url.port);
        const upstreamHeaders: Record<string, string | string[] | undefined> = { ...req.headers };
        // Preserve the original host header (never the pinned IP).
        upstreamHeaders.host = target.url.host;
        delete upstreamHeaders["proxy-connection"];
        delete upstreamHeaders["proxy-authorization"];
        delete upstreamHeaders.connection;
        delete upstreamHeaders["keep-alive"];
        const requestOptions: any = {
          method: req.method,
          hostname: target.host,
          host: target.host,
          port,
          path: `${target.url.pathname || "/"}${target.url.search}`,
          headers: upstreamHeaders,
          setHost: false,
          agent: false,
          lookup: pinnedLookup(target.pinned),
        };
        if (isHttps) {
          requestOptions.rejectUnauthorized = true;
          requestOptions.servername = target.host;
        }
        const upstream = (isHttps ? httpsRequest : httpRequest)(requestOptions, (upRes) => {
          res.writeHead(upRes.statusCode ?? 502, upRes.headers);
          upRes.pipe(res);
        });
        track(upstream as unknown as Socket);
        upstream.on("error", () => {
          if (!res.headersSent) res.writeHead(502, { "content-type": "text/plain" });
          try {
            res.end("bad_gateway");
          } catch {
            // ignore
          }
        });
        req.on("error", () => {
          try {
            upstream.destroy();
          } catch {
            // ignore
          }
        });
        req.pipe(upstream);
      } catch (err) {
        const blocked = err instanceof SsrfError;
        if (!res.headersSent) {
          res.writeHead(blocked ? 403 : 502, { "content-type": "text/plain" });
        }
        try {
          res.end(blocked ? "ssrf_blocked" : "proxy_error");
        } catch {
          // ignore
        }
      }
    })();
  });

  server.on("connect", (req, clientSocket, head) => {
    const downstream = clientSocket as Socket;
    track(downstream);
    void (async () => {
      try {
        const authority = String(req.url ?? "");
        if (!authority) throw new SsrfError("invalid_url", "CONNECT target is missing");
        const target = await resolveSafeHttpTarget(`https://${authority}/`, opts);
        const port = target.url.port === "" ? 443 : Number(target.url.port);
        const upstream = netConnect({ host: target.pinned.address, port, family: target.pinned.family });
        track(upstream);
        let connected = false;
        const timer = setTimeout(() => {
          if (!connected) {
            try {
              downstream.destroy();
            } catch {
              // ignore
            }
            try {
              upstream.destroy();
            } catch {
              // ignore
            }
          }
        }, Math.max(1, opts.connectTimeoutMs ?? 10_000));
        timer.unref?.();
        upstream.once("connect", () => {
          connected = true;
          clearTimeout(timer);
          if (!downstream.destroyed) {
            downstream.write("HTTP/1.1 200 Connection Established\r\n\r\n");
            if (head && head.length > 0) upstream.write(head);
            upstream.pipe(downstream);
            downstream.pipe(upstream);
          }
        });
        upstream.on("error", () => {
          clearTimeout(timer);
          if (!connected) {
            try {
              downstream.write("HTTP/1.1 502 Bad Gateway\r\n\r\n");
            } catch {
              // ignore
            }
          }
          try {
            downstream.destroy();
          } catch {
            // ignore
          }
        });
        downstream.on("error", () => {
          clearTimeout(timer);
          try {
            upstream.destroy();
          } catch {
            // ignore
          }
        });
      } catch (err) {
        const blocked = err instanceof SsrfError;
        try {
          downstream.end(blocked ? "HTTP/1.1 403 Forbidden\r\n\r\n" : "HTTP/1.1 502 Bad Gateway\r\n\r\n");
        } catch {
          // ignore
        }
        try {
          downstream.destroy();
        } catch {
          // ignore
        }
      }
    })();
  });

  server.on("clientError", (_err, socket) => {
    try {
      socket.destroy();
    } catch {
      // ignore
    }
  });

  await new Promise<void>((resolve, reject) => {
    const onError = (err: Error) => reject(err);
    server.once("error", onError);
    server.listen(0, "127.0.0.1", () => {
      server.off("error", onError);
      resolve();
    });
  });
  const address = server.address();
  if (!address || typeof address === "string") {
    await new Promise<void>((resolve) => server.close(() => resolve()));
    throw new Error("pinned_proxy_listen_failed");
  }
  const port = address.port;
  return {
    url: `http://127.0.0.1:${port}`,
    port,
    close: async () => {
      for (const socket of sockets) {
        try {
          socket.destroy();
        } catch {
          // ignore
        }
      }
      sockets.clear();
      await new Promise<void>((resolve) => server.close(() => resolve()));
    },
  };
}
