import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { newId } from "../shared/ids";
import { cryptoSecretFor, decryptString, encryptString } from "../security/crypto";

export interface LibraryChunkRow {
  id: string;
  user_id: string;
  item_id: string;
  chunk_index: number;
  text: string | null;
  text_ciphertext: string | null;
  text_nonce: string | null;
  token_count: number;
  embedding: Uint8Array | null;
  embedding_engine: string | null;
  source_location: string | null;
  created_at: string;
}

export function estimateTokens(text: string): number {
  return Math.max(1, Math.ceil(String(text).length / 4));
}

/** Chunks text into ~800-token windows (bounded ~3200 chars), preferring paragraph breaks. */
export function chunkText(text: string, targetTokens = 800): { text: string; tokenCount: number }[] {
  const clean = String(text ?? "").replace(/\r\n/g, "\n").trim();
  if (!clean) return [];
  const maxChars = Math.max(200, targetTokens * 4);
  const paragraphs = clean.split(/\n{2,}/);
  const chunks: string[] = [];
  let current = "";
  const flush = () => {
    const trimmed = current.trim();
    if (trimmed) chunks.push(trimmed);
    current = "";
  };
  const hardWrap = (para: string) => {
    for (let i = 0; i < para.length; i += maxChars) {
      const part = para.slice(i, i + maxChars).trim();
      if (part) chunks.push(part);
    }
  };
  for (const para of paragraphs) {
    if (para.length > maxChars) {
      // Oversized paragraphs are split without dropping their tail, even when a buffer exists.
      flush();
      hardWrap(para);
      continue;
    }
    if (current.length + para.length + 2 > maxChars && current.trim() !== "") flush();
    current += (current ? "\n\n" : "") + para;
  }
  flush();
  return chunks.map((c) => ({ text: c, tokenCount: estimateTokens(c) }));
}

export interface InsertChunkInput {
  itemId: string;
  chunkIndex: number;
  text: string;
  tokenCount: number;
  embedding?: Float32Array | number[] | null;
  embeddingEngine?: string | null;
  sourceLocation?: string | null;
  sensitive: boolean;
  now: Date;
}

export function insertChunk(
  db: Database,
  config: Config,
  userId: string,
  input: InsertChunkInput,
): string {
  const id = newId("chk");
  const secret = cryptoSecretFor(config, "library-content");
  const encrypted = input.sensitive;
  const plaintextForFts = encrypted ? "" : input.text;
  const textCipher = encrypted ? encryptString(input.text, secret, "library-content") : null;
  const textNonce = encrypted ? "server-encrypted" : null;
  const embeddingBlob = input.embedding ? Buffer.from(new Float32Array(input.embedding).buffer) : null;
  db.query(
    `INSERT INTO library_chunks (id, user_id, item_id, chunk_index, text, text_ciphertext, text_nonce, token_count,
       embedding, embedding_engine, source_location, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  ).run(
    id,
    userId,
    input.itemId,
    input.chunkIndex,
    encrypted ? null : input.text,
    textCipher,
    textNonce,
    input.tokenCount,
    embeddingBlob,
    input.embeddingEngine ?? null,
    input.sourceLocation ?? null,
    input.now.toISOString(),
  );
  db.query("INSERT INTO library_chunks_fts (text, chunk_id, item_id) VALUES (?, ?, ?)").run(
    plaintextForFts,
    id,
    input.itemId,
  );
  return id;
}

export function chunkTextForRow(row: LibraryChunkRow, config: Config): string {
  if (row.text !== null && row.text !== undefined) return row.text;
  if (!row.text_ciphertext) return "";
  const secret = cryptoSecretFor(config, "library-content");
  try {
    return decryptString(row.text_ciphertext, secret, "library-content");
  } catch {
    return "";
  }
}

export function listChunks(db: Database, userId: string, itemId: string): LibraryChunkRow[] {
  return db
    .query("SELECT * FROM library_chunks WHERE user_id = ? AND item_id = ? ORDER BY chunk_index ASC")
    .all(userId, itemId) as LibraryChunkRow[];
}

export function deleteChunksForItem(db: Database, userId: string, itemId: string): number {
  db.query("DELETE FROM library_chunks_fts WHERE item_id = ? AND chunk_id IN (SELECT id FROM library_chunks WHERE user_id = ? AND item_id = ?)").run(
    itemId,
    userId,
    itemId,
  );
  // Also remove any orphaned FTS rows for the item.
  try {
    db.query("DELETE FROM library_chunks_fts WHERE item_id = ?").run(itemId);
  } catch {
    // ignore
  }
  const res = db.query("DELETE FROM library_chunks WHERE user_id = ? AND item_id = ?").run(userId, itemId);
  return res.changes;
}

export function insertDerivative(
  db: Database,
  config: Config,
  userId: string,
  input: { itemId: string; kind: string; content: string; sensitive: boolean; meta?: unknown; now: Date },
): string {
  const id = newId("der");
  const secret = cryptoSecretFor(config, "library-content");
  const cipher = input.sensitive ? encryptString(input.content, secret, "library-content") : null;
  db.query(
    `INSERT INTO library_derivatives (id, user_id, item_id, kind, content, content_ciphertext, content_nonce, meta_json, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  ).run(
    id,
    userId,
    input.itemId,
    input.kind,
    input.sensitive ? null : input.content,
    cipher,
    input.sensitive ? "server-encrypted" : null,
    JSON.stringify(input.meta ?? {}),
    input.now.toISOString(),
  );
  return id;
}

export function listDerivatives(db: Database, config: Config, userId: string, itemId: string): { kind: string; content: string; meta: unknown }[] {
  const rows = db
    .query("SELECT * FROM library_derivatives WHERE user_id = ? AND item_id = ? ORDER BY created_at ASC")
    .all(userId, itemId) as any[];
  const secret = cryptoSecretFor(config, "library-content");
  return rows.map((row) => {
    let content = row.content ?? "";
    if (row.content_ciphertext) {
      try {
        content = decryptString(row.content_ciphertext, secret, "library-content");
      } catch {
        content = "";
      }
    }
    let meta: unknown = {};
    try {
      meta = JSON.parse(row.meta_json ?? "{}");
    } catch {
      meta = {};
    }
    return { kind: row.kind, content, meta };
  });
}
