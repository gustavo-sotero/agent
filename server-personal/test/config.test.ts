import { expect, test } from "bun:test";
import { copyFileSync, mkdtempSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadConfig } from "../src/shared/config";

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

test("config rejects identical model and auto-review key files at startup", () => {
  const sameDeps = {
    stat: () => ({ mode: 0o100600, isFile: () => true }),
    readFile: () => "same-key-value-for-tests-123456\n",
  };
  expect(() =>
    loadConfig(
      baseEnv({ SERVER_MODEL_KEY_FILE: "/secret/model_key", AUTO_REVIEW_KEY_FILE: "/secret/auto_review_key" }),
      sameDeps as any,
    ),
  ).toThrow(/AUTO_REVIEW_KEY_FILE.*SERVER_MODEL_KEY_FILE|different|separate/i);

  const distinctDeps = {
    stat: () => ({ mode: 0o100600, isFile: () => true }),
    readFile: (p: string) => (p.includes("auto_review") ? "review-key-distinct-123456\n" : "model-key-distinct-123456\n"),
  };
  const cfg = loadConfig(
    baseEnv({ SERVER_MODEL_KEY_FILE: "/secret/model_key", AUTO_REVIEW_KEY_FILE: "/secret/auto_review_key" }),
    distinctDeps as any,
  );
  expect(cfg.serverModelKey).toBe("model-key-distinct-123456");
  expect(cfg.autoReviewKey).toBe("review-key-distinct-123456");
  expect(cfg.redactValues).toContain("model-key-distinct-123456");
  expect(cfg.redactValues).toContain("review-key-distinct-123456");

  // A configured auto-review secret file is validated at startup just like the model key file.
  expect(() => loadConfig(baseEnv({ AUTO_REVIEW_KEY_FILE: "/secret/missing" }))).toThrow(/does not exist|not readable/);
});

test("derived approval HMAC key is deterministic from host secret and documented", () => {
  const a = loadConfig(baseEnv());
  const b = loadConfig(baseEnv());
  const c = loadConfig(baseEnv({ HOST_INTERNAL_SECRET: "another-host-secret-0123456789abcdef" }));
  expect(a.approvalHmacKeySource).toBe("derived");
  expect(a.approvalHmacKey).toBe(b.approvalHmacKey);
  expect(a.approvalHmacKey).not.toBe(c.approvalHmacKey);
  expect(a.approvalHmacKey).not.toBe(a.hostInternalSecret);
  expect(a.redactValues).toContain(a.approvalHmacKey);
});
