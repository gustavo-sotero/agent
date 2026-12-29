import { createLogger } from "../shared/log";
import type { Logger, LoggerOptions } from "../shared/log";
import type { Metrics } from "../observability/metrics";
import { verifyInternalRequest } from "../security/hmac";
import { JobRunner, type JobRunnerOptions } from "./runner";
import { resolveConfined, validateSafeId } from "../security/paths";
import { createChromiumEngine } from "./workers/browser";
import { runVaultRelayWorker } from "./workers/vaultRelay";
import { createTranscribeAdapter } from "./workers/transcribe";
import { loadHostRuntimeConfig } from "../shared/config";
import { detectHostTools, type HostToolReadiness } from "./tools";
import { SystemOcrEngine } from "./workers/ocr";
import { HostStreamManager, StreamError } from "./stream";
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
  which?: (bin: string) => string | null | undefined | boolean;
  env?: Record<string, string | undefined>;
  toolReadiness?: Partial<HostToolReadiness>;
  streamManager?: HostStreamManager;
  streamIdleTimeoutMs?: number;
  streamMaxStreams?: number;
}

export interface HostApp {
  server: ReturnType<typeof Bun.serve>;
  port: number;
  url: string;
  runner: JobRunner;
  logger: Logger;
  tools: HostToolReadiness;
  streams: HostStreamManager;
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
  const env = opts.env ?? process.env;
  const runtimeConfig = loadHostRuntimeConfig(env);
  const logger =
    opts.logger ??
    createLogger({
      canaries: [secret, ...(runtimeConfig.transcribeKey ? [runtimeConfig.transcribeKey] : [])],
      service: "agent-host",
      level: "warn",
    } as LoggerOptions);
  const transcribeAdapter =
    opts.transcribeAdapter ??
    createTranscribeAdapter(runtimeConfig, {
      which: opts.which,
      env: opts.env,
    });
  const ocrEngine =
    opts.ocrEngine ??
    new SystemOcrEngine({
      ocrBin: runtimeConfig.ocrBin,
      pdftotextBin: runtimeConfig.pdftotextBin,
      pdftoppmBin: runtimeConfig.pdftoppmBin,
      lang: runtimeConfig.ocrLang,
      env,
      which: opts.which,
    });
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
    ocrEngine,
    transcribeAdapter,
    isPaused: opts.isPaused,
  });
  const tools: HostToolReadiness = {
    ...detectHostTools({ which: opts.which, env }),
    ...(opts.toolReadiness ?? {}),
  };
  const streamMaxRaw = Number(env.BROWSER_MAX_STREAMS ?? 1);
  const streamMaxStreams =
    opts.streamMaxStreams ?? (Number.isFinite(streamMaxRaw) && streamMaxRaw >= 1 ? Math.trunc(streamMaxRaw) : 1);
  const streams =
    opts.streamManager ??
    new HostStreamManager({
      maxStreams: streamMaxStreams,
      idleTimeoutMs: opts.streamIdleTimeoutMs ?? 30_000,
      browserEngineFactory: opts.browserEngineFactory,
      chromiumBin: opts.chromiumBin,
      lookup: opts.lookup,
      allowLoopback: opts.allowLoopback,
      now: opts.nowMs,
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
      const chromiumBin = opts.chromiumBin ?? env.CHROMIUM_BIN?.trim() ?? "chromium";
      const hasChromium = opts.browserEngineFactory
        ? true
        : Boolean((opts.which ?? ((bin: string) => Bun.which(bin)))(chromiumBin));
      return json({ status: "ok", service: "agent-host", ok: true, tools, browserStream: hasChromium });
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
              : (ctx) =>
                  createChromiumEngine({
                    workspace,
                    outputDir: ctx.outputDir,
                    timeoutMs: ctx.timeoutMs,
                    memoryMb: ctx.limits?.memoryMb,
                    lookup: opts.lookup,
                    allowLoopback: opts.allowLoopback,
                    chromiumBin: opts.chromiumBin,
                  }),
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
    const streamPostRoutes: Record<string, (parsed: any) => Promise<unknown>> = {
      "/internal/browser/stream/open": (parsed) =>
        streams.open({
          streamId: typeof parsed?.streamId === "string" ? parsed.streamId : "",
          userId: typeof parsed?.userId === "string" ? parsed.userId : "",
          sessionId: typeof parsed?.sessionId === "string" ? parsed.sessionId : "",
          site: typeof parsed?.site === "string" ? parsed.site : "",
          storageState: parsed?.storageState,
        }),
      "/internal/browser/stream/input": (parsed) => {
        const streamId = typeof parsed?.streamId === "string" ? parsed.streamId : "";
        if (!streamId) throw new StreamError("invalid_stream_id", "streamId is required", 422);
        return streams.input(streamId, parsed?.action);
      },
      "/internal/browser/stream/close": (parsed) => {
        const streamId = typeof parsed?.streamId === "string" ? parsed.streamId : "";
        if (!streamId) throw new StreamError("invalid_stream_id", "streamId is required", 422);
        return streams.close(streamId, { exportProfile: parsed?.exportProfile === true });
      },
    };
    if (req.method === "GET" && url.pathname === "/internal/browser/stream/frame") {
      const rejected = verify(req, url, "");
      if (rejected) return rejected;
      const streamId = url.searchParams.get("streamId") ?? "";
      const waitRaw = Number(url.searchParams.get("waitMs") ?? "250");
      const waitMs = Number.isFinite(waitRaw) ? Math.max(0, Math.min(5000, Math.trunc(waitRaw))) : 250;
      try {
        if (!streamId) throw new StreamError("invalid_stream_id", "streamId is required", 422);
        const frame = await streams.frame(streamId, waitMs);
        return json(frame ?? { frame: null });
      } catch (err) {
        if (err instanceof StreamError) return errorJson(err.status, err.code, err.message);
        return errorJson(500, "internal_error", "Internal server error");
      }
    }
    if (req.method === "POST" && streamPostRoutes[url.pathname]) {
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
      try {
        return json(await streamPostRoutes[url.pathname](parsed));
      } catch (err) {
        if (err instanceof StreamError) return errorJson(err.status, err.code, err.message);
        logger.error("browser stream internal error", { code: err instanceof Error ? err.name : "unknown" });
        return errorJson(500, "internal_error", "Internal server error");
      }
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
    tools,
    streams,
    fetch: handle,
    stop: async () => {
      await streams.closeAll();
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
