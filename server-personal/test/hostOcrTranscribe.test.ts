import { test, expect } from "bun:test";
import { existsSync, mkdtempSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { extractOcrText, type SpawnFn } from "../src/host/workers/ocr";
import { ApiTranscribeAdapter, LocalWhisperAdapter, createTranscribeAdapter, runTranscribeWorker } from "../src/host/workers/transcribe";
import { createHost } from "../src/host/main";
import { loadConfig } from "../src/shared/config";
import { createServer } from "../src/server/main";
import { createLogger } from "../src/shared/log";
import { registerUser, api, baseEnv } from "./helpers/app";

const silentLogger = createLogger({ sink: () => {}, level: "error", service: "test" });

interface Call {
  cmd: string;
  args: string[];
}

function fakeProcess(result: { stdout?: string; stderr?: string; exitCode?: number; pid?: number } = {}) {
  return {
    pid: result.pid ?? 4242,
    stdout: result.stdout ?? "",
    stderr: result.stderr ?? "",
    exited: Promise.resolve(result.exitCode ?? 0),
    kill() {},
  };
}

function recorderSpawn(
  handler: (cmd: string, args: string[]) => ReturnType<typeof fakeProcess> | Promise<ReturnType<typeof fakeProcess>> = () => fakeProcess(),
): { spawn: SpawnFn; calls: Call[] } {
  const calls: Call[] = [];
  const spawn: SpawnFn = (async (cmd: any, args?: any) => {
    // Our adapters invoke three-arg fakes with (bin, args, opts).
    const bin = String(cmd);
    const list = Array.isArray(args) ? args.map(String) : [];
    calls.push({ cmd: bin, args: list });
    return handler(bin, list);
  }) as SpawnFn;
  // Ensure adapter selects the node-style 3-arg signature.
  Object.defineProperty(spawn, "length", { value: 3 });
  return { spawn, calls };
}

test("PDF with embedded text runs pdftotext and skips tesseract", async () => {
  const workspace = mkdtempSync(join(tmpdir(), "ocr-text-pdf-"));
  const { spawn, calls } = recorderSpawn((cmd) => {
    if (cmd === "pdftotext") return fakeProcess({ stdout: "Extracted PDF text\n" });
    throw new Error(`unexpected tool ${cmd}`);
  });
  const text = await extractOcrText(
    {
      data: Buffer.from("%PDF-1.7 fake"),
      mime: "application/pdf",
      fileName: "doc.pdf",
      workspace,
    },
    { spawn, which: () => "/fake/bin", env: { OCR_LANG: "eng" } },
  );
  expect(text).toBe("Extracted PDF text");
  expect(calls).toHaveLength(1);
  expect(calls[0].cmd).toBe("pdftotext");
  expect(calls[0].args[0]).toBe("-layout");
  expect(calls[0].args[1].endsWith(".pdf")).toBe(true);
  expect(calls[0].args[2]).toBe("-");
  expect(readdirSync(workspace)).toEqual([]);
});

test("scanned PDF rasterizes pages and runs tesseract per page, capped at 50", async () => {
  const workspace = mkdtempSync(join(tmpdir(), "ocr-scan-pdf-"));
  const { spawn, calls } = recorderSpawn((cmd, args) => {
    if (cmd === "pdftotext") return fakeProcess({ stdout: "   \n" });
    if (cmd === "pdftoppm") {
      const prefix = args[args.length - 1];
      for (let i = 1; i <= 55; i += 1) writeFileSync(`${prefix}-${i}.png`, `fake-png-${i}`);
      return fakeProcess();
    }
    if (cmd === "tesseract") {
      const page = args[0];
      const n = /-(\d+)\.png$/.exec(page)?.[1] ?? "?";
      return fakeProcess({ stdout: `page ${n}` });
    }
    throw new Error(`unexpected tool ${cmd}`);
  });
  const text = await extractOcrText(
    { data: Buffer.from("%PDF-1.7 scan"), fileName: "scan.pdf", workspace },
    { spawn, which: () => "/fake/bin", env: { OCR_LANG: "eng" } },
  );
  const raster = calls.find((c) => c.cmd === "pdftoppm")!;
  expect(raster.args).toContain("-png");
  expect(raster.args).toContain("150");
  expect(raster.args).toContain("50");
  const tess = calls.filter((c) => c.cmd === "tesseract");
  expect(tess).toHaveLength(50);
  expect(tess[0].args[0].endsWith("-1.png")).toBe(true);
  expect(tess[0].args).toEqual([tess[0].args[0], "stdout", "-l", "eng"]);
  expect(text.startsWith("page 1")).toBe(true);
  expect(text).toContain("page 50");
  expect(text).not.toContain("page 51");
  expect(readdirSync(workspace)).toEqual([]);
});

test("text PDF falls back to raster OCR if pdftotext is unavailable or fails", async () => {
  const workspace = mkdtempSync(join(tmpdir(), "ocr-fallback-pdf-"));
  const { spawn, calls } = recorderSpawn((cmd, args) => {
    if (cmd === "pdftoppm") {
      writeFileSync(`${args[args.length - 1]}-1.png`, "png");
      return fakeProcess();
    }
    if (cmd === "tesseract") return fakeProcess({ stdout: "fallback" });
    throw new Error(`unexpected ${cmd}`);
  });
  const text = await extractOcrText(
    { data: Buffer.from("%PDF-"), fileName: "x.pdf", workspace },
    {
      spawn,
      which: (bin) => (bin === "pdftotext" ? null : "/fake"),
      env: { OCR_LANG: "eng" },
    },
  );
  expect(text).toBe("fallback");
  expect(calls.map((c) => c.cmd)).toEqual(["pdftoppm", "tesseract"]);
});

test("PDF falls back to raster OCR when pdftotext binary disappears between which and spawn", async () => {
  const workspace = mkdtempSync(join(tmpdir(), "ocr-fallback-spawn-"));
  const { spawn, calls } = recorderSpawn((cmd, args) => {
    if (cmd === "pdftotext") throw Object.assign(new Error("spawn pdftotext ENOENT"), { code: "ENOENT" });
    if (cmd === "pdftoppm") {
      writeFileSync(`${args[args.length - 1]}-1.png`, "png");
      return fakeProcess();
    }
    if (cmd === "tesseract") return fakeProcess({ stdout: "spawn-fallback" });
    throw new Error(`unexpected ${cmd}`);
  });
  const text = await extractOcrText(
    { data: Buffer.from("%PDF-"), fileName: "x.pdf", workspace },
    { spawn, which: () => "/fake", env: { OCR_LANG: "eng" } },
  );
  expect(text).toBe("spawn-fallback");
  expect(calls.map((c) => c.cmd)).toEqual(["pdftotext", "pdftoppm", "tesseract"]);
});

test("image OCR runs tesseract with configured language, missing binary is typed, timeout kills and cleans", async () => {
  const workspace = mkdtempSync(join(tmpdir(), "ocr-img-"));
  const { spawn, calls } = recorderSpawn(() => fakeProcess({ stdout: "recognized" }));
  const text = await extractOcrText(
    { data: new Uint8Array([1, 2, 3]), mime: "image/png", fileName: "photo.png", workspace },
    { spawn, which: () => "/fake", env: { OCR_LANG: "por" } },
  );
  expect(text).toBe("recognized");
  expect(calls).toHaveLength(1);
  expect(calls[0].cmd).toBe("tesseract");
  expect(calls[0].args).toContain("por");
  expect(readdirSync(workspace)).toEqual([]);

  await expect(
    extractOcrText(
      { data: new Uint8Array([1]), mime: "image/png", fileName: "a.png", workspace },
      { which: () => null, spawn, env: {} },
    ),
  ).rejects.toMatchObject({ code: "ocr_tool_unavailable", message: "ocr_tool_unavailable" });

  let killed = false;
  const killable: SpawnFn = ((cmd: string, _args?: string[]) => {
    let resolveExit!: (code: number) => void;
    const exited = new Promise<number>((resolve) => {
      resolveExit = resolve;
    });
    return {
      pid: 777,
      stdout: { getReader: () => ({ read: () => new Promise(() => {}), cancel: async () => {} }) },
      stderr: "",
      exited,
      kill: () => {
        if (!killed) {
          killed = true;
          resolveExit(137);
        }
      },
    };
  }) as unknown as SpawnFn;
  Object.defineProperty(killable, "length", { value: 3 });
  const started = Date.now();
  await expect(
    extractOcrText(
      { data: new Uint8Array([1]), mime: "image/png", workspace, timeoutMs: 80 },
      { spawn: killable, which: () => "/fake", env: {}, killTree: () => { killed = true; } },
    ),
  ).rejects.toMatchObject({ code: "ocr_timeout" });
  expect(killed).toBe(true);
  expect(Date.now() - started).toBeLessThan(2000);
  expect(readdirSync(workspace)).toEqual([]);
});

test("LocalWhisperAdapter converts with ffmpeg wav 16k mono, runs whisper, cleans temp; missing tools typed", async () => {
  const workspace = mkdtempSync(join(tmpdir(), "whisper-local-"));
  const created: { wav?: string; input?: string } = {};
  const { spawn, calls } = recorderSpawn((cmd, args) => {
    if (cmd === "ffmpeg") {
      const out = args[args.length - 1];
      created.input = args[args.indexOf("-i") + 1];
      created.wav = out;
      writeFileSync(out, "wav-bytes");
      return fakeProcess();
    }
    if (cmd === "whisper") {
      const idx = args.indexOf("--output_file");
      writeFileSync(args[idx + 1], "hello transcript");
      return fakeProcess();
    }
    throw new Error(`unexpected ${cmd}`);
  });
  const adapter = new LocalWhisperAdapter({ which: () => "/fake/bin" });
  const result = await adapter.transcribe(
    { data: Buffer.from("audio-data"), mime: "audio/m4a", fileName: "note.m4a" },
    { spawn, env: { PATH: "x" }, workspace },
  );
  expect(result).toEqual({ text: "hello transcript", engine: "local" });
  expect(calls.map((c) => c.cmd)).toEqual(["ffmpeg", "whisper"]);
  expect(calls[0].args.slice(0, 2)).toEqual(["-y", "-i"]);
  expect(calls[0].args).toEqual(expect.arrayContaining(["-ac", "1", "-ar", "16000", "-f", "wav"]));
  expect(calls[1].args[0]).toBe(created.wav!);
  expect(calls[1].args[0].endsWith(".wav")).toBe(true);
  expect(created.input).toContain("note.m4a");
  expect(existsSync(created.wav!)).toBe(false);
  expect(existsSync(created.input!)).toBe(false);
  expect(readdirSync(workspace)).toEqual([]);

  for (const missing of ["ffmpeg", "whisper"]) {
    const { spawn: s, calls: c } = recorderSpawn();
    await expect(
      new LocalWhisperAdapter({ which: (bin) => (bin === missing ? null : "/fake") }).transcribe(
        { data: Buffer.from("x"), mime: "audio/m4a", fileName: "x.m4a" },
        { spawn: s, workspace },
      ),
    ).rejects.toThrow("transcribe_tool_unavailable");
    expect(c).toHaveLength(0);
  }
});

test("runTranscribeWorker maps tools; API adapter remains selected for engine=api", async () => {
  const cfg = loadConfig({
    ...baseEnv(),
    DATA_DIR: mkdtempSync(join(tmpdir(), "cfg-")),
    TRANSCRIBE_ENGINE: "api",
    TRANSCRIBE_BASE_URL: "https://transcribe.example.test/v1",
    TRANSCRIBE_KEY: "test-transcribe-key",
    TRANSCRIBE_MODEL: "whisper-large",
  });
  const adapter = createTranscribeAdapter(cfg);
  expect(adapter).toBeInstanceOf(ApiTranscribeAdapter);
  expect(adapter.name).toBe("api");
  const res = await adapter.transcribe(
    { data: Buffer.from("audio"), mime: "audio/m4a", fileName: "a.m4a" },
    {
      fetchImpl: (async (_url: any, init: any) => {
        const form = init.body as FormData;
        expect(form.get("model")).toBe("whisper-large");
        return new Response(JSON.stringify({ text: "api transcript" }), { status: 200, headers: { "content-type": "application/json" } });
      }) as typeof fetch,
      timeoutMs: 1000,
    },
  );
  expect(res).toEqual({ text: "api transcript", engine: "api" });

  const out = await runTranscribeWorker(
    {
      payload: { dataBase64: Buffer.from("audio").toString("base64"), mime: "audio/m4a", fileName: "a.m4a" },
      adapter: new LocalWhisperAdapter({ which: () => null }),
    },
    undefined,
    {},
  );
  expect(out).toEqual({ ok: false, error: "transcribe_tool_unavailable" });
});

test("runTranscribeWorker refuses audio without adapter/config but still maps text notes", async () => {
  const audio = await runTranscribeWorker(
    {
      payload: { dataBase64: Buffer.from("audio-bytes").toString("base64"), mime: "audio/m4a", fileName: "note.m4a" },
    },
    undefined,
    {},
  );
  expect(audio.ok).toBe(false);
  if (!audio.ok) expect(audio.error.startsWith("transcribe_not_configured")).toBe(true);

  const binary = await runTranscribeWorker(
    {
      payload: { dataBase64: Buffer.from("%PDF-1.7").toString("base64"), fileName: "scan.pdf" },
    },
    undefined,
    {},
  );
  expect(binary.ok).toBe(false);
  if (!binary.ok) expect(binary.error.startsWith("transcribe_not_configured")).toBe(true);

  const text = await runTranscribeWorker(
    {
      payload: { dataBase64: Buffer.from("plain notes").toString("base64"), mime: "text/plain", fileName: "notes.txt" },
    },
    undefined,
    {},
  );
  expect(text).toEqual({ ok: true, text: "plain notes", engine: "text" });
});

test("LocalWhisperAdapter resolves whisper CLI output variants (.txt suffix) and cleans all candidates", async () => {
  for (const variant of ["out-suffix", "wav-suffix"] as const) {
    const workspace = mkdtempSync(join(tmpdir(), `whisper-${variant}-`));
    let tmpInput = "";
    let wavPath = "";
    let outPath = "";
    const { spawn, calls } = recorderSpawn((cmd, args) => {
      if (cmd === "ffmpeg") {
        tmpInput = args[args.indexOf("-i") + 1];
        wavPath = args[args.length - 1];
        writeFileSync(wavPath, "wav-bytes");
        return fakeProcess();
      }
      if (cmd === "whisper") {
        expect(args[0]).toBe(wavPath);
        const outIdx = args.indexOf("--output_file");
        outPath = args[outIdx + 1];
        if (variant === "out-suffix") {
          writeFileSync(`${outPath}.txt`, `transcript from ${variant}`);
        } else {
          writeFileSync(`${wavPath}.txt`, `transcript from ${variant}`);
        }
        return fakeProcess();
      }
      throw new Error(`unexpected ${cmd}`);
    });
    const adapter = new LocalWhisperAdapter({ which: () => "/fake/bin", ffmpegBin: "ffmpeg", whisperBin: "whisper" });
    const result = await adapter.transcribe(
      { data: Buffer.from("audio-data"), mime: "audio/m4a", fileName: "note.m4a" },
      { spawn, env: { PATH: "x" }, workspace },
    );
    expect(result).toEqual({ text: `transcript from ${variant}`, engine: "local" });
    expect(calls.map((c) => c.cmd)).toEqual(["ffmpeg", "whisper"]);
    expect(calls[0].args).toEqual(["-y", "-i", tmpInput, "-ac", "1", "-ar", "16000", "-f", "wav", wavPath]);
    expect(tmpInput.startsWith(workspace)).toBe(true);
    expect(tmpInput.endsWith("note.m4a")).toBe(true);
    expect(calls[1].args).toEqual([
      wavPath,
      "--output_format",
      "txt",
      "--output_dir",
      workspace,
      "--output_file",
      outPath,
    ]);
    expect(outPath.startsWith(workspace)).toBe(true);
    expect(outPath.endsWith(".txt")).toBe(true);
    expect(existsSync(`${outPath}.txt`)).toBe(false);
    expect(existsSync(`${wavPath}.txt`)).toBe(false);
    expect(existsSync(wavPath)).toBe(false);
    expect(existsSync(tmpInput)).toBe(false);
    expect(readdirSync(workspace)).toEqual([]);
  }
});

test("createHost derives the transcribe adapter from env; missing local whisper is typed, not text decode", async () => {
  const dir = mkdtempSync(join(tmpdir(), "host-transcribe-env-"));
  const missing = join(dir, "missing-tool");
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: dir,
    secret: "host-internal-secret-0123456789abcdef",
    logger: silentLogger,
    env: {
      TRANSCRIBE_ENGINE: "local",
      WHISPER_BIN: join(missing, "whisper"),
      FFMPEG_BIN: join(missing, "ffmpeg"),
    },
  });
  try {
    const res = await host.runner.run({
      id: "job_transcribe_missing",
      kind: "transcribe",
      payload: {
        dataBase64: Buffer.from("not text audio bytes").toString("base64"),
        mime: "audio/m4a",
        fileName: "note.m4a",
      },
    });
    expect(res.state).toBe("failed");
    expect(res.error).toBe("transcribe_tool_unavailable");
  } finally {
    await host.stop();
  }
});

