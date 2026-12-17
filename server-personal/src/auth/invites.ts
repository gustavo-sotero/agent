import type { Database } from "bun:sqlite";
import { hashToken, newId, nowIso, randomToken } from "../shared/ids";

export const INVITE_TTL_MS = 10 * 60 * 1000;

export interface CreatedInvite {
  id: string;
  token: string;
  expiresAt: string;
}

export function createInvite(db: Database, userId: string, now: Date = new Date()): CreatedInvite {
  const id = newId("inv");
  const token = randomToken(32);
  const createdAt = now.toISOString();
  const expiresAt = new Date(now.getTime() + INVITE_TTL_MS).toISOString();
  db.query("INSERT INTO invites (id, user_id, token_hash, expires_at, used_at, created_at) VALUES (?, ?, ?, ?, NULL, ?)").run(
    id,
    userId,
    hashToken(token),
    expiresAt,
    createdAt,
  );
  return { id, token, expiresAt };
}

export function hasValidInvite(db: Database, token: string, now: Date = new Date()): boolean {
  if (!token) return false;
  const row = db
    .query("SELECT id FROM invites WHERE token_hash = ? AND used_at IS NULL AND expires_at > ?")
    .get(hashToken(token), now.toISOString()) as { id: string } | null;
  return Boolean(row);
}

export function consumeInvite(db: Database, token: string, now: Date = new Date()): boolean {
  if (!token) return false;
  const res = db
    .query("UPDATE invites SET used_at = ? WHERE token_hash = ? AND used_at IS NULL AND expires_at > ?")
    .run(now.toISOString(), hashToken(token), now.toISOString());
  return res.changes === 1;
}
