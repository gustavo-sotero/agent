import type { Database } from "bun:sqlite";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { createHmac } from "node:crypto";
import type { Config } from "../shared/config";
import { constantTimeEqual, sha256Hex } from "../shared/ids";
import { resolveConfined } from "../security/paths";
import { cryptoSecretFor, decryptString, encryptString } from "../security/crypto";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";

export const MAIL_INBOUND_BODY_LIMIT = 1024 * 1024;
export const MAIL_INBOUND_WINDOW_MS = 5 * 60 * 1000;
export const MAIL_LARGE_BODY_CHARS = 60_000;
export const MAIL_PREVIEW_CHARS = 500;

export interface MailAttachmentMeta {
  filename: string | null;
  contentType: string | null;
  sizeBytes: number | null;
}

export interface NormalizedInboundMail {
  messageId: string;
  from: string;
  to: string;
  subject: string;
  text: string;
  headers: Record<string, string>;
  attachments: MailAttachmentMeta[];
  receivedAt: string;
  untrusted: true;
  trust: "external_data";
  raw: Record<string, unknown>;
}

export class MailInboundError extends Error {
  status: number;
  code: string;
  constructor(status: number, code: string, message: string) {
    super(message);
    this.name = "MailInboundError";
    this.status = status;
    this.code = code;
  }
}

function headerValue(headers: Record<string, unknown>, name: string): string | undefined {
  const lower = name.toLowerCase();
  for (const [k, v] of Object.entries(headers)) {
    if (k.toLowerCase() === lower && typeof v === "string") return v;
  }
  return undefined;
}

function cleanStr(value: unknown, max = 2048): string {
  return typeof value === "string" ? value.slice(0, max) : "";
}

export function normalizeInboundMail(raw: unknown, now: Date = new Date()): NormalizedInboundMail {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    throw new MailInboundError(422, "validation_error", "Mail payload must be a JSON object");
  }
  const obj = raw as Record<string, unknown>;
  let headers: Record<string, string> = {};
  if (obj.headers !== undefined) {
    if (!obj.headers || typeof obj.headers !== "object" || Array.isArray(obj.headers)) {
      throw new MailInboundError(422, "validation_error", "headers must be an object");
    }
    for (const [k, v] of Object.entries(obj.headers as Record<string, unknown>)) {
      if (typeof v === "string" && k.length <= 128 && v.length <= 4096) headers[k] = v;
      if (Object.keys(headers).length >= 64) break;
    }
  }
  const messageId = cleanStr(obj.message_id ?? obj.messageId ?? headerValue(headers, "message-id"), 256).trim();
  if (!messageId) throw new MailInboundError(422, "validation_error", "message_id is required");
  const from = cleanStr(obj.from, 512).trim();
  const to = cleanStr(obj.to, 512).trim();
  const subject = cleanStr(obj.subject, 998);
  const bodyRaw = obj.body ?? obj.text ?? obj.plain ?? "";
  if (typeof bodyRaw !== "string") {
    throw new MailInboundError(422, "validation_error", "body must be a string");
  }
  const attachments: MailAttachmentMeta[] = [];
  if (Array.isArray(obj.attachments)) {
    for (const item of obj.attachments.slice(0, 100)) {
      if (!item || typeof item !== "object") continue;
      const a = item as Record<string, unknown>;
      attachments.push({
        filename: typeof a.filename === "string" ? a.filename.slice(0, 256) : typeof a.name === "string" ? a.name.slice(0, 256) : null,
        contentType: typeof a.content_type === "string" ? a.content_type.slice(0, 128) : typeof a.contentType === "string" ? a.contentType.slice(0, 128) : null,
        sizeBytes: typeof a.size_bytes === "number" && Number.isFinite(a.size_bytes) ? Math.trunc(a.size_bytes) : typeof a.sizeBytes === "number" ? Math.trunc(a.sizeBytes) : null,
      });
    }
  }
  const receivedAt = now.toISOString();
  return {
    messageId,
    from,
    to,
    subject,
    text: bodyRaw,
    headers,
    attachments,
    receivedAt,
    untrusted: true,
    trust: "external_data",
    raw: obj,
  };
}

