import type { Database } from "bun:sqlite";
import type { Config } from "./config";
import type { Logger } from "./log";
import type { Metrics } from "../observability/metrics";

export class HttpError extends Error {
  status: number;
  code: string;
  headers?: Record<string, string>;
  constructor(status: number, code: string, message: string, headers?: Record<string, string>) {
    super(message);
    this.status = status;
    this.code = code;
    this.headers = headers;
  }
}

export interface AuthInfo {
  userId: string;
  deviceId: string;
  tokenHash: string;
  email?: string;
}

export interface RequestContext {
  req: Request;
  url: URL;
  params: Record<string, string>;
  requestId: string;
  ip: string;
  config: Config;
  db: Database;
  logger: Logger;
  metrics: Metrics;
  auth?: AuthInfo;
  notifier?: ChangeNotifier;
}

export interface ChangeNotifier {
  notify(userId: string): void;
  wait(userId: string, entity: string | undefined, timeoutMs: number): Promise<void>;
}

export type Handler = (ctx: RequestContext) => Promise<Response> | Response;

interface Route {
  method: string;
  pattern: string;
  segments: string[];
  handler: Handler;
}

export const BODY_LIMIT = 1024 * 1024; // 1 MiB default JSON cap

export function jsonResponse(data: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", ...headers },
  });
}

export function errorResponse(status: number, code: string, message: string, headers: Record<string, string> = {}): Response {
  return jsonResponse({ error: { code, message } }, status, headers);
}

/**
 * Reads a request body with a hard streaming cap. Checking only content-length is insufficient:
 * chunked/HTTP2 bodies can omit it and would otherwise allocate unbounded memory before rejection.
 */
export async function readRawBodyBytes(req: Request, maxBytes = BODY_LIMIT): Promise<Uint8Array> {
  const declared = req.headers.get("content-length");
  if (declared && Number(declared) > maxBytes) {
    throw new HttpError(413, "payload_too_large", `Request body exceeds ${maxBytes} bytes`);
  }
  if (!req.body) return new Uint8Array(0);
  const reader = req.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value || value.byteLength === 0) continue;
      total += value.byteLength;
      if (total > maxBytes) {
        try {
          await reader.cancel();
        } catch {
          // stream may already be closed
        }
        throw new HttpError(413, "payload_too_large", `Request body exceeds ${maxBytes} bytes`);
      }
      chunks.push(value);
    }
  } finally {
    try {
      reader.releaseLock();
    } catch {
      // releaseLock is best effort after cancel/close
    }
  }
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return out;
}

export async function readRawBody(req: Request, maxBytes = BODY_LIMIT): Promise<string> {
  const buf = await readRawBodyBytes(req, maxBytes);
  try {
    return new TextDecoder("utf-8", { fatal: true }).decode(buf);
  } catch {
    throw new HttpError(400, "invalid_json", "Request body must be UTF-8");
  }
}

export async function readJson<T = any>(req: Request, maxBytes = BODY_LIMIT): Promise<T> {
  const buf = await readRawBodyBytes(req, maxBytes);
  if (buf.byteLength === 0) return {} as T;
  let text: string;
  try {
    text = new TextDecoder("utf-8", { fatal: true }).decode(buf);
  } catch {
    throw new HttpError(400, "invalid_json", "Request body must be UTF-8 JSON");
  }
  try {
    return JSON.parse(text) as T;
  } catch {
    throw new HttpError(400, "invalid_json", "Request body must be valid JSON");
  }
}

export function splitPath(path: string): string[] {
  return path.split("/").filter((s) => s.length > 0);
}

export class Router {
  private routes: Route[] = [];

  add(method: string, pattern: string, handler: Handler): this {
    this.routes.push({ method: method.toUpperCase(), pattern, segments: splitPath(pattern), handler });
    return this;
  }

  get(pattern: string, handler: Handler): this {
    return this.add("GET", pattern, handler);
  }
  post(pattern: string, handler: Handler): this {
    return this.add("POST", pattern, handler);
  }
  put(pattern: string, handler: Handler): this {
    return this.add("PUT", pattern, handler);
  }
  patch(pattern: string, handler: Handler): this {
    return this.add("PATCH", pattern, handler);
  }
  delete(pattern: string, handler: Handler): this {
    return this.add("DELETE", pattern, handler);
  }

  match(method: string, path: string): { route?: Route; params: Record<string, string>; pathMatched: boolean } {
    const parts = splitPath(path);
    let pathMatched = false;
    for (const route of this.routes) {
      if (route.segments.length !== parts.length) continue;
      const params: Record<string, string> = {};
      let ok = true;
      for (let i = 0; i < parts.length; i++) {
        const seg = route.segments[i];
        if (seg.startsWith(":")) params[seg.slice(1)] = decodeURIComponent(parts[i]);
        else if (seg !== parts[i]) {
          ok = false;
          break;
        }
      }
      if (!ok) continue;
      pathMatched = true;
      if (route.method === method.toUpperCase()) return { route, params, pathMatched: true };
    }
    return { params: {}, pathMatched };
  }

  async handle(ctx: RequestContext): Promise<Response> {
    const { route, params, pathMatched } = this.match(ctx.req.method, ctx.url.pathname);
    if (!route) {
      if (pathMatched) return errorResponse(405, "method_not_allowed", "Method not allowed");
      return errorResponse(404, "not_found", "Not found");
    }
    ctx.params = params;
    return await route.handler(ctx);
  }
}

function proxyMatches(peer: string, entry: string): boolean {
  const p = peer.replace(/^::ffff:/, "").trim().toLowerCase();
  const e = entry.trim().toLowerCase();
  if (!e) return false;
  if (e === "loopback") return p === "127.0.0.1" || p === "::1";
  if (e.includes("/")) {
    // Basic IPv4 CIDR match for trusted proxy ranges.
    const [base, bitsRaw] = e.split("/");
    const bits = Number(bitsRaw);
    const pParts = p.split(".").map(Number);
    const bParts = base.split(".").map(Number);
    if (bits >= 0 && bits <= 32 && pParts.length === 4 && bParts.length === 4 && [...pParts, ...bParts].every((n) => Number.isInteger(n) && n >= 0 && n <= 255)) {
      const pInt = ((pParts[0] << 24) | (pParts[1] << 16) | (pParts[2] << 8) | pParts[3]) >>> 0;
      const bInt = ((bParts[0] << 24) | (bParts[1] << 16) | (bParts[2] << 8) | bParts[3]) >>> 0;
      const mask = bits === 0 ? 0 : (0xffffffff << (32 - bits)) >>> 0;
      return (pInt & mask) === (bInt & mask);
    }
    return false;
  }
  return p === e.replace(/^::ffff:/, "");
}

export function clientIp(
  req: Request,
  opts: { peer?: string; trustedProxies?: string[] } = {},
): string {
  const peer = opts.peer?.trim() || undefined;
  const trusted = opts.trustedProxies ?? [];
  const fromTrustedProxy = Boolean(peer && trusted.some((entry) => proxyMatches(peer, entry)));
  if (fromTrustedProxy) {
    const xff = req.headers.get("x-forwarded-for");
    if (xff) {
      const first = xff.split(",")[0]?.trim();
      if (first) return first;
    }
    const real = req.headers.get("x-real-ip")?.trim();
    if (real) return real;
  }
  return peer || "local";
}
