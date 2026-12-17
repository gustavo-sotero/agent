import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { VaultValidationError, validateVaultItemInput } from "./envelope";

export interface VaultItemMetadata {
  id: string;
  label: string;
  origin: string;
  algorithm: string;
  createdAt: string;
  updatedAt: string;
}

export interface VaultItemEnvelope extends VaultItemMetadata {
  ciphertext: string;
  nonce: string;
}

function mapMetadata(row: any): VaultItemMetadata {
  return {
    id: row.id,
    label: row.label,
    origin: row.origin,
    algorithm: row.algorithm,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

function mapEnvelope(row: any): VaultItemEnvelope {
  return {
    ...mapMetadata(row),
    ciphertext: row.ciphertext,
    nonce: row.nonce,
  };
}

export function storeVaultItem(
  db: Database,
  userId: string,
  input: unknown,
  opts: { now?: Date; metrics?: Metrics } = {},
): VaultItemMetadata {
  let parsed;
  try {
    parsed = validateVaultItemInput(input);
  } catch (err) {
    if (err instanceof VaultValidationError) throw new HttpError(err.status, err.code, err.message);
    throw err;
  }
  const now = opts.now ?? new Date();
  const id = parsed.id ?? newId("vault");
  const exists = db.query("SELECT id FROM vault_items WHERE user_id = ? AND id = ?").get(userId, id);
  if (exists) throw new HttpError(409, "vault_item_exists", "Vault item already exists");
  const createdAt = parsed.createdAt ?? now.toISOString();
  const ts = now.toISOString();
  db.query(
    `INSERT INTO vault_items (id, user_id, label, origin, ciphertext, nonce, algorithm, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  ).run(id, userId, parsed.label, parsed.origin, parsed.ciphertext, parsed.nonce, parsed.algorithm, createdAt, ts);
  // Audit and logs carry identifiers only; ciphertext is never logged.
  Audit.record(
    db,
    { userId, event: "vault.item_stored", target: id, meta: { origin: parsed.origin, algorithm: parsed.algorithm } },
    now,
  );
  opts.metrics?.inc("vault_items_stored_total");
  const row = db.query("SELECT * FROM vault_items WHERE user_id = ? AND id = ?").get(userId, id);
  return mapMetadata(row);
}

export function listVaultItems(db: Database, userId: string): VaultItemMetadata[] {
  return (
    db.query("SELECT id, user_id, label, origin, algorithm, created_at, updated_at FROM vault_items WHERE user_id = ? ORDER BY created_at DESC, id DESC").all(userId) as any[]
  ).map(mapMetadata);
}

export function getVaultItem(db: Database, userId: string, id: string): VaultItemEnvelope | null {
  const row = db.query("SELECT * FROM vault_items WHERE user_id = ? AND id = ?").get(userId, id);
  return row ? mapEnvelope(row) : null;
}

export function deleteVaultItem(
  db: Database,
  userId: string,
  id: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): boolean {
  const res = db.query("DELETE FROM vault_items WHERE user_id = ? AND id = ?").run(userId, id);
  if (res.changes === 0) return false;
  Audit.record(db, { userId, event: "vault.item_deleted", target: id, meta: {} }, opts.now ?? new Date());
  opts.metrics?.inc("vault_items_deleted_total");
  return true;
}
