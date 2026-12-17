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

function isLoopbackIpv6(host: string): boolean {
  const h = host.toLowerCase();
  return h === "::1" || h === "0:0:0:0:0:0:0:1";
}

function isPrivateIpv6(host: string): boolean {
  const h = host.toLowerCase();
  if (h === "::" || h === "::1") return true;
  // IPv4-mapped address, dotted or hex form.
  const mappedDotted = /^::ffff:(\d{1,3}(?:\.\d{1,3}){3})$/.exec(h);
  if (mappedDotted) return isPrivateIpv4(mappedDotted[1]);
  const mappedHex = /^::ffff:([0-9a-f]{1,4}):([0-9a-f]{1,4})$/.exec(h);
  if (mappedHex) {
    const hi = parseInt(mappedHex[1], 16);
    const lo = parseInt(mappedHex[2], 16);
    return isPrivateIpv4(`${hi >> 8}.${hi & 255}.${lo >> 8}.${lo & 255}`);
  }
  if (h.startsWith("64:ff9b:")) return true; // NAT64
  if (h.startsWith("2001:db8:")) return true; // documentation
  if (h.startsWith("fe8") || h.startsWith("fe9") || h.startsWith("fea") || h.startsWith("feb")) return true; // link-local fe80::/10
  if (h.startsWith("fc") || h.startsWith("fd")) return true; // unique local fc00::/7
  if (h.startsWith("ff")) return true; // multicast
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

/**
 * Full SSRF guard: literal checks plus DNS resolution (all answers must be public) to
 * prevent DNS-rebinding style hostnames resolving to private layers.
 */
export async function assertSafeHttpUrl(raw: string | URL, opts: SsrfOptions = {}): Promise<URL> {
  const url = assertSafeHttpUrlSync(raw, opts);
  const host = normalizeHost(url.hostname);
  if (literalHost(host) || isLocalHostname(host)) return url;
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
      if (isPrivateIpv4(ip)) throw new SsrfError("ssrf_blocked", `Host ${host} resolves to private IP ${ip}`);
    } else if (isIpv6(ip)) {
      if (opts.allowLoopback && isLoopbackIpv6(ip)) continue;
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
