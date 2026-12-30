import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

let cached: string | null = null;

/** Dedicated 0600 browser profile key file for tests that create browser sessions. */
export function testProfileKeyFile(): string {
  if (!cached) {
    const dir = mkdtempSync(join(tmpdir(), "agent-profile-key-"));
    cached = join(dir, "browser_profile_key");
    writeFileSync(cached, "test-browser-profile-key-0123456789abcdef\n", { mode: 0o600 });
  }
  return cached;
}
