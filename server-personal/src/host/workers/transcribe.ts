import { readFileSync } from "node:fs";
import type { Config } from "../../shared/config";
import { pinnedFetch } from "../../net/pinnedFetch";
import type { SpawnedProcessLike, SpawnFn } from "./ocr";

export interface TranscribeInput {
  data?: Uint8Array;
  /** Staged file path inside the sandbox; avoids loading large recordings into memory. */
  filePath?: string;
  mime?: string | null;
  fileName?: string | null;
  language?: string;
}

export interface TranscribeResult {
  text: string;
  engine: "local" | "api" | "text" | string;
}

export interface TranscribeToolDeps {
  spawn?: SpawnFn;
  which?: (bin: string) => string | null | undefined | boolean | Promise<string | null | undefined | boolean>;
  env?: Record<string, string | undefined>;
  killTree?: (pid: number, child?: any) => void;
  maxOutputBytes?: number;
  whisperBin?: string;
  ffmpegBin?: string;
}

export interface TranscribeCallOptions {
  fetchImpl?: typeof fetch;
  config?: Config;
  signal?: AbortSignal;
  timeoutMs?: number;
  workspace?: string;
  killTree?: (pid: number, child?: any) => void;
  spawn?: SpawnFn;
  which?: TranscribeToolDeps["which"];
  env?: Record<string, string | undefined>;
}

export interface TranscribeAdapter {
  readonly name: string;
  transcribe(input: TranscribeInput, opts?: TranscribeCallOptions): Promise<TranscribeResult>;
}

export class TextNotesAdapter implements TranscribeAdapter {
  readonly name = "text";
  async transcribe(input: TranscribeInput): Promise<TranscribeResult> {
    const bytes = input.filePath ? readFileSync(input.filePath) : (input.data ?? new Uint8Array());
    return { text: new TextDecoder().decode(bytes), engine: "text" };
  }
}

function safeChildEnv(envSource: Record<string, string | undefined>, workspace?: string): Record<string, string> {
  const env: Record<string, string> = {};
  for (const [k, v] of Object.entries(envSource)) {
    if (v !== undefined && /^(PATH|HOME|TMPDIR|TEMP|TMP|LANG|LC_ALL|LD_LIBRARY_PATH|SYSTEMROOT|PATHEXT|COMSPEC)$/.test(k)) env[k] = v;
  }
  if (workspace) {
    env.TMPDIR = workspace;
    env.TEMP = workspace;
    env.TMP = workspace;
  }
  return env;
}

async function whichTool(
  which: TranscribeToolDeps["which"],
  bin: string,
): Promise<boolean> {
  if (which) {
    try {
      return Boolean(await which(bin));
    } catch {
      return false;
    }
  }
  try {
    return Boolean(Bun.which(bin));
  } catch {
    return false;
  }
}

function killProcess(
  proc: SpawnedProcessLike,
  killTree: ((pid: number, child?: any) => void) | undefined,
): void {
  const pid = Number(proc.pid ?? 0);
  if (pid > 0) {
    try {
      killTree?.(pid, proc);
    } catch {
      // best effort
    }
    if (!killTree && process.platform !== "win32") {
      try {
        process.kill(-pid, "SIGKILL");
      } catch {
        // ignore
      }
    }
  }
  try {
    proc.kill?.("SIGKILL");
  } catch {
    // ignore
  }
}

async function readText(stream: any, cap = 2 * 1024 * 1024): Promise<string> {
  if (stream === undefined || stream === null) return "";
  if (typeof stream === "string") return stream.slice(0, cap);
  if (stream instanceof Uint8Array) return Buffer.from(stream.subarray(0, cap)).toString("utf8");
  if (typeof stream.text === "function") {
    const text = String(await stream.text());
    return text.slice(0, cap);
  }
  let out = "";
  if (typeof stream.getReader === "function") {
    const reader = stream.getReader();
    const decoder = new TextDecoder();
    try {
      while (out.length < cap) {
        const { value, done } = await reader.read();
        if (done) break;
        if (value !== undefined) out += decoder.decode(value, { stream: true });
      }
      out += decoder.decode();
    } finally {
      try {
        await reader.cancel?.();
      } catch {
        // ignore
      }
    }
  } else if (typeof stream[Symbol.asyncIterator] === "function") {
    const decoder = new TextDecoder();
    for await (const chunk of stream) {
      out += decoder.decode(chunk, { stream: true });
      if (out.length >= cap) break;
    }
    out += decoder.decode();
  }
  return out.slice(0, cap);
}

