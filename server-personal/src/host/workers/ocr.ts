export interface OcrEngine {
  readonly name: string;
  extract(input: {
    data: Uint8Array;
    mime?: string | null;
    fileName?: string | null;
    signal?: AbortSignal;
    timeoutMs?: number;
    workspace?: string;
    killTree?: (pid: number, child?: any) => void;
  }): Promise<string>;
}

export interface OcrWorkerContext {
  payload: { dataBase64?: string; mime?: string; fileName?: string };
  engine?: OcrEngine;
  signal?: AbortSignal;
  timeoutMs?: number;
  killTree?: (pid: number, child?: any) => void;
  workspace?: string;
}

function safeChildEnv(workspace?: string): Record<string, string> {
  const out: Record<string, string> = {};
  for (const [k, v] of Object.entries(process.env)) {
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

/**
 * Default OCR adapter. System tesseract/pdftotext are optional host tooling; when absent
 * the adapter fails clearly instead of fabricating text. Tests inject a fixture engine.
 */
export class SystemOcrEngine implements OcrEngine {
  readonly name = "system_ocr";

  async extract(input: {
    data: Uint8Array;
    mime?: string | null;
    fileName?: string | null;
    signal?: AbortSignal;
    timeoutMs?: number;
    workspace?: string;
    killTree?: (pid: number, child?: any) => void;
  }): Promise<string> {
    const mime = (input.mime ?? "").toLowerCase();
    if (mime.startsWith("text/") || mime.includes("json") || mime.includes("xml") || mime.includes("csv")) {
      return new TextDecoder().decode(input.data);
    }
    if (input.signal?.aborted) throw new Error("cancelled");
    const bin = process.env.OCR_BIN || "tesseract";
    const tmp = joinTemp("ocr", input.fileName || "input.bin", input.workspace);
    let proc: any = null;
    let timedOut = false;
    try {
      await Bun.write(tmp, input.data);
      const spawnOpts: any = {
        stdout: "pipe",
        stderr: "pipe",
        stdin: "ignore",
        cwd: input.workspace || process.cwd(),
        env: safeChildEnv(input.workspace),
      };
      if (process.platform !== "win32") spawnOpts.detached = true;
      proc = Bun.spawn([bin, tmp, "stdout"], spawnOpts);
      const kill = () => {
        try {
          input.killTree?.(proc.pid, proc);
        } catch {
          // best effort
        }
        try {
          if (process.platform !== "win32" && !input.killTree) process.kill(-proc.pid, "SIGKILL");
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
      input.signal?.addEventListener("abort", onAbort, { once: true });
      const timer =
        input.timeoutMs && input.timeoutMs > 0
          ? setTimeout(() => {
              timedOut = true;
              kill();
            }, input.timeoutMs)
          : null;
      let out = "";
      let code = 0;
      try {
        const [stdoutText, exitCode] = await Promise.all([
          new Response(proc.stdout as any).text(),
          proc.exited,
        ]);
        out = stdoutText;
        code = exitCode;
      } finally {
        if (timer) clearTimeout(timer);
        input.signal?.removeEventListener("abort", onAbort);
      }
      if (input.signal?.aborted) throw new Error("cancelled");
      if (timedOut) throw new Error("timeout");
      if (code !== 0) throw new Error("ocr_engine_unavailable: tesseract failed or is not installed");
      return String(out).trim();
    } catch (err) {
      if (err instanceof Error && (err.message.startsWith("ocr_engine_unavailable") || err.message === "timeout" || err.message === "cancelled")) {
        throw err;
      }
      throw new Error(`ocr_engine_unavailable: ${err instanceof Error ? err.message : String(err)}`);
    } finally {
      try {
        await rmFile(tmp);
      } catch {
        // ignore cleanup
      }
    }
  }
}

function joinTemp(prefix: string, name: string, workspace?: string): string {
  const safe = name.replace(/[^A-Za-z0-9_.-]/g, "_").slice(0, 64) || "input.bin";
  const dir = workspace || process.env.TMPDIR || process.env.TEMP || "/tmp";
  return `${dir.replace(/[\\/]+$/, "")}/${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}-${safe}`;
}

async function rmFile(path: string): Promise<void> {
  const { unlinkSync } = await import("node:fs");
  unlinkSync(path);
}

export async function runOcrWorker(
  ctx: OcrWorkerContext,
): Promise<{ ok: true; text: string; engine: string } | { ok: false; error: string }> {
  try {
    if (ctx.signal?.aborted) return { ok: false, error: "cancelled" };
    const data = ctx.payload.dataBase64 ? Buffer.from(ctx.payload.dataBase64, "base64") : new Uint8Array();
    const engine = ctx.engine ?? new SystemOcrEngine();
    const text = await engine.extract({
      data,
      mime: ctx.payload.mime,
      fileName: ctx.payload.fileName,
      signal: ctx.signal,
      timeoutMs: ctx.timeoutMs,
      workspace: ctx.workspace,
      killTree: ctx.killTree,
    });
    return { ok: true, text, engine: engine.name };
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : String(err) };
  }
}
