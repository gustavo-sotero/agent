import { expect, test } from "bun:test";
import { copyFileSync, mkdtempSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadConfig, loadHostRuntimeConfig } from "../src/shared/config";

const secretFile = join(mkdtempSync(join(tmpdir(), "cfg-secret-")), "key");
writeFileSync(secretFile, "sk-canary-secret-value-1234567890\n");

export function baseEnv(extra: Record<string, string | undefined> = {}): Record<string, string | undefined> {
  return {
    HOST_INTERNAL_SECRET: "host-internal-secret-0123456789abcdef",
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
    ...extra,
  };
}

const secureDeps = {
  stat: (p: string) => {
    if (p !== "/secret/key") throw new Error("not found");
    return { mode: 0o100600, isFile: () => true };
  },
  readFile: (p: string) => {
    if (p !== "/secret/key") throw new Error("not found");
    return "model-secret-value-for-tests\n";
  },
};

test("config defaults", () => {
  const cfg = loadConfig(baseEnv());
  expect(cfg.dataDir).toBe("/data");
  expect(cfg.port).toBe(8080);
  expect(cfg.publicUrl).toStartWith("http://");
  expect(cfg.serverModelDailyLimit).toBe(50);
  expect(cfg.autoReviewDailyLimit).toBe(100);
  expect(cfg.allowRegistration).toBe(false);
  expect(cfg.serverModelKeyFile).toBeUndefined();
});

test("config refuses missing, zero, negative and non-integer limits", () => {
  const cases: Record<string, string | undefined>[] = [
    { SERVER_MODEL_DAILY_LIMIT: undefined },
    { SERVER_MODEL_DAILY_LIMIT: "0" },
    { SERVER_MODEL_DAILY_LIMIT: "-5" },
    { SERVER_MODEL_DAILY_LIMIT: "1.5" },
    { SERVER_MODEL_DAILY_LIMIT: "abc" },
    { AUTO_REVIEW_DAILY_LIMIT: undefined },
    { AUTO_REVIEW_DAILY_LIMIT: "0" },
    { AUTO_REVIEW_DAILY_LIMIT: "-1" },
    { AUTO_REVIEW_DAILY_LIMIT: "2.5" },
  ];
  for (const patch of cases) {
    expect(() => loadConfig(baseEnv(patch))).toThrow();
  }
});

test("config refuses missing or short required secrets", () => {
  expect(() => loadConfig(baseEnv({ HOST_INTERNAL_SECRET: undefined }))).toThrow();
  expect(() => loadConfig(baseEnv({ HOST_INTERNAL_SECRET: "short" }))).toThrow();
});

test("config refuses plaintext model key env", () => {
  expect(() => loadConfig(baseEnv({ SERVER_MODEL_KEY: "sk-plaintext" }))).toThrow();
});

test("config checks secret file mode 0600 and loads content as canary", () => {
  const good = loadConfig(baseEnv({ SERVER_MODEL_KEY_FILE: "/secret/key" }), secureDeps as any);
  expect(good.serverModelKey).toBe("model-secret-value-for-tests");
  expect(good.redactValues).toContain("model-secret-value-for-tests");

  const insecureDeps = {
    ...secureDeps,
    stat: () => ({ mode: 0o100644, isFile: () => true }),
  };
  expect(() => loadConfig(baseEnv({ SERVER_MODEL_KEY_FILE: "/secret/key" }), insecureDeps as any)).toThrow(/0600|permission/);
});

test("config refuses configured secret file that does not exist, but ignores unconfigured one", () => {
  expect(() => loadConfig(baseEnv({ SERVER_MODEL_KEY_FILE: secretFile + ".missing" }))).toThrow();
  expect(() => loadConfig(baseEnv())).not.toThrow();
});

test("loadHostRuntimeConfig parses tool bins and transcribe settings with defaults/validation", () => {
  const defaults = loadHostRuntimeConfig({});
  expect(defaults).toEqual({
    transcribeEngine: "local",
    transcribeBaseUrl: undefined,
    transcribeModel: undefined,
    transcribeKey: undefined,
    ocrLang: "eng",
    ocrBin: "tesseract",
    pdftotextBin: "pdftotext",
    pdftoppmBin: "pdftoppm",
    ffmpegBin: "ffmpeg",
    whisperBin: "whisper",
    browserSiteAllowlist: [],
    browserProfileKeyFile: undefined,
    browserProfileKey: undefined,
  });

  const custom = loadHostRuntimeConfig({
    TRANSCRIBE_ENGINE: " API ",
    TRANSCRIBE_BASE_URL: "https://transcribe.example.test/v1/",
    TRANSCRIBE_MODEL: "whisper-large",
    TRANSCRIBE_KEY: "transcribe-key-0123456789",
    OCR_LANG: "por",
    OCR_BIN: "/opt/ocr/tesseract",
    PDFTOTEXT_BIN: "/opt/poppler/pdftotext",
    PDFTOPPM_BIN: "/opt/poppler/pdftoppm",
    FFMPEG_BIN: "/opt/media/ffmpeg",
    WHISPER_BIN: "/opt/media/whisper",
  });
  expect(custom.transcribeEngine).toBe("api");
  expect(custom.transcribeBaseUrl).toBe("https://transcribe.example.test/v1");
  expect(custom.transcribeModel).toBe("whisper-large");
  expect(custom.transcribeKey).toBe("transcribe-key-0123456789");
  expect(custom.ocrLang).toBe("por");
  expect(custom.ocrBin).toBe("/opt/ocr/tesseract");
  expect(custom.pdftotextBin).toBe("/opt/poppler/pdftotext");
  expect(custom.pdftoppmBin).toBe("/opt/poppler/pdftoppm");
  expect(custom.ffmpegBin).toBe("/opt/media/ffmpeg");
  expect(custom.whisperBin).toBe("/opt/media/whisper");

  // WHISPER_MODEL is honored as a fallback model and the key file is read via the 0600 reader.
  const fromFile = loadHostRuntimeConfig(
    { TRANSCRIBE_ENGINE: "api", TRANSCRIBE_KEY_FILE: "/secret/key", WHISPER_MODEL: "base-model" },
    secureDeps as any,
  );
  expect(fromFile.transcribeKey).toBe("model-secret-value-for-tests");
  expect(fromFile.transcribeModel).toBe("base-model");

  expect(() => loadHostRuntimeConfig({ TRANSCRIBE_ENGINE: "bogus" })).toThrow(/TRANSCRIBE_ENGINE/);
  expect(() => loadHostRuntimeConfig({ TRANSCRIBE_KEY: "short" })).toThrow(/TRANSCRIBE_KEY/);
  expect(() => loadHostRuntimeConfig({ TRANSCRIBE_BASE_URL: "http://provider.example.test" })).toThrow(/https/);
});

test("config parses allow registration, port and secret values", () => {
  const cfg = loadConfig(
    baseEnv({
      PORT: "0",
      PUBLIC_URL: "https://agent.example.com",
      ALLOW_REGISTRATION: "1",
      SIGNUP_TOKEN: "signup-token-0123456789",
      AUTO_REVIEW_KEY_FILE: "/secret/key",
    }),
    secureDeps as any,
  );
  expect(cfg.port).toBe(0);
  expect(cfg.publicUrl).toBe("https://agent.example.com");
  expect(cfg.allowRegistration).toBe(true);
  expect(cfg.signupToken).toBe("signup-token-0123456789");
  expect(cfg.redactValues).toContain("host-internal-secret-0123456789abcdef");
  expect(cfg.redactValues).toContain("signup-token-0123456789");
});