async function runTool(
  bin: string,
  args: string[],
  opts: {
    spawn?: SpawnFn;
    which?: TranscribeToolDeps["which"];
    envSource: Record<string, string | undefined>;
    workspace: string;
    signal?: AbortSignal;
    timeoutMs?: number;
    killTree?: (pid: number, child?: any) => void;
    missingError: string;
  },
): Promise<{ stdout: string; stderr: string; exitCode: number }> {
  if (opts.signal?.aborted) throw new Error("cancelled");
  if (!(await whichTool(opts.which, bin))) throw new Error(opts.missingError);
  const spawnOpts: any = {
    stdout: "pipe",
    stderr: "pipe",
    stdin: "ignore",
    cwd: opts.workspace,
    env: safeChildEnv(opts.envSource, opts.workspace),
  };
  if (process.platform !== "win32") spawnOpts.detached = true;
  let proc: SpawnedProcessLike;
  try {
    if (opts.spawn) {
      proc = opts.spawn.length >= 3 ? await opts.spawn(bin, args, spawnOpts) : await opts.spawn([bin, ...args], spawnOpts);
    } else {
      proc = Bun.spawn([bin, ...args], spawnOpts) as unknown as SpawnedProcessLike;
    }
  } catch (err: any) {
    if (err && (err.code === "ENOENT" || err.code === "EACCES")) throw new Error(opts.missingError);
    throw new Error(`transcribe_failed: ${err instanceof Error ? err.message : String(err)}`);
  }
  let timedOut = false;
  let rejectRace: ((err: Error) => void) | null = null;
  const race = new Promise<never>((_, reject) => {
    rejectRace = reject;
  });
  race.catch(() => {});
  const kill = () => killProcess(proc, opts.killTree);
  const onAbort = () => {
    kill();
    rejectRace?.(new Error("cancelled"));
  };
  opts.signal?.addEventListener("abort", onAbort, { once: true });
  const timer =
    opts.timeoutMs && opts.timeoutMs > 0
      ? setTimeout(() => {
          timedOut = true;
          kill();
          rejectRace?.(new Error("timeout"));
        }, opts.timeoutMs)
      : null;
  try {
    const result = await Promise.race([
      Promise.all([readText(proc.stdout), readText(proc.stderr, 256 * 1024), Promise.resolve(proc.exited)]),
      race,
    ]);
    const [stdout, stderr, exitCode] = result as [string, string, number];
    if (opts.signal?.aborted) throw new Error("cancelled");
    if (timedOut) throw new Error("timeout");
    return { stdout, stderr, exitCode: Number(exitCode ?? 0) };
  } catch (err) {
    if (err instanceof Error && (err.message === "cancelled" || err.message === "timeout")) throw err;
    throw new Error(`transcribe_failed: ${err instanceof Error ? err.message : String(err)}`);
  } finally {
    if (timer) clearTimeout(timer);
    opts.signal?.removeEventListener("abort", onAbort);
  }
}

/** Local Whisper adapter driven through system binaries (ffmpeg converts to 16 kHz mono WAV). */
export class LocalWhisperAdapter implements TranscribeAdapter {
  readonly name = "local";
  constructor(private readonly deps: TranscribeToolDeps = {}) {}

