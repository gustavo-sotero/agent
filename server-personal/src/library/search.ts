import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { listChunks, chunkTextForRow, type LibraryChunkRow } from "./chunks";
import { getLibraryItemRow, type LibraryItemRow } from "./items";
import { blobToVector, cosineSimilarity, embedTexts } from "../host/workers/index";
import { embedViaHost, type HostEmbeddingClient } from "../jobs/hostEmbeddings";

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
  /** Host client used to embed the query (local deterministic embeddings stay in agent-host). */
  hostClient?: HostEmbeddingClient;
  /** Test-only injection for query embedding vectors. */
  embed?: (texts: string[]) => Promise<number[][]> | number[][];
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

/** Okapi BM25 over the candidate corpus (all ready chunks of the user's items). */
function bm25Score(
  queryTerms: string[],
  tokens: string[],
  df: Map<string, number>,
  docCount: number,
  avgDocLen: number,
): number {
  if (queryTerms.length === 0 || tokens.length === 0 || docCount <= 0 || avgDocLen <= 0) return 0;
  const k1 = 1.2;
  const b = 0.75;
  const counts = new Map<string, number>();
  for (const t of tokens) counts.set(t, (counts.get(t) ?? 0) + 1);
  let score = 0;
  for (const term of queryTerms) {
    const tf = counts.get(term) ?? 0;
    if (tf <= 0) continue;
    const n = df.get(term) ?? 0;
    const idf = Math.log(1 + (docCount - n + 0.5) / (n + 0.5));
    score += idf * ((tf * (k1 + 1)) / (tf + k1 * (1 - b + b * (tokens.length / avgDocLen))));
  }
  return score;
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
  const embeddingMode = (opts.embeddingEngine ?? config.embeddingEngine ?? "local").toLowerCase();
  let queryVec: number[] = [];
  if (embeddingMode === "api") {
    const results = await embedTexts([q], {
      config,
      userId,
      db,
      fetchImpl: opts.fetchImpl,
      engine: opts.embeddingEngine,
    });
    queryVec = results[0]?.vector ?? [];
  } else if (opts.embed) {
    const vectors = await Promise.resolve(opts.embed([q]));
    queryVec = Array.isArray(vectors?.[0]) ? vectors[0].map((n) => Number(n)) : [];
  } else {
    const { vectors } = await embedViaHost(opts.hostClient, [q], { userId, jobId: "lib_search" });
    queryVec = vectors[0] ?? [];
  }

  const items = db
    .query("SELECT * FROM library_items WHERE user_id = ? AND deleted_at IS NULL AND status = 'ready'")
    .all(userId) as LibraryItemRow[];

  // Collect candidate chunks and corpus statistics once for BM25.
  const candidates: { item: LibraryItemRow; chunk: LibraryChunkRow; text: string; tokens: string[] }[] = [];
  const df = new Map<string, number>();
  let totalLen = 0;
  for (const item of items) {
    for (const chunk of listChunks(db, userId, item.id)) {
      const text = chunkTextForRow(chunk, config);
      if (!text) continue;
      const tokens = tokenize(text);
      candidates.push({ item, chunk, text, tokens });
      totalLen += tokens.length;
      for (const t of new Set(tokens)) df.set(t, (df.get(t) ?? 0) + 1);
    }
  }
  const docCount = candidates.length;
  const avgDocLen = docCount > 0 ? totalLen / docCount : 0;
  const scored: LibrarySearchHit[] = [];
  for (const { item, chunk, text, tokens } of candidates) {
    const bm25 = bm25Score(queryTerms, tokens, df, docCount, avgDocLen);
    const lexical = lexicalScore(queryTerms, text);
    const vec = blobToVector(chunk.embedding);
    const cosine = vec && queryVec.length ? Math.max(0, cosineSimilarity(queryVec, vec)) : 0;
    let score: number;
    if (mode === "cosine") score = cosine;
    else if (mode === "bm25") score = bm25;
    else if (mode === "lexical") score = lexical;
    else score = 0.55 * (bm25 / (1 + bm25)) + 0.45 * cosine;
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
