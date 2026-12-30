import { randomBytes } from "node:crypto";
import type { HostJobRequestEnvelope } from "./internalClient";

/** Minimal host client surface needed to run embedding jobs in agent-host. */
export interface HostEmbeddingClient {
  runJob(
    job: HostJobRequestEnvelope,
    timeoutMs?: number,
  ): Promise<{ state: string; result?: unknown; error?: string }>;
}

export interface HostEmbeddingResult {
  vectors: number[][];
  engine: string;
}

export class HostEmbeddingError extends Error {
  code: string;
  constructor(code: string, message: string) {
    super(message);
    this.name = "HostEmbeddingError";
    this.code = code;
  }
}

export interface EmbedViaHostOptions {
  userId?: string;
  /** Optional safe id prefix; a random suffix is appended to keep concurrent jobs distinct. */
  jobId?: string;
  timeoutMs?: number;
}

function safeJobId(prefix: string | undefined): string {
  const base = prefix && /^[A-Za-z0-9_-]{1,96}$/.test(prefix) ? prefix : "embed";
  return `${base}_${randomBytes(8).toString("hex")}`;
}

/**
 * Runs deterministic/local text embeddings in agent-host (`kind: "index"`, network none).
 * The server process must never compute localEmbed itself for production query/sentinel paths.
 */
export async function embedViaHost(
  hostClient: HostEmbeddingClient | undefined | null,
  texts: string[],
  opts: EmbedViaHostOptions = {},
): Promise<HostEmbeddingResult> {
  const entries = Array.isArray(texts) ? texts.map((t) => String(t ?? "")) : [];
  if (entries.length === 0) return { vectors: [], engine: "local" };
  if (!hostClient || typeof hostClient.runJob !== "function") {
    throw new HostEmbeddingError("host_unavailable", "agent-host internal client is not configured");
  }
  const jobId = safeJobId(opts.jobId);
  let res: { state: string; result?: unknown; error?: string };
  try {
    res = await hostClient.runJob(
      {
        id: jobId,
        jobId,
        kind: "index",
        ...(opts.userId ? { userId: opts.userId } : {}),
        network: { mode: "none" },
        payload: { texts: entries },
      },
      opts.timeoutMs,
    );
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    throw new HostEmbeddingError("host_embedding_failed", message || "host_embedding_failed");
  }
  if (!res || res.state !== "done") {
    throw new HostEmbeddingError(
      "host_embedding_failed",
      String(res?.error ?? "host_embedding_failed").slice(0, 200),
    );
  }
  const result = (res.result ?? {}) as { vectors?: unknown; engine?: unknown };
  if (!Array.isArray(result.vectors) || result.vectors.length !== entries.length) {
    throw new HostEmbeddingError("host_embedding_invalid", "host returned invalid vectors");
  }
  const vectors: number[][] = [];
  for (const raw of result.vectors) {
    if (!Array.isArray(raw) || raw.length === 0) {
      throw new HostEmbeddingError("host_embedding_invalid", "host returned invalid vectors");
    }
    const vector = raw.map((n) => Number(n));
    if (vector.some((n) => !Number.isFinite(n))) {
      throw new HostEmbeddingError("host_embedding_invalid", "host returned non-numeric vector");
    }
    vectors.push(vector);
  }
  const engine = typeof result.engine === "string" && result.engine ? result.engine : "local";
  return { vectors, engine };
}
