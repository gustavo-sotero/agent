import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { listChunks, chunkTextForRow, type LibraryChunkRow } from "./chunks";
import { getLibraryItemRow, type LibraryItemRow } from "./items";
import { blobToVector, cosineSimilarity, embedTexts } from "../host/workers/index";

export type SearchMode = "hybrid" | "bm25" | "cosine" | "lexical";

export interface LibrarySearchHit {
  itemId: string;
  chunkId: string;
  excerpt: string;
  source: {
    itemId: string;
    title: string;
    origin: string;
    mime: string | null;
    fileId: string | null;
    chunkIndex: number;
  };
  score: number;
  citation: {
    itemId: string;
    title: string;
    source: string;
    chunkIndex: number;
    sourceLocation: string | null;
  };
}

export interface SearchOptions {
  mode?: SearchMode | string;
  limit?: number;
  topK?: number;
  embeddingEngine?: string;
  fetchImpl?: typeof fetch;
}

function tokenize(text: string): string[] {
  return String(text ?? "")
    .toLowerCase()
    .split(/[^a-z0-9\u00c0-\u024f]+/u)
    .filter((t) => t.length > 1);
}

function makeExcerpt(text: string, terms: string[], maxLen = 280): string {
  const clean = String(text ?? "").replace(/\s+/g, " ").trim();
  if (clean.length <= maxLen) return clean;
  const lower = clean.toLowerCase();
  let idx = -1;
  for (const term of terms) {
    const at = lower.indexOf(term);
    if (at >= 0 && (idx < 0 || at < idx)) idx = at;
  }
  if (idx < 0) return clean.slice(0, maxLen).trim() + "…";
  const start = Math.max(0, idx - Math.floor((maxLen - terms[0]?.length || 0) / 2));
  const slice = clean.slice(start, start + maxLen).trim();
  return `${start > 0 ? "…" : ""}${slice}${start + maxLen < clean.length ? "…" : ""}`;
}

function lexicalScore(queryTerms: string[], text: string): number {
  if (queryTerms.length === 0) return 0;
  const tokens = tokenize(text);
  if (tokens.length === 0) return 0;
  const counts = new Map<string, number>();
  for (const t of tokens) counts.set(t, (counts.get(t) ?? 0) + 1);
  let score = 0;
  for (const term of queryTerms) {
    const tf = counts.get(term) ?? 0;
    if (tf > 0) score += 1 + Math.log(1 + tf);
    else if (tokens.some((t) => t.startsWith(term) && term.length >= 3)) score += 0.4;
  }
  return score / queryTerms.length;
}

