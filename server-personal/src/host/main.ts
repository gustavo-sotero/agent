import { createLogger } from "../shared/log";
import type { Logger, LoggerOptions } from "../shared/log";
import type { Metrics } from "../observability/metrics";
import { verifyInternalRequest } from "../security/hmac";
import { JobRunner, type JobRunnerOptions } from "./runner";
import { validateSafeId } from "../security/paths";
import { loadHostRuntimeConfig } from "../shared/config";
import { detectHostTools, type HostToolReadiness } from "./tools";
import { HostStreamManager, StreamError } from "./stream";
import { rmSync } from "node:fs";
import { join } from "node:path";
import type { SandboxRuntimeOptions } from "./sandbox";
import { createSandboxedStreamEngine } from "./streamEngine";

const MAX_INTERNAL_BODY = 1024 * 1024;

export interface HostOptions {
  port?: number;
  hostname?: string;
  dataDir?: string;
  filesDir?: string;
  secret?: string;
  sandbox?: SandboxRuntimeOptions;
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
  browserProfileKey?: string;
  allowPorts?: number[];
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
  const filesDir = opts.filesDir ?? join(dataDir, "files");
  const env = opts.env ?? process.env;
  const runtimeConfig = loadHostRuntimeConfig(env);
  const logger =
    opts.logger ??
    createLogger({
      canaries: [secret, ...(runtimeConfig.transcribeKey ? [runtimeConfig.transcribeKey] : [])],
      service: "agent-host",
      level: "warn",
    } as LoggerOptions);
  const runner = new JobRunner({
    dataDir,
    filesDir,
    sandbox: opts.sandbox,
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
    runtimeConfig,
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
      profileKey: opts.browserProfileKey ?? runtimeConfig.browserProfileKey,
      profileDir: join(dataDir, "host-browser-profiles"),
      sandboxEngineFactory: (ctx) =>
        createSandboxedStreamEngine({
          streamId: ctx.streamId,
          workspace: ctx.workspace,
          dataDir,
          filesDir,
          runtimeConfig,
          sandbox: opts.sandbox,
          lookup: opts.lookup,
          allowLoopback: opts.allowLoopback,
          allowPorts: opts.allowPorts,
          chromiumBin: opts.chromiumBin,
          timeoutMs: ctx.timeoutMs,
        }),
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

  let sandboxProbe: { at: number; ok: boolean } | null = null;
  async function sandboxHealthAvailable(): Promise<boolean> {
    if (env.SANDBOX_DISABLED === "1") return false;
    const now = opts.nowMs ? opts.nowMs() : Date.now();
    if (sandboxProbe && now - sandboxProbe.at < 5_000) return sandboxProbe.ok;
    let bin: string;
    try {
      if (opts.sandbox?.whichImpl) {
        const found = opts.sandbox.whichImpl("bwrap");
        if (!found) {
          sandboxProbe = { at: now, ok: false };
          return false;
        }
        bin = opts.sandbox.bwrapBin ?? (typeof found === "string" ? found : "bwrap");
      } else if (opts.sandbox?.bwrapBin) {
        bin = opts.sandbox.bwrapBin;
      } else {
        const found = Bun.which("bwrap");
        if (!found) {
          sandboxProbe = { at: now, ok: false };
          return false;
        }
        bin = found;
      }
    } catch {
      sandboxProbe = { at: now, ok: false };
      return false;
    }
    let ok = false;
    try {
      const argv = [bin, "--unshare-all", "--ro-bind", "/", "/", "--", process.execPath, "--version"];
      const spawnOpts = { stdin: "ignore", stdout: "ignore", stderr: "ignore", env: {} as Record<string, string> };
      const child: any = opts.sandbox?.spawnImpl
        ? await opts.sandbox.spawnImpl(argv, spawnOpts)
        : Bun.spawn(argv, spawnOpts as any);
      let timer: ReturnType<typeof setTimeout> | undefined;
      const code = await Promise.race([
        Promise.resolve(child.exited),
        new Promise<number>((resolve) => {
          timer = setTimeout(() => {
            try {
              child.kill?.("SIGKILL");
            } catch {
              // ignore
            }
            resolve(124);
          }, 2_000);
          (timer as any)?.unref?.();
        }),
      ]);
      if (timer) clearTimeout(timer);
      ok = code === 0;
    } catch {
      ok = false;
    }
    sandboxProbe = { at: now, ok };
    return ok;
  }

  async function handle(req: Request): Promise<Response> {
    const url = new URL(req.url);
    if (req.method === "GET" && url.pathname === "/health") {
      const chromiumBin = opts.chromiumBin ?? env.CHROMIUM_BIN?.trim() ?? "chromium";
      const hasChromium = opts.browserEngineFactory
        ? true
        : Boolean((opts.which ?? ((bin: string) => Bun.which(bin)))(chromiumBin));
      const sandboxAvailable = await sandboxHealthAvailable();
      return json({ status: "ok", service: "agent-host", ok: true, tools, browserStream: hasChromium, sandbox: sandboxAvailable ? "available" : "unavailable" });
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
        const jobId = typeof parsed.jobId === "string" ? parsed.jobId : typeof parsed.id === "string" ? parsed.id : "";
        const kind = typeof parsed.kind === "string" ? parsed.kind : "";
        if (!jobId || !kind) return errorJson(422, "validation_error", "jobId and kind are required");
        if (parsed.network !== undefined && parsed.network !== null) {
          if (typeof parsed.network !== "object" || Array.isArray(parsed.network)) {
            return errorJson(422, "validation_error", "network must be an object");
          }
          if (parsed.network.mode !== undefined && parsed.network.mode !== "none" && parsed.network.mode !== "proxy") {
            return errorJson(422, "validation_error", "network.mode must be none or proxy");
          }
        }
        const network =
          parsed.network && typeof parsed.network === "object"
            ? {
                mode: parsed.network.mode === "proxy" ? ("proxy" as const) : ("none" as const),
                allowHosts: Array.isArray(parsed.network.allowHosts) ? parsed.network.allowHosts.map((h: any) => String(h)) : undefined,
              }
            : { mode: "none" as const };
        const files = Array.isArray(parsed.files) ? parsed.files.map((f: any) => String(f)) : undefined;
        const outcome = await runner.run({
          id: jobId,
          jobId,
          kind,
          payload: parsed.payload,
          workspaceId: typeof parsed.workspaceId === "string" ? parsed.workspaceId : undefined,
          userId: typeof parsed.userId === "string" ? parsed.userId : undefined,
          files,
          network,
        });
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
        const jobId = `vault-${safeId}`;
        const outcome = await runner.run({
          id: jobId,
          jobId,
          kind: "vault.fill",
          network: { mode: "proxy" },
          payload: {
            grantId: grantIdRaw,
            origin: typeof parsed.origin === "string" ? parsed.origin : "",
            selector: typeof parsed.selector === "string" ? parsed.selector : "",
            kind: typeof parsed.kind === "string" ? parsed.kind : "login",
            valueBase64: typeof parsed.valueBase64 === "string" ? parsed.valueBase64 : "",
          },
        });
        try {
          rmSync(runner.workspaceFor(jobId), { recursive: true, force: true });
        } catch {
          // best effort cleanup; workspace is ephemeral for vault fills
        }
        const result =
          outcome.state === "done" && outcome.result && typeof outcome.result === "object"
            ? outcome.result
            : { filled: false, error: outcome.error ?? "vault_fill_failed" };
        return json({ ok: true, grantId: grantIdRaw, ...(result as object) });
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
        return streams.close(streamId, { exportProfile: parsed?.exportProfile === true, wipeProfile: parsed?.wipeProfile === true });
      },
      "/internal/browser/stream/wipe-profile": (parsed) => {
        const userId = typeof parsed?.userId === "string" ? parsed.userId : "";
        const sessionId = typeof parsed?.sessionId === "string" ? parsed.sessionId : "";
        if (!userId || !sessionId) throw new StreamError("invalid_request", "userId and sessionId are required", 422);
        streams.wipeStoredProfile(userId, sessionId);
        return { ok: true };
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
