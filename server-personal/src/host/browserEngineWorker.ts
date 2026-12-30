import { createChromiumEngine, type BrowserEngine } from "./workers/browser";

interface RpcRequest {
  id: number;
  method: string;
  params?: any;
}

let engine: BrowserEngine | null = null;
let workspace = process.cwd();
let chromiumBin: string | undefined;
let memoryMb: number | undefined;
let allowLoopback: boolean | undefined;
let timeoutMs = 120_000;

function write(message: unknown): void {
  process.stdout.write(`${JSON.stringify(message)}\n`);
}

async function ensureEngine(): Promise<BrowserEngine> {
  if (!engine) {
    engine = await createChromiumEngine({ workspace, chromiumBin, memoryMb, allowLoopback, timeoutMs });
  }
  return engine;
}

async function handle(req: RpcRequest): Promise<void> {
  try {
    if (req.method === "init") {
      const p = req.params ?? {};
      if (typeof p.workspace === "string" && p.workspace) workspace = p.workspace;
      if (typeof p.chromiumBin === "string" && p.chromiumBin) chromiumBin = p.chromiumBin;
      if (typeof p.memoryMb === "number") memoryMb = p.memoryMb;
      if (typeof p.timeoutMs === "number" && p.timeoutMs > 0) timeoutMs = p.timeoutMs;
      if (typeof p.allowLoopback === "boolean") allowLoopback = p.allowLoopback;
      write({ id: req.id, result: true });
      return;
    }
    const eng = await ensureEngine();
    const a = req.params ?? {};
    let result: unknown;
    switch (req.method) {
      case "goto": result = await eng.goto(String(a.url)); break;
      case "click": result = await eng.click(String(a.selector)); break;
      case "type": result = await eng.type(String(a.selector), String(a.text)); break;
      case "waitFor": result = await eng.waitFor(a); break;
      case "text": result = await eng.text(a.selector); break;
      case "screenshot": result = await eng.screenshot(a.name); break;
      case "evaluate": result = eng.evaluate ? await eng.evaluate(String(a.script)) : null; break;
      case "applyProfile": result = eng.applyProfile ? await eng.applyProfile(a.profile) : undefined; break;
      case "exportProfile": result = eng.exportProfile ? await eng.exportProfile() : undefined; break;
      case "captureJpeg": result = eng.captureJpeg ? await eng.captureJpeg() : undefined; break;
      case "streamInput": result = eng.streamInput ? await eng.streamInput(a.action) : undefined; break;
      case "pendingDialog": result = eng.pendingDialog ? eng.pendingDialog() : null; break;
      case "answerDialog": result = eng.answerDialog ? await eng.answerDialog(String(a.action), a.promptText ?? null) : undefined; break;
      case "close":
        await eng.close();
        engine = null;
        result = undefined;
        break;
      default:
        throw new Error(`rpc_method_unknown: ${req.method}`);
    }
    write({ id: req.id, result: result ?? null });
  } catch (err) {
    write({ id: req.id, error: err instanceof Error ? err.message : String(err) });
  }
}

const decoder = new TextDecoder();
const reader = (Bun.stdin.stream() as ReadableStream<Uint8Array>).getReader();
let buffer = "";
let chain: Promise<void> = Promise.resolve();
while (true) {
  const { done, value } = await reader.read();
  if (done) break;
  buffer += decoder.decode(value, { stream: true });
  let newline = buffer.indexOf("\n");
  while (newline >= 0) {
    const line = buffer.slice(0, newline).trim();
    buffer = buffer.slice(newline + 1);
    newline = buffer.indexOf("\n");
    if (!line) continue;
    let req: RpcRequest;
    try {
      req = JSON.parse(line);
    } catch {
      continue;
    }
    // Preserve request ordering; close ends the loop after processing.
    const isClose = req.method === "close";
    chain = chain.then(() => handle(req));
    if (isClose) {
      await chain;
      await reader.cancel().catch(() => {});
      process.exit(0);
    }
  }
  await chain;
}
await chain;
try {
  if (engine) await (engine as BrowserEngine).close();
} catch {
  // ignore
}
process.exit(0);
