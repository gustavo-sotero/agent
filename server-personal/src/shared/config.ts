import { readSecretFile, type SecretFileDeps } from "../security/secrets";
import { sha256Hex } from "./ids";

export interface Config {
  dataDir: string;
  port: number;
  publicUrl: string;
  allowRegistration: boolean;
  signupToken?: string;
  hostInternalSecret: string;
  serverModelKeyFile?: string;
  serverModelKey?: string;
  serverModelBaseUrl?: string;
  serverModelName?: string;
  autoReviewKeyFile?: string;
  autoReviewKey?: string;
  autoReviewBaseUrl?: string;
  autoReviewModel?: string;
  serverModelDailyLimit: number;
  autoReviewDailyLimit: number;
  backupEncryptionKey?: string;
  backupEncryptionKeyFile?: string;
  approvalHmacKey: string;
  approvalHmacKeySource: "env" | "file" | "derived";
  genericSecretKey?: string;
  mailInboundSecret?: string;
  mailEgressUrl?: string;
  mailEgressApiKey?: string;
  mailEgressFrom?: string;
  mailEgressDailyLimit: number;
  mailEgressDkimDomain?: string;
  mailEgressDkimSelector?: string;
  mailEgressDkimKey?: string;
  fcmProjectId?: string;
  fcmServerKey?: string;
  fcmEndpoint?: string;
  shareLinkTtlSeconds: number;
  redactValues: string[];
}

export type ConfigDeps = SecretFileDeps;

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

