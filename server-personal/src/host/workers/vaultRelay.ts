import type { BrowserEngine, BrowserEngineFactory } from "./browser";

export interface VaultRelayPayload {
  grantId: string;
  origin: string;
  selector: string;
  kind?: string;
  valueBase64: string;
}

export interface VaultRelayContext {
  payload: VaultRelayPayload;
  workspace: string;
  outputDir?: string;
  timeoutMs?: number;
  engineFactory?: BrowserEngineFactory;
  engine?: BrowserEngine;
}

/**
 * Host-side ephemeral vault fill: decodes the value into a mutable Buffer, types it
 * into the page through the browser engine, and zeroes the buffer in finally.
 * The value is never logged, returned or written to disk.
 */
export async function runVaultRelayWorker(ctx: VaultRelayContext): Promise<{ filled: boolean; error?: string }> {
  const payload = ctx.payload ?? ({} as VaultRelayPayload);
  if (!payload.valueBase64 || typeof payload.valueBase64 !== "string") return { filled: false, error: "missing_payload" };
  if (!payload.selector || typeof payload.selector !== "string") return { filled: false, error: "missing_selector" };
  if (payload.valueBase64.length > 16_384) return { filled: false, error: "payload_too_large" };
  let buffer: Buffer | null = null;
  let engine: BrowserEngine | null = ctx.engine ?? null;
  let owned = false;
  try {
    buffer = Buffer.from(payload.valueBase64, "base64");
    if (buffer.byteLength === 0) return { filled: false, error: "missing_payload" };
    if (!engine) {
      if (!ctx.engineFactory) return { filled: false, error: "browser_unavailable" };
      engine = await ctx.engineFactory({
        workspace: ctx.workspace,
        outputDir: ctx.outputDir ?? ctx.workspace,
        limits: { timeoutMs: ctx.timeoutMs ?? 30_000, memoryMb: 1024, contexts: 1 },
        timeoutMs: ctx.timeoutMs ?? 30_000,
      });
      owned = true;
    }
    if (payload.origin && typeof engine.goto === "function") {
      // Origin is bound by the grant server-side; navigation happens only to that origin.
      await engine.goto(payload.origin);
    }
    await engine.type(payload.selector, buffer.toString("utf8"));
    return { filled: true };
  } catch (err) {
    const message = err instanceof Error ? err.message : "fill_failed";
    const code = /^[a-z0-9_]+$/i.test(message) ? message.slice(0, 64) : "fill_failed";
    return { filled: false, error: code };
  } finally {
    if (buffer) {
      try {
        buffer.fill(0);
      } catch {
        // ignore
      }
    }
    if (engine && (owned || !ctx.engine)) {
      try {
        await engine.close();
      } catch {
        // ignore close failure
      }
    }
    // Scrub the base64 payload field so callers cannot accidentally persist/reuse it.
    try {
      (payload as any).valueBase64 = "";
    } catch {
      // ignore
    }
  }
}

export function bufferIsZeroed(buf: Uint8Array | null | undefined): boolean {
  if (!buf) return true;
  for (let i = 0; i < buf.length; i++) if (buf[i] !== 0) return false;
  return true;
}
