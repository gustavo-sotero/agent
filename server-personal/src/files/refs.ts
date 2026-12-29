import type { Database } from "bun:sqlite";

function parseAttachments(text: string | null | undefined): any[] {
  if (!text) return [];
  try {
    const parsed = JSON.parse(text);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

export interface MailAttachmentReferenceSets {
  libraryItemIds: Set<string>;
  fileIds: Set<string>;
}

/** References held by mail messages that are not being deleted. */
export function remainingMailAttachmentRefs(
  db: Database,
  userId: string,
  exclude: { threadId?: string; messageIds?: Set<string> } = {},
): MailAttachmentReferenceSets {
  const rows = db.query("SELECT id, thread_id, attachments_json FROM mail_messages WHERE user_id = ?").all(userId) as any[];
  const libraryItemIds = new Set<string>();
  const fileIds = new Set<string>();
  for (const row of rows) {
    if (exclude.threadId && row.thread_id === exclude.threadId) continue;
    if (exclude.messageIds?.has(row.id)) continue;
    for (const att of parseAttachments(row.attachments_json)) {
      if (!att || typeof att !== "object") continue;
      if (typeof att.libraryItemId === "string" && att.libraryItemId) libraryItemIds.add(att.libraryItemId);
      if (typeof att.fileId === "string" && att.fileId) fileIds.add(att.fileId);
    }
  }
  return { libraryItemIds, fileIds };
}

export function isFileReferencedElsewhere(
  db: Database,
  userId: string,
  fileId: string,
  opts: {
    excludeLibraryItemIds?: Set<string>;
    excludeMailThreadId?: string;
    excludeMailMessageIds?: Set<string>;
    excludeMeetingId?: string;
    excludeRoomSharedFileId?: string;
  } = {},
): boolean {
  const excludeLibraryItemIds = opts.excludeLibraryItemIds ?? new Set<string>();
  const libRows = db.query("SELECT id FROM library_items WHERE user_id = ? AND file_id = ? AND deleted_at IS NULL").all(userId, fileId) as { id: string }[];
  if (libRows.some((row) => !excludeLibraryItemIds.has(row.id))) return true;
  if (opts.excludeMeetingId !== undefined) {
    const meeting = db
      .query("SELECT 1 AS n FROM meeting_media WHERE user_id = ? AND file_id = ? AND meeting_id != ? LIMIT 1")
      .get(userId, fileId, opts.excludeMeetingId);
    if (meeting) return true;
  } else {
    const meeting = db.query("SELECT 1 AS n FROM meeting_media WHERE user_id = ? AND file_id = ? LIMIT 1").get(userId, fileId);
    if (meeting) return true;
  }
  const room = db.query("SELECT id FROM room_shared_files WHERE user_id = ? AND file_id = ?").all(userId, fileId) as { id: string }[];
  if (room.some((row) => row.id !== opts.excludeRoomSharedFileId)) return true;
  const mailRefs = remainingMailAttachmentRefs(db, userId, {
    threadId: opts.excludeMailThreadId,
    messageIds: opts.excludeMailMessageIds,
  });
  if (mailRefs.fileIds.has(fileId)) return true;
  return false;
}
