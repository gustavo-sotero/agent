import { readSecretFile, type SecretFileDeps } from "../security/secrets";
import { sha256Hex } from "./ids";
import { parseServiceAccount } from "../fcm/auth";

export interface Config {
  dataDir: string;
  agentHostUrl: string;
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
  fcmServiceAccountFile?: string;
  fcmProjectId?: string;
  fcmEndpoint?: string;
  fcmTokenUrl: string;
  shareLinkTtlSeconds: number;
  browserMaxSessions: number;
  browserMaxStreams: number;
  browserStreamFps: number;
  browserSiteAllowlist: string[];
  browserProfileKeyFile?: string;
  browserProfileKey?: string;
  embeddingEngine: "local" | "api";
  embeddingBaseUrl?: string;
  embeddingModel?: string;
  embeddingKey?: string;
  embeddingDailyLimit: number;
  transcribeEngine: "local" | "api";
  transcribeBaseUrl?: string;
  transcribeModel?: string;
  transcribeKey?: string;
  ocrLang: string;
  ocrBin: string;
  pdftotextBin: string;
  pdftoppmBin: string;
  ffmpegBin: string;
  whisperBin: string;
  oauthClientId?: string;
  oauthClientSecret?: string;
  oauthRedirectBase?: string;
  oauthAuthorizeUrl?: string;
  oauthTokenUrl?: string;
  oauthRevokeUrl?: string;
  oauthProviders: Record<string, {
    clientId?: string;
    clientSecret?: string;
    authorizeUrl?: string;
    tokenUrl?: string;
    revokeUrl?: string;
  }>;
  cardIssuerPartner?: string;
  meetingRetentionDays: number;
  meetingMaxBytes: number;
  trustedProxies: string[];
  metricsToken?: string;
  redactValues: string[];
}

export type ConfigDeps = SecretFileDeps;

export interface HostRuntimeConfig {
  transcribeEngine: "local" | "api";
  transcribeBaseUrl?: string;
  transcribeModel?: string;
  transcribeKey?: string;
  ocrLang: string;
  ocrBin: string;
  pdftotextBin: string;
  pdftoppmBin: string;
  ffmpegBin: string;
  whisperBin: string;
  browserSiteAllowlist: string[];
  browserProfileKeyFile?: string;
  browserProfileKey?: string;
}

/**
 * Loads only the host-local tool configuration (no server/provider/backup secrets).
 * Mirrors the validation used by loadConfig so the host behaves the same standalone.
 */
