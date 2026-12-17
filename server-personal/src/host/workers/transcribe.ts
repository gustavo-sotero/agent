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

export interface TranscribeCallOptions {
  fetchImpl?: typeof fetch;
  config?: Config;
  signal?: AbortSignal;
  timeoutMs?: number;
  workspace?: string;
  killTree?: (pid: number, child?: any) => void;
}

export interface TranscribeAdapter {
  readonly name: string;
  transcribe(input: TranscribeInput, opts?: TranscribeCallOptions): Promise<TranscribeResult>;
}

export class TextNotesAdapter implements TranscribeAdapter {
  readonly name = "text";
  async transcribe(input: TranscribeInput): Promise<TranscribeResult> {
    return { text: new TextDecoder().decode(input.data), engine: "text" };
  }
}

function safeChildEnv(workspace?: string): Record<string, string> {
  const env: Record<string, string> = {};
  for (const [k, v] of Object.entries(process.env)) {
    if (v !== undefined && /^(PATH|HOME|TMPDIR|TEMP|TMP|LANG|LC_ALL|LD_LIBRARY_PATH|SYSTEMROOT|PATHEXT|COMSPEC)$/.test(k)) env[k] = v;
  }
  if (workspace) {
    env.TMPDIR = workspace;
    env.TEMP = workspace;
    env.TMP = workspace;
  }
  return env;
}

/** Local Whisper adapter driven through a system binary (ffmpeg/whisper are host tooling). */
export class LocalWhisperAdapter implements TranscribeAdapter {
  readonly name = "local";
  async transcribe(input: TranscribeInput, opts: TranscribeCallOptions = {}): Promise<TranscribeResult> {
    if ((input.mime ?? "").startsWith("text/") || /\.(txt|md|json|csv)$/i.test(input.fileName ?? "")) {
      return { text: new TextDecoder().decode(input.data), engine: "text" };
    }
    if (opts.signal?.aborted) throw new Error("cancelled");
    const bin = process.env.WHISPER_BIN || "whisper";
    const dir = opts.workspace || process.env.TMPDIR || process.env.TEMP || "/tmp";
    const safe = (input.fileName || "audio.bin").replace(/[^A-Za-z0-9_.-]/g, "_").slice(0, 64);
    const tmp = `${dir.replace(/[\\/]+$/, "")}/transcribe-${Date.now()}-${Math.random().toString(36).slice(2, 8)}-${safe}`;
    const out = `${tmp}.txt`;
    let proc: any = null;
    let timedOut = false;
    try {
      await Bun.write(tmp, input.data);
      const env = safeChildEnv(dir);
      const args = [tmp, "--output_format", "txt", "--output_dir", `${dir}`, "--output_file", out];
      const spawnOpts: any = { env, stdout: "pipe", stderr: "pipe", stdin: "ignore", cwd: dir };
      if (process.platform !== "win32") spawnOpts.detached = true;
      proc = Bun.spawn([bin, ...args], spawnOpts);
      const kill = () => {
        try {
          opts.killTree?.(proc.pid, proc);
        } catch {
          // best effort
        }
        try {
          if (process.platform !== "win32" && !opts.killTree) process.kill(-proc.pid, "SIGKILL");
        } catch {
          // ignore
        }
        try {
          proc.kill("SIGKILL");
        } catch {
          // ignore
        }
      };
      const onAbort = () => kill();
      opts.signal?.addEventListener("abort", onAbort, { once: true });
      const timer =
        opts.timeoutMs && opts.timeoutMs > 0
          ? setTimeout(() => {
              timedOut = true;
              kill();
            }, opts.timeoutMs)
          : null;
      let code = 0;
      try {
        code = await proc.exited;
      } finally {
        if (timer) clearTimeout(timer);
        opts.signal?.removeEventListener("abort", onAbort);
      }
      if (opts.signal?.aborted) throw new Error("cancelled");
      if (timedOut) throw new Error("timeout");
      if (code !== 0) throw new Error("transcribe_engine_unavailable: whisper failed or is not installed");
      const text = await Bun.file(out).text();
      return { text: text.trim(), engine: "local" };
    } catch (err) {
      if (err instanceof Error && (err.message.startsWith("transcribe_engine_unavailable") || err.message === "timeout" || err.message === "cancelled")) throw err;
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

  async transcribe(input: TranscribeInput, opts: TranscribeCallOptions = {}): Promise<TranscribeResult> {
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
    let timedOut = false;
    const timer = setTimeout(
      () => {
        timedOut = true;
        controller.abort();
      },
      Math.max(1, opts.timeoutMs ?? 120_000),
    );
    const onAbort = () => controller.abort();
    if (opts.signal) {
      if (opts.signal.aborted) controller.abort();
      else opts.signal.addEventListener("abort", onAbort, { once: true });
    }
    let res: Response;
    try {
      res = await (opts.fetchImpl ?? fetch)(url.toString(), {
        method: "POST",
        headers: { authorization: `Bearer ${key}` },
        body: form,
        signal: controller.signal,
      });
    } catch (err) {
      if (opts.signal?.aborted) throw new Error("cancelled");
      if (timedOut) throw new Error("timeout");
      throw err;
    } finally {
      clearTimeout(timer);
      opts.signal?.removeEventListener("abort", onAbort);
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
  ctx: {
    payload: { dataBase64?: string; mime?: string; fileName?: string; language?: string };
    adapter?: TranscribeAdapter;
    signal?: AbortSignal;
    timeoutMs?: number;
    workspace?: string;
    killTree?: (pid: number, child?: any) => void;
  },
  config?: Config,
  opts: { fetchImpl?: typeof fetch } = {},
): Promise<{ ok: true; text: string; engine: string } | { ok: false; error: string }> {
  try {
    if (ctx.signal?.aborted) return { ok: false, error: "cancelled" };
    const data = ctx.payload.dataBase64 ? Buffer.from(ctx.payload.dataBase64, "base64") : new Uint8Array();
    const adapter = ctx.adapter ?? (config ? createTranscribeAdapter(config) : new TextNotesAdapter());
    const result = await adapter.transcribe(
      { data, mime: ctx.payload.mime, fileName: ctx.payload.fileName, language: ctx.payload.language },
      {
        fetchImpl: opts.fetchImpl,
        config,
        signal: ctx.signal,
        timeoutMs: ctx.timeoutMs,
        workspace: ctx.workspace,
        killTree: ctx.killTree,
      },
    );
    return { ok: true, text: result.text, engine: result.engine };
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : String(err) };
  }
}
