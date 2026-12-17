import type { Database } from "bun:sqlite";
import { newId } from "../shared/ids";
import { isValidMailAddress } from "./transport/outbound";

export function normalizeAddress(value: unknown): string {
  if (typeof value !== "string") return "";
  const trimmed = value.trim().toLowerCase();
  // Accept "Name <addr@example.test>" shapes and keep the address.
  const bracket = /<([^<>]+)>/.exec(trimmed);
  const addr = bracket ? bracket[1].trim() : trimmed;
  return isValidMailAddress(addr) ? addr : "";
}

export function listOwners(db: Database, userId: string): string[] {
  const rows = db.query("SELECT address FROM mail_owners WHERE user_id = ? ORDER BY address ASC").all(userId) as { address: string }[];
  return rows.map((r) => r.address);
}

export function setOwners(db: Database, userId: string, addresses: string[], now: Date): void {
  db.query("DELETE FROM mail_owners WHERE user_id = ?").run(userId);
  const ts = now.toISOString();
  for (const address of [...new Set(addresses)]) {
    db.query("INSERT INTO mail_owners (id, user_id, address, created_at) VALUES (?, ?, ?, ?)").run(
      newId("own"),
      userId,
      address,
      ts,
    );
  }
  try {
    const row = db.query("SELECT address, verified_owners_json FROM mail_identities WHERE user_id = ?").get(userId) as any;
    if (row) {
      db.query("UPDATE mail_identities SET verified_owners_json = ?, updated_at = ? WHERE user_id = ?").run(
        JSON.stringify(addresses),
        ts,
        userId,
      );
    }
  } catch {
    // identity may not exist yet
  }
}

export function isVerifiedOwner(db: Database, userId: string, fromAddr: string): boolean {
  const addr = normalizeAddress(fromAddr);
  if (!addr) return false;
  const direct = db.query("SELECT 1 AS ok FROM mail_owners WHERE user_id = ? AND address = ?").get(userId, addr) as { ok: number } | null;
  if (direct) return true;
  const identity = db.query("SELECT address, verified_owners_json FROM mail_identities WHERE user_id = ?").get(userId) as
    | { address: string | null; verified_owners_json: string }
    | null;
  if (!identity) return false;
  if (identity.address && normalizeAddress(identity.address) === addr) return true;
  try {
    const owners = JSON.parse(identity.verified_owners_json ?? "[]");
    return Array.isArray(owners) && owners.some((o: any) => normalizeAddress(o) === addr);
  } catch {
    return false;
  }
}
