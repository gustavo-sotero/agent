import type { Config } from "../shared/config";
import { hostClientForConfig, type HostJobClient } from "../jobs/internalClient";
import { randomBytes } from "node:crypto";

export interface TranscribeResult {
  text: string;
  engine: string;
}

export function isTextNotes(mime: string | null | undefined, fileName?: string | null): boolean {
  const m = (mime ?? "").toLowerCase();
  if (m.startsWith("text/") || m.includes("json") || m.includes("markdown")) return true;
  return /\.(txt|md|markdown|json|csv)$/i.test(fileName ?? "");
}

/**
 * Meeting transcription runs on agent-host (`meeting.transcribe`): the server never
 * spawns ffmpeg/Whisper locally. The host receives the shared file-relative path and
 * returns text/engine; API adapters live in the host process as before.
 */
export async function transcribeMeetingMedia(
  input: { data?: Uint8Array; filePath?: string; mime?: string | null; fileName?: string | null },
  opts: { config: Config; hostClient?: HostJobClient; fetchImpl?: typeof fetch; userId?: string },
): Promise<TranscribeResult> {
  if (input.data && isTextNotes(input.mime, input.fileName)) {
    return { text: new TextDecoder().decode(input.data), engine: "text" };
  }
  if (!input.filePath) throw new Error("meeting_media_path_required");
  const client = opts.hostClient ?? hostClientForConfig(opts.config, { fetchImpl: opts.fetchImpl });
  const jobId = `meeting_tr_${randomBytes(8).toString("hex")}`;
  const res = await client.runJob({
    id: jobId,
    jobId,
    workspaceId: jobId,
    userId: opts.userId,
    kind: "meeting.transcribe",
    files: [input.filePath],
    network: { mode: "none" },
    payload: {
      filePath: input.filePath,
      mime: input.mime ?? undefined,
      fileName: input.fileName ?? undefined,
    },
  });
  if (res.state !== "done") throw new Error(res.error ?? "transcription_failed");
  const result = (res.result ?? {}) as { text?: unknown; engine?: unknown };
  return {
    text: String(result.text ?? ""),
    engine: String(result.engine ?? "transcribe"),
  };
}
