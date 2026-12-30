import http from "node:http";
import https from "node:https";
import tls from "node:tls";
import { promises as dnsPromises } from "node:dns";
import type { Socket } from "node:net";
import type { IncomingMessage } from "node:http";
import {
  SsrfError,
  assertSafeHttpUrlSync,
  assertSafeResolvedAddress,
  type SsrfOptions,
} from "../security/ssrf";
import { ensureSandboxProxyBridge, sandboxProxyMode, sandboxSkipDns } from "../host/sandboxRuntime";

export interface ResolvedAddress {
  address: string;
  family?: number;
}

export type PinnedResolver = (hostname: string) => Promise<ResolvedAddress[]>;

export interface PinnedFetchOptions {
  /** DNS resolver used once per hop; connection is pinned to the validated answer. */
  resolver?: PinnedResolver;
  /** Alias for resolver (matches SsrfOptions.lookup callers). */
  lookup?: PinnedResolver;
  clock?: () => number;
  maxBytes?: number;
  maxRedirects?: number;
  timeoutMs?: number;
  allowLoopback?: boolean;
  allowPrivateNetwork?: boolean;
  allowPorts?: number[];
  /** Optional explicit host allowlist (e.g. sandboxed script network guard). */
  allowHosts?: string[];
  /** Trust the host proxy for DNS (true inside sandbox proxy mode when unset). */
  skipDns?: boolean;
  /** Test-only transport hook. */
  request?: (url: URL, options: http.RequestOptions, init: RequestInit, pinned: ResolvedAddress) => Promise<Response>;
}

export class PinnedFetchError extends Error {
  code: string;
  constructor(code: string, message: string) {
    super(`${code}: ${message}`);
    this.name = "PinnedFetchError";
    this.code = code;
  }
}

export const DEFAULT_PINNED_MAX_BYTES = 10 * 1024 * 1024;
export const DEFAULT_PINNED_MAX_REDIRECTS = 5;
export const DEFAULT_PINNED_TIMEOUT_MS = 30_000;

function normalizedHost(hostname: string): string {
  return hostname.trim().toLowerCase().replace(/^\[|\]$/g, "").replace(/\.+$/, "");
}

function isIpLiteral(host: string): boolean {
  return /^\d{1,3}(\.\d{1,3}){3}$/.test(host) || host.includes(":");
}

function isLoopbackHost(host: string): boolean {
  return host === "localhost" || host.endsWith(".localhost") || host.startsWith("127.") || host === "::1";
}

function matchesAllowHosts(host: string, allowHosts: string[] | undefined): boolean {
  if (!allowHosts || allowHosts.length === 0) return true;
  return allowHosts.some((raw) => {
    const pattern = raw.trim().toLowerCase();
    if (!pattern) return false;
    if (pattern === "*") return true;
    if (pattern.startsWith("*.")) return host.endsWith(pattern.slice(1)) && host.length > pattern.length - 1;
    return pattern === host || pattern === `${host}:*`;
  });
}

async function resolvePinnedAddress(
  url: URL,
  opts: PinnedFetchOptions,
  ssrfOpts: SsrfOptions,
): Promise<ResolvedAddress> {
  const host = normalizedHost(url.hostname);
  if (!matchesAllowHosts(host, opts.allowHosts)) {
    throw new SsrfError("host_not_allowed", `Host ${host} is not in the network allowlist`);
  }
  if (isIpLiteral(host)) {
    assertSafeResolvedAddress(host, ssrfOpts);
    return { address: host, family: host.includes(":") ? 6 : 4 };
  }
  const resolver = opts.resolver ?? opts.lookup;
  let resolved: ResolvedAddress[] | ResolvedAddress;
  try {
    resolved = resolver ? await resolver(host) : await dnsPromises.lookup(host, { all: true });
  } catch (err) {
    if (err instanceof SsrfError) throw err;
    throw new SsrfError("dns_lookup_failed", `Could not resolve host ${host}`);
  }
  const addrs: ResolvedAddress[] = Array.isArray(resolved) ? resolved : resolved ? [resolved] : [];
  if (addrs.length === 0) {
    throw new SsrfError("dns_lookup_failed", `Host ${host} has no addresses`);
  }
  // Validate all returned answers before connecting so mixed public/private answers fail closed.
  for (const addr of addrs) {
    if (!addr || typeof addr.address !== "string") {
      throw new SsrfError("ssrf_blocked", `Host ${host} resolved to an invalid address`);
    }
    assertSafeResolvedAddress(addr.address, ssrfOpts);
  }
  const first = addrs[0];
  const address = normalizedHost(first.address);
  const family = first.family ?? (address.includes(":") ? 6 : 4);
  return { address, family };
}

