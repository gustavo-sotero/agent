import { expect, test } from "bun:test";
import { loadConfig } from "../src/shared/config";
import { baseEnv } from "./helpers/app";
import { serviceAccountJson, writeServiceAccountFile } from "./helpers/fcm";

test("config parses optional capability secrets, limits and FCM/mail settings; registers canaries", () => {
  const serviceAccountFile = writeServiceAccountFile();
  const privateKey = JSON.parse(serviceAccountJson()).private_key.trim();
  const cfg = loadConfig(
    baseEnv({
      APPROVAL_HMAC_KEY: "approval-hmac-key-0123456789abcdef",
      GENERIC_SECRET_KEY: "generic-secret-key-0123456789abcdef",
      MAIL_INBOUND_SECRET: "mail-inbound-secret-0123456789abcdef",
      MAIL_EGRESS_URL: "https://relay.example.test/v1/send",
      MAIL_EGRESS_API_KEY: "relay-api-key-12345678",
      MAIL_EGRESS_FROM: "agent@example.test",
      MAIL_EGRESS_DAILY_LIMIT: "25",
      MAIL_EGRESS_DKIM_DOMAIN: "example.test",
      MAIL_EGRESS_DKIM_SELECTOR: "mail",
      FCM_SERVICE_ACCOUNT_FILE: serviceAccountFile,
      FCM_ENDPOINT: "https://fcm.example.test/v1/projects/example-project/messages:send",
      SHARE_LINK_TTL_SECONDS: "120",
      AUTO_REVIEW_BASE_URL: "https://review.example.test/v1",
      AUTO_REVIEW_MODEL: "review-model",
    }),
  );
  expect(cfg.approvalHmacKeySource).toBe("env");
  expect(cfg.approvalHmacKey).toBe("approval-hmac-key-0123456789abcdef");
  expect(cfg.genericSecretKey).toBe("generic-secret-key-0123456789abcdef");
  expect(cfg.mailInboundSecret).toBe("mail-inbound-secret-0123456789abcdef");
  expect(cfg.mailEgressUrl).toBe("https://relay.example.test/v1/send");
  expect(cfg.mailEgressFrom).toBe("agent@example.test");
  expect(cfg.mailEgressDailyLimit).toBe(25);
  expect(cfg.mailEgressDkimDomain).toBe("example.test");
  expect(cfg.mailEgressDkimSelector).toBe("mail");
  expect(cfg.fcmServiceAccountFile).toBe(serviceAccountFile);
  expect(cfg.fcmProjectId).toBe("example-project");
  expect(cfg.fcmEndpoint).toBe("https://fcm.example.test/v1/projects/example-project/messages:send");
  expect(cfg.fcmTokenUrl).toBe("https://oauth2.googleapis.com/token");
  expect((cfg as any).fcmServerKey).toBeUndefined();
  expect(cfg.shareLinkTtlSeconds).toBe(120);
  expect(cfg.autoReviewBaseUrl).toBe("https://review.example.test/v1");
  expect(cfg.autoReviewModel).toBe("review-model");
  for (const secret of [
    "approval-hmac-key-0123456789abcdef",
    "generic-secret-key-0123456789abcdef",
    "mail-inbound-secret-0123456789abcdef",
    "relay-api-key-12345678",
    privateKey,
  ]) {
    expect(cfg.redactValues).toContain(secret);
  }
});

test("config defaults derive approval key, reject invalid limits/TTL, legacy FCM env and invalid secrets", () => {
  const cfg = loadConfig({
    HOST_INTERNAL_SECRET: "host-internal-secret-0123456789abcdef",
    SERVER_MODEL_DAILY_LIMIT: "50",
    AUTO_REVIEW_DAILY_LIMIT: "100",
  });
  expect(cfg.approvalHmacKeySource).toBe("derived");
  expect(cfg.approvalHmacKey.length).toBeGreaterThanOrEqual(32);
  expect(cfg.mailEgressDailyLimit).toBe(100);
  expect(cfg.shareLinkTtlSeconds).toBe(7 * 24 * 60 * 60);
  expect(cfg.fcmTokenUrl).toBe("https://oauth2.googleapis.com/token");
  expect(() => loadConfig(baseEnv({ MAIL_EGRESS_DAILY_LIMIT: "0" }))).toThrow();
  expect(() => loadConfig(baseEnv({ SHARE_LINK_TTL_SECONDS: "-1" }))).toThrow();
  expect(() => loadConfig(baseEnv({ APPROVAL_HMAC_KEY: "short" }))).toThrow();
  expect(() => loadConfig(baseEnv({ MAIL_INBOUND_SECRET: "short" }))).toThrow();
  expect(() => loadConfig(baseEnv({ FCM_SERVER_KEY: "fcm-server-key-12345678" }))).toThrow(/FCM_SERVER_KEY is no longer supported/);
  expect(() => loadConfig(baseEnv({ FCM_SERVER_KEY_FILE: "/tmp/fcm-key" }))).toThrow(/FCM_SERVER_KEY_FILE is no longer supported/);

  // FCM_PROJECT_ID overrides the account's project_id; custom token URL is validated.
  const serviceAccountFile = writeServiceAccountFile();
  const override = loadConfig(
    baseEnv({
      FCM_SERVICE_ACCOUNT_FILE: serviceAccountFile,
      FCM_PROJECT_ID: "override-project",
      FCM_TOKEN_URL: "https://oauth.fake.test/token",
    }),
  );
  expect(override.fcmProjectId).toBe("override-project");
  expect(override.fcmTokenUrl).toBe("https://oauth.fake.test/token");
});

test("config clamps browserStreamFps to 1..4 and keeps validation default behavior for 0/invalid", () => {
  expect(loadConfig(baseEnv()).browserStreamFps).toBe(2);
  expect(loadConfig(baseEnv({ BROWSER_STREAM_FPS: "1" })).browserStreamFps).toBe(1);
  expect(loadConfig(baseEnv({ BROWSER_STREAM_FPS: "4" })).browserStreamFps).toBe(4);
  expect(loadConfig(baseEnv({ BROWSER_STREAM_FPS: "5" })).browserStreamFps).toBe(4);
  expect(loadConfig(baseEnv({ BROWSER_STREAM_FPS: "99" })).browserStreamFps).toBe(4);
  expect(() => loadConfig(baseEnv({ BROWSER_STREAM_FPS: "0" }))).toThrow(/BROWSER_STREAM_FPS/);
  expect(() => loadConfig(baseEnv({ BROWSER_STREAM_FPS: "abc" }))).toThrow(/BROWSER_STREAM_FPS/);
  expect(loadConfig(baseEnv({ BROWSER_MAX_STREAMS: "3" })).browserMaxStreams).toBe(3);
});
