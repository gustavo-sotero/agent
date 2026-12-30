import type { Database } from "bun:sqlite";
import { mkdirSync, rmSync, unlinkSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import type { Config } from "../shared/config";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { getLibraryItemRow, libraryItemView, readLibraryOriginal, recordLibrarySync, type LibraryItemView, type LibraryItemRow } from "./items";
import { chunkText, deleteChunksForItem, insertChunk, insertDerivative } from "./chunks";
import { embedTexts } from "../host/workers/index";
import { enqueueJob, claimJobById, completeJob, failJobOrRetry, findJobByIdempotencyKey } from "../jobs/queue";
import { getFileRow, fileStoragePath } from "../files/store";
import { hostClientForConfig, type HostJobClient } from "../jobs/internalClient";
import { randomBytes } from "node:crypto";

export interface ProcessLibraryOptions {
  now?: Date;
  metrics?: Metrics;
  ocrEngine?: any;
  transcribeAdapter?: any;
  fetchImpl?: typeof fetch;
  embeddingEngine?: string;
  maxRetries?: number;
  jobFailure?: (attempt: number) => Error | null;
  retryOnFailure?: boolean;
  hostClient?: HostJobClient;
}

function hostJobId(prefix: string, itemId: string): string {
  return `${prefix}_${itemId.replace(/[^A-Za-z0-9_-]/g, "_").slice(0, 80)}_${randomBytes(4).toString("hex")}`;
}

/**
 * Resolves a host-readable relative path inside the shared files volume for a library
 * original. Sensitive items stay encrypted at rest on the server; the decrypted copy is
 * written to a per-job staging directory under the shared files volume and removed in
 * the caller's finally block.
 */
function stageLibraryFileForHost(
  db: Database,
  config: Config,
  userId: string,
  item: LibraryItemRow,
  jobId: string,
): { relativePath: string; cleanup: () => void } {
  if (!item.file_id) throw new Error("file_content_missing");
  const row = getFileRow(db, userId, item.file_id);
  if (!row) throw new Error("file_content_missing");
  if (!item.encrypted) {
    return { relativePath: row.storage_key ?? row.path, cleanup: () => {} };
  }
  const data = readLibraryOriginal(db, config, userId, item);
  if (!data) throw new Error("file_content_missing");
  const stagingDir = join(fileStoragePath(config.dataDir, "."), ".jobs", jobId);
  mkdirSync(stagingDir, { recursive: true });
  const safeName = (item.title || "input.bin").replace(/[^A-Za-z0-9_.-]/g, "_").replace(/^\.+/, "").slice(0, 80) || "input.bin";
  const abs = join(stagingDir, safeName);
  writeFileSync(abs, data, { mode: 0o600, flag: "w" });
  return {
    relativePath: `.jobs/${jobId}/${safeName}`,
    cleanup: () => {
      try {
        unlinkSync(abs);
      } catch {
        // ignore
      }
      try {
        rmSync(stagingDir, { recursive: true, force: true });
      } catch {
        // ignore
      }
    },
  };
}

async function runHostExtraction(
  db: Database,
  config: Config,
  userId: string,
  item: LibraryItemRow,
  kind: "library.ocr" | "library.transcribe",
  client: HostJobClient,
): Promise<{ text: string; engine: string }> {
  const jobId = hostJobId(kind === "library.ocr" ? "lib_ocr" : "lib_tr", item.id);
  const staged = stageLibraryFileForHost(db, config, userId, item, jobId);
  try {
    const res = await client.runJob({
      id: jobId,
      jobId,
      workspaceId: jobId,
      userId,
      kind,
      files: [staged.relativePath],
      network: { mode: "none" },
      payload: {
        filePath: staged.relativePath,
        mime: item.mime,
        fileName: item.title,
      },
    });
    if (res.state !== "done") throw new Error(res.error ?? `${kind}_failed`);
    const result = (res.result ?? {}) as { text?: unknown; engine?: unknown };
    return { text: String(result.text ?? ""), engine: String(result.engine ?? (kind === "library.ocr" ? "ocr" : "transcribe")) };
  } finally {
    staged.cleanup();
  }
}

async function runHostEmbedding(
  db: Database,
  config: Config,
  userId: string,
  itemId: string,
  texts: string[],
  opts: ProcessLibraryOptions,
): Promise<{ vector: number[]; engine: string }[]> {
  const mode = (opts.embeddingEngine ?? config.embeddingEngine ?? "local").toLowerCase();
  if (mode === "api") {
    return embedTexts(texts, {
      config,
      userId,
      db,
      now: opts.now ?? new Date(),
      fetchImpl: opts.fetchImpl,
      engine: opts.embeddingEngine,
    });
  }
  const client = opts.hostClient ?? hostClientForConfig(config, { fetchImpl: opts.fetchImpl });
  const jobId = hostJobId("lib_idx", itemId);
  const res = await client.runJob({
    id: jobId,
    jobId,
    workspaceId: jobId,
    userId,
    kind: "index",
    network: { mode: "none" },
    payload: { texts },
  });
  if (res.state !== "done") throw new Error(res.error ?? "library_index_failed");
  const result = (res.result ?? {}) as { vectors?: unknown; engine?: unknown };
  if (!Array.isArray(result.vectors) || result.vectors.length !== texts.length) {
    throw new Error("library_index_failed: host returned invalid vectors");
  }
  const engine = typeof result.engine === "string" ? result.engine : "local";
  return result.vectors.map((vector: any) => ({
    vector: Array.isArray(vector) ? vector.map((n: any) => Number(n)) : [],
    engine,
  }));
}

function looksTextual(mime: string | null, title: string, data: Uint8Array): boolean {
  const lowerMime = (mime ?? "").toLowerCase();
  if (
    lowerMime.startsWith("image/") ||
    lowerMime.startsWith("audio/") ||
    lowerMime.startsWith("video/") ||
    lowerMime === "application/pdf"
  ) {
    return false;
  }
  if (lowerMime.startsWith("text/") || lowerMime.includes("json") || lowerMime.includes("xml") || lowerMime.includes("csv") || lowerMime.includes("markdown")) {
    return true;
  }
  if (/\.(txt|md|markdown|json|csv|log|html?|xml)$/i.test(title)) return true;
  const sample = data.subarray(0, Math.min(data.byteLength, 512));
  if (sample.byteLength === 0) return false;
  let printable = 0;
  for (const b of sample) {
    if (b === 0) return false;
    if (b === 9 || b === 10 || b === 13 || (b >= 32 && b < 127) || b >= 128) printable += 1;
  }
  return printable / sample.byteLength > 0.95;
}

function trackJob(db: Database, userId: string, itemId: string, state: "done" | "failed", error: string | null, now: Date, retry: boolean): void {
  try {
    const key = `library:${itemId}`;
    let job = findJobByIdempotencyKey(db, userId, key);
    if (!job) {
      const enq = enqueueJob(db, {
        userId,
        kind: "index",
        idempotencyKey: key,
        payload: { libraryItemId: itemId },
        maxAttempts: 3,
        now,
      });
      job = enq.job;
    }
    if (job.state === "queued") {
      const claimed = claimJobById(db, job.id, now);
      if (!claimed) return;
      if (state === "done") completeJob(db, job.id, { state: "done", result: { itemId }, now });
      else if (retry) failJobOrRetry(db, job.id, { error: error ?? "library_failed", now, backoffBaseMs: 0 });
      else completeJob(db, job.id, { state: "failed", error: error ?? "library_failed", now });
    } else if (job.state === "failed" && state === "done") {
      // Retried inline processing succeeded; keep the same job row but reflect the final state.
      db.query("UPDATE jobs SET state = 'done', result = ?, error = NULL, ended_at = ?, updated_at = ? WHERE id = ? AND user_id = ? AND state = 'failed'").run(
        JSON.stringify({ itemId }),
        now.toISOString(),
        now.toISOString(),
        job.id,
        userId,
      );
    }
  } catch {
    // job visibility is best-effort and must not mask the item state
  }
}

export async function processLibraryItem(
  db: Database,
  config: Config,
  userId: string,
  itemId: string,
  opts: ProcessLibraryOptions = {},
): Promise<LibraryItemView> {
  const now = opts.now ?? new Date();
  const item = getLibraryItemRow(db, userId, itemId);
  if (!item) throw new Error("library_item_not_found");
  const jobAttempt = Number(item.retries ?? 0);
  const fail = (code: string, retryable: boolean): LibraryItemView => {
    const retries = Number(item.retries ?? 0) + 1;
    const maxRetries = opts.maxRetries ?? 3;
    const nextStatus = retryable && retries < maxRetries && opts.retryOnFailure ? "pending" : "failed";
    const message = String(code).slice(0, 200);
    db.query(
      "UPDATE library_items SET status = ?, error = ?, retries = ?, updated_at = ? WHERE id = ? AND user_id = ?",
    ).run(nextStatus, message, retries, now.toISOString(), itemId, userId);
    trackJob(db, userId, itemId, "failed", message, now, nextStatus === "pending");
    Audit.record(
      db,
      { userId, event: "library.item_failed", target: itemId, meta: { error: message, retries, retryable: nextStatus === "pending" } },
      now,
    );
    opts.metrics?.inc("library_items_failed_total", { outcome: nextStatus === "pending" ? "retry" : "failed" });
    if (nextStatus === "failed") opts.metrics?.inc("library_queue_failed_total");
    return libraryItemView(getLibraryItemRow(db, userId, itemId)!);
  };

  try {
    db.query("UPDATE library_items SET status = 'processing', error = NULL, updated_at = ? WHERE id = ? AND user_id = ?").run(
      now.toISOString(),
      itemId,
      userId,
    );
    const injectedFailure = opts.jobFailure?.(jobAttempt);
    if (injectedFailure) return fail(injectedFailure.message || "job_failure", true);

    const data = readLibraryOriginal(db, config, userId, item);
    if (!data) return fail("file_content_missing", false);

    const mime = (item.mime ?? "").toLowerCase();
    let extractedText = "";
    let extractEngine = "text";
    const derivatives: { kind: string; content: string; meta: any }[] = [];

    const isAudio = mime.startsWith("audio/") || mime.startsWith("video/") || /\.(mp3|wav|m4a|ogg|webm|mp4)$/i.test(item.title);
    const isImageOrPdf = mime.startsWith("image/") || mime === "application/pdf" || /\.(png|jpe?g|webp|gif|pdf)$/i.test(item.title);
    const hostClient = opts.hostClient ?? hostClientForConfig(config, { fetchImpl: opts.fetchImpl });

    if (isAudio && !looksTextual(mime, item.title, data)) {
      const res = await runHostExtraction(db, config, userId, item, "library.transcribe", hostClient);
      extractedText = res.text;
      extractEngine = res.engine || "transcribe";
      derivatives.push({ kind: "transcript", content: extractedText, meta: { engine: extractEngine } });
    } else if (isImageOrPdf && !looksTextual(mime, item.title, data)) {
      const res = await runHostExtraction(db, config, userId, item, "library.ocr", hostClient);
      extractedText = res.text;
      extractEngine = res.engine || "ocr";
      derivatives.push({ kind: "ocr", content: extractedText, meta: { engine: extractEngine } });
    } else if (looksTextual(mime, item.title, data)) {
      extractedText = new TextDecoder().decode(data);
    } else {
      // Unknown binary: attempt host OCR, otherwise record empty ready item honestly.
      try {
        const res = await runHostExtraction(db, config, userId, item, "library.ocr", hostClient);
        extractedText = res.text;
        extractEngine = res.engine || "ocr";
        derivatives.push({ kind: "ocr", content: extractedText, meta: { engine: extractEngine } });
      } catch {
        extractedText = "";
        extractEngine = "binary";
      }
    }

    const pieces = chunkText(extractedText, 800);
    const embeddings = pieces.length
      ? await runHostEmbedding(
          db,
          config,
          userId,
          itemId,
          pieces.map((p) => p.text),
          opts,
        )
      : [];
    const embeddingEngine = embeddings[0]?.engine ?? (opts.embeddingEngine ?? config.embeddingEngine ?? "local");

    deleteChunksForItem(db, userId, itemId);
    db.query("DELETE FROM library_derivatives WHERE user_id = ? AND item_id = ?").run(userId, itemId);
    for (const der of derivatives) {
      insertDerivative(db, config, userId, {
        itemId,
        kind: der.kind,
        content: der.content,
        sensitive: Boolean(item.sensitive),
        meta: der.meta,
        now,
      });
    }
    let chunkIndex = 0;
    for (const piece of pieces) {
      insertChunk(db, config, userId, {
        itemId,
        chunkIndex,
        text: piece.text,
        tokenCount: piece.tokenCount,
        embedding: embeddings[chunkIndex]?.vector ?? null,
        embeddingEngine,
        sourceLocation: `chunk:${chunkIndex}`,
        sensitive: Boolean(item.sensitive),
        now,
      });
      chunkIndex += 1;
    }
    db.query(
      `UPDATE library_items SET status = 'ready', error = NULL, chunks_count = ?, engine = ?, updated_at = ?
       WHERE id = ? AND user_id = ?`,
    ).run(pieces.length, `${extractEngine}+${embeddingEngine}`, now.toISOString(), itemId, userId);
    const updated = getLibraryItemRow(db, userId, itemId)!;
    recordLibrarySync(db, userId, updated, now, false);
    trackJob(db, userId, itemId, "done", null, now, false);
    Audit.record(
      db,
      {
        userId,
        event: "library.item_indexed",
        target: itemId,
        meta: { chunks: pieces.length, engine: `${extractEngine}+${embeddingEngine}`, chars: extractedText.length },
      },
      now,
    );
    opts.metrics?.inc("library_items_indexed_total", { engine: embeddingEngine });
    return libraryItemView(updated);
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    return fail(message, true);
  }
}
