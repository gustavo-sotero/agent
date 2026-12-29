import { newId } from "../../shared/ids";
import { getJobLimits } from "../limits";

export interface HostJobClient {
  runJob(
    job: { id: string; kind: string; payload?: unknown },
    timeoutMs?: number,
  ): Promise<{ state?: string; result?: unknown; error?: string }>;
}

function errorText(err: unknown): string {
  return err instanceof Error ? err.message : String(err);
}

async function runHost(
  hostClient: HostJobClient,
  kind: "ocr" | "transcribe" | "index",
  payload: Record<string, unknown>,
  timeoutMs?: number,
): Promise<any> {
  const id = newId(kind === "index" ? "idx" : kind);
  let res: { state?: string; result?: unknown; error?: string };
  try {
    const hostBudgetMs = getJobLimits(kind)?.timeoutMs ?? 120_000;
    res = await hostClient.runJob({ id, kind, payload }, timeoutMs ?? hostBudgetMs + 5_000);
  } catch (err) {
    throw new Error(`host_${kind}_failed: ${errorText(err)}`);
  }
  if (!res || res.state !== "done") {
    const detail = res?.error ?? res?.state ?? "unknown";
    throw new Error(`host_${kind}_failed: ${detail}`);
  }
  return res.result;
}

function payloadForInput(input: {
  data?: Uint8Array;
  filePath?: string | null;
  mime?: string | null;
  fileName?: string | null;
}): Record<string, unknown> {
  const payload: Record<string, unknown> = {
    mime: input.mime ?? null,
    fileName: input.fileName ?? null,
  };
  if (input.filePath) payload.filePath = input.filePath;
  else if (input.data) payload.dataBase64 = Buffer.from(input.data).toString("base64");
  else throw new Error("input_required");
  return payload;
}

export async function runHostOcrJob(
  hostClient: HostJobClient,
  input: { data?: Uint8Array; filePath?: string | null; mime?: string | null; fileName?: string | null },
  opts: { timeoutMs?: number } = {},
): Promise<{ text: string; engine: string }> {
  const result = await runHost(hostClient, "ocr", payloadForInput(input), opts.timeoutMs);
  if (!result || typeof result.text !== "string") throw new Error("host_ocr_invalid_response");
  return { text: result.text, engine: typeof result.engine === "string" ? result.engine : "ocr" };
}

export async function runHostTranscribeJob(
  hostClient: HostJobClient,
  input: {
    data?: Uint8Array;
    filePath?: string | null;
    mime?: string | null;
    fileName?: string | null;
    language?: string;
  },
  opts: { timeoutMs?: number } = {},
): Promise<{ text: string; engine: string }> {
  const payload = payloadForInput(input);
  if (input.language) payload.language = input.language;
  const result = await runHost(hostClient, "transcribe", payload, opts.timeoutMs);
  if (!result || typeof result.text !== "string") throw new Error("host_transcribe_invalid_response");
  return { text: result.text, engine: typeof result.engine === "string" ? result.engine : "transcribe" };
}

export async function runHostIndexJob(
  hostClient: HostJobClient,
  input: { texts: string[] },
  opts: { timeoutMs?: number } = {},
): Promise<{ vectors: number[][]; engine: string }> {
  const result = await runHost(hostClient, "index", { texts: input.texts }, opts.timeoutMs);
  if (!result || !Array.isArray(result.vectors)) throw new Error("host_index_invalid_response");
  return { vectors: result.vectors, engine: typeof result.engine === "string" ? result.engine : "local" };
}
