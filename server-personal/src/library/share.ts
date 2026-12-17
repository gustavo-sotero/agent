import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId, randomToken, sha256Hex } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { getLibraryItemRow } from "./items";
import { listChunks, chunkTextForRow } from "./chunks";

export interface LibraryShareView {
  id: string;
  itemId: string;
  expiresAt: string | null;
  revokedAt: string | null;
  views: number;
  createdAt: string;
  updatedAt: string;
}

function shareView(row: any): LibraryShareView {
  return {
    id: row.id,
    itemId: row.item_id,
    expiresAt: row.expires_at ?? null,
    revokedAt: row.revoked_at ?? null,
    views: Number(row.views ?? 0),
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function createLibraryShare(
  db: Database,
  config: Config,
  userId: string,
  itemId: string,
  input: { ttlSeconds?: unknown } = {},
  opts: { now?: Date; metrics?: Metrics } = {},
): { share: LibraryShareView; token: string; url: string } {
  const now = opts.now ?? new Date();
  const item = getLibraryItemRow(db, userId, itemId);
  if (!item) throw new HttpError(404, "library_item_not_found", "Library item not found");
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
  const id = newId("lsh");
  const ts = now.toISOString();
  const expiresAt = new Date(now.getTime() + ttlSeconds * 1000).toISOString();
  db.query(
    `INSERT INTO library_shares (id, user_id, item_id, share_token_hash, expires_at, revoked_at, views, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, NULL, 0, ?, ?)`,
  ).run(id, userId, itemId, tokenHash, expiresAt, ts, ts);
  Audit.record(db, { userId, event: "library.share_created", target: id, meta: { itemId, expiresAt } }, now);
  opts.metrics?.inc("library_shares_created_total");
  const row = db.query("SELECT * FROM library_shares WHERE id = ?").get(id) as any;
  return { share: shareView(row), token, url: `${config.publicUrl}/v1/library/content/${token}` };
}

export function listLibraryShares(db: Database, userId: string, itemId?: string): LibraryShareView[] {
  const rows = itemId
    ? (db.query("SELECT * FROM library_shares WHERE user_id = ? AND item_id = ? ORDER BY created_at DESC").all(userId, itemId) as any[])
    : (db.query("SELECT * FROM library_shares WHERE user_id = ? ORDER BY created_at DESC").all(userId) as any[]);
  return rows.map(shareView);
}

export function revokeLibraryShareByHash(db: Database, userId: string, tokenHash: string, now: Date = new Date()): boolean {
  const row = db.query("SELECT * FROM library_shares WHERE user_id = ? AND share_token_hash = ?").get(userId, tokenHash) as any;
  if (!row) return false;
  db.query("UPDATE library_shares SET revoked_at = COALESCE(revoked_at, ?), updated_at = ? WHERE id = ? AND user_id = ?").run(
    now.toISOString(),
    now.toISOString(),
    row.id,
    userId,
  );
  Audit.record(db, { userId, event: "library.share_revoked", target: row.id, meta: { itemId: row.item_id } }, now);
  return true;
}

export function resolveLibraryShare(db: Database, token: string, config: Config, now: Date = new Date()): {
  status: "ok" | "expired" | "revoked" | "not_found";
  item?: { id: string; title: string; origin: string; mime: string | null; content: string; sha256: string };
  share?: LibraryShareView;
} {
  if (typeof token !== "string" || token.length < 16 || token.length > 256) return { status: "not_found" };
  const hash = sha256Hex(token);
  const row = db.query("SELECT * FROM library_shares WHERE share_token_hash = ?").get(hash) as any;
  if (!row) return { status: "not_found" };
  if (row.revoked_at) return { status: "revoked", share: shareView(row) };
  if (row.expires_at && now.getTime() >= Date.parse(row.expires_at)) return { status: "expired", share: shareView(row) };
  const item = getLibraryItemRow(db, row.user_id, row.item_id);
  if (!item) return { status: "not_found" };
  db.query("UPDATE library_shares SET views = views + 1 WHERE id = ?").run(row.id);
  const chunks = listChunks(db, item.user_id, item.id);
  const content = chunks.map((c) => chunkTextForRow(c, config)).join("\n\n");
  void config;
  return {
    status: "ok",
    share: shareView(row),
    item: { id: item.id, title: item.title, origin: item.origin, mime: item.mime ?? null, content, sha256: item.sha256 },
  };
}
