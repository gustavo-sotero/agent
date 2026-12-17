import { readFileSync, statSync } from "node:fs";

export interface Config {
  dataDir: string;
  port: number;
  publicUrl: string;
  allowRegistration: boolean;
  signupToken?: string;
  hostInternalSecret: string;
  serverModelKeyFile?: string;
  serverModelKey?: string;
  autoReviewKeyFile?: string;
  autoReviewKey?: string;
  serverModelDailyLimit: number;
  autoReviewDailyLimit: number;
  redactValues: string[];
}

export interface ConfigDeps {
  stat?: (path: string) => { mode: number; isFile(): boolean };
  readFile?: (path: string) => string;
}

function positiveInt(value: string | undefined, name: string): number {
  if (value === undefined || value === "") throw new Error(`${name} is required`);
  if (!/^\d+$/.test(value.trim())) throw new Error(`${name} must be a positive integer`);
  const n = Number(value.trim());
  if (!Number.isSafeInteger(n) || n <= 0) throw new Error(`${name} must be a positive integer`);
  return n;
}

function parsePort(value: string | undefined): number {
  if (value === undefined || value === "") return 8080;
  if (!/^\d+$/.test(value.trim())) throw new Error("PORT must be an integer between 0 and 65535");
  const n = Number(value.trim());
  if (!Number.isInteger(n) || n < 0 || n > 65535) throw new Error("PORT must be an integer between 0 and 65535");
  return n;
}

function parseBool(value: string | undefined, name: string): boolean {
  if (value === undefined || value === "") return false;
  const v = value.trim().toLowerCase();
  if (["1", "true", "yes", "on"].includes(v)) return true;
  if (["0", "false", "no", "off"].includes(v)) return false;
  throw new Error(`${name} must be a boolean (0/1/true/false)`);
}

function requireSecretValue(value: string | undefined, name: string, minLen = 32): string {
  if (!value || value.trim().length < minLen) {
    throw new Error(`${name} is required and must be at least ${minLen} characters`);
  }
  return value.trim();
}

function loadSecretFile(path: string, name: string, deps: ConfigDeps): string {
  let st: { mode: number; isFile(): boolean };
  let content: string;
  try {
    if (deps.stat) st = deps.stat(path);
    else st = statSync(path);
  } catch {
    throw new Error(`${name}: secret file ${path} does not exist or is not readable`);
  }
  if (!st.isFile()) throw new Error(`${name}: ${path} is not a regular file`);
  // Node/Bun on Windows cannot express POSIX permission bits; enforce only where meaningful,
  // or when a stat implementation is injected (used by tests).
  const enforceMode = Boolean(deps.stat) || process.platform !== "win32";
  if (enforceMode && (st.mode & 0o077) !== 0) {
    throw new Error(`${name}: secret file ${path} must have 0600 permissions (found ${(st.mode & 0o777).toString(8).padStart(4, "0")})`);
  }
  try {
    content = deps.readFile ? deps.readFile(path) : readFileSync(path, "utf8");
  } catch {
    throw new Error(`${name}: could not read secret file ${path}`);
  }
  const trimmed = content.trim();
  if (trimmed.length < 8) throw new Error(`${name}: secret file ${path} is empty or too short`);
  return trimmed;
}

export function loadConfig(env: Record<string, string | undefined> = process.env, deps: ConfigDeps = {}): Config {
  if (env.SERVER_MODEL_KEY && env.SERVER_MODEL_KEY.trim() !== "") {
    throw new Error("SERVER_MODEL_KEY must not be supplied as plaintext env; use SERVER_MODEL_KEY_FILE (0600)");
  }
  if (env.AUTO_REVIEW_KEY && env.AUTO_REVIEW_KEY.trim() !== "") {
    throw new Error("AUTO_REVIEW_KEY must not be supplied as plaintext env; use AUTO_REVIEW_KEY_FILE (0600)");
  }

  const dataDir = env.DATA_DIR?.trim() || "/data";
  const port = parsePort(env.PORT);
  const publicUrl = (env.PUBLIC_URL?.trim() || "http://localhost:8080").replace(/\/+$/, "");
  let parsedUrl: URL;
  try {
    parsedUrl = new URL(publicUrl);
  } catch {
    throw new Error("PUBLIC_URL must be a valid http(s) URL");
  }
  if (parsedUrl.protocol !== "http:" && parsedUrl.protocol !== "https:") {
    throw new Error("PUBLIC_URL must start with http:// or https://");
  }

  const allowRegistration = parseBool(env.ALLOW_REGISTRATION, "ALLOW_REGISTRATION");
  let signupToken: string | undefined;
  if (env.SIGNUP_TOKEN !== undefined && env.SIGNUP_TOKEN.trim() !== "") {
    signupToken = env.SIGNUP_TOKEN.trim();
    if (signupToken.length < 8) throw new Error("SIGNUP_TOKEN must be at least 8 characters");
  }

  const hostInternalSecret = requireSecretValue(env.HOST_INTERNAL_SECRET, "HOST_INTERNAL_SECRET", 32);
  const serverModelDailyLimit = positiveInt(env.SERVER_MODEL_DAILY_LIMIT, "SERVER_MODEL_DAILY_LIMIT");
  const autoReviewDailyLimit = positiveInt(env.AUTO_REVIEW_DAILY_LIMIT, "AUTO_REVIEW_DAILY_LIMIT");

  const redactValues: string[] = [hostInternalSecret];
  if (signupToken) redactValues.push(signupToken);

  let serverModelKeyFile: string | undefined;
  let serverModelKey: string | undefined;
  if (env.SERVER_MODEL_KEY_FILE?.trim()) {
    serverModelKeyFile = env.SERVER_MODEL_KEY_FILE.trim();
    serverModelKey = loadSecretFile(serverModelKeyFile, "SERVER_MODEL_KEY_FILE", deps);
    redactValues.push(serverModelKey);
  }
  let autoReviewKeyFile: string | undefined;
  let autoReviewKey: string | undefined;
  if (env.AUTO_REVIEW_KEY_FILE?.trim()) {
    autoReviewKeyFile = env.AUTO_REVIEW_KEY_FILE.trim();
    autoReviewKey = loadSecretFile(autoReviewKeyFile, "AUTO_REVIEW_KEY_FILE", deps);
    if (autoReviewKey !== serverModelKey) redactValues.push(autoReviewKey);
  }

  return {
    dataDir,
    port,
    publicUrl,
    allowRegistration,
    signupToken,
    hostInternalSecret,
    serverModelKeyFile,
    serverModelKey,
    autoReviewKeyFile,
    autoReviewKey,
    serverModelDailyLimit,
    autoReviewDailyLimit,
    redactValues,
  };
}