function parseHttpUrl(value: string | undefined, name: string): string | undefined {
  if (!value || value.trim() === "") return undefined;
  const trimmed = value.trim().replace(/\/+$/, "");
  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    throw new Error(`${name} must be a valid http(s) URL`);
  }
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    throw new Error(`${name} must start with http:// or https://`);
  }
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
    serverModelKey = readSecretFile(serverModelKeyFile, "SERVER_MODEL_KEY_FILE", deps);
    redactValues.push(serverModelKey);
  }
  let autoReviewKeyFile: string | undefined;
  let autoReviewKey: string | undefined;
  if (env.AUTO_REVIEW_KEY_FILE?.trim()) {
    autoReviewKeyFile = env.AUTO_REVIEW_KEY_FILE.trim();
    autoReviewKey = readSecretFile(autoReviewKeyFile, "AUTO_REVIEW_KEY_FILE", deps);
    if (autoReviewKey !== serverModelKey) redactValues.push(autoReviewKey);
  }

  const serverModelBaseUrl = parseHttpUrl(
    env.SERVER_MODEL_BASE_URL?.trim() || env.SERVER_MODEL_PROVIDER_URL?.trim(),
    "SERVER_MODEL_BASE_URL",
  );
  const serverModelName = env.SERVER_MODEL_NAME?.trim() || env.SERVER_MODEL?.trim() || undefined;
  const autoReviewBaseUrl = parseHttpUrl(env.AUTO_REVIEW_BASE_URL?.trim(), "AUTO_REVIEW_BASE_URL");
  const autoReviewModel = env.AUTO_REVIEW_MODEL?.trim() || undefined;

  let approvalHmacKeySource: "env" | "file" | "derived" = "derived";
  let approvalHmacKey: string;
  if (env.APPROVAL_HMAC_KEY_FILE?.trim()) {
    approvalHmacKey = readSecretFile(env.APPROVAL_HMAC_KEY_FILE.trim(), "APPROVAL_HMAC_KEY_FILE", deps);
    approvalHmacKeySource = "file";
  } else if (env.APPROVAL_HMAC_KEY && env.APPROVAL_HMAC_KEY.trim() !== "") {
    approvalHmacKey = env.APPROVAL_HMAC_KEY.trim();
    if (approvalHmacKey.length < 16) throw new Error("APPROVAL_HMAC_KEY must be at least 16 characters");
    approvalHmacKeySource = "env";
  } else {
    approvalHmacKey = sha256Hex(`approval-hmac:${hostInternalSecret}`);
  }
  redactValues.push(approvalHmacKey);

  let genericSecretKey: string | undefined;
  if (env.GENERIC_SECRET_KEY_FILE?.trim()) {
    genericSecretKey = readSecretFile(env.GENERIC_SECRET_KEY_FILE.trim(), "GENERIC_SECRET_KEY_FILE", deps);
  } else if (env.GENERIC_SECRET_KEY && env.GENERIC_SECRET_KEY.trim() !== "") {
    genericSecretKey = env.GENERIC_SECRET_KEY.trim();
    if (genericSecretKey.length < 16) throw new Error("GENERIC_SECRET_KEY must be at least 16 characters");
  }
  if (genericSecretKey) redactValues.push(genericSecretKey);

  let mailInboundSecret: string | undefined;
  if (env.MAIL_INBOUND_SECRET_FILE?.trim()) {
    mailInboundSecret = readSecretFile(env.MAIL_INBOUND_SECRET_FILE.trim(), "MAIL_INBOUND_SECRET_FILE", deps);
  } else if (env.MAIL_INBOUND_SECRET && env.MAIL_INBOUND_SECRET.trim() !== "") {
    mailInboundSecret = env.MAIL_INBOUND_SECRET.trim();
    if (mailInboundSecret.length < 16) throw new Error("MAIL_INBOUND_SECRET must be at least 16 characters");
  }
  if (mailInboundSecret) redactValues.push(mailInboundSecret);

  const mailEgressUrl = parseHttpUrl(env.MAIL_EGRESS_URL?.trim(), "MAIL_EGRESS_URL");
  let mailEgressApiKey: string | undefined;
  if (env.MAIL_EGRESS_API_KEY_FILE?.trim()) {
    mailEgressApiKey = readSecretFile(env.MAIL_EGRESS_API_KEY_FILE.trim(), "MAIL_EGRESS_API_KEY_FILE", deps);
  } else if (env.MAIL_EGRESS_API_KEY && env.MAIL_EGRESS_API_KEY.trim() !== "") {
    mailEgressApiKey = env.MAIL_EGRESS_API_KEY.trim();
    if (mailEgressApiKey.length < 8) throw new Error("MAIL_EGRESS_API_KEY must be at least 8 characters");
  }
  if (mailEgressApiKey) redactValues.push(mailEgressApiKey);
  const mailEgressFrom = env.MAIL_EGRESS_FROM?.trim() || undefined;
  const mailEgressDailyLimit =
    env.MAIL_EGRESS_DAILY_LIMIT && env.MAIL_EGRESS_DAILY_LIMIT.trim() !== ""
      ? positiveInt(env.MAIL_EGRESS_DAILY_LIMIT, "MAIL_EGRESS_DAILY_LIMIT")
      : 100;
  let mailEgressDkimKey: string | undefined;
  if (env.MAIL_EGRESS_DKIM_KEY_FILE?.trim()) {
    mailEgressDkimKey = readSecretFile(env.MAIL_EGRESS_DKIM_KEY_FILE.trim(), "MAIL_EGRESS_DKIM_KEY_FILE", deps);
    redactValues.push(mailEgressDkimKey);
  }

  let fcmServerKey: string | undefined;
  if (env.FCM_SERVER_KEY_FILE?.trim()) {
    fcmServerKey = readSecretFile(env.FCM_SERVER_KEY_FILE.trim(), "FCM_SERVER_KEY_FILE", deps);
  } else if (env.FCM_SERVER_KEY && env.FCM_SERVER_KEY.trim() !== "") {
    fcmServerKey = env.FCM_SERVER_KEY.trim();
    if (fcmServerKey.length < 8) throw new Error("FCM_SERVER_KEY must be at least 8 characters");
  }
  if (fcmServerKey) redactValues.push(fcmServerKey);
  const fcmProjectId = env.FCM_PROJECT_ID?.trim() || undefined;
  const fcmEndpoint = env.FCM_ENDPOINT?.trim() || undefined;
  if (fcmProjectId && !fcmServerKey) {
    // Project id alone is not enough credentials; leave unconfigured at runtime.
  }
  const shareLinkTtlSeconds =
    env.SHARE_LINK_TTL_SECONDS && env.SHARE_LINK_TTL_SECONDS.trim() !== ""
      ? positiveInt(env.SHARE_LINK_TTL_SECONDS, "SHARE_LINK_TTL_SECONDS")
      : 7 * 24 * 60 * 60;

  let backupEncryptionKey: string | undefined;
  let backupEncryptionKeyFile: string | undefined;
  if (env.BACKUP_ENCRYPTION_KEY_FILE?.trim()) {
    backupEncryptionKeyFile = env.BACKUP_ENCRYPTION_KEY_FILE.trim();
    backupEncryptionKey = readSecretFile(backupEncryptionKeyFile, "BACKUP_ENCRYPTION_KEY_FILE", deps);
    redactValues.push(backupEncryptionKey);
  } else if (env.BACKUP_ENCRYPTION_KEY?.trim()) {
    backupEncryptionKey = env.BACKUP_ENCRYPTION_KEY.trim();
    if (backupEncryptionKey.length < 8) throw new Error("BACKUP_ENCRYPTION_KEY must be at least 8 characters");
    redactValues.push(backupEncryptionKey);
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
    serverModelBaseUrl,
    serverModelName,
    autoReviewKeyFile,
    autoReviewKey,
    autoReviewBaseUrl,
    autoReviewModel,
    serverModelDailyLimit,
    autoReviewDailyLimit,
    backupEncryptionKey,
    backupEncryptionKeyFile,
    approvalHmacKey,
    approvalHmacKeySource,
    genericSecretKey,
    mailInboundSecret,
    mailEgressUrl,
    mailEgressApiKey,
    mailEgressFrom,
    mailEgressDailyLimit,
    mailEgressDkimDomain: env.MAIL_EGRESS_DKIM_DOMAIN?.trim() || undefined,
    mailEgressDkimSelector: env.MAIL_EGRESS_DKIM_SELECTOR?.trim() || undefined,
    mailEgressDkimKey,
    fcmProjectId,
    fcmServerKey,
    fcmEndpoint,
    shareLinkTtlSeconds,
    redactValues,
  };
}
