import type { Config } from "../../shared/config";

export interface TranscribeInput {
  data: Uint8Array;
  mime?: string | null;
  fileName?: string | null;
  language?: string;
}

export interface TranscribeResult {
  text: string;
  engine: "local" | "api" | "text" | string;
}

export interface TranscribeAdapter {
  readonly name: string;
  transcribe(input: TranscribeInput, opts?: { fetchImpl?: typeof fetch; config?: Config }): Promise<TranscribeResult>;
}

export class TextNotesAdapter implements TranscribeAdapter {
  readonly name = "text";
  async transcribe(input: TranscribeInput): Promise<TranscribeResult> {
    return { text: new TextDecoder().decode(input.data), engine: "text" };
  }
}

/** Local Whisper adapter driven through a system binary (ffmpeg/whisper are host tooling). */
export class LocalWhisperAdapter implements TranscribeAdapter {
  readonly name = "local";
  async transcribe(input: TranscribeInput): Promise<TranscribeResult> {
    if ((input.mime ?? "").startsWith("text/") || /\.(txt|md|json|csv)$/i.test(input.fileName ?? "")) {
      return { text: new TextDecoder().decode(input.data), engine: "text" };
    }
    const bin = process.env.WHISPER_BIN || "whisper";
    const dir = process.env.TMPDIR || process.env.TEMP || "/tmp";
    const safe = (input.fileName || "audio.bin").replace(/[^A-Za-z0-9_.-]/g, "_").slice(0, 64);
    const tmp = `${dir.replace(/[\\/]+$/, "")}/transcribe-${Date.now()}-${Math.random().toString(36).slice(2, 8)}-${safe}`;
    const out = `${tmp}.txt`;
    try {
      await Bun.write(tmp, input.data);
      const env: Record<string, string> = {};
      for (const [k, v] of Object.entries(process.env)) {
        if (v !== undefined && /^(PATH|HOME|TMPDIR|TEMP|TMP|LANG|LC_ALL|LD_LIBRARY_PATH)$/.test(k)) env[k] = v;
      }
      const args = [tmp, "--output_format", "txt", "--output_dir", `${dir}`, "--output_file", out];
      const proc = Bun.spawn([bin, ...args], { env, stdout: "pipe", stderr: "pipe", stdin: "ignore" });
      const code = await proc.exited;
      if (code !== 0) throw new Error("transcribe_engine_unavailable: whisper failed or is not installed");
      const text = await Bun.file(out).text();
      return { text: text.trim(), engine: "local" };
    } catch (err) {
      if (err instanceof Error && err.message.startsWith("transcribe_engine_unavailable")) throw err;
      throw new Error(`transcribe_engine_unavailable: ${err instanceof Error ? err.message : String(err)}`);
    } finally {
      try {
        const { unlinkSync } = await import("node:fs");
        unlinkSync(tmp);
      } catch {
        // ignore
      }
      try {
        const { unlinkSync } = await import("node:fs");
        unlinkSync(out);
      } catch {
        // ignore
      }
    }
  }
}

export class ApiTranscribeAdapter implements TranscribeAdapter {
  readonly name = "api";
  constructor(private readonly config?: Config) {}

  async transcribe(input: TranscribeInput, opts: { fetchImpl?: typeof fetch; config?: Config } = {}): Promise<TranscribeResult> {
    if ((input.mime ?? "").startsWith("text/") || /\.(txt|md|json|csv)$/i.test(input.fileName ?? "")) {
      return { text: new TextDecoder().decode(input.data), engine: "text" };
    }
    const config = opts.config ?? this.config;
    const baseUrl = config?.transcribeBaseUrl;
    const key = config?.transcribeKey;
    if (!baseUrl || !key) throw new Error("transcribe_not_configured: TRANSCRIBE_BASE_URL/TRANSCRIBE_KEY_FILE are required");
    const url = new URL(baseUrl);
    if (url.protocol !== "https:" && url.hostname !== "127.0.0.1" && url.hostname !== "localhost") {
      throw new Error("transcribe_https_required: transcription provider must use HTTPS");
    }
    const form = new FormData();
    form.set("file", new Blob([input.data], { type: input.mime || "application/octet-stream" }), input.fileName || "audio.bin");
    if (config?.transcribeModel) form.set("model", config.transcribeModel);
    if (input.language) form.set("language", input.language);
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 120_000);
    let res: Response;
    try {
      res = await (opts.fetchImpl ?? fetch)(url.toString(), {
        method: "POST",
        headers: { authorization: `Bearer ${key}` },
        body: form,
        signal: controller.signal,
      });
    } finally {
      clearTimeout(timer);
    }
    if (!res.ok) throw new Error(`transcribe_failed: HTTP ${res.status}`);
    const body: any = await res.json().catch(() => null);
    const text = typeof body?.text === "string" ? body.text : typeof body?.transcript === "string" ? body.transcript : null;
    if (text === null) throw new Error("transcribe_invalid_response: provider returned no text");
    return { text, engine: "api" };
  }
}

export function createTranscribeAdapter(config: Config): TranscribeAdapter {
  if (config.transcribeEngine === "api") return new ApiTranscribeAdapter(config);
  return new LocalWhisperAdapter();
}

export async function runTranscribeWorker(
  ctx: { payload: { dataBase64?: string; mime?: string; fileName?: string; language?: string }; adapter?: TranscribeAdapter },
  config?: Config,
  opts: { fetchImpl?: typeof fetch } = {},
): Promise<{ ok: true; text: string; engine: string } | { ok: false; error: string }> {
  try {
    const data = ctx.payload.dataBase64 ? Buffer.from(ctx.payload.dataBase64, "base64") : new Uint8Array();
    const adapter = ctx.adapter ?? (config ? createTranscribeAdapter(config) : new TextNotesAdapter());
    const result = await adapter.transcribe({ data, mime: ctx.payload.mime, fileName: ctx.payload.fileName, language: ctx.payload.language }, opts);
    return { ok: true, text: result.text, engine: result.engine };
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : String(err) };
  }
}