function normalizeHeaders(input: HeadersInit | undefined): Record<string, string> {
  const out: Record<string, string> = {};
  if (!input) return out;
  if (input instanceof Headers) {
    input.forEach((value, key) => {
      out[key] = value;
    });
    return out;
  }
  if (Array.isArray(input)) {
    for (const pair of input) {
      if (Array.isArray(pair) && typeof pair[0] === "string" && pair[1] !== undefined) {
        out[pair[0]] = String(pair[1]);
      }
    }
    return out;
  }
  for (const [key, value] of Object.entries(input as Record<string, unknown>)) {
    if (value === undefined || value === null) continue;
    if (Array.isArray(value)) out[key] = value.map(String).join(", ");
    else out[key] = String(value);
  }
  return out;
}

async function bodyToBuffer(body: RequestInit["body"] | undefined): Promise<Buffer | null> {
  if (body === undefined || body === null) return null;
  if (typeof body === "string") return Buffer.from(body, "utf8");
  if (body instanceof URLSearchParams) return Buffer.from(body.toString(), "utf8");
  if (typeof Buffer !== "undefined" && Buffer.isBuffer(body)) return body;
  if (body instanceof ArrayBuffer) return Buffer.from(body);
  if (ArrayBuffer.isView(body)) return Buffer.from(body.buffer, body.byteOffset, body.byteLength);
  if (typeof Blob !== "undefined" && body instanceof Blob) return Buffer.from(await body.arrayBuffer());
  throw new PinnedFetchError("unsupported_body", "pinnedFetch supports string, URLSearchParams, Blob and binary bodies");
}

function responseFromNode(res: IncomingMessage, body: Buffer): Response {
  const headers = new Headers();
  for (const [key, value] of Object.entries(res.headers)) {
    if (value === undefined) continue;
    if (Array.isArray(value)) {
      for (const v of value) headers.append(key, v);
    } else {
      headers.set(key, value);
    }
  }
  const status = res.statusCode ?? 0;
  if (status < 200 || status > 599) {
    throw new PinnedFetchError("invalid_response", `Unexpected HTTP status ${status}`);
  }
  const nullBody = status === 204 || status === 205 || status === 304;
  return new Response(nullBody ? null : new Uint8Array(body), {
    status,
    statusText: res.statusMessage ?? "",
    headers,
  });
}

function nodeHeaders(headers: Record<string, string>, url: URL): Record<string, string> {
  const out: Record<string, string> = {};
  for (const [key, value] of Object.entries(headers)) {
    if (key.toLowerCase() === "host") continue;
    out[key] = value;
  }
  out.host = url.host;
  return out;
}

function collectProxyResponse(res: IncomingMessage, maxBytes: number): Promise<Response> {
  return new Promise((resolvePromise, rejectPromise) => {
    const declared = Number(res.headers["content-length"] ?? "");
    if (Number.isFinite(declared) && declared > maxBytes) {
      res.destroy();
      rejectPromise(new PinnedFetchError("response_too_large", `response exceeds ${maxBytes} bytes`));
      return;
    }
    const chunks: Buffer[] = [];
    let total = 0;
    res.on("data", (chunk: Buffer | string) => {
      const buf = typeof chunk === "string" ? Buffer.from(chunk) : chunk;
      total += buf.length;
      if (total > maxBytes) {
        res.destroy();
        rejectPromise(new PinnedFetchError("response_too_large", `response exceeds ${maxBytes} bytes`));
        return;
      }
      chunks.push(Buffer.from(buf));
    });
    res.on("end", () => {
      try {
        resolvePromise(responseFromNode(res, Buffer.concat(chunks)));
      } catch (err) {
        rejectPromise(err);
      }
    });
    res.on("error", (err) => rejectPromise(err));
  });
}

