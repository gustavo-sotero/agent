import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { isValidMailAddress } from "./transport/outbound";
import { getMailIdentity } from "./identities";
import { normalizeAddress } from "./owners";
import { getMessageRowByMessageId, parseJsonArray, parseJsonAny } from "./messages";
import { cryptoSecretFor, decryptString, encryptString } from "../security/crypto";

export const MAIL_DRAFT_CIPHER_PURPOSE = "mail-draft";

export function draftBody(row: any, config?: Config): string {
  if (row?.body_ciphertext) {
    if (!config) return "";
    try {
      return decryptString(row.body_ciphertext, cryptoSecretFor(config, MAIL_DRAFT_CIPHER_PURPOSE), MAIL_DRAFT_CIPHER_PURPOSE);
    } catch {
      return "";
    }
  }
  return String(row?.body_text ?? "");
}

export const ASSISTANT_DISCLOSURE_LINE = "This message was sent with the help of an AI assistant.";

export interface MailDraftView {
  id: string;
  threadId: string | null;
  inReplyTo: string | null;
  to: string[];
  cc: string[];
  bcc: string[];
  subject: string;
  body: string;
  assistantDisclosure: boolean;
  state: string;
  sentMessageId: string | null;
  createdAt: string;
  updatedAt: string;
}

