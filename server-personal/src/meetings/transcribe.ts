import type { Database } from "bun:sqlite";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import type { Config } from "../shared/config";
import { resolveConfined } from "../security/paths";
import {
  ApiTranscribeAdapter,
  LocalWhisperAdapter,
  TextNotesAdapter,
  createTranscribeAdapter,
  reserveTranscribeUsage,
  type TranscribeAdapter,
  type TranscribeResult,
} from "../host/workers/transcribe";
import { runHostTranscribeJob, type HostJobClient } from "../host/workers/remote";

export type { TranscribeAdapter, TranscribeResult };

export function isTextNotes(mime: string | null | undefined, fileName?: string | null): boolean {
  const m = (mime ?? "").toLowerCase();
  if (m.startsWith("text/") || m.includes("json") || m.includes("markdown")) return true;
  return /\.(txt|md|markdown|json|csv)$/i.test(fileName ?? "");
}

function readTextByPath(config: Config, filePath: string): string {
  const filesRoot = join(config.dataDir, "files");
  const abs = resolveConfined(filesRoot, filePath);
  return readFileSync(abs, "utf8");
}

export async function transcribeMeetingMedia(
  input: { data?: Uint8Array; filePath?: string | null; mime?: string | null; fileName?: string | null },
  opts: {
    config: Config;
    adapter?: TranscribeAdapter;
    hostClient?: HostJobClient;
    fetchImpl?: typeof fetch;
    db?: Database;
    userId?: string;
    now?: Date;
    workspace?: string;
    timeoutMs?: number;
  },
): Promise<{ text: string; engine: string }> {
  if (isTextNotes(input.mime, input.fileName)) {
    const text = input.data ? new TextDecoder().decode(input.data) : input.filePath ? readTextByPath(opts.config, input.filePath) : "";
    return { text, engine: "text" };
  }
  if (opts.adapter) {
    if (opts.config.transcribeEngine === "api" && opts.db && opts.userId) {
      reserveTranscribeUsage(opts.db, opts.userId, opts.config, { now: opts.now });
    }
    const res = await opts.adapter.transcribe(
      { data: input.data ?? new Uint8Array(), filePath: input.filePath ?? null, mime: input.mime, fileName: input.fileName },
      {
        config: opts.config,
        fetchImpl: opts.fetchImpl,
        timeoutMs: opts.timeoutMs,
        workspace: opts.workspace,
      },
    );
    return { text: res.text, engine: res.engine || opts.adapter.name };
  }
  if (!opts.hostClient) {
    throw new Error("host_not_configured: transcription must run through agent-host /internal/run");
  }
  if (opts.config.transcribeEngine === "api" && opts.db && opts.userId) {
    reserveTranscribeUsage(opts.db, opts.userId, opts.config, { now: opts.now });
  }
  const res = await runHostTranscribeJob(
    opts.hostClient,
    {
      data: input.data,
      filePath: input.filePath,
      mime: input.mime,
      fileName: input.fileName,
    },
    { timeoutMs: opts.timeoutMs },
  );
  return { text: res.text, engine: res.engine };
}

export { ApiTranscribeAdapter, LocalWhisperAdapter, TextNotesAdapter, createTranscribeAdapter };
