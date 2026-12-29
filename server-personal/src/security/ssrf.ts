import { promises as dnsPromises } from "node:dns";
import * as http from "node:http";
import * as https from "node:https";

export class SsrfError extends Error {
  code: string;
  constructor(code: string, message: string) {
    super(message);
    this.name = "SsrfError";
    this.code = code;
  }
}

export interface SsrfOptions {
  /** Test-only escape hatch: allow loopback targets (fake local HTTP servers). Private
   * ranges, link-local/metadata and other non-loopback local networks stay blocked. */
  allowLoopback?: boolean;
  /** Additional allowed ports beyond 80/443 (must be explicit). */
  allowPorts?: number[];
  /** Inject a DNS lookup for tests; defaults to node:dns promises lookup. */
  lookup?: (hostname: string) => Promise<{ address: string; family?: number }[]>;
}

export const DEFAULT_SAFE_PORTS = [80, 443];

function parseIpv4(host: string): number[] | null {
  if (!/^\d{1,3}(\.\d{1,3}){3}$/.test(host)) return null;
  const parts = host.split(".").map((p) => Number(p));
  if (parts.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return null;
  return parts;
}

function ipv4ToInt(parts: number[]): number {
  return ((parts[0] << 24) | (parts[1] << 16) | (parts[2] << 8) | parts[3]) >>> 0;
}

const BLOCKED_V4_RANGES: [string, number][] = [
  ["0.0.0.0", 8],
  ["10.0.0.0", 8],
  ["100.64.0.0", 10],
  ["127.0.0.0", 8],
  ["169.254.0.0", 16],
  ["172.16.0.0", 12],
  ["192.0.0.0", 24],
  ["192.0.2.0", 24],
  ["192.88.99.0", 24],
  ["192.168.0.0", 16],
  ["198.18.0.0", 15],
  ["198.51.100.0", 24],
  ["203.0.113.0", 24],
  ["224.0.0.0", 4],
  ["240.0.0.0", 4],
];

function v4InRange(ip: number, base: string, bits: number): boolean {
  const baseInt = ipv4ToInt(base.split(".").map(Number));
  const mask = bits === 0 ? 0 : (0xffffffff << (32 - bits)) >>> 0;
  return (ip & mask) === (baseInt & mask);
}

function isLoopbackIpv4(host: string): boolean {
  const parts = parseIpv4(host);
  return Boolean(parts && parts[0] === 127);
}

function isPrivateIpv4(host: string): boolean {
  const parts = parseIpv4(host);
  if (!parts) return false;
  if (parts[0] === 127) return true;
  const ip = ipv4ToInt(parts);
  return BLOCKED_V4_RANGES.some(([base, bits]) => v4InRange(ip, base, bits));
}

function stripBrackets(host: string): string {
  return host.startsWith("[") && host.endsWith("]") ? host.slice(1, -1) : host;
}

function normalizeHost(hostname: string): string {
  return stripBrackets(hostname.trim().toLowerCase()).replace(/\.+$/, "");
}

function isIpv6(host: string): boolean {
  return host.includes(":");
}

function parseIpv6(host: string): Uint8Array | null {
  let h = host.toLowerCase().split("%")[0];
  if (!h.includes(":")) return null;
  let tailV4: number[] | null = null;
  if (h.includes(".")) {
    const idx = h.lastIndexOf(":");
    if (idx < 0) return null;
    tailV4 = parseIpv4(h.slice(idx + 1));
    if (!tailV4) return null;
    h = h.slice(0, idx) + ":" + ((tailV4[0] << 8) | tailV4[1]).toString(16) + ":" + ((tailV4[2] << 8) | tailV4[3]).toString(16);
  }
  const halves = h.split("::");
  if (halves.length > 2) return null;
  const parseGroups = (part: string): number[] | null => {
    if (part === "") return [];
    const groups = part.split(":");
    const out: number[] = [];
    for (const g of groups) {
      if (!/^[0-9a-f]{1,4}$/.test(g)) return null;
      out.push(parseInt(g, 16));
    }
    return out;
  };
  const left = parseGroups(halves[0]);
  if (!left) return null;
  let groups: number[];
  if (halves.length === 2) {
    const right = parseGroups(halves[1]);
    if (!right) return null;
    if (left.length + right.length >= 8) return null;
    groups = [...left, ...new Array(8 - left.length - right.length).fill(0), ...right];
  } else {
    if (left.length !== 8) return null;
    groups = left;
  }
  const bytes = new Uint8Array(16);
  for (let i = 0; i < 8; i++) {
    bytes[i * 2] = (groups[i] >> 8) & 0xff;
    bytes[i * 2 + 1] = groups[i] & 0xff;
  }
  return bytes;
}

function embeddedV4Private(bytes: Uint8Array, offset: number): boolean {
  return isPrivateIpv4(`${bytes[offset]}.${bytes[offset + 1]}.${bytes[offset + 2]}.${bytes[offset + 3]}`);
}

function isLoopbackIpv6(host: string): boolean {
  const b = parseIpv6(host);
  if (!b) return false;
  for (let i = 0; i < 15; i++) if (b[i] !== 0) return false;
  return b[15] === 1;
}

function isPrivateIpv6(host: string): boolean {
  const b = parseIpv6(host);
  if (!b) return true; // fail closed on malformed IPv6 literals
  const zeroPrefix = (n: number) => {
    for (let i = 0; i < n; i++) if (b[i] !== 0) return false;
    return true;
  };
  // ::/128 unspecified and ::1 loopback
  if (zeroPrefix(15) && (b[15] === 0 || b[15] === 1)) return true;
  // IPv4-mapped ::ffff:0:0/96 (dotted or hex canonical form)
  if (zeroPrefix(10) && b[10] === 0xff && b[11] === 0xff) return embeddedV4Private(b, 12);
  // IPv4-compatible ::/96 (deprecated, includes ::7f00:1)
  if (zeroPrefix(12)) return true;
  // NAT64 64:ff9b::/96
  if (b[0] === 0x00 && b[1] === 0x64 && b[2] === 0xff && b[3] === 0x9b) return true;
  // 6to4 2002::/16 with embedded IPv4 bytes[2..5]
  if (b[0] === 0x20 && b[1] === 0x02) return embeddedV4Private(b, 2);
  // Teredo 2001:0000::/32
  if (b[0] === 0x20 && b[1] === 0x01 && b[2] === 0x00 && b[3] === 0x00) return true;
  // Documentation 2001:db8::/32
  if (b[0] === 0x20 && b[1] === 0x01 && b[2] === 0x0d && b[3] === 0xb8) return true;
  // Link-local fe80::/10 and site-local fec0::/10 (deprecated)
  if (b[0] === 0xfe && (b[1] & 0xc0) === 0x80) return true;
  if (b[0] === 0xfe && (b[1] & 0xc0) === 0xc0) return true;
  // Unique local fc00::/7
  if ((b[0] & 0xfe) === 0xfc) return true;
  // Multicast ff00::/8
  if (b[0] === 0xff) return true;
  return false;
}

function isLocalHostname(host: string): boolean {
  return (
    host === "localhost" ||
    host.endsWith(".localhost") ||
    host === "metadata" ||
    host === "metadata.google.internal" ||
    host === "instance-data" ||
    host === "instance-data.ec2.internal"
  );
}

/**
 * Synchronous literal-IP/host check. Rejects non-http(s) schemes, credentials in URL,
 * loopback/private/link-local/metadata hosts and odd numeric host forms.
 */
export function assertSafeHttpUrlSync(raw: string | URL, opts: SsrfOptions = {}): URL {
  let url: URL;
  try {
    url = raw instanceof URL ? new URL(raw.toString()) : new URL(raw);
  } catch {
    throw new SsrfError("invalid_url", "URL is invalid");
  }
  if (url.protocol !== "http:" && url.protocol !== "https:") {
    throw new SsrfError("invalid_scheme", `Blocked URL scheme ${url.protocol.replace(":", "")}`);
  }
  if (url.username || url.password) {
    throw new SsrfError("credentials_blocked", "URLs with credentials are not allowed");
  }
  const host = normalizeHost(url.hostname);
  if (!host) throw new SsrfError("invalid_host", "URL host is missing");
  const isLoopbackHost =
    host === "localhost" || host.endsWith(".localhost") || isLoopbackIpv4(host) || isLoopbackIpv6(host);
  const port = url.port === "" ? (url.protocol === "https:" ? 443 : 80) : Number(url.port);
  const allowedPorts = [...DEFAULT_SAFE_PORTS, ...(opts.allowPorts ?? [])];
  if (!(opts.allowLoopback && isLoopbackHost) && !allowedPorts.includes(port)) {
    throw new SsrfError("port_blocked", `Blocked URL port ${url.port || port}; only ports 80 and 443 are allowed`);
  }

  if (isLocalHostname(host)) {
    if (opts.allowLoopback && (host === "localhost" || host.endsWith(".localhost"))) return url;
    throw new SsrfError("ssrf_blocked", `Blocked local host ${host}`);
  }

  const v4 = parseIpv4(host);
  if (v4) {
    if (opts.allowLoopback && isLoopbackIpv4(host)) return url;
    if (isPrivateIpv4(host)) throw new SsrfError("ssrf_blocked", `Blocked private IP ${host}`);
    return url;
  }

  if (isIpv6(host)) {
    if (opts.allowLoopback && isLoopbackIpv6(host)) return url;
    if (isPrivateIpv6(host)) throw new SsrfError("ssrf_blocked", `Blocked private IPv6 ${host}`);
    return url;
  }

  // Numeric-looking hostnames that the URL parser did not canonicalize (octal/hex/decimal).
  if (/^[0-9]+$/.test(host) || /^0x[0-9a-f]+$/i.test(host) || /^[0-9a-fx.]+$/i.test(host) && /[0-9]/.test(host) && !/[g-z]/i.test(host)) {
    throw new SsrfError("ssrf_blocked", `Blocked numeric host ${host}`);
  }
  return url;
}

function literalHost(host: string): boolean {
  return Boolean(parseIpv4(host)) || isIpv6(host);
}

function familyOf(address: string): 4 | 6 {
  return address.includes(":") ? 6 : 4;
}

export interface ResolvedSafeTarget {
  url: URL;
  host: string;
  addresses: { address: string; family: 4 | 6 }[];
  pinned: { address: string; family: 4 | 6 };
}

/**
 * Validates URL + resolves DNS exactly once and returns the validated addresses plus the
 * address callers must pin the connection to. All resolved answers must be allowed; a single
 * private answer rejects the host. Callers must never re-resolve through the OS afterwards
 * (DNS rebinding TOCTOU).
 */
export async function resolveSafeHttpTarget(raw: string | URL, opts: SsrfOptions = {}): Promise<ResolvedSafeTarget> {
  const url = assertSafeHttpUrlSync(raw, opts);
  const host = normalizeHost(url.hostname);
  if (literalHost(host)) {
    const address = host;
    const pinned = { address, family: familyOf(address) };
    return { url, host, addresses: [pinned], pinned };
  }
  if (isLocalHostname(host)) {
    if (opts.lookup) {
      let addrs: { address: string; family?: number }[];
      try {
        addrs = await opts.lookup(host);
      } catch {
        throw new SsrfError("dns_lookup_failed", `Could not resolve host ${host}`);
      }
      if (!addrs || addrs.length === 0) throw new SsrfError("dns_lookup_failed", `Host ${host} has no addresses`);
      const validated = addrs.map((a) => ({ address: normalizeHost(a.address), family: familyOf(normalizeHost(a.address)) }));
      for (const a of validated) assertSafeResolvedAddress(a.address, opts);
      return { url, host, addresses: validated, pinned: validated[0] };
    }
    // Local hostnames are only allowed with allowLoopback and pin to loopback without DNS.
    const pinned = { address: "127.0.0.1", family: 4 as const };
    return { url, host, addresses: [pinned], pinned };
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
  const validated: { address: string; family: 4 | 6 }[] = [];
  for (const addr of addrs) {
    const ip = normalizeHost(addr.address);
    if (parseIpv4(ip)) {
      if (opts.allowLoopback && isLoopbackIpv4(ip)) {
        validated.push({ address: ip, family: 4 });
        continue;
      }
      if (isPrivateIpv4(ip)) throw new SsrfError("ssrf_blocked", `Host ${host} resolves to private IP ${ip}`);
      validated.push({ address: ip, family: 4 });
    } else if (isIpv6(ip)) {
      if (opts.allowLoopback && isLoopbackIpv6(ip)) {
        validated.push({ address: ip, family: 6 });
        continue;
      }
      if (isPrivateIpv6(ip)) throw new SsrfError("ssrf_blocked", `Host ${host} resolves to private IPv6 ${ip}`);
      validated.push({ address: ip, family: 6 });
    } else {
      throw new SsrfError("ssrf_blocked", `Host ${host} resolved to invalid address`);
    }
  }
  return { url, host, addresses: validated, pinned: validated[0] };
}

/**
 * Full SSRF guard: literal checks plus DNS resolution (all answers must be public) to
 * prevent DNS-rebinding style hostnames resolving to private layers.
 */
export async function assertSafeHttpUrl(raw: string | URL, opts: SsrfOptions = {}): Promise<URL> {
  const resolved = await resolveSafeHttpTarget(raw, opts);
  return resolved.url;
}

export interface PinnedFetchOptions extends SsrfOptions {
  /** Abort the request after this many milliseconds (combined with init.signal). */
  timeoutMs?: number;
}

function abortError(): Error {
  const err = new Error("aborted");
  err.name = "AbortError";
  return err;
}

function normalizeBody(body: BodyInit | null | undefined): Buffer | undefined {
  if (body === undefined || body === null) return undefined;
  if (typeof body === "string") return Buffer.from(body, "utf8");
  if (body instanceof URLSearchParams) return Buffer.from(body.toString(), "utf8");
  if (body instanceof Uint8Array) return Buffer.from(body);
  if (body instanceof ArrayBuffer) return Buffer.from(body);
  if (ArrayBuffer.isView(body)) return Buffer.from(body.buffer, body.byteOffset, body.byteLength);
  throw new TypeError("ssrfFetch does not support streamed request bodies");
}

export function pinnedLookup(pinned: { address: string; family: 4 | 6 }) {
  return function lookup(hostname: string, options: any, callback?: any): void {
    let opts = options;
    let cb = callback;
    if (typeof opts === "function") {
      cb = opts;
      opts = {};
    }
    if (typeof cb !== "function") return;
    if (opts && opts.all) {
      // Node's autoSelectFamily / Bun 1.4.5 pass all=true and expect an array of addresses.
      cb(null, [{ address: pinned.address, family: pinned.family }]);
    } else {
      cb(null, pinned.address, pinned.family);
    }
  };
}

/**
 * SSRF-safe fetch: validates URL + DNS once, then connects only to the pinned validated IP
 * using node:http/https with a custom lookup. It preserves the original Host header, TLS SNI
 * and certificate validation, returns a real Response with a web ReadableStream, honors
 * timeout/abort signals and never follows redirects (callers revalidate each Location).
 */
export async function ssrfFetch(
  input: string | URL | Request,
  init: RequestInit = {},
  opts: PinnedFetchOptions = {},
): Promise<Response> {
  const rawUrl = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url;
  const target = await resolveSafeHttpTarget(rawUrl, opts);
  const url = target.url;
  const method = String(init.method ?? (input instanceof Request ? input.method : "GET")).toUpperCase();
  const headers = new Headers(input instanceof Request ? input.headers : undefined);
  if (init.headers) {
    new Headers(init.headers).forEach((value, key) => headers.set(key, value));
  }
  headers.delete("host");
  const bodyBuffer = normalizeBody(init.body);
  const headerRecord: Record<string, string> = {};
  headers.forEach((value, key) => {
    headerRecord[key] = value;
  });
  headerRecord.host = url.host;
  if (bodyBuffer) headerRecord["content-length"] = String(bodyBuffer.byteLength);

  const isHttps = url.protocol === "https:";
  let connectHost = stripBrackets(url.hostname);
  if (target.host && !literalHost(target.host)) connectHost = target.host;
  const port = url.port === "" ? (isHttps ? 443 : 80) : Number(url.port);
  const path = `${url.pathname || "/"}${url.search}`;

  const controller = new AbortController();
  let timedOut = false;
  const externalSignal = init.signal ?? (input instanceof Request ? input.signal : undefined);
  const onAbort = () => {
    if (!controller.signal.aborted) controller.abort(externalSignal?.reason ?? abortError());
  };
  if (externalSignal) {
    if (externalSignal.aborted) onAbort();
    else externalSignal.addEventListener("abort", onAbort, { once: true });
  }
  let timer: ReturnType<typeof setTimeout> | null = null;
  const timeoutMs = opts.timeoutMs ?? (init as any).timeoutMs;
  if (typeof timeoutMs === "number" && Number.isFinite(timeoutMs) && timeoutMs > 0) {
    timer = setTimeout(() => {
      timedOut = true;
      if (!controller.signal.aborted) controller.abort(abortError());
    }, timeoutMs);
  }
  const cleanup = () => {
    if (timer) clearTimeout(timer);
    externalSignal?.removeEventListener("abort", onAbort);
  };

  return await new Promise<Response>((resolve, reject) => {
    let settled = false;
    let activeRes: http.IncomingMessage | null = null;
    const finishReject = (err: Error) => {
      if (settled) return;
      settled = true;
      cleanup();
      reject(err);
    };
    const requestOptions: any = {
      method,
      hostname: connectHost,
      host: connectHost,
      port,
      path,
      headers: headerRecord,
      setHost: false,
      agent: false,
      lookup: pinnedLookup(target.pinned),
    };
    if (isHttps) {
      // Certificate validation stays enabled; check identity/SNI against the original host.
      requestOptions.rejectUnauthorized = true;
      if (!literalHost(target.host)) requestOptions.servername = target.host;
    }
    let req: http.ClientRequest;
    const transport = isHttps ? https : http;
    try {
      req = transport.request(requestOptions, (res) => {
        activeRes = res;
        res.once("end", cleanup);
        res.once("close", cleanup);
        res.once("error", cleanup);
        const status = res.statusCode ?? 200;
        const responseHeaders = new Headers();
        for (let i = 0; i < res.rawHeaders.length; i += 2) {
          const name = res.rawHeaders[i];
          const value = res.rawHeaders[i + 1];
          if (name && value !== undefined) {
            try {
              responseHeaders.append(name, value);
            } catch {
              // skip invalid header names
            }
          }
        }
        let responseBody: ReadableStream<Uint8Array> | null = null;
        if (method === "HEAD" || status === 204 || status === 205 || status === 304) {
          res.resume();
        } else {
          responseBody = new ReadableStream<Uint8Array>({
            start(streamController) {
              res.on("data", (chunk: Buffer | Uint8Array) => {
                try {
                  streamController.enqueue(chunk instanceof Uint8Array ? new Uint8Array(chunk) : new Uint8Array(Buffer.from(chunk)));
                } catch {
                  // stream already closed/cancelled
                }
              });
              res.on("end", () => {
                try {
                  streamController.close();
                } catch {
                  // ignore
                }
              });
              res.on("error", (err: Error) => {
                try {
                  streamController.error(err);
                } catch {
                  // ignore
                }
              });
              res.on("aborted", () => {
                try {
                  streamController.error(new Error("response_aborted"));
                } catch {
                  // ignore
                }
              });
            },
            cancel() {
              res.destroy();
            },
          });
        }
        if (settled) {
          res.destroy();
          return;
        }
        settled = true;
        try {
          resolve(
            new Response(responseBody, {
              status,
              statusText: res.statusMessage ?? "",
              headers: responseHeaders,
            }),
          );
        } catch (err) {
          res.destroy();
          reject(err instanceof Error ? err : new Error(String(err)));
        }
      });
    } catch (err) {
      finishReject(err instanceof Error ? err : new Error(String(err)));
      return;
    }

    const onControllerAbort = () => {
      const err = abortError();
      if (settled && activeRes) {
        // Headers already returned: abort the response stream as well.
        try {
          activeRes.destroy(err);
        } catch {
          // ignore
        }
        try {
          if (!req.destroyed) req.destroy(err);
        } catch {
          // ignore
        }
        return;
      }
      try {
        req.destroy(err);
      } catch {
        // ignore
      }
      finishReject(err);
    };
    if (controller.signal.aborted) {
      onControllerAbort();
      return;
    }
    controller.signal.addEventListener("abort", onControllerAbort, { once: true });
    req.on("error", (err: Error) => {
      if (timedOut && !settled) {
        const timeoutErr = abortError();
        finishReject(timeoutErr);
        return;
      }
      finishReject(err);
    });
    if (bodyBuffer && method !== "GET" && method !== "HEAD") {
      req.write(bodyBuffer);
    }
    req.end();
  });
}

/** Convenience factory returning a fetch-compatible SSRF-pinned function. */
export function createSsrfFetch(opts: PinnedFetchOptions = {}): typeof fetch {
  return ((input: string | URL | Request, init?: RequestInit) => ssrfFetch(input, init, opts)) as typeof fetch;
}

/**
 * Revalidates a redirect target against the SSRF guard (including scheme, port, host and
 * DNS answers) so a public URL cannot redirect into a private target or file:// URL.
 */
export async function revalidateRedirect(
  currentUrl: string | URL,
  location: string,
  opts: SsrfOptions = {},
): Promise<URL> {
  let next: URL;
  try {
    next = new URL(location, currentUrl instanceof URL ? currentUrl.toString() : currentUrl);
  } catch {
    throw new SsrfError("invalid_redirect", "Redirect location is invalid");
  }
  return assertSafeHttpUrl(next, opts);
}

/** Validates a single resolved address (exported for DNS-rebinding guard tests). */
export function assertSafeResolvedAddress(address: string, opts: SsrfOptions = {}): void {
  const ip = normalizeHost(address);
  if (parseIpv4(ip)) {
    if (opts.allowLoopback && isLoopbackIpv4(ip)) return;
    if (isPrivateIpv4(ip)) throw new SsrfError("ssrf_blocked", `Blocked private IP ${ip}`);
    return;
  }
  if (isIpv6(ip)) {
    if (opts.allowLoopback && isLoopbackIpv6(ip)) return;
    if (isPrivateIpv6(ip)) throw new SsrfError("ssrf_blocked", `Blocked private IPv6 ${ip}`);
    return;
  }
  throw new SsrfError("ssrf_blocked", `Invalid resolved address ${address}`);
}

// Convenience aliases used by later phases/tests.
export const validateUrl = assertSafeHttpUrlSync;
export const assertSafeUrl = assertSafeHttpUrlSync;
