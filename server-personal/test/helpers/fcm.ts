import { chmodSync, mkdtempSync, writeFileSync } from "node:fs";
import { generateKeyPairSync } from "node:crypto";
import { tmpdir } from "node:os";
import { join } from "node:path";

let cachedKey: { privateKeyPem: string; publicKeyPem: string } | null = null;
let cachedWeakKey: string | null = null;

/** Generates (once) an ephemeral 2048-bit RSA PKCS#8 test key pair. Fake tests only. */
export function testRsaKey(): { privateKeyPem: string; publicKeyPem: string } {
  if (!cachedKey) {
    const pair = generateKeyPairSync("rsa", {
      modulusLength: 2048,
      publicKeyEncoding: { type: "spki", format: "pem" },
      privateKeyEncoding: { type: "pkcs8", format: "pem" },
    });
    cachedKey = { privateKeyPem: pair.privateKey, publicKeyPem: pair.publicKey };
  }
  return cachedKey;
}

/** 1024-bit RSA PKCS#8 key used only to prove weak-key rejection. */
export function testWeakRsaPrivateKeyPem(): string {
  if (!cachedWeakKey) {
    const pair = generateKeyPairSync("rsa", {
      modulusLength: 1024,
      publicKeyEncoding: { type: "spki", format: "pem" },
      privateKeyEncoding: { type: "pkcs8", format: "pem" },
    });
    cachedWeakKey = pair.privateKey;
  }
  return cachedWeakKey;
}

export function serviceAccountJson(overrides: Record<string, unknown> = {}): string {
  return JSON.stringify({
    type: "service_account",
    client_email: "agent-push@example-project.iam.gserviceaccount.com",
    private_key: testRsaKey().privateKeyPem,
    project_id: "example-project",
    ...overrides,
  });
}

/** Writes a 0600 fake service account JSON file and returns its path. */
export function writeServiceAccountFile(dir?: string, overrides: Record<string, unknown> = {}): string {
  const targetDir = dir ?? mkdtempSync(join(tmpdir(), "fcm-account-"));
  const path = join(targetDir, "fcm-service-account.json");
  writeFileSync(path, serviceAccountJson(overrides), { encoding: "utf8", mode: 0o600 });
  try {
    chmodSync(path, 0o600);
  } catch {
    // Windows does not enforce POSIX mode bits.
  }
  return path;
}
