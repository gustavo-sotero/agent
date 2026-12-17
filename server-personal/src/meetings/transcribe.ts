import type { Config } from "../shared/config";
import {
  ApiTranscribeAdapter,
  LocalWhisperAdapter,
  TextNotesAdapter,
  createTranscribeAdapter,
  type TranscribeAdapter,
  type TranscribeResult,
} from "../host/workers/transcribe";

export type { TranscribeAdapter, TranscribeResult };

export function isTextNotes(mime: string | null | undefined, fileName?: string | null): boolean {
  const m = (mime ?? "").toLowerCase();
  if (m.startsWith("text/") || m.includes("json") || m.includes("markdown")) return true;
  return /\.(txt|md|markdown|json|csv)$/i.test(fileName ?? "");
}

export async function transcribeMeetingMedia(
  input: { data: Uint8Array; mime?: string | null; fileName?: string | null },
  opts: { config: Config; adapter?: TranscribeAdapter; fetchImpl?: typeof fetch },
): Promise<{ text: string; engine: string }> {
  if (isTextNotes(input.mime, input.fileName)) {
    return { text: new TextDecoder().decode(input.data), engine: "text" };
  }
  const adapter = opts.adapter ?? createTranscribeAdapter(opts.config);
  const res = await adapter.transcribe(
    { data: input.data, mime: input.mime, fileName: input.fileName },
    { config: opts.config, fetchImpl: opts.fetchImpl },
  );
  return { text: res.text, engine: res.engine || adapter.name };
}

export { ApiTranscribeAdapter, LocalWhisperAdapter, TextNotesAdapter, createTranscribeAdapter };