export function loadHostRuntimeConfig(
  env: Record<string, string | undefined> = process.env,
  deps: ConfigDeps = {},
): HostRuntimeConfig {
  const transcribeEngineRaw = env.TRANSCRIBE_ENGINE?.trim().toLowerCase() || "local";
  if (transcribeEngineRaw !== "local" && transcribeEngineRaw !== "api") {
    throw new Error("TRANSCRIBE_ENGINE must be local or api");
  }
  const transcribeBaseUrl = parseHttpUrl(env.TRANSCRIBE_BASE_URL, "TRANSCRIBE_BASE_URL");
  const transcribeModel = env.TRANSCRIBE_MODEL?.trim() || env.WHISPER_MODEL?.trim() || undefined;
  let transcribeKey: string | undefined;
  if (env.TRANSCRIBE_KEY_FILE?.trim()) {
    transcribeKey = readSecretFile(env.TRANSCRIBE_KEY_FILE.trim(), "TRANSCRIBE_KEY_FILE", deps);
  } else if (env.TRANSCRIBE_KEY && env.TRANSCRIBE_KEY.trim() !== "") {
    transcribeKey = env.TRANSCRIBE_KEY.trim();
    if (transcribeKey.length < 8) throw new Error("TRANSCRIBE_KEY must be at least 8 characters");
  }
  if (env.BROWSER_PROFILE_KEY && env.BROWSER_PROFILE_KEY.trim() !== "") {
    throw new Error("BROWSER_PROFILE_KEY must not be supplied as plaintext env; use BROWSER_PROFILE_KEY_FILE (0600)");
  }
  let browserProfileKeyFile: string | undefined;
  let browserProfileKey: string | undefined;
  if (env.BROWSER_PROFILE_KEY_FILE?.trim()) {
    browserProfileKeyFile = env.BROWSER_PROFILE_KEY_FILE.trim();
    browserProfileKey = readSecretFile(browserProfileKeyFile, "BROWSER_PROFILE_KEY_FILE", deps);
  }
  const browserSiteAllowlist = (env.BROWSER_SITE_ALLOWLIST ?? "")
    .split(",")
    .map((v) => v.trim().toLowerCase())
    .filter((v) => v.length > 0);
  return {
    transcribeEngine: transcribeEngineRaw as "local" | "api",
    transcribeBaseUrl,
    transcribeModel,
    transcribeKey,
    ocrLang: env.OCR_LANG?.trim() || "eng",
    ocrBin: env.OCR_BIN?.trim() || "tesseract",
    pdftotextBin: env.PDFTOTEXT_BIN?.trim() || "pdftotext",
    pdftoppmBin: env.PDFTOPPM_BIN?.trim() || "pdftoppm",
    ffmpegBin: env.FFMPEG_BIN?.trim() || "ffmpeg",
    whisperBin: env.WHISPER_BIN?.trim() || "whisper",
    browserSiteAllowlist,
    browserProfileKeyFile,
    browserProfileKey,
  };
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

function looksLikePlaceholder(value: string): boolean {
  const v = value.trim().toLowerCase();
  if (/(change[-_ ]?me|placeholder|example|replace[-_ ]?me|changeme)/.test(v)) return true;
  if (/^(.)\1{7,}$/.test(v.replace(/[-_ ]/g, ""))) return true;
  return false;
}

function requireSecretValue(value: string | undefined, name: string, minLen = 32): string {
  if (!value || value.trim().length < minLen) {
    throw new Error(`${name} is required and must be at least ${minLen} characters`);
  }
  if (looksLikePlaceholder(value)) {
    throw new Error(`${name} looks like a placeholder; supply a real random secret`);
  }
  return value.trim();
}

function isLoopbackHost(hostname: string): boolean {
  return hostname === "localhost" || hostname === "127.0.0.1" || hostname === "::1" || hostname === "[::1]";
}

function parseHttpUrl(value: string | undefined, name: string, allowHttpLoopback = true): string | undefined {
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
  if (parsed.protocol === "http:" && !(allowHttpLoopback && isLoopbackHost(parsed.hostname))) {
    throw new Error(`${name} must use https:// (plain http is only allowed on loopback)`);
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
  const agentHostUrl = (env.AGENT_HOST_URL?.trim() || "http://agent-host:8081").replace(/\/+$/, "");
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
    if (looksLikePlaceholder(signupToken)) throw new Error("SIGNUP_TOKEN looks like a placeholder; supply a real random secret");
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

  if (env.FCM_SERVER_KEY_FILE?.trim()) {
    throw new Error(
      "FCM_SERVER_KEY_FILE is no longer supported; configure FCM_SERVICE_ACCOUNT_FILE with an FCM HTTP v1 service account JSON file",
    );
  }
  if (env.FCM_SERVER_KEY && env.FCM_SERVER_KEY.trim() !== "") {
    throw new Error(
      "FCM_SERVER_KEY is no longer supported; configure FCM_SERVICE_ACCOUNT_FILE with an FCM HTTP v1 service account JSON file",
    );
  }
  let fcmServiceAccountFile: string | undefined;
  let fcmProjectId = env.FCM_PROJECT_ID?.trim() || undefined;
  if (env.FCM_SERVICE_ACCOUNT_FILE?.trim()) {
    fcmServiceAccountFile = env.FCM_SERVICE_ACCOUNT_FILE.trim();
    const raw = readSecretFile(fcmServiceAccountFile, "FCM_SERVICE_ACCOUNT_FILE", deps);
    let account: ReturnType<typeof parseServiceAccount>;
    try {
      account = parseServiceAccount(raw);
    } catch (err) {
      const detail = err instanceof Error ? err.message : "invalid JSON";
      throw new Error(`FCM_SERVICE_ACCOUNT_FILE: ${detail}`);
    }
    if (!fcmProjectId) fcmProjectId = account.project_id;
    redactValues.push(account.private_key);
  }
  const fcmEndpoint = env.FCM_ENDPOINT?.trim() || undefined;
  if (fcmEndpoint) parseHttpUrl(fcmEndpoint, "FCM_ENDPOINT");
  const fcmTokenUrlRaw = env.FCM_TOKEN_URL?.trim() || "https://oauth2.googleapis.com/token";
  const fcmTokenUrl = parseHttpUrl(fcmTokenUrlRaw, "FCM_TOKEN_URL") ?? "https://oauth2.googleapis.com/token";
  const shareLinkTtlSeconds =
    env.SHARE_LINK_TTL_SECONDS && env.SHARE_LINK_TTL_SECONDS.trim() !== ""
      ? positiveInt(env.SHARE_LINK_TTL_SECONDS, "SHARE_LINK_TTL_SECONDS")
      : 7 * 24 * 60 * 60;
  const browserMaxSessions =
    env.BROWSER_MAX_SESSIONS && env.BROWSER_MAX_SESSIONS.trim() !== ""
      ? positiveInt(env.BROWSER_MAX_SESSIONS, "BROWSER_MAX_SESSIONS")
      : 4;
  const browserMaxStreams = env.BROWSER_MAX_STREAMS?.trim()
    ? positiveInt(env.BROWSER_MAX_STREAMS, "BROWSER_MAX_STREAMS")
    : 1;
  const browserStreamFpsRaw = env.BROWSER_STREAM_FPS?.trim()
    ? positiveInt(env.BROWSER_STREAM_FPS, "BROWSER_STREAM_FPS")
    : 2;
  const browserStreamFps = Math.max(1, Math.min(4, browserStreamFpsRaw));
  const browserSiteAllowlist = (env.BROWSER_SITE_ALLOWLIST ?? "")
    .split(",")
    .map((v) => v.trim().toLowerCase())
    .filter((v) => v.length > 0);
  if (env.BROWSER_PROFILE_KEY && env.BROWSER_PROFILE_KEY.trim() !== "") {
    throw new Error("BROWSER_PROFILE_KEY must not be supplied as plaintext env; use BROWSER_PROFILE_KEY_FILE (0600)");
  }
  let browserProfileKeyFile: string | undefined;
  let browserProfileKey: string | undefined;
  if (env.BROWSER_PROFILE_KEY_FILE?.trim()) {
    browserProfileKeyFile = env.BROWSER_PROFILE_KEY_FILE.trim();
    browserProfileKey = readSecretFile(browserProfileKeyFile, "BROWSER_PROFILE_KEY_FILE", deps);
    redactValues.push(browserProfileKey);
  }
  const embeddingEngineRaw = (env.EMBEDDING_ENGINE?.trim().toLowerCase() || "local");
  if (embeddingEngineRaw !== "local" && embeddingEngineRaw !== "api") {
    throw new Error("EMBEDDING_ENGINE must be local or api");
  }
  const embeddingEngine = embeddingEngineRaw as "local" | "api";
  const embeddingBaseUrl = parseHttpUrl(env.EMBEDDING_BASE_URL, "EMBEDDING_BASE_URL");
  const embeddingModel = env.EMBEDDING_MODEL?.trim() || undefined;
  let embeddingKey: string | undefined;
  if (env.EMBEDDING_KEY_FILE?.trim()) {
    embeddingKey = readSecretFile(env.EMBEDDING_KEY_FILE.trim(), "EMBEDDING_KEY_FILE", deps);
  } else if (env.EMBEDDING_KEY && env.EMBEDDING_KEY.trim() !== "") {
    embeddingKey = env.EMBEDDING_KEY.trim();
    if (embeddingKey.length < 8) throw new Error("EMBEDDING_KEY must be at least 8 characters");
  }
  if (embeddingKey) redactValues.push(embeddingKey);
  const embeddingDailyLimit =
    env.EMBEDDING_DAILY_LIMIT && env.EMBEDDING_DAILY_LIMIT.trim() !== ""
      ? positiveInt(env.EMBEDDING_DAILY_LIMIT, "EMBEDDING_DAILY_LIMIT")
      : 1000;
  const transcribeEngineRaw = (env.TRANSCRIBE_ENGINE?.trim().toLowerCase() || "local");
  if (transcribeEngineRaw !== "local" && transcribeEngineRaw !== "api") {
    throw new Error("TRANSCRIBE_ENGINE must be local or api");
  }
  const transcribeEngine = transcribeEngineRaw as "local" | "api";
  const transcribeBaseUrl = parseHttpUrl(env.TRANSCRIBE_BASE_URL, "TRANSCRIBE_BASE_URL");
  const transcribeModel = env.TRANSCRIBE_MODEL?.trim() || env.WHISPER_MODEL?.trim() || undefined;
  let transcribeKey: string | undefined;
  if (env.TRANSCRIBE_KEY_FILE?.trim()) {
    transcribeKey = readSecretFile(env.TRANSCRIBE_KEY_FILE.trim(), "TRANSCRIBE_KEY_FILE", deps);
  } else if (env.TRANSCRIBE_KEY && env.TRANSCRIBE_KEY.trim() !== "") {
    transcribeKey = env.TRANSCRIBE_KEY.trim();
    if (transcribeKey.length < 8) throw new Error("TRANSCRIBE_KEY must be at least 8 characters");
  }
  if (transcribeKey) redactValues.push(transcribeKey);
  const ocrLang = env.OCR_LANG?.trim() || "eng";
  const ocrBin = env.OCR_BIN?.trim() || "tesseract";
  const pdftotextBin = env.PDFTOTEXT_BIN?.trim() || "pdftotext";
  const pdftoppmBin = env.PDFTOPPM_BIN?.trim() || "pdftoppm";
  const ffmpegBin = env.FFMPEG_BIN?.trim() || "ffmpeg";
  const whisperBin = env.WHISPER_BIN?.trim() || "whisper";
  const oauthClientId = env.OAUTH_CLIENT_ID?.trim() || undefined;
  let oauthClientSecret: string | undefined;
  if (env.OAUTH_CLIENT_SECRET_FILE?.trim()) {
    oauthClientSecret = readSecretFile(env.OAUTH_CLIENT_SECRET_FILE.trim(), "OAUTH_CLIENT_SECRET_FILE", deps);
  } else if (env.OAUTH_CLIENT_SECRET && env.OAUTH_CLIENT_SECRET.trim() !== "") {
    oauthClientSecret = env.OAUTH_CLIENT_SECRET.trim();
  }
  if (oauthClientSecret) redactValues.push(oauthClientSecret);
  const oauthRedirectBase = env.OAUTH_REDIRECT_BASE?.trim() || undefined;
  const oauthAuthorizeUrl = parseHttpUrl(env.OAUTH_AUTHORIZE_URL, "OAUTH_AUTHORIZE_URL");
  const oauthTokenUrl = parseHttpUrl(env.OAUTH_TOKEN_URL, "OAUTH_TOKEN_URL");
  const oauthRevokeUrl = parseHttpUrl(env.OAUTH_REVOKE_URL, "OAUTH_REVOKE_URL");
  const oauthProviders: Config["oauthProviders"] = {};
  const providerPrefix = /^OAUTH_([A-Z0-9]+)_(CLIENT_ID|CLIENT_SECRET|AUTHORIZE_URL|TOKEN_URL|REVOKE_URL)$/;
  for (const [key, value] of Object.entries(env)) {
    if (!value || value.trim() === "") continue;
    const m = providerPrefix.exec(key);
    if (!m) continue;
    const provider = m[1].toLowerCase();
    const entry = oauthProviders[provider] ?? (oauthProviders[provider] = {});
    if (m[2] === "CLIENT_ID") entry.clientId = value.trim();
    else if (m[2] === "CLIENT_SECRET") {
      entry.clientSecret = value.trim();
      redactValues.push(entry.clientSecret);
    } else {
      const field = m[2] === "AUTHORIZE_URL" ? "authorizeUrl" : m[2] === "TOKEN_URL" ? "tokenUrl" : "revokeUrl";
      entry[field] = parseHttpUrl(value, key);
    }
  }
  const cardIssuerPartner = env.CARD_ISSUER_PARTNER?.trim() || undefined;
  const meetingRetentionDays =
    env.MEETING_RETENTION_DAYS && env.MEETING_RETENTION_DAYS.trim() !== ""
      ? positiveInt(env.MEETING_RETENTION_DAYS, "MEETING_RETENTION_DAYS")
      : 30;
  const meetingMaxBytes =
    env.MEETING_MAX_BYTES && env.MEETING_MAX_BYTES.trim() !== ""
      ? positiveInt(env.MEETING_MAX_BYTES, "MEETING_MAX_BYTES")
      : 2 * 1024 * 1024 * 1024;
  const trustedProxies = (env.TRUSTED_PROXY ?? env.TRUSTED_PROXIES ?? "127.0.0.1,::1,::ffff:127.0.0.1")
    .split(",")
    .map((v) => v.trim())
    .filter((v) => v.length > 0);
  let metricsToken: string | undefined;
  if (env.METRICS_TOKEN && env.METRICS_TOKEN.trim() !== "") {
    metricsToken = env.METRICS_TOKEN.trim();
    if (metricsToken.length < 16) throw new Error("METRICS_TOKEN must be at least 16 characters");
    if (looksLikePlaceholder(metricsToken)) throw new Error("METRICS_TOKEN looks like a placeholder; supply a real random secret");
    redactValues.push(metricsToken);
  }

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
    agentHostUrl,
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
    fcmServiceAccountFile,
    fcmProjectId,
    fcmEndpoint,
    fcmTokenUrl,
    shareLinkTtlSeconds,
    browserMaxSessions,
    browserMaxStreams,
    browserStreamFps,
    browserSiteAllowlist,
    browserProfileKeyFile,
    browserProfileKey,
    embeddingEngine,
    embeddingBaseUrl,
    embeddingModel,
    embeddingKey,
    embeddingDailyLimit,
    transcribeEngine,
    transcribeBaseUrl,
    transcribeModel,
    transcribeKey,
    ocrLang,
    ocrBin,
    pdftotextBin,
    pdftoppmBin,
    ffmpegBin,
    whisperBin,
    oauthClientId,
    oauthClientSecret,
    oauthRedirectBase,
    oauthAuthorizeUrl,
    oauthTokenUrl,
    oauthRevokeUrl,
    oauthProviders,
    cardIssuerPartner,
    meetingRetentionDays,
    meetingMaxBytes,
    trustedProxies,
    metricsToken,
    redactValues,
  };
}
