import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { newId } from "../shared/ids";
import { cryptoSecretFor, decryptString, encryptString } from "../security/crypto";

export const MAIL_MESSAGE_CIPHER_PURPOSE = "mail-message";

export function encryptMailText(text: string, config: Config, purpose = MAIL_MESSAGE_CIPHER_PURPOSE): string {
  return encryptString(text, cryptoSecretFor(config, purpose), purpose);
}

export function decryptMailText(cipher: string | null | undefined, config: Config | undefined, purpose = MAIL_MESSAGE_CIPHER_PURPOSE): string | null {
  if (!cipher) return null;
  if (!config) return null;
  try {
    return decryptString(cipher, cryptoSecretFor(config, purpose), purpose);
  } catch {
    return null;
  }
}

export function parseJsonArray(text: string | null | undefined): string[] {
  if (!text) return [];
  try {
    const parsed = JSON.parse(text);
    return Array.isArray(parsed) ? parsed.map((v) => String(v)) : [];
  } catch {
    return [];
  }
}

export function parseJsonAny(text: string | null | undefined, fallback: unknown = {}): any {
  if (!text) return fallback;
  try {
    return JSON.parse(text);
  } catch {
    return fallback;
  }
}

export interface MailMessageView {
  id: string;
  threadId: string;
  messageId: string;
  direction: string;
  from: string | null;
  to: string[];
  cc: string[];
  bcc: string[];
  subject: string;
  body: string | null;
  attachments: any[];
  references: string[];
  inReplyTo: string | null;
  headers: Record<string, string>;
  untrusted: boolean;
  ownerFlag: boolean;
  sentAt: string | null;
  createdAt: string;
}

export function messageView(row: any, config?: Config): MailMessageView {
  let body = row.body_text ?? null;
  if (row.body_ciphertext) {
    const decrypted = decryptMailText(row.body_ciphertext, config);
    body = decrypted !== null ? decrypted : null;
  }
  return {
    id: row.id,
    threadId: row.thread_id,
    messageId: row.message_id,
    direction: row.direction,
    from: row.from_addr ?? null,
    to: parseJsonArray(row.to_json),
    cc: parseJsonArray(row.cc_json),
    bcc: parseJsonArray(row.bcc_json),
    subject: row.subject ?? "",
    body,
    attachments: parseJsonAny(row.attachments_json, []),
    references: parseJsonArray(row.references_json),
    inReplyTo: row.in_reply_to ?? null,
    headers: parseJsonAny(row.headers_json, {}),
    untrusted: Boolean(row.untrusted),
    ownerFlag: Boolean(row.owner_flag),
    sentAt: row.sent_at ?? null,
    createdAt: row.created_at,
  };
}

export function getMessageRowByMessageId(db: Database, userId: string, messageId: string): any | null {
  const raw = String(messageId ?? "").trim();
  if (!raw) return null;
  const stripped = raw.replace(/^<|>$/g, "");
  const candidates = [...new Set([raw, stripped, `<${stripped}>`])];
  for (const candidate of candidates) {
    const row = db.query("SELECT * FROM mail_messages WHERE user_id = ? AND message_id = ?").get(userId, candidate) as any;
    if (row) return row;
  }
  return null;
}

export function listMessagesForThread(db: Database, userId: string, threadId: string, config?: Config): MailMessageView[] {
  return (db
    .query("SELECT * FROM mail_messages WHERE user_id = ? AND thread_id = ? ORDER BY COALESCE(sent_at, created_at) ASC, id ASC")
    .all(userId, threadId) as any[]).map((row) => messageView(row, config));
}

export function insertMessage(
  db: Database,
  input: {
    userId: string;
    threadId: string;
    messageId: string;
    direction?: string;
    from?: string | null;
    to?: string[];
    cc?: string[];
    bcc?: string[];
    subject?: string;
    body?: string | null;
    attachments?: unknown[];
    references?: string[];
    inReplyTo?: string | null;
    headers?: Record<string, string>;
    untrusted?: boolean;
    ownerFlag?: boolean;
    sentAt?: string | null;
    now: Date;
    config?: Config;
  },
): any {
  const id = newId("msgrow");
  const ts = input.now.toISOString();
  const bodyCipher = input.config && input.body !== undefined && input.body !== null ? encryptMailText(input.body, input.config) : null;
  db.query(
    `INSERT INTO mail_messages (id, user_id, thread_id, message_id, direction, from_addr, to_json, cc_json, bcc_json,
       subject, body_text, body_ciphertext, attachments_json, references_json, in_reply_to, headers_json, untrusted, owner_flag,
       sent_at, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  ).run(
    id,
    input.userId,
    input.threadId,
    input.messageId,
    input.direction ?? "inbound",
    input.from ?? null,
    JSON.stringify(input.to ?? []),
    JSON.stringify(input.cc ?? []),
    JSON.stringify(input.bcc ?? []),
    input.subject ?? "",
    bodyCipher ? null : (input.body ?? null),
    bodyCipher,
    JSON.stringify(input.attachments ?? []),
    JSON.stringify(input.references ?? []),
    input.inReplyTo ?? null,
    JSON.stringify(input.headers ?? {}),
    input.untrusted === false ? 0 : 1,
    input.ownerFlag ? 1 : 0,
    input.sentAt ?? null,
    ts,
    ts,
  );
  return db.query("SELECT * FROM mail_messages WHERE id = ?").get(id);
}