export function draftView(row: any, config?: Config): MailDraftView {
  return {
    id: row.id,
    threadId: row.thread_id ?? null,
    inReplyTo: row.in_reply_to ?? null,
    to: parseJsonArray(row.to_json),
    cc: parseJsonArray(row.cc_json),
    bcc: parseJsonArray(row.bcc_json),
    subject: row.subject ?? "",
    body: draftBody(row, config),
    assistantDisclosure: Boolean(row.assistant_disclosure),
    state: row.state,
    sentMessageId: row.sent_message_id ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function normalizeRecipients(value: unknown, label = "recipient"): string[] {
  if (value === undefined || value === null || value === "") return [];
  const list = Array.isArray(value) ? value : typeof value === "string" ? value.split(/[,;]/) : null;
  if (!list) throw new HttpError(422, "validation_error", `${label} must be a string or array of addresses`);
  if (list.length > 100) throw new HttpError(422, "validation_error", `too many ${label}s`);
  const out: string[] = [];
  for (const raw of list) {
    if (typeof raw !== "string") throw new HttpError(422, "validation_error", `${label} is invalid`);
    const trimmed = raw.trim();
    if (!trimmed) continue;
    const match = /<([^<>]+)>/.exec(trimmed);
    const addr = (match ? match[1] : trimmed).trim().toLowerCase();
    if (!isValidMailAddress(addr)) throw new HttpError(422, "validation_error", `Invalid email address: ${trimmed.slice(0, 80)}`);
    if (!out.includes(addr)) out.push(addr);
  }
  return out;
}

function stripBrackets(value: string): string {
  return value.trim().replace(/^<|>$/g, "");
}

export function expandReplyAll(
  db: Database,
  userId: string,
  parent: any,
  selfAddress: string | null,
): { to: string[]; cc: string[] } {
  const self = selfAddress ? normalizeAddress(selfAddress) : "";
  const parentFrom = normalizeAddress(parent.from_addr ?? "");
  const parentTo = parseJsonArray(parent.to_json).map(normalizeAddress).filter(Boolean);
  const parentCc = parseJsonArray(parent.cc_json).map(normalizeAddress).filter(Boolean);
  const to: string[] = [];
  const cc: string[] = [];
  const add = (list: string[], addr: string) => {
    if (!addr || addr === self || list.includes(addr) || to.includes(addr)) return;
    list.push(addr);
  };
  if (parent.direction === "outbound" && parentFrom === self) {
    for (const addr of parentTo) add(to, addr);
    for (const addr of parentCc) add(cc, addr);
  } else {
    if (parentFrom) add(to, parentFrom);
    for (const addr of parentTo) add(cc, addr);
    for (const addr of parentCc) add(cc, addr);
  }
  if (to.length === 0 && cc.length > 0) {
    to.push(cc.shift()!);
  }
  return { to, cc };
}

export interface CreateDraftOptions {
  now?: Date;
  metrics?: Metrics;
  idempotencyKey?: string | null;
}

export function createMailDraft(
  db: Database,
  config: Config,
  userId: string,
  input: any,
  opts: CreateDraftOptions = {},
): { draft: MailDraftView; duplicate: boolean } {
  if (!input || typeof input !== "object" || Array.isArray(input)) {
    throw new HttpError(422, "validation_error", "Request body must be a JSON object");
  }
  const now = opts.now ?? new Date();
  const idempotencyKey =
    typeof input.idempotencyKey === "string" && input.idempotencyKey.trim()
      ? input.idempotencyKey.trim()
      : typeof opts.idempotencyKey === "string" && opts.idempotencyKey.trim()
        ? opts.idempotencyKey.trim()
        : null;
  if (idempotencyKey) {
    const existing = db.query("SELECT * FROM mail_drafts WHERE user_id = ? AND idempotency_key = ?").get(userId, idempotencyKey) as any;
    if (existing) return { draft: draftView(existing, config), duplicate: true };
  }
  const identity = getMailIdentity(db, userId, config);
  const selfAddress = identity.address ?? config.mailEgressFrom ?? null;
  const replyAll = input.replyAll === true || input.mode === "reply_all" || input.replyAll === "true";
  let parent: any = null;
  const inReplyToRaw = input.inReplyTo ?? input.in_reply_to ?? null;
  const threadIdInput = typeof input.threadId === "string" ? input.threadId : null;
  if (inReplyToRaw) {
    const key = stripBrackets(String(inReplyToRaw));
    parent = getMessageRowByMessageId(db, userId, key);
    if (!parent) throw new HttpError(404, "mail_message_not_found", "Parent message not found");
  } else if (replyAll || threadIdInput) {
    if (threadIdInput) {
      parent = db.query("SELECT * FROM mail_messages WHERE user_id = ? AND thread_id = ? ORDER BY COALESCE(sent_at, created_at) DESC, id DESC LIMIT 1").get(userId, threadIdInput);
    }
    if (!parent) {
      throw new HttpError(
        422,
        "validation_error",
        replyAll ? "reply-all requires inReplyTo or a thread with messages" : "reply requires a thread with messages",
      );
    }
  }
  const bodyRaw = input.body ?? input.text ?? input.bodyText ?? "";
  if (typeof bodyRaw !== "string") throw new HttpError(422, "validation_error", "body must be a string");
  if (bodyRaw.length > 1_000_000) throw new HttpError(413, "payload_too_large", "body is too large");
  let to: string[];
  let cc: string[];
  let bcc = normalizeRecipients(input.bcc, "bcc");
  if (replyAll) {
    const expanded = expandReplyAll(db, userId, parent, selfAddress);
    to = expanded.to;
    cc = expanded.cc;
    const extraCc = normalizeRecipients(input.cc, "cc");
    for (const addr of extraCc) if (!cc.includes(addr) && !to.includes(addr)) cc.push(addr);
  } else {
    const explicitTo = normalizeRecipients(input.to, "to");
    cc = normalizeRecipients(input.cc, "cc");
    if (explicitTo.length > 0 || !parent) {
      to = explicitTo;
    } else {
      // A normal reply addressed only by threadId replies to the parent's sender (or, for an
      // outbound parent, its first external recipient), never to the user's own address.
      const self = selfAddress ? normalizeAddress(selfAddress) : "";
      const parentFrom = normalizeAddress(parent.from_addr ?? "");
      if (parent.direction === "outbound" && parentFrom === self) {
        to = parseJsonArray(parent.to_json)
          .map(normalizeAddress)
          .filter((addr): addr is string => Boolean(addr) && addr !== self);
        to = to.slice(0, 1);
      } else {
        to = parentFrom && parentFrom !== self ? [parentFrom] : [];
      }
    }
  }
  for (const addr of [...to, ...cc, ...bcc]) {
    // normalize already validated; dedupe bcc against to/cc
    if ((to.includes(addr) || cc.includes(addr)) && bcc.includes(addr)) {
      bcc = bcc.filter((b) => b !== addr);
    }
  }
  if (to.length === 0) throw new HttpError(422, "validation_error", "At least one recipient is required");
  const subjectRaw = input.subject !== undefined ? input.subject : parent ? `Re: ${parent.subject ?? ""}`.trim() : "";
  if (typeof subjectRaw !== "string") throw new HttpError(422, "validation_error", "subject must be a string");
  const subject = subjectRaw.slice(0, 998);
  const assistantDisclosure =
    input.assistantDisclosure === undefined ? identity.assistantDisclosure : Boolean(input.assistantDisclosure);
  const threadId = threadIdInput ?? parent?.thread_id ?? null;
  const inReplyTo = parent?.message_id ?? (inReplyToRaw ? stripBrackets(String(inReplyToRaw)) : null);
  const id = newId("drf");
  const ts = now.toISOString();
  const bodyCipher = encryptString(bodyRaw, cryptoSecretFor(config, MAIL_DRAFT_CIPHER_PURPOSE), MAIL_DRAFT_CIPHER_PURPOSE);
  db.query(
    `INSERT INTO mail_drafts (id, user_id, thread_id, in_reply_to, to_json, cc_json, bcc_json, subject, body_text, body_ciphertext,
       assistant_disclosure, idempotency_key, state, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, '', ?, ?, ?, 'draft', ?, ?)`,
  ).run(
    id,
    userId,
    threadId,
    inReplyTo,
    JSON.stringify(to),
    JSON.stringify(cc),
    JSON.stringify(bcc),
    subject,
    bodyCipher,
    assistantDisclosure ? 1 : 0,
    idempotencyKey,
    ts,
    ts,
  );
  Audit.record(
    db,
    { userId, event: "mail.draft_created", target: id, meta: { recipients: to.length + cc.length + bcc.length, replyAll, assistantDisclosure } },
    now,
  );
  opts.metrics?.inc("mail_drafts_created_total");
  return { draft: draftView(db.query("SELECT * FROM mail_drafts WHERE id = ?").get(id), config), duplicate: false };
}

export function getMailDraftRow(db: Database, userId: string, id: string): any | null {
  return (db.query("SELECT * FROM mail_drafts WHERE id = ? AND user_id = ?").get(id, userId) as any) ?? null;
}

export function listMailDrafts(db: Database, userId: string, config?: Config): MailDraftView[] {
  return (db.query("SELECT * FROM mail_drafts WHERE user_id = ? ORDER BY created_at DESC, id DESC").all(userId) as any[]).map((row) =>
    draftView(row, config),
  );
}

export function cancelMailDraft(db: Database, userId: string, id: string, now: Date = new Date(), config?: Config): MailDraftView {
  const row = getMailDraftRow(db, userId, id);
  if (!row) throw new HttpError(404, "mail_draft_not_found", "Draft not found");
  if (row.state !== "draft") throw new HttpError(409, "mail_draft_not_draft", `Draft is already ${row.state}`);
  db.query("DELETE FROM mail_drafts WHERE id = ? AND user_id = ?").run(id, userId);
  Audit.record(db, { userId, event: "mail.draft_cancelled", target: id, meta: {} }, now);
  return draftView(row, config);
}
