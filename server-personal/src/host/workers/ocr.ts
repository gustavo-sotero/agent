import { closeSync, mkdtempSync, mkdirSync, openSync, readFileSync, readSync, readdirSync, rmSync, unlinkSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

export type OcrErrorCode = "ocr_tool_unavailable" | "ocr_timeout" | "ocr_failed";

export class OcrError extends Error {
  code: OcrErrorCode;
  detail?: string;
  constructor(code: OcrErrorCode, detail?: string) {
    super(code);
    this.name = "OcrError";
    this.code = code;
    this.detail = detail;
  }
}

export interface SpawnedProcessLike {
  pid?: number;
  stdout?: any;
  stderr?: any;
  exited: Promise<number> | number;
  kill?: (signal?: string) => void;
}

/**
 * Injectable process spawn. Supports either Bun.spawn's `(argv, opts)` signature or a
 * node-style `(cmd, args, opts)` signature for fake test doubles.
 */
export type SpawnFn = (...args: any[]) => SpawnedProcessLike | Promise<SpawnedProcessLike>;

export interface OcrToolDeps {
  spawn?: SpawnFn;
  which?: (bin: string) => string | null | undefined | boolean | Promise<string | null | undefined | boolean>;
  env?: Record<string, string | undefined>;
  killTree?: (pid: number, child?: any) => void;
  maxOutputBytes?: number;
  ocrBin?: string;
  pdftotextBin?: string;
  pdftoppmBin?: string;
  lang?: string;
}

export interface OcrExtractInput {
  data?: Uint8Array;
  /** Staged file path inside the sandbox; avoids loading large files into memory. */
  filePath?: string;
  mime?: string | null;
  fileName?: string | null;
  signal?: AbortSignal;
  timeoutMs?: number;
  workspace?: string;
  killTree?: (pid: number, child?: any) => void;
}

export interface OcrEngine {
  readonly name: string;
  extract(input: OcrExtractInput): Promise<string>;
}

export interface OcrWorkerContext {
  payload: { dataBase64?: string; filePath?: string; mime?: string; fileName?: string };
  engine?: OcrEngine;
  signal?: AbortSignal;
  timeoutMs?: number;
  killTree?: (pid: number, child?: any) => void;
  workspace?: string;
}

const MAX_OCR_OUTPUT = 8 * 1024 * 1024;
const MAX_OCR_PDF_PAGES = 50;

function safeChildEnv(envSource: Record<string, string | undefined>, workspace?: string): Record<string, string> {
  const out: Record<string, string> = {};
  for (const [k, v] of Object.entries(envSource)) {
    if (v !== undefined && /^(PATH|HOME|TMPDIR|TEMP|TMP|LANG|LC_ALL|LD_LIBRARY_PATH|SYSTEMROOT|PATHEXT|COMSPEC)$/.test(k)) {
      out[k] = v;
    }
  }
  if (workspace) {
    out.TMPDIR = workspace;
    out.TEMP = workspace;
    out.TMP = workspace;
  }
  return out;
}

function isTextLike(input: { mime?: string | null; fileName?: string | null }): boolean {
  const mime = (input.mime ?? "").toLowerCase();
  if (mime.startsWith("text/") || mime.includes("json") || mime.includes("xml") || mime.includes("csv")) return true;
  return /\.(txt|md|markdown|json|xml|csv|log|rtf)$/i.test(input.fileName ?? "");
}

function readHead(path: string, length: number): Uint8Array {
  let fd: number | null = null;
  try {
    fd = openSync(path, "r");
    const buf = Buffer.alloc(length);
    const read = readSync(fd, buf, 0, length, 0);
    return buf.subarray(0, read);
  } catch {
    return new Uint8Array();
  } finally {
    if (fd !== null) {
      try {
        closeSync(fd);
      } catch {
        // ignore
      }
    }
  }
}

function readTextFileBounded(path: string, cap: number): string {
  const head = readHead(path, cap);
  return new TextDecoder().decode(head);
}

function isPdfLike(input: { data?: Uint8Array; filePath?: string; mime?: string | null; fileName?: string | null }): boolean {
  const mime = (input.mime ?? "").toLowerCase();
  if (mime === "application/pdf" || mime.includes("pdf")) return true;
  if (/\.pdf$/i.test(input.fileName ?? "")) return true;
  const head = input.filePath ? readHead(input.filePath, 5) : (input.data ?? new Uint8Array()).subarray(0, 5);
  return head.length === 5 && new TextDecoder().decode(head) === "%PDF-";
}

function joinTemp(prefix: string, name: string, workspace?: string): string {
  const safe = name.replace(/[^A-Za-z0-9_.-]/g, "_").slice(0, 64) || "input.bin";
  const dir = workspace || process.env.TMPDIR || process.env.TEMP || tmpdir();
  return `${dir.replace(/[\\/]+$/, "")}/${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}-${safe}`;
}

async function readBounded(stream: any, cap: number): Promise<{ text: string; truncated: boolean }> {
  if (stream === undefined || stream === null) return { text: "", truncated: false };
  if (typeof stream === "string") {
    const buf = Buffer.from(stream, "utf8");
    return { text: buf.subarray(0, cap).toString("utf8"), truncated: buf.byteLength > cap };
  }
  if (stream instanceof Uint8Array) {
    return { text: Buffer.from(stream.subarray(0, cap)).toString("utf8"), truncated: stream.byteLength > cap };
  }
  if (typeof stream.text === "function") {
    const text = String(await stream.text());
    const buf = Buffer.from(text, "utf8");
    return { text: buf.subarray(0, cap).toString("utf8"), truncated: buf.byteLength > cap };
  }
  const decoder = new TextDecoder();
  let total = 0;
  let text = "";
  let truncated = false;
  const consume = (chunk: Uint8Array | string) => {
    if (truncated) return;
    const buf = typeof chunk === "string" ? Buffer.from(chunk, "utf8") : Buffer.from(chunk);
    total += buf.byteLength;
    if (total > cap) {
      text += decoder.decode(buf.subarray(0, Math.max(0, buf.byteLength - (total - cap))));
      if (text.length > cap) text = text.slice(0, cap);
      truncated = true;
      return;
    }
    text += decoder.decode(buf, { stream: true });
  };
  if (typeof stream.getReader === "function") {
    const reader = stream.getReader();
    try {
      while (!truncated) {
        const { value, done } = await reader.read();
        if (done) break;
        if (value !== undefined) consume(value);
      }
    } finally {
      try {
        await reader.cancel?.();
      } catch {
        // stream may already be closed
      }
    }
  } else if (typeof stream[Symbol.asyncIterator] === "function") {
    for await (const chunk of stream) {
      consume(chunk);
      if (truncated) break;
    }
  }
  text += decoder.decode();
  return { text, truncated };
}

interface RunResult {
  stdout: string;
  stderr: string;
  exitCode: number;
}

async function whichAvailable(
  deps: OcrToolDeps,
  bin: string,
): Promise<boolean> {
  if (deps.which) {
    try {
      const found = await deps.which(bin);
      return Boolean(found);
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

async function ensureTool(deps: OcrToolDeps, bin: string): Promise<void> {
  if (!(await whichAvailable(deps, bin))) throw new OcrError("ocr_tool_unavailable");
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

async function spawnCollect(
  bin: string,
  args: string[],
  opts: {
    deps: OcrToolDeps;
    workspace: string;
    signal?: AbortSignal;
    timeoutMs?: number;
    killTree?: (pid: number, child?: any) => void;
  },
): Promise<RunResult> {
  if (opts.signal?.aborted) throw new Error("cancelled");
  const envSource = opts.deps.env ?? process.env;
  const spawnOpts: any = {
    stdout: "pipe",
    stderr: "pipe",
    stdin: "ignore",
    cwd: opts.workspace || process.cwd(),
    env: safeChildEnv(envSource, opts.workspace),
  };
  if (process.platform !== "win32") spawnOpts.detached = true;
  let proc: SpawnedProcessLike;
  try {
    const injected = opts.deps.spawn;
    if (injected) {
      if (injected.length >= 3) {
        proc = await injected(bin, args, spawnOpts);
      } else {
        proc = await injected([bin, ...args], spawnOpts);
      }
    } else {
      proc = Bun.spawn([bin, ...args], spawnOpts) as unknown as SpawnedProcessLike;
    }
  } catch (err: any) {
    if (err && (err.code === "ENOENT" || err.code === "EACCES")) throw new OcrError("ocr_tool_unavailable");
    throw new OcrError("ocr_failed", err instanceof Error ? err.message : String(err));
  }
  let timedOut = false;
  let rejectRace: ((err: Error) => void) | null = null;
  const race = new Promise<never>((_, reject) => {
    rejectRace = reject;
  });
  race.catch(() => {});
  const kill = () => killProcess(proc, opts.killTree ?? opts.deps.killTree);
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
          rejectRace?.(new OcrError("ocr_timeout"));
        }, opts.timeoutMs)
      : null;
  try {
    const cap = Math.max(1024, opts.deps.maxOutputBytes ?? MAX_OCR_OUTPUT);
    const result = await Promise.race([
      Promise.all([
        readBounded(proc.stdout, cap),
        readBounded(proc.stderr, 256 * 1024),
        Promise.resolve(proc.exited),
      ]),
      race,
    ]);
    const [stdout, stderr, exitCode] = result as [Awaited<ReturnType<typeof readBounded>>, Awaited<ReturnType<typeof readBounded>>, number];
    if (opts.signal?.aborted) throw new Error("cancelled");
    if (timedOut) throw new OcrError("ocr_timeout");
    return { stdout: stdout.text, stderr: stderr.text, exitCode: Number(exitCode ?? 0) };
  } catch (err) {
    if (err instanceof OcrError) throw err;
    if (err instanceof Error && err.message === "cancelled") throw err;
    throw new OcrError("ocr_failed", err instanceof Error ? err.message : String(err));
  } finally {
    if (timer) clearTimeout(timer);
    opts.signal?.removeEventListener("abort", onAbort);
  }
}

function remainingTimeout(startedAt: number, totalTimeoutMs: number | undefined): number | undefined {
  if (!totalTimeoutMs || totalTimeoutMs <= 0) return undefined;
  const elapsed = Date.now() - startedAt;
  return Math.max(1, totalTimeoutMs - elapsed);
}

/**
 * PDF-first OCR: text PDFs go through `pdftotext -layout` and skip OCR; scanned PDFs rasterize
 * up to 50 pages with `pdftoppm` and run tesseract per page. Images run tesseract directly.
 */
export async function extractOcrText(input: OcrExtractInput, deps: OcrToolDeps = {}): Promise<string> {
  if (input.signal?.aborted) throw new Error("cancelled");
  if (isTextLike(input)) {
    if (input.filePath) return readTextFileBounded(input.filePath, MAX_OCR_OUTPUT);
    return new TextDecoder().decode(input.data ?? new Uint8Array());
  }
  const env = deps.env ?? process.env;
  const ocrBin = deps.ocrBin ?? env.OCR_BIN?.trim() ?? "tesseract";
  const pdftotextBin = deps.pdftotextBin ?? env.PDFTOTEXT_BIN?.trim() ?? "pdftotext";
  const pdftoppmBin = deps.pdftoppmBin ?? env.PDFTOPPM_BIN?.trim() ?? "pdftoppm";
  const lang = deps.lang ?? env.OCR_LANG?.trim() ?? "eng";
  const workspace = input.workspace || env.TMPDIR || env.TEMP || tmpdir();
  try {
    mkdirSync(workspace, { recursive: true });
  } catch {
    // workspace may already exist and be read-only; child commands will report clearly
  }
  const pdf = isPdfLike(input);
  const baseName = (input.fileName || (pdf ? "input.pdf" : "input.bin")).replace(/[^A-Za-z0-9_.-]/g, "_").slice(0, 64) || "input.bin";
  const stamp = `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
  const tmp = `${workspace.replace(/[\\/]+$/, "")}/ocr-${stamp}-${baseName}`;
  const pagePrefix = `${workspace.replace(/[\\/]+$/, "")}/ocr-pages-${stamp}-page`;
  const startedAt = Date.now();
  const created: string[] = [];
  let temporaryDir: string | null = null;
  try {
    let writePath: string;
    if (input.filePath) {
      writePath = input.filePath;
    } else {
      if (!input.workspace && !env.TMPDIR && !env.TEMP) {
        temporaryDir = mkdtempSync(join(tmpdir(), "agent-ocr-"));
      }
      writePath = temporaryDir ? join(temporaryDir, baseName) : tmp;
      created.push(writePath);
      await Bun.write(writePath, input.data ?? new Uint8Array());
    }

    if (pdf) {
      const textAvailable = await whichAvailable(deps, pdftotextBin);
      if (textAvailable) {
        try {
          const textRun = await spawnCollect(pdftotextBin, ["-layout", writePath, "-"], {
            deps,
            workspace,
            signal: input.signal,
            timeoutMs: remainingTimeout(startedAt, input.timeoutMs),
            killTree: input.killTree,
          });
          if (textRun.exitCode === 0 && textRun.stdout.trim().length > 0) return textRun.stdout.trim();
        } catch (err) {
          // A broken or removed pdftotext binary should still fall back to raster OCR.
          if (!(err instanceof OcrError) || err.code !== "ocr_tool_unavailable") throw err;
        }
      }
      await ensureTool(deps, pdftoppmBin);
      await ensureTool(deps, ocrBin);
      const prefix = temporaryDir ? join(temporaryDir, "page") : pagePrefix;
      const raster = await spawnCollect(
        pdftoppmBin,
        ["-png", "-r", "150", "-f", "1", "-l", String(MAX_OCR_PDF_PAGES), writePath, prefix],
        {
          deps,
          workspace,
          signal: input.signal,
          timeoutMs: remainingTimeout(startedAt, input.timeoutMs),
          killTree: input.killTree,
        },
      );
      if (raster.exitCode !== 0) throw new OcrError("ocr_failed", `pdftoppm exited ${raster.exitCode}`);
      const prefixName = prefix.split(/[\\/]/).pop()!;
      const dir = prefix.split(/[\\/]/).slice(0, -1).join("/") || ".";
      let pages: string[] = [];
      try {
        pages = readdirSync(dir)
          .filter((name) => name.startsWith(`${prefixName}-`) && name.toLowerCase().endsWith(".png"))
          .map((name) => join(dir, name))
          .sort((a, b) => {
            const na = Number(/(\d+)\.png$/i.exec(a)?.[1] ?? 0);
            const nb = Number(/(\d+)\.png$/i.exec(b)?.[1] ?? 0);
            return na - nb;
          })
          .slice(0, MAX_OCR_PDF_PAGES);
      } catch {
        pages = [];
      }
      created.push(...pages);
      if (pages.length === 0) throw new OcrError("ocr_failed", "pdftoppm produced no pages");
      const texts: string[] = [];
      for (const page of pages) {
        if (input.signal?.aborted) throw new Error("cancelled");
        const pageRun = await spawnCollect(ocrBin, [page, "stdout", "-l", lang], {
          deps,
          workspace,
          signal: input.signal,
          timeoutMs: remainingTimeout(startedAt, input.timeoutMs),
          killTree: input.killTree,
        });
        if (pageRun.exitCode !== 0) throw new OcrError("ocr_failed", `tesseract exited ${pageRun.exitCode}`);
        const pageText = pageRun.stdout.trim();
        if (pageText) texts.push(pageText);
      }
      return texts.join("\n\n").trim();
    }

    await ensureTool(deps, ocrBin);
    const run = await spawnCollect(ocrBin, [writePath, "stdout", "-l", lang], {
      deps,
      workspace,
      signal: input.signal,
      timeoutMs: remainingTimeout(startedAt, input.timeoutMs),
      killTree: input.killTree,
    });
    if (run.exitCode !== 0) throw new OcrError("ocr_failed", `tesseract exited ${run.exitCode}`);
    return run.stdout.trim();
  } catch (err) {
    if (err instanceof OcrError) throw err;
    if (err instanceof Error && (err.message === "cancelled" || err.message === "timeout")) {
      if (err.message === "timeout") throw new OcrError("ocr_timeout");
      throw err;
    }
    throw new OcrError("ocr_failed", err instanceof Error ? err.message : String(err));
  } finally {
    for (const path of created) {
      try {
        unlinkSync(path);
      } catch {
        // ignore cleanup errors
      }
    }
    // pdftoppm can emit more pages than the cap; remove every page sharing this run's prefix.
    try {
      const prefixName = pagePrefix.split(/[\\/]/).pop()!;
      const dir = pagePrefix.split(/[\\/]/).slice(0, -1).join("/") || ".";
      for (const name of readdirSync(dir)) {
        if (name.startsWith(`${prefixName}-`) && name.toLowerCase().endsWith(".png")) {
          try {
            unlinkSync(join(dir, name));
          } catch {
            // ignore cleanup errors
          }
        }
      }
    } catch {
      // ignore cleanup errors
    }
    if (temporaryDir) {
      try {
        rmSync(temporaryDir, { recursive: true, force: true });
      } catch {
        // ignore cleanup errors
      }
    }
  }
}

/**
 * Default OCR adapter. System tesseract/poppler are optional host tooling; when absent
 * the adapter fails clearly (`ocr_tool_unavailable`) instead of fabricating text.
 */
export class SystemOcrEngine implements OcrEngine {
  readonly name = "system_ocr";
  constructor(private readonly deps: OcrToolDeps = {}) {}

  async extract(input: OcrExtractInput): Promise<string> {
    return extractOcrText(input, this.deps);
  }
}

export async function runOcrWorker(
  ctx: OcrWorkerContext,
): Promise<{ ok: true; text: string; engine: string } | { ok: false; error: string }> {
  try {
    if (ctx.signal?.aborted) return { ok: false, error: "cancelled" };
    const data =
      !ctx.payload.filePath && ctx.payload.dataBase64 ? Buffer.from(ctx.payload.dataBase64, "base64") : new Uint8Array();
    const engine = ctx.engine ?? new SystemOcrEngine();
    const text = await engine.extract({
      data,
      filePath: ctx.payload.filePath,
      mime: ctx.payload.mime,
      fileName: ctx.payload.fileName,
      signal: ctx.signal,
      timeoutMs: ctx.timeoutMs,
      workspace: ctx.workspace,
      killTree: ctx.killTree,
    });
    return { ok: true, text, engine: engine.name };
  } catch (err) {
    if (err instanceof OcrError) return { ok: false, error: err.code };
    return { ok: false, error: err instanceof Error ? err.message : String(err) };
  }
}
