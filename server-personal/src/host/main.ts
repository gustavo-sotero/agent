import { createLogger } from "../shared/log";
import type { Logger, LoggerOptions } from "../shared/log";
import type { Metrics } from "../observability/metrics";
import { verifyInternalRequest } from "../security/hmac";
import { JobRunner, type JobRunnerOptions } from "./runner";
import { resolveConfined, validateSafeId } from "../security/paths";
import { runVaultRelayWorker } from "./workers/vaultRelay";
import { mkdirSync, mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const MAX_INTERNAL_BODY = 1024 * 1024;

export interface HostOptions {
  port?: number;
  hostname?: string;
  dataDir?: string;
  secret?: string;
  allowLoopback?: boolean;
  logger?: Logger;
  metrics?: Metrics;
  nowMs?: () => number;
  fetchImpl?: typeof fetch;
  lookup?: JobRunnerOptions["lookup"];
  browserEngineFactory?: JobRunnerOptions["browserEngineFactory"];
  chromiumBin?: string;
  ocrEngine?: any;
  transcribeAdapter?: JobRunnerOptions["transcribeAdapter"];
  isPaused?: JobRunnerOptions["isPaused"];
}

export interface HostApp {
  server: ReturnType<typeof Bun.serve>;
  port: number;
  url: string;
  runner: JobRunner;
  logger: Logger;
  fetch: (req: Request) => Promise<Response>;
  stop: () => Promise<void>;
}

function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

function errorJson(status: number, code: string, message: string): Response {
  return json({ error: { code, message } }, status);
}

export function createHost(opts: HostOptions = {}): HostApp {
  const secret = opts.secret ?? process.env.HOST_INTERNAL_SECRET;
  if (!secret || secret.trim().length < 32) {
    throw new Error("HOST_INTERNAL_SECRET is required and must be at least 32 characters");
  }
  const dataDir = opts.dataDir ?? process.env.DATA_DIR ?? "/data";
  const logger =
    opts.logger ?? createLogger({ canaries: [secret], service: "agent-host", level: "warn" } as LoggerOptions);
  const runner = new JobRunner({
    dataDir,
    allowLoopback: opts.allowLoopback,
    logger,
    metrics: opts.metrics,
    nowMs: opts.nowMs,
    fetchImpl: opts.fetchImpl,
    lookup: opts.lookup,
    browserEngineFactory: opts.browserEngineFactory,
    chromiumBin: opts.chromiumBin,
    ocrEngine: opts.ocrEngine,
    transcribeAdapter: opts.transcribeAdapter,
    isPaused: opts.isPaused,
  });

  async function readBody(req: Request): Promise<string> {
    const declared = req.headers.get("content-length");
    if (declared && Number(declared) > MAX_INTERNAL_BODY) throw new Error("payload_too_large");
    const buf = await req.arrayBuffer();
    if (buf.byteLength > MAX_INTERNAL_BODY) throw new Error("payload_too_large");
    return new TextDecoder().decode(buf);
  }

  function verify(req: Request, url: URL, body: string): Response | null {
    const result = verifyInternalRequest({
      secret,
      method: req.method,
      path: `${url.pathname}${url.search}`,
      body,
      timestamp: req.headers.get("x-agent-timestamp"),
      signature: req.headers.get("x-agent-signature"),
      nowMs: opts.nowMs ? opts.nowMs() : Date.now(),
    });
    if (result.ok) return null;
    logger.warn("internal request rejected", { reason: result.reason, path: url.pathname });
    return errorJson(401, "invalid_signature", "Internal request signature is missing or invalid");
  }

  async function handle(req: Request): Promise<Response> {
    const url = new URL(req.url);
    if (req.method === "GET" && url.pathname === "/health") {
      return json({ status: "ok", service: "agent-host" });
    }
    if (req.method === "POST" && (url.pathname === "/internal/run" || url.pathname === "/internal/cancel" || url.pathname === "/internal/vault/fill")) {
      let body: string;
      try {
        body = await readBody(req);
      } catch (err) {
        return errorJson(413, "payload_too_large", err instanceof Error ? err.message : "body too large");
      }
      const rejected = verify(req, url, body);
      if (rejected) return rejected;
      let parsed: any;
      try {
        parsed = body.trim() === "" ? {} : JSON.parse(body);
      } catch {
        return errorJson(400, "invalid_json", "Request body must be valid JSON");
      }
      if (url.pathname === "/internal/run") {
        const jobId = typeof parsed.jobId === "string" ? parsed.jobId : "";
        const kind = typeof parsed.kind === "string" ? parsed.kind : "";
        if (!jobId || !kind) return errorJson(422, "validation_error", "jobId and kind are required");
        const outcome = await runner.run({ id: jobId, kind, payload: parsed.payload });
        return json({ ok: true, jobId, kind, ...outcome });
      }
      if (url.pathname === "/internal/vault/fill") {
        const grantIdRaw = typeof parsed.grantId === "string" ? parsed.grantId : "vault";
        let safeId = "vault";
        try {
          safeId = validateSafeId(grantIdRaw, "grantId");
        } catch {
          safeId = "vault";
        }
        void safeId;
        // Ephemeral temp workspace (never under persistent DATA_DIR); always removed in finally.
        const workspace = mkdtempSync(join(tmpdir(), "agent-vault-relay-"));
        try {
          const result = await runVaultRelayWorker({
            payload: {
              grantId: grantIdRaw,
              origin: typeof parsed.origin === "string" ? parsed.origin : "",
              selector: typeof parsed.selector === "string" ? parsed.selector : "",
              kind: typeof parsed.kind === "string" ? parsed.kind : "login",
              valueBase64: typeof parsed.valueBase64 === "string" ? parsed.valueBase64 : "",
            },
            workspace,
            outputDir: workspace,
            timeoutMs: 30_000,
            engineFactory: opts.browserEngineFactory
              ? async (ctx) => opts.browserEngineFactory!({ ...ctx, workspace })
              : undefined,
          });
          return json({ ok: true, grantId: grantIdRaw, ...result });
        } finally {
          try {
            rmSync(workspace, { recursive: true, force: true });
          } catch {
            // best effort cleanup; workspace is ephemeral
          }
        }
      }
      const jobId = typeof parsed.jobId === "string" ? parsed.jobId : "";
      if (!jobId) return errorJson(422, "validation_error", "jobId is required");
      const cancelled = runner.cancel(jobId);
      return json({ ok: true, jobId, cancelled });
    }
    return errorJson(404, "not_found", "Not found");
  }

  const server = Bun.serve({
    port: opts.port ?? Number(process.env.HOST_PORT ?? "8081"),
    hostname: opts.hostname ?? process.env.HOST_BIND ?? "0.0.0.0",
    fetch: handle,
  });

  return {
    server,
    port: server.port ?? opts.port ?? 8081,
    url: `http://127.0.0.1:${server.port}`,
    runner,
    logger,
    fetch: handle,
    stop: async () => {
      await server.stop(true);
    },
  };
}

if (import.meta.main) {
  try {
    const host = createHost();
    host.logger.info("agent-host listening", { port: host.port });
  } catch (err) {
    console.error(
      JSON.stringify({ level: "error", msg: "host startup failed", error: err instanceof Error ? err.message : String(err) }),
    );
    process.exit(1);
  }
}
