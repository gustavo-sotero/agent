import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId, randomToken, sha256Hex } from "../shared/ids";
import { Audit } from "../observability/audit";
import { getFileRow } from "./store";

export type ShareKind = "page" | "text" | "file";

export interface ShareLinkView {
  id: string;
  kind: ShareKind;
  title: string | null;
  fileId: string | null;
  expiresAt: string | null;
  revokedAt: string | null;
  views: number;
  createdAt: string;
  updatedAt: string;
}

export interface ShareLinkRow {
  id: string;
  user_id: string;
  file_id: string | null;
  kind: ShareKind;
  title: string | null;
  content: string | null;
  share_token_hash: string;
  expires_at: string | null;
  revoked_at: string | null;
  views: number;
  created_at: string;
  updated_at: string;
}

export function shareLinkView(row: ShareLinkRow): ShareLinkView {
  return {
    id: row.id,
    kind: row.kind,
    title: row.title,
    fileId: row.file_id ?? null,
    expiresAt: row.expires_at ?? null,
    revokedAt: row.revoked_at ?? null,
    views: Number(row.views ?? 0),
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export interface CreateShareInput {
  kind?: unknown;
  title?: unknown;
  content?: unknown;
  fileId?: unknown;
  ttlSeconds?: unknown;
}

export function createShareLink(
  db: Database,
  userId: string,
  input: CreateShareInput,
  config: Config,
  opts: { now?: Date } = {},
): { share: ShareLinkView; token: string; url: string } {
  const now = opts.now ?? new Date();
  const kindRaw = input.kind === undefined ? (input.fileId ? "file" : "page") : input.kind;
  if (kindRaw !== "page" && kindRaw !== "text" && kindRaw !== "file") {
    throw new HttpError(422, "validation_error", "kind must be page, text or file");
  }
  const kind = kindRaw as ShareKind;
  const title = typeof input.title === "string" ? input.title.trim().slice(0, 256) : null;
  let content: string | null = null;
  let fileId: string | null = null;
  if (kind === "file") {
    if (typeof input.fileId !== "string" || input.fileId.trim() === "") {
      throw new HttpError(422, "validation_error", "fileId is required for file share links");
    }
    const file = getFileRow(db, userId, input.fileId.trim());
    if (!file) throw new HttpError(404, "file_not_found", "File not found");
    fileId = file.id;
  } else {
    if (typeof input.content !== "string") throw new HttpError(422, "validation_error", "content is required");
    if (input.content.length > 2_000_000) throw new HttpError(413, "payload_too_large", "content is too large");
    content = input.content;
  }
  let ttlSeconds = config.shareLinkTtlSeconds;
  if (input.ttlSeconds !== undefined) {
    if (typeof input.ttlSeconds !== "number" || !Number.isInteger(input.ttlSeconds) || input.ttlSeconds < 1) {
      throw new HttpError(422, "validation_error", "ttlSeconds must be a positive integer");
    }
    if (input.ttlSeconds > 10 * 365 * 24 * 3600) throw new HttpError(422, "validation_error", "ttlSeconds is too large");
    ttlSeconds = input.ttlSeconds;
  }
  const token = randomToken(32);
  const tokenHash = sha256Hex(token);
  const id = newId("shr");
  const ts = now.toISOString();
  const expiresAt = new Date(now.getTime() + ttlSeconds * 1000).toISOString();
  db.query(
    `INSERT INTO share_links (id, user_id, file_id, kind, title, content, share_token_hash, expires_at, revoked_at, views, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, 0, ?, ?)`,
  ).run(id, userId, fileId, kind, title, content, tokenHash, expiresAt, ts, ts);
  Audit.record(
    db,
    { userId, event: "share.created", target: id, meta: { kind, fileId, expiresAt } },
    now,
  );
  const row = db.query("SELECT * FROM share_links WHERE id = ?").get(id) as ShareLinkRow;
  return {
    share: shareLinkView(row),
    token,
    url: `${config.publicUrl}/p/${token}`,
  };
}

export function listShareLinks(db: Database, userId: string): ShareLinkView[] {
  return (
    db.query("SELECT * FROM share_links WHERE user_id = ? ORDER BY created_at DESC, id DESC").all(userId) as ShareLinkRow[]
  ).map(shareLinkView);
}

export function getShareLinkOwner(db: Database, userId: string, id: string): ShareLinkView | null {
  const row = db.query("SELECT * FROM share_links WHERE id = ? AND user_id = ?").get(id, userId) as ShareLinkRow | null;
  return row ? shareLinkView(row) : null;
}

export interface ResolvedShare {
  status: "ok" | "expired" | "revoked" | "not_found";
  row?: ShareLinkRow;
  share?: ShareLinkView;
}

export function resolveShareToken(db: Database, token: string, now: Date = new Date()): ResolvedShare {
  if (typeof token !== "string" || token.length < 16 || token.length > 256) return { status: "not_found" };
  const hash = sha256Hex(token);
  const row = db.query("SELECT * FROM share_links WHERE share_token_hash = ?").get(hash) as ShareLinkRow | null;
  if (!row) return { status: "not_found" };
  if (row.revoked_at) return { status: "revoked", row, share: shareLinkView(row) };
  if (row.expires_at && now.getTime() >= Date.parse(row.expires_at)) {
    return { status: "expired", row, share: shareLinkView(row) };
  }
  db.query("UPDATE share_links SET views = views + 1 WHERE id = ?").run(row.id);
  const fresh = db.query("SELECT * FROM share_links WHERE id = ?").get(row.id) as ShareLinkRow;
  return { status: "ok", row: fresh, share: shareLinkView(fresh) };
}

export function revokeShareLink(db: Database, userId: string, id: string, now: Date = new Date()): boolean {
  const row = db.query("SELECT id, revoked_at FROM share_links WHERE id = ? AND user_id = ?").get(id, userId) as
    | { id: string; revoked_at: string | null }
    | null;
  if (!row) return false;
  const ts = now.toISOString();
  db.query("UPDATE share_links SET revoked_at = COALESCE(revoked_at, ?), updated_at = ? WHERE id = ? AND user_id = ?").run(
    ts,
    ts,
    id,
    userId,
  );
  Audit.record(db, { userId, event: "share.revoked", target: id, meta: {} }, now);
  return true;
}

export function deleteShareLink(db: Database, userId: string, id: string, now: Date = new Date()): boolean {
  const row = db.query("SELECT id FROM share_links WHERE id = ? AND user_id = ?").get(id, userId);
  if (!row) return false;
  db.query("DELETE FROM share_links WHERE id = ? AND user_id = ?").run(id, userId);
  Audit.record(db, { userId, event: "share.deleted", target: id, meta: {} }, now);
  return true;
}
