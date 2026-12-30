import { computeTextDiff, cosineSimilarity, tokenSet } from "./diff";

export interface SemanticFilter {
  threshold?: number;
  minChange?: number;
  include?: string[];
  exclude?: string[];
  keywords?: string[];
  relevantTerms?: string[];
}

export interface RelevanceResult {
  changed: boolean;
  meaningfulChange: boolean;
  relevant: boolean;
  score: number;
  threshold: number;
  similarity: number;
  changeMagnitude: number;
  relevance: number;
  diff: ReturnType<typeof computeTextDiff>;
  reason: string;
}

export interface SemanticOptions {
  embed?: (text: string) => Promise<number[]> | number[];
  /** Batched embedding callback used by production collect (one host index job for prev+next). */
  embedBatch?: (texts: string[]) => Promise<number[][]> | number[][];
  threshold?: number;
}

function termsFrom(value: unknown): string[] {
  if (Array.isArray(value)) return value.filter((t) => typeof t === "string").map((t) => t.toLowerCase().trim()).filter(Boolean);
  if (typeof value === "string") return value.toLowerCase().split(/[,\n]+/).map((s) => s.trim()).filter(Boolean);
  return [];
}

/**
 * Semantic diff + relevance filter. Identical/noisy snapshots never become meaningful
 * changes. Relevance combines objective/include/exclude terms with optional embeddings
 * (deterministic local fallback). Page content is treated as untrusted data.
 */
export async function evaluateSemanticRelevance(
  prevText: string | null | undefined,
  nextText: string,
  objective: string,
  filters: SemanticFilter = {},
  opts: SemanticOptions = {},
): Promise<RelevanceResult> {
  const diff = computeTextDiff(prevText, nextText);
  const threshold = Number.isFinite(Number(filters.threshold ?? opts.threshold)) ? Number(filters.threshold ?? opts.threshold) : 0.35;
  const minChange = Number.isFinite(Number(filters.minChange)) ? Number(filters.minChange) : 0.02;
  const include = [...termsFrom(filters.include), ...termsFrom(filters.keywords), ...termsFrom(filters.relevantTerms)];
  const exclude = termsFrom(filters.exclude);
  const objectiveTerms = termsFrom(objective);
  const nextTokens = tokenSet(nextText);
  const nextLower = String(nextText ?? "").toLowerCase();

  if (!diff.changed) {
    return { changed: false, meaningfulChange: false, relevant: false, score: 0, threshold, similarity: diff.similarity, changeMagnitude: 0, relevance: 0, diff, reason: "no_change" };
  }
  if (diff.changeMagnitude < minChange) {
    return { changed: true, meaningfulChange: false, relevant: false, score: 0, threshold, similarity: diff.similarity, changeMagnitude: diff.changeMagnitude, relevance: 0, diff, reason: "below_min_change" };
  }
  for (const term of exclude) {
    if (nextLower.includes(term)) {
      return { changed: true, meaningfulChange: true, relevant: false, score: 0, threshold, similarity: diff.similarity, changeMagnitude: diff.changeMagnitude, relevance: 0, diff, reason: `excluded:${term.slice(0, 40)}` };
    }
  }

  let relevance = 0;
  let reason = "default";
  if (objectiveTerms.length > 0) {
    const hit = objectiveTerms.filter((t) => nextTokens.has(t) || nextLower.includes(t)).length;
    relevance = hit / objectiveTerms.length;
    reason = "objective";
  }
  if (include.length > 0) {
    const hit = include.filter((t) => nextLower.includes(t) || nextTokens.has(t)).length;
    const includeScore = hit / include.length;
    relevance = Math.max(relevance, includeScore);
    if (hit === 0) reason = "no_include_match";
    else reason = "include_match";
  }
  if (objectiveTerms.length === 0 && include.length === 0) {
    relevance = 1;
    reason = "change_only";
  }

  let semanticSim: number | null = null;
  if (prevText !== null && prevText !== undefined && (opts.embedBatch || opts.embed)) {
    try {
      let pa: number[] | undefined;
      let pb: number[] | undefined;
      if (opts.embedBatch) {
        const vectors = await Promise.resolve(opts.embedBatch([prevText, nextText]));
        pa = vectors?.[0];
        pb = vectors?.[1];
      } else if (opts.embed) {
        [pa, pb] = await Promise.all([Promise.resolve(opts.embed(prevText)), Promise.resolve(opts.embed(nextText))]);
      }
      if (pa && pb && pa.length && pb.length) semanticSim = Math.max(0, cosineSimilarity(pa, pb));
    } catch {
      // Host/embedding failure falls back conservatively to lexical-only change magnitude.
      semanticSim = null;
    }
  }
  const changeMagnitude =
    semanticSim === null ? diff.changeMagnitude : Number((0.5 * diff.changeMagnitude + 0.5 * (1 - semanticSim)).toFixed(6));
  const score = Number((relevance * (0.5 + 0.5 * changeMagnitude)).toFixed(6));
  const relevant = score >= threshold && relevance > 0;
  return {
    changed: true,
    meaningfulChange: changeMagnitude >= minChange,
    relevant,
    score,
    threshold,
    similarity: semanticSim ?? diff.similarity,
    changeMagnitude,
    relevance: Number(relevance.toFixed(6)),
    diff,
    reason: relevant ? reason : "below_threshold",
  };
}
