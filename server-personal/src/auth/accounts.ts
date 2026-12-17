import type { Database } from "bun:sqlite";
import { newId, nowIso } from "../shared/ids";

export interface UserRow {
  id: string;
  email: string;
  password_hash: string;
  created_at: string;
}

export function normalizeEmail(email: unknown): string {
  return typeof email === "string" ? email.trim().toLowerCase() : "";
}

export function isValidEmail(email: string): boolean {
  if (!email || email.length > 254) return false;
  return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email);
}

export function countUsers(db: Database): number {
  const row = db.query("SELECT COUNT(*) AS n FROM users").get() as { n: number };
  return row?.n ?? 0;
}

export function findUserByEmail(db: Database, email: string): UserRow | null {
  return (db.query("SELECT id, email, password_hash, created_at FROM users WHERE email = ?").get(email) as UserRow | null) ?? null;
}

export function findUserById(db: Database, id: string): UserRow | null {
  return (db.query("SELECT id, email, password_hash, created_at FROM users WHERE id = ?").get(id) as UserRow | null) ?? null;
}

export function createUser(db: Database, email: string, passwordHash: string, now: Date = new Date()): UserRow {
  const id = newId("usr");
  const createdAt = nowIso(now);
  db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(id, email, passwordHash, createdAt);
  return { id, email, password_hash: passwordHash, created_at: createdAt };
}
