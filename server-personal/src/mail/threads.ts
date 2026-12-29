import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { insertChange } from "../sync/changes";
import { listMessagesForThread, parseJsonAny, parseJsonArray } from "./messages";

export interface MailThreadView {
  id: string;
  subject: string;
  label: string;
  ownerOnly: boolean;
  messageCount: number;
  lastMessageAt: string | null;
  createdAt: string;
  updatedAt: string;
  messages?: any[];
}

function threadSummary(row: any): MailThreadView {
  return {
    id: row.id,
    subject: row.subject ?? "",
    label: row.label ?? "general",
    ownerOnly: Boolean(row.owner_only),
    messageCount: Number(row.message_count ?? 0),
    lastMessageAt: row.last_message_at ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function recordThreadSync(db: Database, userId: string, thread: MailThreadView, now: Date, deleted = false): void {
  try {
    insertChange(
      db,
      userId,
      {
        entity: "email_thread",
        id: thread.id,
        deleted,
        stamp: now.toISOString(),
        payload: deleted
          ? { id: thread.id, deleted: true, updatedAt: now.toISOString() }
          : {
              id: thread.id,
              subject: thread.subject,
              label: thread.label,
              ownerOnly: thread.ownerOnly,
              messageCount: thread.messageCount,
              updatedAt: now.toISOString(),
            },
      },
      now,
    );
  } catch {
    // sync summary best-effort
  }
}

export function listMailThreads(db: Database, userId: string): MailThreadView[] {
  return (db
    .query("SELECT * FROM mail_threads WHERE user_id = ? ORDER BY COALESCE(last_message_at, updated_at) DESC, id DESC")
    .all(userId) as any[]).map(threadSummary);
}

export function getMailThread(db: Database, userId: string, id: string, config?: Config): MailThreadView | null {
  const row = db.query("SELECT * FROM mail_threads WHERE id = ? AND user_id = ?").get(id, userId) as any;
  if (!row) return null;
  return { ...threadSummary(row), messages: listMessagesForThread(db, userId, id, config) };
}

export function createMailThread(
  db: Database,
  userId: string,
  input: { subject?: string; ownerOnly?: boolean; label?: string },
  now: Date,
): MailThreadView {
  const id = newId("thr");
  const ts = now.toISOString();
  const ownerOnly = Boolean(input.ownerOnly);
  const label = input.label ?? (ownerOnly ? "owner" : "external");
  db.query(
    `INSERT INTO mail_threads (id, user_id, subject, label, owner_only, message_count, last_message_at, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, 0, NULL, ?, ?)`,
  ).run(id, userId, (input.subject ?? "").slice(0, 998), label, ownerOnly ? 1 : 0, ts, ts);
  return threadSummary(db.query("SELECT * FROM mail_threads WHERE id = ?").get(id));
}

export function touchThread(
  db: Database,
  userId: string,
  threadId: string,
  patch: { ownerOnly?: boolean; subject?: string; lastMessageAt?: string },
  now: Date,
): MailThreadView {
  const row = db.query("SELECT * FROM mail_threads WHERE id = ? AND user_id = ?").get(threadId, userId) as any;
  if (!row) throw new HttpError(404, "mail_thread_not_found", "Mail thread not found");
  const count = db.query("SELECT COUNT(*) AS n FROM mail_messages WHERE user_id = ? AND thread_id = ?").get(userId, threadId) as { n: number };
  const ownerOnly = patch.ownerOnly === undefined ? Boolean(row.owner_only) : patch.ownerOnly;
  const label = ownerOnly ? "owner" : row.label === "owner" ? "external" : row.label ?? "external";
  const subject = patch.subject !== undefined && patch.subject !== "" ? patch.subject.slice(0, 998) : row.subject;
  const lastMessageAt = patch.lastMessageAt ?? row.last_message_at ?? now.toISOString();
  db.query(
    `UPDATE mail_threads SET subject = ?, label = ?, owner_only = ?, message_count = ?, last_message_at = ?, updated_at = ?
     WHERE id = ? AND user_id = ?`,
  ).run(subject, label, ownerOnly ? 1 : 0, Number(count.n), lastMessageAt, now.toISOString(), threadId, userId);
  return threadSummary(db.query("SELECT * FROM mail_threads WHERE id = ?").get(threadId));
}

export function deleteMailThread(
  db: Database,
  config: Config,
  userId: string,
  threadId: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): {
  ok: true;
  id: string;
  deletedMessages: number;
  deletedAttachments: number;
  deletedDerivatives: number;
  pendingDeletes: number;
} | null {
  const now = opts.now ?? new Date();
  const thread = db.query("SELECT * FROM mail_threads WHERE id = ? AND user_id = ?").get(threadId, userId) as any;
  if (!thread) return null;
  const messages = db.query("SELECT * FROM mail_messages WHERE user_id = ? AND thread_id = ?").all(userId, threadId) as any[];
  let deletedAttachments = 0;
  let deletedDerivatives = 0;
  let pendingDeletes = 0;
  const { deleteFile } = require("../files/store");
  const { deleteLibraryItem } = require("../library/retention");
  const { remainingMailAttachmentRefs, isFileReferencedElsewhere } = require("../files/refs");
  const remaining = remainingMailAttachmentRefs(db, userId, { threadId }) as { libraryItemIds: Set<string>; fileIds: Set<string> };
  const seenLibraryItems = new Set<string>();
  const seenFiles = new Set<string>();
  const pendingLibraryItems = new Set<string>();
  for (const msg of messages) {
    const attachments = parseJsonAny(msg.attachments_json, []);
    if (!Array.isArray(attachments)) continue;
    for (const att of attachments) {
      if (!att || typeof att !== "object") continue;
      if (typeof att.libraryItemId === "string" && att.libraryItemId && !seenLibraryItems.has(att.libraryItemId)) {
        seenLibraryItems.add(att.libraryItemId);
        if (remaining.libraryItemIds.has(att.libraryItemId)) continue;
        // An item first owned outside mail (upload/room/meeting) is only referenced by
        // mail; deleting the message must not delete the owner's item. Legacy/synthetic
        // attachments without the deduped item's own fileId remain mail-owned.
        const libRow = db
          .query("SELECT origin, file_id FROM library_items WHERE id = ? AND user_id = ? AND deleted_at IS NULL")
          .get(att.libraryItemId, userId) as { origin: string; file_id: string | null } | null;
        if (libRow && libRow.origin !== "email" && typeof att.fileId === "string" && att.fileId === libRow.file_id) continue;
        const res = deleteLibraryItem(db, config, userId, att.libraryItemId, {
          now,
          metrics: opts.metrics,
          fileReferenceExclusions: { mailThreadId: threadId },
        });
        if (res.deleted) deletedDerivatives += 1;
        else if (res.pendingDelete) {
          pendingDeletes += 1;
          pendingLibraryItems.add(att.libraryItemId);
        }
      }
    }
  }
  for (const msg of messages) {
    const attachments = parseJsonAny(msg.attachments_json, []);
    if (!Array.isArray(attachments)) continue;
    for (const att of attachments) {
      if (!att || typeof att !== "object") continue;
      if (typeof att.fileId !== "string" || !att.fileId || seenFiles.has(att.fileId)) continue;
      seenFiles.add(att.fileId);
      if (typeof att.libraryItemId === "string" && pendingLibraryItems.has(att.libraryItemId)) continue;
      if (remaining.fileIds.has(att.fileId)) continue;
      try {
        if (isFileReferencedElsewhere(db, userId, att.fileId, { excludeMailThreadId: threadId })) continue;
        const res = deleteFile(db, userId, att.fileId, config.dataDir, { now });
        if (res) deletedAttachments += 1;
      } catch {
        // keep shared/owned blobs; library pendingDelete reports retry state
      }
    }
    if (msg.body_file) {
      try {
        const { unlinkSync } = require("node:fs");
        const { resolveConfined } = require("../security/paths");
        unlinkSync(resolveConfined(config.dataDir, msg.body_file));
      } catch {
        // ignore already-missing body
      }
    }
  }
  // Forget guardian receipts/subscriptions/obligations derived from deleted mail.
  try {
    const { forgetGuardianBySource } = require("../guardian/confirm");
    for (const msg of messages) {
      forgetGuardianBySource(db, userId, "mail", msg.id, now);
    }
  } catch {
    // guardian tables may be absent in isolated tests
  }
  // Remove inbound body copies for these message ids.
  for (const msg of messages) {
    try {
      const inbound = db.query("SELECT body_file FROM mail_inbound_messages WHERE user_id = ? AND message_id = ?").get(userId, msg.message_id) as any;
      if (inbound?.body_file) {
        const { unlinkSync } = require("node:fs");
        const { resolveConfined } = require("../security/paths");
        unlinkSync(resolveConfined(config.dataDir, inbound.body_file));
      }
      db.query("DELETE FROM mail_inbound_messages WHERE user_id = ? AND message_id = ?").run(userId, msg.message_id);
    } catch {
      // ignore
    }
  }
  db.query("DELETE FROM mail_drafts WHERE user_id = ? AND thread_id = ?").run(userId, threadId);
  db.query("DELETE FROM mail_messages WHERE user_id = ? AND thread_id = ?").run(userId, threadId);
  db.query("DELETE FROM mail_threads WHERE id = ? AND user_id = ?").run(threadId, userId);
  recordThreadSync(db, userId, threadSummary(thread), now, true);
  try {
    insertChange(db, userId, { entity: "email_thread", id: threadId, deleted: true, stamp: now.toISOString(), payload: { id: threadId, deleted: true, updatedAt: now.toISOString() } }, now);
  } catch {
    // ignore duplicate summary error
  }
  try {
    const { purgeDerivativesForTargets } = require("../sync/derivatives");
    purgeDerivativesForTargets(db, userId, [
      { entity: "email_thread", id: threadId },
      ...messages.map((m) => ({ entity: "mail_message", id: String(m.id) })),
    ]);
  } catch {
    // derivative cleanup best-effort
  }
  Audit.record(
    db,
    {
      userId,
      event: "mail.thread_deleted",
      target: threadId,
      meta: { deletedMessages: messages.length, deletedAttachments, deletedDerivatives, pendingDeletes },
    },
    now,
  );
  opts.metrics?.inc("mail_threads_deleted_total");
  return { ok: true, id: threadId, deletedMessages: messages.length, deletedAttachments, deletedDerivatives, pendingDeletes };
}
