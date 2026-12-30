import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { normalizeInboundMail } from "./inbound";
import { evaluatePolicy } from "../policy/evaluate";
import { isVerifiedOwner, normalizeAddress } from "./owners";
import { createMailThread, recordThreadSync, touchThread } from "./threads";
import { getMessageRowByMessageId, insertMessage, messageView, parseJsonArray } from "./messages";

export interface IngestInboundOptions {
  userId?: string;
  now?: Date;
  metrics?: Metrics;
  createLibraryItem?: (input: any) => Promise<any> | any;
}

function attachmentItems(raw: unknown): { filename: string | null; contentType: string | null; sizeBytes: number; data: Uint8Array | null }[] {
  const obj = raw && typeof raw === "object" ? (raw as Record<string, unknown>) : {};
  if (!Array.isArray(obj.attachments)) return [];
  const out: { filename: string | null; contentType: string | null; sizeBytes: number; data: Uint8Array | null }[] = [];
  for (const item of obj.attachments.slice(0, 50)) {
    if (!item || typeof item !== "object") continue;
    const a = item as Record<string, unknown>;
    let data: Uint8Array | null = null;
    if (typeof a.content_base64 === "string" || typeof a.contentBase64 === "string") {
      data = Buffer.from((a.content_base64 ?? a.contentBase64) as string, "base64");
    } else if (typeof a.content === "string") {
      data = Buffer.from(a.content, "utf8");
    }
    out.push({
      filename: typeof a.filename === "string" ? a.filename.slice(0, 256) : typeof a.name === "string" ? a.name.slice(0, 256) : null,
      contentType: typeof a.content_type === "string" ? a.content_type : typeof a.contentType === "string" ? a.contentType : null,
      sizeBytes: data ? data.byteLength : typeof a.size_bytes === "number" ? a.size_bytes : typeof a.sizeBytes === "number" ? a.sizeBytes : 0,
      data,
    });
  }
  return out;
}

function resolveUser(db: Database, raw: unknown, explicit?: string): string {
  if (explicit) return explicit;
  const obj = raw && typeof raw === "object" ? (raw as Record<string, unknown>) : {};
  const fromBody = obj.user_id ?? obj.userId;
  if (typeof fromBody === "string" && fromBody.trim() !== "") return fromBody.trim();
  const users = db.query("SELECT id FROM users ORDER BY created_at ASC, id ASC LIMIT 2").all() as { id: string }[];
  if (users.length === 1) return users[0].id;
  throw new Error("user_required");
}

