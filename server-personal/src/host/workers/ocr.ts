export interface OcrEngine {
  readonly name: string;
  extract(input: { data: Uint8Array; mime?: string | null; fileName?: string | null }): Promise<string>;
}

export interface OcrWorkerContext {
  payload: { dataBase64?: string; mime?: string; fileName?: string };
  engine?: OcrEngine;
}

/**
 * Default OCR adapter. System tesseract/pdftotext are optional host tooling; when absent
 * the adapter fails clearly instead of fabricating text. Tests inject a fixture engine.
 */
export class SystemOcrEngine implements OcrEngine {
  readonly name = "system_ocr";

  async extract(input: { data: Uint8Array; mime?: string | null; fileName?: string | null }): Promise<string> {
    const mime = (input.mime ?? "").toLowerCase();
    if (mime.startsWith("text/") || mime.includes("json") || mime.includes("xml") || mime.includes("csv")) {
      return new TextDecoder().decode(input.data);
    }
    const bin = process.env.OCR_BIN || "tesseract";
    const tmp = joinTemp("ocr", input.fileName || "input.bin");
    try {
      await Bun.write(tmp, input.data);
      const proc = Bun.spawn([bin, tmp, "stdout"], { stdout: "pipe", stderr: "pipe", stdin: "ignore" });
      const out = await new Response(proc.stdout as any).text();
      const code = await proc.exited;
      if (code !== 0) throw new Error("ocr_engine_unavailable: tesseract failed or is not installed");
      return out.trim();
    } catch (err) {
      if (err instanceof Error && err.message.startsWith("ocr_engine_unavailable")) throw err;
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

function joinTemp(prefix: string, name: string): string {
  const safe = name.replace(/[^A-Za-z0-9_.-]/g, "_").slice(0, 64) || "input.bin";
  const dir = process.env.TMPDIR || process.env.TEMP || "/tmp";
  return `${dir.replace(/[\\/]+$/, "")}/${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}-${safe}`;
}

async function rmFile(path: string): Promise<void> {
  const { unlinkSync } = await import("node:fs");
  unlinkSync(path);
}

export async function runOcrWorker(ctx: OcrWorkerContext): Promise<{ ok: true; text: string; engine: string } | { ok: false; error: string }> {
  try {
    const data = ctx.payload.dataBase64 ? Buffer.from(ctx.payload.dataBase64, "base64") : new Uint8Array();
    const engine = ctx.engine ?? new SystemOcrEngine();
    const text = await engine.extract({ data, mime: ctx.payload.mime, fileName: ctx.payload.fileName });
    return { ok: true, text, engine: engine.name };
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : String(err) };
  }
}
