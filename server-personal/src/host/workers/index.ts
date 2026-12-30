import type { Database } from "bun:sqlite";
import type { Config } from "../../shared/config";
import { reserveUsage } from "../../policy/limits";
import { pinnedFetch } from "../../net/pinnedFetch";

export type EmbeddingEngineName = "local" | "api";

export interface EmbeddingResult {
  vector: number[];
  engine: EmbeddingEngineName;
}

export const LOCAL_EMBEDDING_DIM = 64;

/** Deterministic local bag-of-words hashing embedding used by the zero-dependency fallback. */
export function localEmbed(text: string, dim = LOCAL_EMBEDDING_DIM): number[] {
  const vec = new Array<number>(dim).fill(0);
  const tokens = String(text ?? "")
    .toLowerCase()
    .split(/[^a-z0-9\u00c0-\u024f]+/u)
    .filter((t) => t.length > 0);
  for (const token of tokens) {
    let h = 2166136261 >>> 0;
    for (let i = 0; i < token.length; i++) {
      h ^= token.charCodeAt(i);
      h = Math.imul(h, 16777619) >>> 0;
    }
    const idx = h % dim;
    const sign = (h >>> 8) & 1 ? 1 : -1;
    vec[idx] += sign;
  }
  const norm = Math.sqrt(vec.reduce((s, v) => s + v * v, 0)) || 1;
  return vec.map((v) => Number((v / norm).toFixed(6)));
}

export function cosineSimilarity(a: ArrayLike<number>, b: ArrayLike<number>): number {
  const n = Math.min(a.length, b.length);
  if (n === 0) return 0;
  let dot = 0;
  let na = 0;
  let nb = 0;
  for (let i = 0; i < n; i++) {
    dot += a[i] * b[i];
    na += a[i] * a[i];
    nb += b[i] * b[i];
  }
  if (na === 0 || nb === 0) return 0;
  return dot / (Math.sqrt(na) * Math.sqrt(nb));
}

export function vectorToBlob(vec: number[]): Buffer {
  return Buffer.from(new Float32Array(vec).buffer);
}

export function blobToVector(blob: Uint8Array | null | undefined): number[] | null {
  if (!blob || blob.byteLength < 4) return null;
  const copy = new Uint8Array(blob);
  const floats = new Float32Array(copy.buffer, copy.byteOffset, Math.floor(copy.byteLength / 4));
  return Array.from(floats);
}

export async function embedTexts(
  texts: string[],
  opts: {
    config: Config;
    userId?: string;
    db?: Database;
    now?: Date;
    fetchImpl?: typeof fetch;
    engine?: EmbeddingEngineName | string;
  },
): Promise<EmbeddingResult[]> {
  const mode = (opts.engine ?? opts.config.embeddingEngine ?? "local").toLowerCase();
  if (mode === "api") {
    if (!opts.config.embeddingKey || !opts.config.embeddingBaseUrl) {
      throw new Error("embedding_not_configured: EMBEDDING_BASE_URL and EMBEDDING_KEY_FILE are required for api embeddings");
    }
    const url = new URL(opts.config.embeddingBaseUrl);
    if (url.protocol !== "https:" && url.hostname !== "127.0.0.1" && url.hostname !== "localhost") {
      throw new Error("embedding_https_required: embedding provider must use HTTPS");
    }
    if (opts.db && opts.userId) {
      const now = opts.now ?? new Date();
      const reservation = reserveUsage(opts.db, {
        userId: opts.userId,
        kind: "embedding_api",
        limit: opts.config.embeddingDailyLimit,
        day: now.toISOString().slice(0, 10),
        delta: Math.max(1, texts.length),
        now,
        meta: { status: "reserved" },
      });
      if (!reservation.allowed) throw new Error("embedding_daily_limit: daily API embedding limit reached");
    }
    const results: EmbeddingResult[] = [];
    for (const text of texts) {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), 30_000);
      let res: Response;
      try {
        res = await (opts.fetchImpl ?? pinnedFetch)(url.toString(), {
          method: "POST",
          headers: { "content-type": "application/json", authorization: `Bearer ${opts.config.embeddingKey}` },
          body: JSON.stringify({ model: opts.config.embeddingModel ?? "text-embedding-3-small", input: text }),
          signal: controller.signal,
        });
      } finally {
        clearTimeout(timer);
      }
      if (!res.ok) throw new Error(`embedding_failed: HTTP ${res.status}`);
      const body: any = await res.json().catch(() => null);
      const arr = body?.data?.[0]?.embedding ?? body?.embedding;
      if (!Array.isArray(arr)) throw new Error("embedding_invalid_response: provider returned no vector");
      const vec = arr.map((n: any) => Number(n));
      if (vec.some((n: number) => !Number.isFinite(n))) throw new Error("embedding_invalid_response: non-numeric vector");
      results.push({ vector: vec, engine: "api" });
    }
    return results;
  }
  if (opts.config.embeddingEngine === "api" && !opts.config.embeddingKey) {
    throw new Error("embedding_not_configured: EMBEDDING_KEY_FILE is required for api embeddings");
  }
  return texts.map((text) => ({ vector: localEmbed(text), engine: "local" as const }));
}
