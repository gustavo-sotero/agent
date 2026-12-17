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

export async function readJson<T = any>(req: Request, maxBytes = BODY_LIMIT): Promise<T> {
  const declared = req.headers.get("content-length");
  if (declared && Number(declared) > maxBytes) {
    throw new HttpError(413, "payload_too_large", `Request body exceeds ${maxBytes} bytes`);
  }
  const buf = await req.arrayBuffer();
  if (buf.byteLength > maxBytes) {
    throw new HttpError(413, "payload_too_large", `Request body exceeds ${maxBytes} bytes`);
  }
  if (buf.byteLength === 0) return {} as T;
  let text: string;
  try {
    text = new TextDecoder().decode(buf);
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

export function clientIp(req: Request): string {
  const xff = req.headers.get("x-forwarded-for");
  if (xff) {
    const first = xff.split(",")[0]?.trim();
    if (first) return first;
  }
  const real = req.headers.get("x-real-ip")?.trim();
  if (real) return real;
  try {
    const addr = (req as any).server?.requestIP?.(req);
    if (addr?.address) return addr.address;
  } catch {
    // ignore
  }
  return "local";
}