export function mailInboundSignature(secret: string, timestamp: string | number, rawBody: string): string {
  return createHmac("sha256", secret).update(`${timestamp}.${rawBody}`, "utf8").digest("hex");
}

export function verifyMailInboundSignature(input: {
  secret: string;
  timestamp: string | null | undefined;
  signature: string | null | undefined;
  rawBody: string;
  nowMs?: number;
  windowMs?: number;
}): { ok: boolean; reason?: string } {
  if (!input.timestamp || !input.signature) return { ok: false, reason: "missing_signature" };
  if (!/^\d+$/.test(input.timestamp)) return { ok: false, reason: "invalid_timestamp" };
  const ts = Number(input.timestamp);
  const tsMs = input.timestamp.length >= 13 ? ts : ts * 1000;
  const nowMs = input.nowMs ?? Date.now();
  const windowMs = input.windowMs ?? MAIL_INBOUND_WINDOW_MS;
  if (!Number.isFinite(tsMs) || Math.abs(nowMs - tsMs) > windowMs) {
    return { ok: false, reason: "timestamp_out_of_range" };
  }
  const expected = mailInboundSignature(input.secret, input.timestamp, input.rawBody);
  const raw = input.signature.trim();
  const candidates = raw
    .split(/\s+/)
    .map((s) => s.replace(/^sha256=/i, "").toLowerCase())
    .filter(Boolean);
  const ok = candidates.some((c) => constantTimeEqual(expected, c));
  return ok ? { ok: true } : { ok: false, reason: "invalid_signature" };
}

export interface StoreInboundResult {
  duplicate: boolean;
  id?: number;
  normalized: NormalizedInboundMail;
  preview: string;
  truncated: boolean;
  bodyFile: string | null;
}

function storeLargeMailBody(dataDir: string, userId: string, messageId: string, body: string, config: Config): { relPath: string; absPath: string } {
  const userKey = /^[A-Za-z0-9_-]{1,128}$/.test(userId) ? userId : sha256Hex(userId).slice(0, 32);
  const key = sha256Hex(messageId).slice(0, 32);
  const relDir = join("files", userKey, `mail-${key}`);
  mkdirSync(resolveConfined(dataDir, relDir), { recursive: true });
  const relPath = join(relDir, "body.txt").split("\\").join("/");
  const absPath = resolveConfined(dataDir, relPath);
  const cipher = encryptString(body, cryptoSecretFor(config, "mail-inbound-body"), "mail-inbound-body");
  writeFileSync(absPath, cipher, { encoding: "utf8", mode: 0o600 });
  return { relPath, absPath };
}

export function decryptInboundPreview(row: any, config: Config): string {
  if (row?.body_preview_ciphertext) {
    try {
      return decryptString(row.body_preview_ciphertext, cryptoSecretFor(config, "mail-inbound-preview"), "mail-inbound-preview");
    } catch {
      return "";
    }
  }
  return String(row?.body_preview ?? "");
}

export function decryptInboundRaw(row: any, config: Config): any {
  if (row?.raw_ciphertext) {
    try {
      return JSON.parse(decryptString(row.raw_ciphertext, cryptoSecretFor(config, "mail-inbound-raw"), "mail-inbound-raw"));
    } catch {
      return null;
    }
  }
  try {
    return JSON.parse(row?.raw_json ?? "{}");
  } catch {
    return null;
  }
}

export function decryptInboundBodyFile(dataDir: string, relPath: string, config: Config): string | null {
  try {
    const abs = resolveConfined(dataDir, relPath);
    if (!existsSync(abs)) return null;
    const raw = readFileSync(abs, "utf8");
    if (raw.startsWith("v1:")) {
      return decryptString(raw, cryptoSecretFor(config, "mail-inbound-body"), "mail-inbound-body");
    }
    return raw;
  } catch {
    return null;
  }
}