export async function searchLibrary(
  db: Database,
  config: Config,
  userId: string,
  query: string,
  opts: SearchOptions = {},
): Promise<{ query: string; mode: string; results: LibrarySearchHit[] }> {
  const q = String(query ?? "").trim();
  const modeRaw = typeof opts.mode === "string" ? opts.mode.toLowerCase() : "hybrid";
  const mode = ["hybrid", "bm25", "cosine", "lexical"].includes(modeRaw) ? modeRaw : "hybrid";
  const topK = Math.max(1, Math.min(20, Math.trunc(Number(opts.topK ?? opts.limit ?? 10)) || 10));
  if (!q) return { query: "", mode, results: [] };

  const queryTerms = tokenize(q);
  const queryVec = (
    await embedTexts([q], {
      config,
      userId,
      db,
      fetchImpl: opts.fetchImpl,
      engine: opts.embeddingEngine,
    })
  )[0]?.vector ?? [];

  // Candidate rows come from SQL: FTS5 B-tree match for lexical, bounded vector scan for semantic.
  // This avoids per-item chunk queries and giant JS scans on lexical-only searches.
  const hitRows = new Map<string, { chunk: LibraryChunkRow; item: LibraryItemRow }>();
  const ftsIds = new Set<string>();
  const ftsQuery = queryTerms.map((t) => `"${t.replace(/"/g, " ")}"`).join(" OR ");
  const wantsLexical = mode === "bm25" || mode === "lexical" || mode === "hybrid";
  if (wantsLexical && ftsQuery) {
    try {
      const rows = db
        .query(
          `SELECT c.id AS id
             FROM library_chunks_fts f
             JOIN library_chunks c ON c.id = f.chunk_id
             JOIN library_items i ON i.id = c.item_id
            WHERE library_chunks_fts MATCH ?
              AND c.user_id = ?
              AND i.user_id = ?
              AND i.deleted_at IS NULL
              AND i.status = 'ready'
            ORDER BY bm25(library_chunks_fts)
            LIMIT 250`,
        )
        .all(ftsQuery, userId, userId) as { id: string }[];
      for (const r of rows) ftsIds.add(r.id);
    } catch {
      // A malformed FTS expression must not fail search; lexical scoring below still works.
    }
  }
  const wantsVector = mode === "cosine" || mode === "hybrid";
  if (wantsVector || ftsIds.size === 0) {
    const rows = db
      .query(
        `SELECT c.*, i.id AS item_id, i.title AS item_title, i.origin AS item_origin,
                i.mime AS item_mime, i.file_id AS item_file_id
           FROM library_chunks c
           JOIN library_items i ON i.id = c.item_id
          WHERE c.user_id = ? AND i.user_id = ? AND i.deleted_at IS NULL AND i.status = 'ready'
          ORDER BY c.created_at DESC, c.chunk_index ASC
          LIMIT 5000`,
      )
      .all(userId, userId) as any[];
    for (const r of rows) {
      if (wantsLexical && !ftsIds.has(r.id) && mode !== "hybrid" && mode !== "cosine") {
        if (ftsIds.size > 0) continue;
      }
      const chunk: LibraryChunkRow = {
        id: r.id,
        user_id: r.user_id,
        item_id: r.item_id,
        chunk_index: r.chunk_index,
        text: r.text,
        text_ciphertext: r.text_ciphertext,
        text_nonce: r.text_nonce,
        token_count: r.token_count,
        embedding: r.embedding,
        embedding_engine: r.embedding_engine,
        source_location: r.source_location,
        created_at: r.created_at,
      };
      const item = {
        id: r.item_id,
        title: r.item_title,
        origin: r.item_origin,
        mime: r.item_mime,
        file_id: r.item_file_id,
      } as LibraryItemRow;
      hitRows.set(r.id, { chunk, item });
    }
  }
  // Load exact chunks matched by FTS even when they are outside the bounded vector window.
  if (ftsIds.size > 0) {
    const placeholders = [...ftsIds].map(() => "?").join(",");
    const rows = db
      .query(
        `SELECT c.*, i.id AS item_id, i.title AS item_title, i.origin AS item_origin,
                i.mime AS item_mime, i.file_id AS item_file_id
           FROM library_chunks c
           JOIN library_items i ON i.id = c.item_id
          WHERE c.user_id = ? AND i.user_id = ? AND c.id IN (${placeholders})`,
      )
      .all(userId, userId, ...ftsIds) as any[];
    for (const r of rows) {
      if (hitRows.has(r.id)) continue;
      const chunk: LibraryChunkRow = {
        id: r.id,
        user_id: r.user_id,
        item_id: r.item_id,
        chunk_index: r.chunk_index,
        text: r.text,
        text_ciphertext: r.text_ciphertext,
        text_nonce: r.text_nonce,
        token_count: r.token_count,
        embedding: r.embedding,
        embedding_engine: r.embedding_engine,
        source_location: r.source_location,
        created_at: r.created_at,
      };
      const item = {
        id: r.item_id,
        title: r.item_title,
        origin: r.item_origin,
        mime: r.item_mime,
        file_id: r.item_file_id,
      } as LibraryItemRow;
      hitRows.set(r.id, { chunk, item });
    }
  }

  const scored: LibrarySearchHit[] = [];
  for (const { chunk, item } of hitRows.values()) {
    const text = chunkTextForRow(chunk, config);
    if (!text) continue;
    const lexical = lexicalScore(queryTerms, text);
    const vec = blobToVector(chunk.embedding);
    const cosine = vec && queryVec.length ? Math.max(0, cosineSimilarity(queryVec, vec)) : 0;
    let score: number;
    if (mode === "cosine") score = cosine;
    else if (mode === "bm25" || mode === "lexical") score = lexical;
    else score = 0.55 * lexical + 0.45 * cosine;
    if (!(score > 0)) continue;
    const excerpt = makeExcerpt(text, queryTerms);
    scored.push({
      itemId: item.id,
      chunkId: chunk.id,
      excerpt,
      source: {
        itemId: item.id,
        title: item.title,
        origin: item.origin,
        mime: item.mime ?? null,
        fileId: item.file_id ?? null,
        chunkIndex: Number(chunk.chunk_index ?? 0),
      },
      score: Number(score.toFixed(6)),
      citation: {
        itemId: item.id,
        title: item.title,
        source: item.origin,
        chunkIndex: Number(chunk.chunk_index ?? 0),
        sourceLocation: chunk.source_location ?? null,
      },
    });
  }
  scored.sort((a, b) => b.score - a.score || a.itemId.localeCompare(b.itemId) || a.source.chunkIndex - b.source.chunkIndex);
  return { query: q, mode, results: scored.slice(0, topK) };
}