export async function ingestInboundMail(
  db: Database,
  config: Config,
  raw: unknown,
  opts: IngestInboundOptions = {},
): Promise<{
  duplicate: boolean;
  thread: { id: string; subject: string; label: string; ownerOnly: boolean; messageCount: number };
  message: any;
  ownerOnly: boolean;
}> {
  const now = opts.now ?? new Date();
  const normalized = normalizeInboundMail(raw, now);
  const userId = resolveUser(db, raw, opts.userId);
  const existing = getMessageRowByMessageId(db, userId, normalized.messageId);
  if (existing) {
    const thread = db.query("SELECT * FROM mail_threads WHERE id = ? AND user_id = ?").get(existing.thread_id, userId) as any;
    return {
      duplicate: true,
      thread: {
        id: thread.id,
        subject: thread.subject,
        label: thread.label,
        ownerOnly: Boolean(thread.owner_only),
        messageCount: Number(thread.message_count ?? 0),
      },
      message: messageView(existing, config),
      ownerOnly: Boolean(existing.owner_flag),
    };
  }

  const ownerOnly = isVerifiedOwner(db, userId, normalized.from);
  const rawObj = raw && typeof raw === "object" ? (raw as Record<string, unknown>) : {};
  const headers = normalized.headers ?? {};
  const findHeader = (name: string): string | undefined => {
    const lower = name.toLowerCase();
    for (const [k, v] of Object.entries(headers)) if (k.toLowerCase() === lower) return v;
    return typeof rawObj[name] === "string" ? (rawObj[name] as string) : undefined;
  };
  const parseAddressList = (value: unknown): string[] => {
    const list = Array.isArray(value) ? value : typeof value === "string" ? value.split(/[,;]/) : [];
    return list
      .map((v) => normalizeAddress(v))
      .filter((v): v is string => Boolean(v));
  };
  const toList = parseAddressList(rawObj.to ?? rawObj.to_addr ?? findHeader("to") ?? normalized.to);
  const ccList = parseAddressList(rawObj.cc ?? findHeader("cc"));
  const bccList = parseAddressList(rawObj.bcc ?? findHeader("bcc"));
  const references = parseJsonArrayFromUnknown(rawObj.references) ?? splitReferences(findHeader("references") ?? "");
  const inReplyTo = (typeof rawObj.in_reply_to === "string" ? rawObj.in_reply_to : typeof rawObj.inReplyTo === "string" ? rawObj.inReplyTo : findHeader("in-reply-to")) ?? null;

  // Thread by in-reply-to/references matching an existing message; else new thread.
  // Trust label is sticky-conservative: a thread is owner-only only while every message is from a verified owner.
  let threadId: string | null = null;
  let mergedOwner: boolean | null = null;
  const candidates = [inReplyTo ? stripBrackets(inReplyTo) : null, ...references.map(stripBrackets)].filter(Boolean) as string[];
  for (const candidate of candidates) {
    const parent = getMessageRowByMessageId(db, userId, candidate);
    if (parent) {
      threadId = parent.thread_id;
      break;
    }
  }
  if (!threadId) {
    const created = createMailThread(db, userId, { subject: normalized.subject, ownerOnly }, now);
    threadId = created.id;
  } else {
    const current = db.query("SELECT owner_only FROM mail_threads WHERE id = ? AND user_id = ?").get(threadId, userId) as { owner_only: number } | null;
    mergedOwner = Boolean(current?.owner_only) && ownerOnly;
    touchThread(db, userId, threadId, { ownerOnly: mergedOwner, subject: normalized.subject || undefined, lastMessageAt: now.toISOString() }, now);
  }

  // Import attachments into the library (size/policy guarded inside library create).
  const attachments: any[] = [];
  const attachmentsRaw = attachmentItems(raw);
  for (const att of attachmentsRaw) {
    const meta: any = {
      filename: att.filename,
      contentType: att.contentType,
      sizeBytes: att.sizeBytes,
    };
    if (att.data && att.data.byteLength > 0 && att.data.byteLength <= 500 * 1024 * 1024) {
      // Inbound attachments are external content: library.save goes through the policy gate.
      const policy = evaluatePolicy(
        db,
        {
          userId,
          tool: "library",
          action: "save",
          scope: "mail",
          target: normalized.messageId,
          payload: {
            source: "mail",
            messageId: normalized.messageId,
            filename: att.filename,
            contentType: att.contentType,
            sizeBytes: att.sizeBytes,
          },
          interactive: false,
          now,
        },
        { config, now, metrics: opts.metrics },
      );
      if (policy.decision !== "allow") {
        meta.error = policy.decision === "deny" ? "policy_denied" : "policy_approval_required";
        meta.policyReason = policy.reason;
        attachments.push(meta);
        continue;
      }
      try {
        let created: any;
        if (opts.createLibraryItem) {
          created = await opts.createLibraryItem({
            title: att.filename || "attachment",
            origin: "email",
            mime: att.contentType,
            data: att.data,
          });
        } else {
          const mod = await import("../library/items");
          created = await mod.createLibraryItem(db, config, userId, {
            title: att.filename || "attachment",
            origin: "email",
            mime: att.contentType,
            data: att.data,
          });
        }
        const item = created?.item ?? created;
        if (item?.id) {
          meta.libraryItemId = item.id;
          meta.fileId = item.fileId ?? null;
          meta.sha256 = item.sha256;
          meta.sensitive = Boolean(item.sensitive);
        }
      } catch (err) {
        meta.error = "attachment_import_failed";
      }
    }
    attachments.push(meta);
  }

  const row = insertMessage(db, {
    userId,
    threadId,
    messageId: normalized.messageId,
    direction: "inbound",
    from: normalized.from || null,
    to: toList,
    cc: ccList,
    bcc: bccList,
    subject: normalized.subject,
    body: normalized.text,
    attachments,
    references,
    inReplyTo: inReplyTo ? stripBrackets(inReplyTo) : null,
    headers,
    untrusted: !ownerOnly,
    ownerFlag: ownerOnly,
    sentAt: normalized.receivedAt,
    now,
    config,
  });
  const updatedThread = touchThread(db, userId, threadId, { ownerOnly: mergedOwner ?? ownerOnly, lastMessageAt: now.toISOString() }, now);
  recordThreadSync(db, userId, updatedThread, now, false);
  Audit.record(
    db,
    {
      userId,
      event: "mail.ingested",
      target: row.id,
      meta: {
        messageId: normalized.messageId,
        threadId,
        ownerOnly,
        untrusted: !ownerOnly,
        attachments: attachments.length,
        bodyChars: normalized.text.length,
      },
    },
    now,
  );
  opts.metrics?.inc("mail_ingested_total", { trust: ownerOnly ? "owner" : "external" });
  return {
    duplicate: false,
    thread: {
      id: updatedThread.id,
      subject: updatedThread.subject,
      label: updatedThread.label,
      ownerOnly: updatedThread.ownerOnly,
      messageCount: updatedThread.messageCount,
    },
    message: messageView(row, config),
    ownerOnly,
  };
}

function parseJsonArrayFromUnknown(value: unknown): string[] | null {
  if (typeof value === "string") {
    try {
      const parsed = JSON.parse(value);
      return Array.isArray(parsed) ? parsed.map(String) : null;
    } catch {
      return null;
    }
  }
  if (Array.isArray(value)) return value.map(String);
  return null;
}

function splitReferences(value: string): string[] {
  return value
    .split(/\s+/)
    .map((s) => s.trim())
    .filter(Boolean);
}

function stripBrackets(value: string): string {
  return value.trim().replace(/^<|>$/g, "");
}
