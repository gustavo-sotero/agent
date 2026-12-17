import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadConfig } from "../../src/shared/config";
import { createLogger } from "../../src/shared/log";
import { createServer, type AppServer, type ServerOptions } from "../../src/server/main";

export const TEST_SECRET = "host-internal-secret-0123456789abcdef";
export const TEST_APPROVAL_KEY = "approval-hmac-key-0123456789abcdef";
export const TEST_GENERIC_KEY = "generic-secret-key-0123456789abcdef";
export const TEST_MAIL_INBOUND_SECRET = "mail-inbound-secret-0123456789abcdef";

export function baseEnv(extra: Record<string, string | undefined> = {}): Record<string, string | undefined> {
  return {
    HOST_INTERNAL_SECRET: TEST_SECRET,
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
    APPROVAL_HMAC_KEY: TEST_APPROVAL_KEY,
    ALLOW_REGISTRATION: "1",
    ...extra,
  };
}

export interface TestApp {
  dir: string;
  app: AppServer;
  logs: string[];
  cfg: AppServer["config"];
  stop: () => Promise<void>;
}

export function makeTestApp(
  extraEnv: Record<string, string | undefined> = {},
  opts: Omit<ServerOptions, "logger"> & { baseDir?: string; baseEnv?: Record<string, string | undefined> } = {},
): TestApp {
  const dir = opts.baseDir ?? mkdtempSync(join(tmpdir(), "agent-test-"));
  const cfg = loadConfig({ DATA_DIR: dir, ...baseEnv(extraEnv), ...(opts.baseEnv ?? {}) });
  const logs: string[] = [];
  const logger = createLogger({
    sink: (line) => logs.push(line),
    level: "error",
    canaries: cfg.redactValues,
    service: "test",
  });
  const { baseDir: _b, baseEnv: _e, ...serverOpts } = opts;
  const app = createServer(cfg, { port: 0, ...serverOpts, logger });
  return { dir, app, logs, cfg, stop: () => app.stop() };
}

export interface ApiResult {
  status: number;
  headers: Headers;
  text: string;
  json: any;
}

export async function api(
  app: { url: string },
  method: string,
  path: string,
  token?: string,
  body?: unknown,
  extraHeaders: Record<string, string> = {},
): Promise<ApiResult> {
  const headers: Record<string, string> = { ...extraHeaders };
  if (token) headers.authorization = `Bearer ${token}`;
  let payload: BodyInit | undefined;
  if (body !== undefined) {
    if (typeof body === "string") {
      payload = body;
    } else if (body instanceof FormData || body instanceof Uint8Array || body instanceof Blob) {
      payload = body as any;
    } else {
      headers["content-type"] = headers["content-type"] ?? "application/json";
      payload = JSON.stringify(body);
    }
  }
  const res = await fetch(`${app.url}${path}`, { method, headers, body: payload });
  const text = await res.text();
  let json: any = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch {
    json = null;
  }
  return { status: res.status, headers: res.headers, text, json };
}

export async function registerUser(
  app: { url: string },
  email = `user-${Math.random().toString(36).slice(2, 8)}@example.test`,
  deviceName = "phone",
): Promise<{ token: string; userId: string; deviceId: string; email: string }> {
  const res = await api(app, "POST", "/v1/auth/register", undefined, {
    email,
    password: "correct-horse-1",
    deviceName,
  });
  if (res.status !== 201) throw new Error(`register failed: ${res.status} ${res.text}`);
  return { token: res.json.token, userId: res.json.userId, deviceId: res.json.deviceId, email };
}

export async function allowPolicy(
  app: { url: string },
  token: string,
  rules: any[] = [
    { id: "allow-all", scope: "global", decision: "allow" },
  ],
  version = 1,
): Promise<ApiResult> {
  return api(app, "PUT", "/v1/policies", token, { version, rules });
}