async function performProxiedRequest(
  url: URL,
  opts: PinnedFetchOptions,
  init: RequestInit,
  body: Buffer | null,
  method: string,
  headers: Record<string, string>,
  signal: AbortSignal | undefined,
): Promise<Response> {
  const proxyUrl = new URL(await ensureSandboxProxyBridge());
  const proxyHost = proxyUrl.hostname;
  const proxyPort = Number(proxyUrl.port || 80);
  const requestHeaders = nodeHeaders(headers, url);
  if (body && !Object.keys(requestHeaders).some((k) => k.toLowerCase() === "content-length")) {
    requestHeaders["content-length"] = String(body.length);
  }
  const maxBytes = Math.max(1, opts.maxBytes ?? DEFAULT_PINNED_MAX_BYTES);
  const timeoutMs = Math.max(1, opts.timeoutMs ?? DEFAULT_PINNED_TIMEOUT_MS);
  const isHttps = url.protocol === "https:";
  const port = url.port ? Number(url.port) : isHttps ? 443 : 80;

  return await new Promise<Response>((resolvePromise, rejectPromise) => {
    let settled = false;
    let activeReq: http.ClientRequest | null = null;
    let activeSocket: Socket | null = null;
    const timer = setTimeout(() => {
      const timeoutError: any = new Error("timeout");
      timeoutError.name = "AbortError";
      timeoutError.code = "timeout";
      finishReject(timeoutError);
    }, timeoutMs);
    const onAbort = () => {
      const abortError: any = new Error("aborted");
      abortError.name = "AbortError";
      finishReject(abortError);
    };
    const cleanup = () => {
      clearTimeout(timer);
      if (signal) signal.removeEventListener("abort", onAbort);
    };
    const finishReject = (err: unknown) => {
      if (settled) return;
      settled = true;
      cleanup();
      try {
        activeReq?.destroy();
      } catch {
        // ignore
      }
      try {
        activeSocket?.destroy();
      } catch {
        // ignore
      }
      rejectPromise(err);
    };
    const finishResolve = (res: Response) => {
      if (settled) return;
      settled = true;
      cleanup();
      resolvePromise(res);
    };
    if (signal) {
      if (signal.aborted) {
        onAbort();
        return;
      }
      signal.addEventListener("abort", onAbort, { once: true });
    }

    const sendRequest = (socket?: Socket) => {
      const requestOptions: http.RequestOptions = socket
        ? {
            host: url.hostname,
            port,
            path: `${url.pathname}${url.search}`,
            method,
            headers: requestHeaders,
            createConnection: () => socket,
            agent: false,
          }
        : {
            host: proxyHost,
            port: proxyPort,
            path: url.toString(),
            method,
            headers: requestHeaders,
          };
      try {
        const req = http.request(requestOptions, (res) => {
          collectProxyResponse(res, maxBytes).then(finishResolve, finishReject);
        });
        activeReq = req;
        req.on("error", finishReject);
        if (body) req.write(body);
        req.end();
      } catch (err) {
        finishReject(err);
      }
    };

    if (!isHttps) {
      sendRequest();
      return;
    }

    const connectHeaders: Record<string, string> = { host: `${url.hostname}:${port}` };
    const connectReq = http.request({
      host: proxyHost,
      port: proxyPort,
      method: "CONNECT",
      path: `${url.hostname}:${port}`,
      headers: connectHeaders,
    });
    activeReq = connectReq;
    connectReq.on("error", finishReject);
    connectReq.on("connect", (res, socket, head) => {
      activeSocket = socket;
      if (res.statusCode !== 200) {
        socket.destroy();
        finishReject(new PinnedFetchError("proxy_connect_failed", `proxy CONNECT returned ${res.statusCode}`));
        return;
      }
      if (head && head.length > 0) socket.unshift(head);
      const hostForSni = normalizedHost(url.hostname);
      const secure = tls.connect({
        socket,
        servername: isIpLiteral(hostForSni) ? undefined : hostForSni,
      });
      activeSocket = secure;
      secure.once("error", finishReject);
      secure.once("secureConnect", () => {
        sendRequest(secure);
      });
    });
    connectReq.end();
  });
}