  async transcribe(input: TranscribeInput, opts: TranscribeCallOptions = {}): Promise<TranscribeResult> {
    if ((input.mime ?? "").startsWith("text/") || /\.(txt|md|json|csv)$/i.test(input.fileName ?? "")) {
      const bytes = input.filePath ? readFileSync(input.filePath) : (input.data ?? new Uint8Array());
      return { text: new TextDecoder().decode(bytes), engine: "text" };
    }
    if (opts.signal?.aborted) throw new Error("cancelled");
    const env = opts.env ?? this.deps.env ?? process.env;
    const ffmpegBin = this.deps.ffmpegBin ?? env.FFMPEG_BIN?.trim() ?? "ffmpeg";
    const whisperBin = this.deps.whisperBin ?? env.WHISPER_BIN?.trim() ?? "whisper";
    const spawn = opts.spawn ?? this.deps.spawn;
    const which = opts.which ?? this.deps.which;
    const killTree = opts.killTree ?? this.deps.killTree;
    // Validate both binaries before creating temp files so missing tooling fails fast.
    const ffmpegFound = await whichTool(which, ffmpegBin);
    const whisperFound = await whichTool(which, whisperBin);
    if (!ffmpegFound || !whisperFound) throw new Error("transcribe_tool_unavailable");

    const dir = opts.workspace || env.TMPDIR || env.TEMP || "/tmp";
    const safe = (input.fileName || "audio.bin").replace(/[^A-Za-z0-9_.-]/g, "_").slice(0, 64) || "audio.bin";
    const base = `${dir.replace(/[\\/]+$/, "")}/transcribe-${Date.now()}-${Math.random().toString(36).slice(2, 8)}-${safe}`;
    const tmp = input.filePath || base;
    const generatedTmp = !input.filePath;
    const wav = `${base}.wav`;
    const out = `${base}.txt`;
    const startedAt = Date.now();
    const remaining = () => {
      if (!opts.timeoutMs || opts.timeoutMs <= 0) return undefined;
      return Math.max(1, opts.timeoutMs - (Date.now() - startedAt));
    };
    try {
      if (!input.filePath) await Bun.write(tmp, input.data ?? new Uint8Array());
      const ffmpeg = await runTool(
        ffmpegBin,
        ["-y", "-i", tmp, "-ac", "1", "-ar", "16000", "-f", "wav", wav],
        {
          spawn,
          which,
          envSource: env,
          workspace: dir,
          signal: opts.signal,
          timeoutMs: remaining(),
          killTree,
          missingError: "transcribe_tool_unavailable",
        },
      );
      if (ffmpeg.exitCode !== 0) throw new Error(`transcribe_failed: ffmpeg exited ${ffmpeg.exitCode}`);
      const whisper = await runTool(
        whisperBin,
        [wav, "--output_format", "txt", "--output_dir", dir, "--output_file", out],
        {
          spawn,
          which,
          envSource: env,
          workspace: dir,
          signal: opts.signal,
          timeoutMs: remaining(),
          killTree,
          missingError: "transcribe_tool_unavailable",
        },
      );
      if (whisper.exitCode !== 0) throw new Error(`transcribe_failed: whisper exited ${whisper.exitCode}`);
      // Whisper CLIs differ: some write the exact --output_file path, others append .txt.
      const candidates = [out, `${out}.txt`, `${base}.txt`, `${wav}.txt`];
      let resolved: string | null = null;
      for (const candidate of candidates) {
        try {
          const { statSync } = await import("node:fs");
          if (statSync(candidate).isFile()) {
            resolved = candidate;
            break;
          }
        } catch {
          // try next candidate
        }
      }
      if (!resolved) throw new Error("transcribe_failed: whisper produced no transcript file");
      const text = await Bun.file(resolved).text();
      return { text: text.trim(), engine: "local" };
    } catch (err) {
      if (
        err instanceof Error &&
        (err.message.startsWith("transcribe_failed") ||
          err.message === "transcribe_tool_unavailable" ||
          err.message === "timeout" ||
          err.message === "cancelled")
      ) {
        throw err;
      }
      throw new Error(`transcribe_failed: ${err instanceof Error ? err.message : String(err)}`);
    } finally {
      const cleanup = generatedTmp ? [tmp, wav, out, `${out}.txt`, `${base}.txt`, `${wav}.txt`] : [wav, out, `${out}.txt`, `${base}.txt`, `${wav}.txt`];
      for (const path of cleanup) {
        try {
          const { unlinkSync } = await import("node:fs");
          unlinkSync(path);
        } catch {
          // ignore cleanup errors
        }
      }
    }
  }
}

