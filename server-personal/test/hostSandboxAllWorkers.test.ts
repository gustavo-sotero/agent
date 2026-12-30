import { expect, test } from "bun:test";
import { mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createHost } from "../src/host/main";
import { createSandboxedStreamEngine } from "../src/host/streamEngine";

const SECRET = "host-sandbox-all-workers-secret-0123456789";

test("every production host job kind fails closed when bwrap is unavailable (no unsandboxed fallback)", async () => {
  const dataDir = mkdtempSync(join(tmpdir(), "host-sandbox-all-"));
  mkdirSync(join(dataDir, "files"), { recursive: true });
  writeFileSync(join(dataDir, "files", "input.txt"), "hello");
  const host = createHost({
    port: 0,
    secret: SECRET,
    dataDir,
    env: { HOST_INTERNAL_SECRET: SECRET, DATA_DIR: dataDir },
    sandbox: { whichImpl: () => null },
  });
  try {
    const cases: { kind: string; payload: Record<string, unknown>; files?: string[]; network?: { mode: "proxy"; allowHosts: string[] } }[] = [
      { kind: "script", payload: { script: "console.log('x')" } },
      { kind: "http", payload: { url: "https://example.com/" }, network: { mode: "proxy", allowHosts: ["example.com"] } },
      { kind: "browser", payload: { actions: [{ type: "goto", url: "https://example.com/" }] }, network: { mode: "proxy", allowHosts: ["example.com"] } },
      { kind: "pageMonitor.run", payload: { actions: [{ type: "goto", url: "https://example.com/" }] }, network: { mode: "proxy", allowHosts: ["example.com"] } },
      { kind: "ocr", payload: { mime: "text/plain", filePath: "input.txt" }, files: ["input.txt"] },
      { kind: "library.ocr", payload: { mime: "text/plain", filePath: "input.txt" }, files: ["input.txt"] },
      { kind: "transcribe", payload: { mime: "text/plain", fileName: "input.txt", filePath: "input.txt" }, files: ["input.txt"] },
      { kind: "meeting.transcribe", payload: { mime: "text/plain", fileName: "input.txt", filePath: "input.txt" }, files: ["input.txt"] },
      { kind: "index", payload: { texts: ["hello"] } },
      { kind: "vault.fill", payload: { origin: "https://example.com/", selector: "#x", valueBase64: "eA==" }, network: { mode: "proxy", allowHosts: ["example.com"] } },
    ];
    for (const c of cases) {
      const out = await host.runner.run({
        id: `job-${c.kind.replace(/\./g, "-")}`,
        kind: c.kind,
        payload: c.payload,
        files: c.files,
        network: c.network,
      });
      expect(out.state).toBe("failed");
      expect(String(out.error)).toMatch(/host_sandbox_unavailable|bwrap is not installed/);
    }
  } finally {
    await host.stop();
  }
});

test("persistent browser stream engine fails closed without bwrap instead of spawning Chromium directly", async () => {
  const dataDir = mkdtempSync(join(tmpdir(), "stream-sandbox-"));
  let threw: any = null;
  try {
    await createSandboxedStreamEngine({
      streamId: "stream-fail-closed",
      workspace: join(dataDir, "workspace"),
      dataDir,
      filesDir: join(dataDir, "files"),
      runtimeConfig: { transcribeEngine: "local", ocrLang: "eng", ocrBin: "tesseract", pdftotextBin: "pdftotext", pdftoppmBin: "pdftoppm", ffmpegBin: "ffmpeg", whisperBin: "whisper", browserSiteAllowlist: ["*"] } as any,
      sandbox: { whichImpl: () => null },
      timeoutMs: 1000,
    });
  } catch (err) {
    threw = err;
  }
  expect(threw).not.toBeNull();
  expect(String(threw?.code ?? threw?.message)).toContain("host_sandbox_unavailable");
});