async function performPinnedRequest(
  url: URL,
  opts: PinnedFetchOptions,
  ssrfOpts: SsrfOptions,
  init: RequestInit,
  body: Buffer | null,
  method: string,
  headers: Record<string, string>,
  signal: AbortSignal | undefined,
): Promise<Response> {
  const host = normalizedHost(url.hostname);
  if (sandboxProxyMode() && !isLoopbackHost(host)) {
    if (!matchesAllowHosts(host, opts.allowHosts)) {
      throw new SsrfError("host_not_allowed", `Host ${host} is not in the network allowlist`);
    }
    return await performProxiedRequest(url, opts, init, body, method, headers, signal);
  }
  const pinned = await resolvePinnedAddress(url, opts, ssrfOpts);
  if (opts.request) {
    return opts.request(url, {}, init, pinned);
  }
  const isHttps = url.protocol === "https:";
  const transport = isHttps ? https : http;
  const port = url.port ? Number(url.port) : isHttps ? 443 : 80;
  const requestHeaders: Record<string, string> = { ...headers };
  // Host must stay the original hostname (not the pinned IP) for virtual hosts and TLS.
  for (const key of Object.keys(requestHeaders)) {
    if (key.toLowerCase() === "host") delete requestHeaders[key];
  }
  requestHeaders.host = url.host;
  if (body && !Object.keys(requestHeaders).some((k) => k.toLowerCase() === "content-length")) {
    requestHeaders["content-length"] = String(body.length);
  }
  const maxBytes = Math.max(1, opts.maxBytes ?? DEFAULT_PINNED_MAX_BYTES);
  const timeoutMs = Math.max(1, opts.timeoutMs ?? DEFAULT_PINNED_TIMEOUT_MS);
  const hostForSni = normalizedHost(url.hostname);
  const requestOptions: https.RequestOptions = {
    protocol: url.protocol,
    // Connect to the resolved, validated address; Host/SNI retain the original host.
    hostname: pinned.address,
    port,
    path: `${url.pathname}${url.search}`,
    method,
    headers: requestHeaders,
    servername: isHttps && !isIpLiteral(hostForSni) ? hostForSni : undefined,
  };

  return await new Promise<Response>((resolvePromise, rejectPromise) => {
    let settled = false;
    const finishReject = (err: unknown) => {
      if (settled) return;
      settled = true;
      cleanup();
      rejectPromise(err);
    };
    const finishResolve = (res: Response) => {
      if (settled) return;
      settled = true;
      cleanup();
      resolvePromise(res);
    };
    let req: http.ClientRequest;
    try {
      req = transport.request(requestOptions, (res) => {
        const status = res.statusCode ?? 0;
        const location = res.headers.location;
        if (
          status >= 300 &&
          status < 400 &&
          typeof location === "string" &&
          init.redirect !== "manual"
        ) {
          res.resume();
          // Resolve caller handles redirects; this branch is unreachable (see loop below).
        }
        const declared = Number(res.headers["content-length"] ?? "");
        if (Number.isFinite(declared) && declared > maxBytes) {
          res.destroy();
          finishReject(new PinnedFetchError("response_too_large", `response exceeds ${maxBytes} bytes`));
          return;
        }
        const chunks: Buffer[] = [];
        let total = 0;
        res.on("data", (chunk: Buffer | string) => {
          const buf = typeof chunk === "string" ? Buffer.from(chunk) : chunk;
          total += buf.length;
          if (total > maxBytes) {
            res.destroy();
            finishReject(new PinnedFetchError("response_too_large", `response exceeds ${maxBytes} bytes`));
            return;
          }
          chunks.push(Buffer.from(buf));
        });
        res.on("end", () => {
          try {
            finishResolve(responseFromNode(res, Buffer.concat(chunks)));
          } catch (err) {
            finishReject(err);
          }
        });
        res.on("error", (err) => finishReject(err));
      });
    } catch (err) {
      finishReject(err);
      return;
    }
    const timer = setTimeout(() => {
      try {
        req.destroy();
      } catch {
        // ignore
      }
      const timeoutError: any = new Error("timeout");
      timeoutError.name = "AbortError";
      timeoutError.code = "timeout";
      finishReject(timeoutError);
    }, timeoutMs);
    const onAbort = () => {
      try {
        req.destroy();
      } catch {
        // ignore
      }
      const abortError: any = new Error("aborted");
      abortError.name = "AbortError";
      finishReject(abortError);
    };
    const cleanup = () => {
      clearTimeout(timer);
      if (signal) signal.removeEventListener("abort", onAbort);
    };
    if (signal) {
      if (signal.aborted) {
        onAbort();
        return;
      }
      signal.addEventListener("abort", onAbort, { once: true });
    }
    req.on("error", (err) => finishReject(err));
    if (body) req.write(body);
    req.end();
  });
}