export function resolveInboundUser(db: Database, raw: unknown): string {
  const obj = raw && typeof raw === "object" ? (raw as Record<string, unknown>) : {};
  const explicit = obj.user_id ?? obj.userId;
  if (typeof explicit === "string" && explicit.trim() !== "") {
    const row = db.query("SELECT id FROM users WHERE id = ?").get(explicit.trim()) as { id: string } | null;
    if (!row) throw new MailInboundError(404, "user_not_found", "Unknown user for inbound mail");
    return row.id;
  }
  const users = db.query("SELECT id FROM users ORDER BY created_at ASC, id ASC LIMIT 2").all() as { id: string }[];
  if (users.length === 1) return users[0].id;
  if (users.length === 0) throw new MailInboundError(404, "user_not_found", "No user account exists for inbound mail");
  throw new MailInboundError(422, "user_required", "userId is required when multiple accounts exist");
}

export function storeInboundMail(
  db: Database,
  config: Config,
  raw: unknown,
  opts: { userId?: string; now?: Date; metrics?: Metrics } = {},
): StoreInboundResult {
  const now = opts.now ?? new Date();
  const normalized = normalizeInboundMail(raw, now);
  const userId = opts.userId ?? resolveInboundUser(db, raw);
  const existing = db
    .query("SELECT * FROM mail_inbound_messages WHERE user_id = ? AND message_id = ?")
    .get(userId, normalized.messageId) as any | null;
  if (existing) {
    return {
      duplicate: true,
      id: existing.id,
      normalized,
      preview: decryptInboundPreview(existing, config),
      truncated: Boolean(existing.body_file),
      bodyFile: existing.body_file,
    };
  }
  const truncated = normalized.text.length > MAIL_LARGE_BODY_CHARS;
  let bodyFile: string | null = null;
  let preview: string;
  if (truncated) {
    const saved = storeLargeMailBody(config.dataDir, userId, normalized.messageId, normalized.text, config);
    bodyFile = saved.relPath;
    preview = normalized.text.slice(0, MAIL_PREVIEW_CHARS);
  } else {
    preview = normalized.text.slice(0, MAIL_LARGE_BODY_CHARS);
  }
  const rawJson = JSON.stringify({
    ...normalized,
    preview,
    truncated,
    bodyFile,
    // Large bodies are stored only in the file; raw_json keeps the bounded preview.
    text: truncated ? undefined : normalized.text,
    raw: undefined,
  });
  const rawCipher = encryptString(rawJson, cryptoSecretFor(config, "mail-inbound-raw"), "mail-inbound-raw");
  const previewCipher = encryptString(preview, cryptoSecretFor(config, "mail-inbound-preview"), "mail-inbound-preview");
  const res = db
    .query(
      `INSERT OR IGNORE INTO mail_inbound_messages (user_id, message_id, from_addr, to_addr, subject, body_preview, body_preview_ciphertext, body_file,
         body_chars, raw_json, raw_ciphertext, untrusted, created_at)
       VALUES (?, ?, ?, ?, ?, NULL, ?, ?, ?, '{}', ?, 1, ?)`,
    )
    .run(
      userId,
      normalized.messageId,
      normalized.from,
      normalized.to,
      normalized.subject,
      previewCipher,
      bodyFile,
      normalized.text.length,
      rawCipher,
      now.toISOString(),
    );
  if (res.changes === 0) {
    // A concurrent/retried delivery inserted the same (user_id, message_id) first;
    // return the stored row as a 202 duplicate instead of surfacing SQLITE_CONSTRAINT.
    const raced = db
      .query("SELECT * FROM mail_inbound_messages WHERE user_id = ? AND message_id = ?")
      .get(userId, normalized.messageId) as any | null;
    if (raced) {
      return {
        duplicate: true,
        id: raced.id,
        normalized,
        preview: decryptInboundPreview(raced, config),
        truncated: Boolean(raced.body_file),
        bodyFile: raced.body_file,
      };
    }
  }
  Audit.record(
    db,
    {
      userId,
      event: "mail.inbound_received",
      target: normalized.messageId,
      meta: { messageId: normalized.messageId, untrusted: true, truncated, bodyFile, chars: normalized.text.length },
    },
    now,
  );
  opts.metrics?.inc("mail_inbound_total", { outcome: truncated ? "truncated" : "stored" });
  return { duplicate: false, id: Number(res.lastInsertRowid), normalized, preview, truncated, bodyFile };
}
