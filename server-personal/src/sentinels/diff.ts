import { localEmbed, cosineSimilarity } from "../host/workers/index";

export interface TextDiffResult {
  changed: boolean;
  similarity: number;
  changeMagnitude: number;
  added: string[];
  removed: string[];
  addedCount: number;
  removedCount: number;
  digest: string;
}

export function normalizeSnapshotText(text: string): string {
  return String(text ?? "")
    .replace(/\r\n/g, "\n")
    .replace(/[ \t]+/g, " ")
    .replace(/\n{3,}/g, "\n\n")
    .trim();
}

function tokenSet(text: string): Set<string> {
  return new Set(
    normalizeSnapshotText(text)
      .toLowerCase()
      .split(/[^a-z0-9\u00c0-\u024f]+/u)
      .filter((t) => t.length > 1),
  );
}

function lexicalSimilarity(a: string, b: string): number {
  const sa = tokenSet(a);
  const sb = tokenSet(b);
  if (sa.size === 0 && sb.size === 0) return 1;
  if (sa.size === 0 || sb.size === 0) return 0;
  let inter = 0;
  for (const t of sa) if (sb.has(t)) inter += 1;
  return inter / (sa.size + sb.size - inter);
}

export function computeTextDiff(prevText: string | null | undefined, nextText: string): TextDiffResult {
  const next = normalizeSnapshotText(nextText);
  const prev = prevText === null || prevText === undefined ? null : normalizeSnapshotText(prevText);
  const digest = new Bun.CryptoHasher("sha256").update(next, "utf8").digest("hex").slice(0, 16);
  if (prev === null) {
    const tokens = [...tokenSet(next)];
    return { changed: tokens.length > 0, similarity: 0, changeMagnitude: tokens.length > 0 ? 1 : 0, added: tokens.slice(0, 50), removed: [], addedCount: tokens.length, removedCount: 0, digest };
  }
  if (prev === next) {
    return { changed: false, similarity: 1, changeMagnitude: 0, added: [], removed: [], addedCount: 0, removedCount: 0, digest };
  }
  const sa = tokenSet(prev);
  const sb = tokenSet(next);
  const added = [...sb].filter((t) => !sa.has(t));
  const removed = [...sa].filter((t) => !sb.has(t));
  const similarity = lexicalSimilarity(prev, next);
  const changeMagnitude = Number((1 - similarity).toFixed(6));
  // Whitespace-only or punctuation-only changes produce no token diff -> noise.
  const changed = added.length > 0 || removed.length > 0;
  if (!changed) {
    return { changed: false, similarity: 1, changeMagnitude: 0, added: [], removed: [], addedCount: 0, removedCount: 0, digest };
  }
  return {
    changed,
    similarity,
    changeMagnitude,
    added: added.slice(0, 50),
    removed: removed.slice(0, 50),
    addedCount: added.length,
    removedCount: removed.length,
    digest,
  };
}

export { localEmbed, cosineSimilarity, tokenSet };
