import type { Database } from "bun:sqlite";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { basename, join } from "node:path";
import type { Config } from "../../shared/config";
import { reserveUsage } from "../../policy/limits";
import { resolveHostFileInput } from "./input";

export interface TranscribeInput {
  data: Uint8Array;
  mime?: string | null;
  fileName?: string | null;
  language?: string;
  /** Host-side confined path inside DATA_DIR/files for large files (avoids 1 MiB internal body cap). */
  filePath?: string | null;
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
  db?: Database;
  userId?: string;
  now?: Date;
  dailyLimit?: number;
}

export interface TranscribeAdapter {
  readonly name: string;
  transcribe(input: TranscribeInput, opts?: TranscribeCallOptions): Promise<TranscribeResult>;
}

function isTextual(input: TranscribeInput): boolean {
  return (input.mime ?? "").startsWith("text/") || /\.(txt|md|json|csv)$/i.test(input.fileName ?? "");
}

function decodeTextInput(input: TranscribeInput): string {
  if (input.filePath) {
    try {
      return readFileSync(input.filePath, "utf8");
    } catch {
      throw new Error("transcribe_engine_unavailable: input file is not readable");
    }
  }
  return new TextDecoder().decode(input.data);
}

export class TextNotesAdapter implements TranscribeAdapter {
  readonly name = "text";
  async transcribe(input: TranscribeInput): Promise<TranscribeResult> {
    return { text: decodeTextInput(input), engine: "text" };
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

async function convertAudioToWav(
  input: string,
  output: string,
  opts: {
    env: Record<string, string>;
    cwd: string;
    signal?: AbortSignal;
    timeoutMs?: number;
    killTree?: (pid: number, child?: any) => void;
  },
): Promise<boolean> {
  if (opts.signal?.aborted) return false;
  const bin = process.env.FFMPEG_BIN || "ffmpeg";
  const spawnOpts: any = { env: opts.env, stdout: "ignore", stderr: "ignore", stdin: "ignore", cwd: opts.cwd };
  if (process.platform !== "win32") spawnOpts.detached = true;
  let proc: any = null;
  try {
    proc = Bun.spawn([bin, "-y", "-loglevel", "error", "-i", input, "-ar", "16000", "-ac", "1", output], spawnOpts);
    const kill = () => {
      try {
        if (opts.killTree) opts.killTree(proc.pid, proc);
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
    opts.signal?.addEventListener("abort", kill, { once: true });
    const timer = opts.timeoutMs && opts.timeoutMs > 0 ? setTimeout(kill, opts.timeoutMs) : null;
    try {
      const code = await proc.exited;
      if (code !== 0) return false;
      const { existsSync, statSync } = await import("node:fs");
      return existsSync(output) && statSync(output).size > 0;
    } finally {
      if (timer) clearTimeout(timer);
      opts.signal?.removeEventListener("abort", kill);
    }
  } catch {
    return false;
  } finally {
    if (proc && proc.exitCode === null) {
      try {
        proc.kill("SIGKILL");
      } catch {
        // ignore
      }
    }
  }
}

/** Local Whisper adapter driven through a system binary (ffmpeg/whisper are host tooling). */
export class LocalWhisperAdapter implements TranscribeAdapter {
  readonly name = "local";
  async transcribe(input: TranscribeInput, opts: TranscribeCallOptions = {}): Promise<TranscribeResult> {
    if (isTextual(input)) {
      return { text: decodeTextInput(input), engine: "text" };
    }
    if (opts.signal?.aborted) throw new Error("cancelled");
    const bin = process.env.WHISPER_BIN || "whisper";
    const ephemeralWorkspace = !opts.workspace;
    const dir = opts.workspace || mkdtempSync(join(tmpdir(), "agent-transcribe-"));
    const rawName = input.fileName || (input.filePath ? basename(input.filePath) : "audio.bin");
    const safe = String(rawName).replace(/[^A-Za-z0-9_.-]/g, "_").slice(0, 64) || "audio.bin";
    const token = `transcribe-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
    const tmp = `${dir.replace(/[\\/]+$/, "")}/${token}-${safe}`;
    const wav = `${tmp}.16k.wav`;
    const out = `${tmp}.txt`;
    let proc: any = null;
    let timedOut = false;
    let createdTmp = false;
    let inputPath = input.filePath || tmp;
    // Host runner always supplies a finite timeout; direct callers get a bounded default too.
    const timeoutMs = opts.timeoutMs && opts.timeoutMs > 0 ? opts.timeoutMs : 15 * 60_000;
    try {
      if (input.filePath) {
        inputPath = input.filePath;
      } else {
        await Bun.write(tmp, input.data);
        createdTmp = true;
      }
      const env = safeChildEnv(dir);
      // Normalize arbitrary audio containers to 16 kHz mono WAV before whisper.
      const converted = await convertAudioToWav(inputPath, wav, {
        env,
        cwd: dir,
        signal: opts.signal,
        timeoutMs: Math.min(timeoutMs, 60_000),
        killTree: opts.killTree,
      });
      if (converted) inputPath = wav;
      const args = [inputPath, "--output_format", "txt", "--output_dir", `${dir}`, "--output_file", out];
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
      const timer = setTimeout(() => {
        timedOut = true;
        kill();
      }, timeoutMs);
      let code = 0;
      try {
        code = await proc.exited;
      } finally {
        clearTimeout(timer);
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
        if (createdTmp) unlinkSync(tmp);
      } catch {
        // ignore
      }
      try {
        const { unlinkSync } = await import("node:fs");
        unlinkSync(wav);
      } catch {
        // ignore
      }
      try {
        const { unlinkSync } = await import("node:fs");
        unlinkSync(out);
      } catch {
        // ignore
      }
      if (ephemeralWorkspace) {
        try {
          rmSync(dir, { recursive: true, force: true });
        } catch {
          // ignore
        }
      }
    }
  }
}

export function reserveTranscribeUsage(
  db: Database,
  userId: string,
  config: Pick<Config, "transcribeDailyLimit"> | undefined,
  opts: { now?: Date; limit?: number; meta?: Record<string, unknown> } = {},
): void {
  const limit = Math.max(1, Math.trunc(opts.limit ?? config?.transcribeDailyLimit ?? 1000));
  const now = opts.now ?? new Date();
  const day = now.toISOString().slice(0, 10);
  const reservation = reserveUsage(db, {
    userId,
    kind: "transcribe_api",
    limit,
    day,
    delta: 1,
    now,
    meta: { status: "reserved", ...(opts.meta ?? {}) },
  });
  if (!reservation.allowed) {
    throw new Error(`transcribe_daily_limit: daily transcription limit (${limit}) reached for ${day}`);
  }
}

export class ApiTranscribeAdapter implements TranscribeAdapter {
  readonly name = "api";
  constructor(private readonly config?: Config) {}

  async transcribe(input: TranscribeInput, opts: TranscribeCallOptions = {}): Promise<TranscribeResult> {
    if (isTextual(input)) {
      return { text: decodeTextInput(input), engine: "text" };
    }
    const config = opts.config ?? this.config;
    const baseUrl = config?.transcribeBaseUrl;
    const key = config?.transcribeKey;
    if (!baseUrl || !key) throw new Error("transcribe_not_configured: TRANSCRIBE_BASE_URL/TRANSCRIBE_KEY_FILE are required");
    const url = new URL(baseUrl);
    if (url.protocol !== "https:" && url.hostname !== "127.0.0.1" && url.hostname !== "localhost") {
      throw new Error("transcribe_https_required: transcription provider must use HTTPS");
    }
    if (opts.db && opts.userId) {
      reserveTranscribeUsage(opts.db, opts.userId, config, { now: opts.now, limit: opts.dailyLimit });
    }
    const form = new FormData();
    const blob: Blob = input.filePath
      ? (Bun.file(input.filePath) as unknown as Blob)
      : new Blob([input.data], { type: input.mime || "application/octet-stream" });
    form.set("file", blob, input.fileName || (input.filePath ? basename(input.filePath) : "audio.bin"));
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

/**
 * Host-side adapter selection from environment only. The host never receives the server's
 * full config/DB; optional API keys must be mounted explicitly as 0600 key files.
 */
export function createTranscribeAdapterFromEnv(env: Record<string, string | undefined> = process.env): TranscribeAdapter {
  const engine = (env.TRANSCRIBE_ENGINE ?? "local").trim().toLowerCase();
  if (engine !== "api") return new LocalWhisperAdapter();
  let key = env.TRANSCRIBE_KEY?.trim() || undefined;
  const keyFile = env.TRANSCRIBE_KEY_FILE?.trim();
  if (keyFile) {
    key = readFileSync(keyFile, "utf8").trim();
  }
  const partial = {
    transcribeEngine: "api",
    transcribeBaseUrl: env.TRANSCRIBE_BASE_URL?.trim() || undefined,
    transcribeModel: env.TRANSCRIBE_MODEL?.trim() || env.WHISPER_MODEL?.trim() || undefined,
    transcribeKey: key,
    transcribeDailyLimit: 1000,
  } as Config;
  return new ApiTranscribeAdapter(partial);
}

export async function runTranscribeWorker(
  ctx: {
    payload: { dataBase64?: string; filePath?: string; mime?: string; fileName?: string; language?: string };
    adapter?: TranscribeAdapter;
    signal?: AbortSignal;
    timeoutMs?: number;
    workspace?: string;
    dataDir?: string;
    killTree?: (pid: number, child?: any) => void;
  },
  config?: Config,
  opts: { fetchImpl?: typeof fetch } = {},
): Promise<{ ok: true; text: string; engine: string } | { ok: false; error: string }> {
  try {
    if (ctx.signal?.aborted) return { ok: false, error: "cancelled" };
    let data: Uint8Array = new Uint8Array();
    let filePath: string | null = null;
    if (typeof ctx.payload.dataBase64 === "string") {
      data = Buffer.from(ctx.payload.dataBase64, "base64");
    } else if (typeof ctx.payload.filePath === "string" && ctx.payload.filePath) {
      filePath = resolveHostFileInput(ctx.dataDir, ctx.payload.filePath);
    }
    const adapter = ctx.adapter ?? (config ? createTranscribeAdapter(config) : new TextNotesAdapter());
    const result = await adapter.transcribe(
      { data, filePath, mime: ctx.payload.mime, fileName: ctx.payload.fileName, language: ctx.payload.language },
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
