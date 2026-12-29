import type { Database } from "bun:sqlite";
import { mkdirSync, unlinkSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import type { Config } from "../shared/config";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { getLibraryItemRow, libraryItemView, readLibraryOriginal, recordLibrarySync, type LibraryItemView } from "./items";
import { chunkText, deleteChunksForItem, insertChunk, insertDerivative } from "./chunks";
import { embedTexts } from "../host/workers/index";
import { reserveTranscribeUsage } from "../host/workers/transcribe";
import { runHostIndexJob, runHostOcrJob, runHostTranscribeJob, type HostJobClient } from "../host/workers/remote";
import { randomToken } from "../shared/ids";
import { getFileRow } from "../files/store";
import { enqueueJob, claimJobById, completeJob, failJobOrRetry, findJobByIdempotencyKey } from "../jobs/queue";

export interface ProcessLibraryOptions {
  now?: Date;
  metrics?: Metrics;
  ocrEngine?: any;
  transcribeAdapter?: any;
  hostClient?: HostJobClient;
  /** Dispatcher-run index jobs delegate chunk embeddings to the host `index` worker. */
  useHostIndex?: boolean;
  fetchImpl?: typeof fetch;
  embeddingEngine?: string;
  maxRetries?: number;
  jobFailure?: (attempt: number) => Error | null;
  retryOnFailure?: boolean;
}

function stageHostInput(
  config: Config,
  item: any,
  db: Database,
  userId: string,
  data: Uint8Array,
): { filePath: string; cleanup: () => void } {
  if (!item.encrypted && item.file_id) {
    const row = getFileRow(db, userId, item.file_id);
    if (row?.path) return { filePath: row.path, cleanup: () => {} };
  }
  const token = randomToken(12).replace(/[^A-Za-z0-9_-]/g, "_");
  const safe = String(item.title || "input.bin").replace(/[^A-Za-z0-9_.-]/g, "_").slice(0, 64) || "input.bin";
  const relPath = `.host-staging/${token}-${safe}`;
  const filesRoot = join(config.dataDir, "files");
  const absPath = join(filesRoot, relPath);
  mkdirSync(join(filesRoot, ".host-staging"), { recursive: true, mode: 0o700 });
  writeFileSync(absPath, data, { mode: 0o600 });
  return {
    filePath: relPath,
    cleanup: () => {
      try {
        unlinkSync(absPath);
      } catch {
        // staging file already removed
      }
    },
  };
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
        payload: { libraryItemId: itemId, _gatePassed: true },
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
    const stagingCleanups: (() => void)[] = [];
    const runOcr = async (): Promise<{ text: string; engine: string }> => {
      if (opts.ocrEngine) {
        const text = await opts.ocrEngine.extract({ data, mime: item.mime, fileName: item.title });
        return { text, engine: opts.ocrEngine.name ?? "ocr" };
      }
      if (!opts.hostClient) throw new Error("host_not_configured: OCR must run through agent-host /internal/run");
      const staged = stageHostInput(config, item, db, userId, data);
      stagingCleanups.push(staged.cleanup);
      try {
        return await runHostOcrJob(opts.hostClient, { filePath: staged.filePath, mime: item.mime, fileName: item.title });
      } finally {
        staged.cleanup();
      }
    };
    const runTranscribe = async (): Promise<{ text: string; engine: string }> => {
      if (opts.transcribeAdapter) {
        if (config.transcribeEngine === "api") reserveTranscribeUsage(db, userId, config, { now });
        const res = await opts.transcribeAdapter.transcribe(
          { data, mime: item.mime, fileName: item.title },
          { fetchImpl: opts.fetchImpl, config },
        );
        return { text: res.text, engine: res.engine ?? opts.transcribeAdapter.name ?? "transcribe" };
      }
      if (!opts.hostClient) throw new Error("host_not_configured: transcription must run through agent-host /internal/run");
      if (config.transcribeEngine === "api") reserveTranscribeUsage(db, userId, config, { now });
      const staged = stageHostInput(config, item, db, userId, data);
      stagingCleanups.push(staged.cleanup);
      try {
        return await runHostTranscribeJob(opts.hostClient, {
          filePath: staged.filePath,
          mime: item.mime,
          fileName: item.title,
        });
      } finally {
        staged.cleanup();
      }
    };

    try {
      if (isAudio && !looksTextual(mime, item.title, data)) {
        const res = await runTranscribe();
        extractedText = res.text;
        extractEngine = res.engine || "transcribe";
        derivatives.push({ kind: "transcript", content: extractedText, meta: { engine: extractEngine } });
      } else if (isImageOrPdf && !looksTextual(mime, item.title, data)) {
        const res = await runOcr();
        extractedText = res.text;
        extractEngine = res.engine || "ocr";
        derivatives.push({ kind: "ocr", content: extractedText, meta: { engine: extractEngine } });
      } else if (looksTextual(mime, item.title, data)) {
        extractedText = new TextDecoder().decode(data);
      } else {
        // Unknown binary: attempt host/injected OCR, otherwise record empty ready item honestly.
        try {
          const res = await runOcr();
          extractedText = res.text;
          extractEngine = res.engine || "ocr";
          derivatives.push({ kind: "ocr", content: extractedText, meta: { engine: extractEngine } });
        } catch {
          extractedText = "";
          extractEngine = "binary";
        }
      }
    } finally {
      for (const cleanup of stagingCleanups) {
        try {
          cleanup();
        } catch {
          // ignore
        }
      }
    }

    const pieces = chunkText(extractedText, 800);
    let embeddings: { vector: number[]; engine: string }[] = [];
    const embeddingMode = (opts.embeddingEngine ?? config.embeddingEngine ?? "local").toLowerCase();
    if (pieces.length && opts.useHostIndex && embeddingMode === "local") {
      if (!opts.hostClient) throw new Error("host_not_configured: index must run through agent-host /internal/run");
      // Index job embeddings run on agent-host (5 min/512 MB limit), not the API server.
      for (let i = 0; i < pieces.length; i += 40) {
        const batch = pieces.slice(i, i + 40).map((p) => p.text);
        const res = await runHostIndexJob(opts.hostClient, { texts: batch });
        if (res.vectors.length !== batch.length) throw new Error("host_index_vector_count_mismatch");
        for (const vector of res.vectors) embeddings.push({ vector, engine: res.engine || "local" });
      }
    } else if (pieces.length) {
      embeddings = await embedTexts(
        pieces.map((p) => p.text),
        {
          config,
          userId,
          db,
          now,
          fetchImpl: opts.fetchImpl,
          engine: opts.embeddingEngine,
        },
      );
    }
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
