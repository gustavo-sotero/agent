import { expect, test } from "bun:test";
import { mkdtempSync, readFileSync, readdirSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { HostStreamManager } from "../src/host/stream";

test("host idle close persists exported profile for next open of the same session", async () => {
  const profileDir = mkdtempSync(join(tmpdir(), "host-stream-profile-"));
  const applied: unknown[] = [];
  let stream = 0;
  const makeEngine = () => ({
    async goto() {},
    async click() {},
    async type() {},
    async waitFor() {},
    async text() { return ""; },
    async screenshot() { return ""; },
    async applyProfile(profile: unknown) { applied.push(profile); },
    async exportProfile() { return { cookies: [{ name: "sid", value: `v${stream}` }], storage: { k: "v" } }; },
    async captureJpeg() { return { data: Buffer.from("jpeg").toString("base64"), width: 640, height: 480 }; },
    async streamInput() {},
    async close() {},
  });
  const manager = new HostStreamManager({
    maxStreams: 1,
    idleTimeoutMs: 60,
    profileDir,
    profileKey: "host-stream-profile-test-key",
    allowLoopback: true,
    engineFactory: async () => { stream += 1; return makeEngine(); },
  });
  await manager.open({ streamId: "s1", userId: "u1", sessionId: "bs1", site: "http://127.0.0.1:8080" });
  await new Promise((resolve) => setTimeout(resolve, 150));
  expect(manager.activeCount()).toBe(0);
  const stored = readdirSync(profileDir);
  expect(stored.length).toBe(1);
  const raw = readFileSync(join(profileDir, stored[0]), "utf8");
  expect(raw).not.toContain("\"cookies\"");
  expect(raw).not.toContain("\"storage\"");
  expect(raw.startsWith("{")).toBe(false);
  await manager.open({ streamId: "s2", userId: "u1", sessionId: "bs1", site: "http://127.0.0.1:8080" });
  expect(applied).toEqual([{ cookies: [{ name: "sid", value: "v1" }], storage: { k: "v" } }]);
  await manager.closeAll();
});

test("host profile persistence fails closed without the dedicated browser profile key", async () => {
  const profileDir = mkdtempSync(join(tmpdir(), "host-stream-profile-nokey-"));
  const manager = new HostStreamManager({
    maxStreams: 1,
    idleTimeoutMs: 60,
    profileDir,
    allowLoopback: true,
    engineFactory: async () => ({
      async goto() {}, async click() {}, async type() {}, async waitFor() {},
      async text() { return ""; }, async screenshot() { return ""; },
      async applyProfile() {},
      async exportProfile() { return { cookies: [{ name: "sid", value: "secret" }], storage: {} }; },
      async captureJpeg() { return { data: "", width: 1, height: 1 }; },
      async streamInput() {}, async close() {},
    }),
  });
  await manager.open({ streamId: "s1", userId: "u1", sessionId: "bs1", site: "http://127.0.0.1:8080" });
  await expect(manager.close("s1", { exportProfile: true })).rejects.toMatchObject({ code: "profile_key_unavailable" });
  expect(readdirSync(profileDir).length).toBe(0);
});