test("docker compose passes OCR/transcribe/browser-stream env through to agent-host", () => {
  const compose = readFileSync(join(import.meta.dir, "..", "docker-compose.yml"), "utf8");
  const hostBlock = compose.slice(compose.indexOf("agent-host:"));
  expect(hostBlock.length).toBeGreaterThan(0);
  for (const key of [
    "TRANSCRIBE_ENGINE",
    "TRANSCRIBE_MODEL",
    "TRANSCRIBE_BASE_URL",
    "TRANSCRIBE_KEY_FILE",
    "WHISPER_BIN",
    "FFMPEG_BIN",
    "OCR_BIN",
    "PDFTOTEXT_BIN",
    "PDFTOPPM_BIN",
    "BROWSER_MAX_STREAMS",
    "BROWSER_STREAM_FPS",
  ]) {
    expect(hostBlock).toContain(`${key}:`);
  }
  expect(hostBlock).toContain("WHISPER_BIN: ${WHISPER_BIN:-/usr/local/bin/whisper}");
  expect(hostBlock).toContain("BROWSER_STREAM_FPS: ${BROWSER_STREAM_FPS:-2}");
});

test("host /health exposes readiness booleans only; /v1/status capabilities reflect host readiness", async () => {
  const tools = { ffmpeg: true, tesseract: true, pdftotext: true, pdftoppm: false, whisper: false };
  const host = createHost({
    port: 0,
    hostname: "127.0.0.1",
    dataDir: mkdtempSync(join(tmpdir(), "host-health-")),
    secret: "host-internal-secret-0123456789abcdef",
    logger: silentLogger,
    which: (bin) => (bin === "ffmpeg" || bin === "tesseract" || bin === "pdftotext" || bin === "chromium" ? "/secret/bin/path" : null),
  });
  try {
    const healthRes = await fetch(`${host.url}/health`);
    expect(healthRes.status).toBe(200);
    const health = (await healthRes.json()) as any;
    expect(health.status).toBe("ok");
    expect(health.ok).toBe(true);
    expect(health.tools).toEqual({ ffmpeg: true, tesseract: true, pdftotext: true, pdftoppm: false, whisper: false });
    expect(health.browserStream).toBe(true);
    const healthText = JSON.stringify(health);
    expect(healthText).not.toContain("/secret/bin/path");
    expect(Object.values(health.tools).every((v) => typeof v === "boolean")).toBe(true);
    expect(host.tools).toEqual(health.tools);
  } finally {
    await host.stop();
  }

  const dir = mkdtempSync(join(tmpdir(), "status-ready-"));
  const cfg = loadConfig({
    ...baseEnv(),
    DATA_DIR: dir,
    BROWSER_MAX_STREAMS: "2",
    BROWSER_STREAM_FPS: "3",
    OCR_LANG: "por",
    FFMPEG_BIN: "/opt/ffmpeg",
  });
  expect(cfg.browserMaxStreams).toBe(2);
  expect(cfg.browserStreamFps).toBe(3);
  expect(cfg.ocrLang).toBe("por");
  expect(cfg.ffmpegBin).toBe("/opt/ffmpeg");
  const app = createServer(cfg, {
    port: 0,
    logger: silentLogger,
    hostClient: {
      runJob: async () => ({ state: "done" as const }),
      cancelJob: async () => ({ ok: true, cancelled: false }),
      health: async () => ({ status: "ok", service: "agent-host", ok: true, tools, browserStream: true }),
    },
  });
  try {
    const user = await registerUser(app);
    const statusRes = await api(app, "GET", "/v1/status", user.token);
    expect(statusRes.status).toBe(200);
    const status = statusRes.json;
    expect(status.capabilities.ocr).toEqual({ engine: "local", ready: true });
    expect(status.capabilities.transcribe).toEqual({ engine: "local", ready: false });
    expect(status.capabilities.browserStream).toEqual({ ready: true });
    expect(status.capabilities.fcm).toEqual({ configured: false });
    expect(status.health.browser).toBe("chromium");
    expect(JSON.stringify(status)).not.toContain("/opt/ffmpeg");
    expect(status.health.capabilities).toEqual(status.capabilities);
  } finally {
    await app.stop();
  }

  const dockerfile = readFileSync(join(import.meta.dir, "..", "Dockerfile"), "utf8");
  expect(dockerfile).toContain("ffmpeg");
  expect(dockerfile).toContain("tesseract-ocr-eng");
  expect(dockerfile).toContain("poppler-utils");
});
