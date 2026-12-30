import { promises as dnsPromises } from "node:dns";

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
  /** Narrow opt-in for trusted internal service URLs (e.g. the compose agent-host hostname):
   * allows RFC1918/ULA private ranges but never loopback (use allowLoopback), link-local,
   * metadata or public-to-private rebinding unless the host is also explicitly allowlisted. */
  allowPrivateNetwork?: boolean;
  /** Additional allowed ports beyond 80/443 (must be explicit). */
  allowPorts?: number[];
  /** Inject a DNS lookup for tests; defaults to node:dns promises lookup. */
  lookup?: (hostname: string) => Promise<{ address: string; family?: number }[]>;
  /** Sandboxed workers delegate DNS resolution and pinning to the host proxy. */
  skipDns?: boolean;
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

function isPrivateNetworkIpv4(host: string): boolean {
  const parts = parseIpv4(host);
  if (!parts) return false;
  const ip = ipv4ToInt(parts);
  return v4InRange(ip, "10.0.0.0", 8) || v4InRange(ip, "172.16.0.0", 12) || v4InRange(ip, "192.168.0.0", 16);
}

function isUniqueLocalIpv6(host: string): boolean {
  const b = parseIpv6(host);
  return Boolean(b && (b[0] & 0xfe) === 0xfc);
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
    if (opts.allowPrivateNetwork && isPrivateNetworkIpv4(host)) return url;
    if (isPrivateIpv4(host)) throw new SsrfError("ssrf_blocked", `Blocked private IP ${host}`);
    return url;
  }

  if (isIpv6(host)) {
    if (opts.allowLoopback && isLoopbackIpv6(host)) return url;
    if (opts.allowPrivateNetwork && isUniqueLocalIpv6(host)) return url;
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

/**
 * Full SSRF guard: literal checks plus DNS resolution (all answers must be public) to
 * prevent DNS-rebinding style hostnames resolving to private layers.
 */
export async function assertSafeHttpUrl(raw: string | URL, opts: SsrfOptions = {}): Promise<URL> {
  const url = assertSafeHttpUrlSync(raw, opts);
  const host = normalizeHost(url.hostname);
  // In proxy mode the host proxy resolves DNS and pins the outbound connection; the
  // sandbox has no usable resolver and must not perform DNS itself.
  if (opts.skipDns || process.env.AGENT_SANDBOX_SKIP_DNS === "1" || literalHost(host) || isLocalHostname(host)) return url;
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
    const ip = normalizeHost(addr.address);
    if (parseIpv4(ip)) {
      if (opts.allowLoopback && isLoopbackIpv4(ip)) continue;
      if (opts.allowPrivateNetwork && isPrivateNetworkIpv4(ip)) continue;
      if (isPrivateIpv4(ip)) throw new SsrfError("ssrf_blocked", `Host ${host} resolves to private IP ${ip}`);
    } else if (isIpv6(ip)) {
      if (opts.allowLoopback && isLoopbackIpv6(ip)) continue;
      if (opts.allowPrivateNetwork && isUniqueLocalIpv6(ip)) continue;
      if (isPrivateIpv6(ip)) throw new SsrfError("ssrf_blocked", `Host ${host} resolves to private IPv6 ${ip}`);
    } else {
      throw new SsrfError("ssrf_blocked", `Host ${host} resolved to invalid address`);
    }
  }
  return url;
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
    if (opts.allowPrivateNetwork && isPrivateNetworkIpv4(ip)) return;
    if (isPrivateIpv4(ip)) throw new SsrfError("ssrf_blocked", `Blocked private IP ${ip}`);
    return;
  }
  if (isIpv6(ip)) {
    if (opts.allowLoopback && isLoopbackIpv6(ip)) return;
    if (opts.allowPrivateNetwork && isUniqueLocalIpv6(ip)) return;
    if (isPrivateIpv6(ip)) throw new SsrfError("ssrf_blocked", `Blocked private IPv6 ${ip}`);
    return;
  }
  throw new SsrfError("ssrf_blocked", `Invalid resolved address ${address}`);
}

// Convenience aliases used by later phases/tests.
export const validateUrl = assertSafeHttpUrlSync;
export const assertSafeUrl = assertSafeHttpUrlSync;