/**
 * `fetch` replacement that resolves DNS once per hop, validates every resolved IP against the
 * SSRF guard, pins the socket connection to the validated IP, revalidates each redirect target,
 * and caps redirects, time, and response bytes.
 */
export async function pinnedFetch(
  input: string | URL,
  init: RequestInit = {},
  options: PinnedFetchOptions = {},
): Promise<Response> {
  const maxRedirects = Math.max(0, Math.trunc(options.maxRedirects ?? DEFAULT_PINNED_MAX_REDIRECTS));
  const maxBytes = Math.max(1, Math.trunc(options.maxBytes ?? DEFAULT_PINNED_MAX_BYTES));
  const skipDns = options.skipDns ?? sandboxSkipDns();
  const ssrfOpts: SsrfOptions = {
    allowLoopback: options.allowLoopback,
    allowPrivateNetwork: options.allowPrivateNetwork,
    allowPorts: options.allowPorts,
    skipDns,
  };
  let current: URL;
  try {
    current = assertSafeHttpUrlSync(input, ssrfOpts);
  } catch (err) {
    throw err;
  }
  let method = (init.method ?? "GET").toUpperCase();
  let body = await bodyToBuffer(init.body);
  let headers = normalizeHeaders(init.headers);
  const signal = init.signal ?? undefined;

  for (let hop = 0; hop <= maxRedirects; hop++) {
    const url = new URL(current.toString());
    const response = await performPinnedRequest(url, { ...options, maxBytes }, ssrfOpts, init, body, method, headers, signal);
    if (init.redirect === "manual" || response.status < 300 || response.status >= 400) {
      return response;
    }
    const location = response.headers.get("location");
    if (!location) return response;
    try {
      await response.body?.cancel();
    } catch {
      // ignore body cleanup failure
    }
    if (hop >= maxRedirects) {
      throw new PinnedFetchError("too_many_redirects", `redirect limit (${maxRedirects}) exceeded`);
    }
    let next: URL;
    try {
      next = new URL(location, url);
    } catch {
      throw new SsrfError("invalid_redirect", "Redirect location is invalid");
    }
    // Revalidate scheme, host, port and resolved IPs for every redirect target.
    next = assertSafeHttpUrlSync(next, ssrfOpts);
    if (response.status === 303 || ((response.status === 301 || response.status === 302) && method === "POST")) {
      method = "GET";
      body = null;
      delete headers["content-type"];
      delete headers["Content-Type"];
      delete headers["content-length"];
      delete headers["Content-Length"];
    } else if (url.origin !== next.origin) {
      delete headers.authorization;
      delete headers.Authorization;
    }
    current = next;
  }
  throw new PinnedFetchError("too_many_redirects", `redirect limit (${maxRedirects}) exceeded`);
}

export default pinnedFetch;