export class ApiTranscribeAdapter implements TranscribeAdapter {
  readonly name = "api";
  constructor(private readonly config?: Config) {}

  async transcribe(input: TranscribeInput, opts: TranscribeCallOptions = {}): Promise<TranscribeResult> {
    if ((input.mime ?? "").startsWith("text/") || /\.(txt|md|json|csv)$/i.test(input.fileName ?? "")) {
      const bytes = input.filePath ? readFileSync(input.filePath) : (input.data ?? new Uint8Array());
      return { text: new TextDecoder().decode(bytes), engine: "text" };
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
    const blob = input.filePath
      ? Bun.file(input.filePath, { type: input.mime || "application/octet-stream" })
      : new Blob([input.data ?? new Uint8Array()], { type: input.mime || "application/octet-stream" });
    form.set("file", blob, input.fileName || "audio.bin");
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
      res = await (opts.fetchImpl ?? pinnedFetch)(url.toString(), {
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

export function createTranscribeAdapter(
  config: Pick<Config, "transcribeEngine" | "transcribeBaseUrl" | "transcribeModel" | "transcribeKey" | "ffmpegBin" | "whisperBin">,
  deps: Pick<TranscribeToolDeps, "spawn" | "which" | "env" | "killTree"> = {},
): TranscribeAdapter {
  if (config.transcribeEngine === "api") return new ApiTranscribeAdapter(config as Config);
  return new LocalWhisperAdapter({ whisperBin: config.whisperBin, ffmpegBin: config.ffmpegBin, ...deps });
}

export async function runTranscribeWorker(
  ctx: {
    payload: { dataBase64?: string; filePath?: string; mime?: string; fileName?: string; language?: string };
    adapter?: TranscribeAdapter;
    signal?: AbortSignal;
    timeoutMs?: number;
    workspace?: string;
    killTree?: (pid: number, child?: any) => void;
  },
  config?: Config,
  opts: {
    fetchImpl?: typeof fetch;
    spawn?: SpawnFn;
    which?: TranscribeToolDeps["which"];
    env?: Record<string, string | undefined>;
  } = {},
): Promise<{ ok: true; text: string; engine: string } | { ok: false; error: string }> {
  try {
    if (ctx.signal?.aborted) return { ok: false, error: "cancelled" };
    const data =
      !ctx.payload.filePath && ctx.payload.dataBase64 ? Buffer.from(ctx.payload.dataBase64, "base64") : new Uint8Array();
    const isText = (ctx.payload.mime ?? "").startsWith("text/") || /\.(txt|md|json|csv)$/i.test(ctx.payload.fileName ?? "");
    const adapter = ctx.adapter ?? (config ? createTranscribeAdapter(config) : isText ? new TextNotesAdapter() : null);
    if (!adapter) {
      return {
        ok: false,
        error: "transcribe_not_configured: TRANSCRIBE_ENGINE/WHISPER_BIN or an API adapter is required for audio",
      };
    }
    const result = await adapter.transcribe(
      {
        data,
        filePath: ctx.payload.filePath,
        mime: ctx.payload.mime,
        fileName: ctx.payload.fileName,
        language: ctx.payload.language,
      },
      {
        fetchImpl: opts.fetchImpl,
        config,
        signal: ctx.signal,
        timeoutMs: ctx.timeoutMs,
        workspace: ctx.workspace,
        killTree: ctx.killTree,
        spawn: opts.spawn,
        which: opts.which,
        env: opts.env,
      },
    );
    return { ok: true, text: result.text, engine: result.engine };
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : String(err) };
  }
}
