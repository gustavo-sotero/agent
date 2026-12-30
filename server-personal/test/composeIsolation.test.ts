import { test, expect } from "bun:test";
import { readFileSync } from "node:fs";
import { join } from "node:path";

const ROOT = join(import.meta.dir, "..");

function readServiceBlock(compose: string, name: string): string {
  const lines = compose.split(/\r?\n/);
  const start = lines.findIndex((line) => line === `  ${name}:`);
  expect(start).toBeGreaterThanOrEqual(0);
  const out: string[] = [lines[start]];
  for (let i = start + 1; i < lines.length; i++) {
    const line = lines[i];
    if (line.trim() === "") {
      out.push(line);
      continue;
    }
    // Stop at the next top-level key or sibling service (2-space indentation).
    if (/^(?:\S|  [A-Za-z0-9_-]+:)/.test(line)) break;
    out.push(line);
  }
  return out.join("\n");
}

function readHostBlock(compose: string): string {
  return readServiceBlock(compose, "agent-host");
}

test("compose isolates host data: no agent-data on agent-host, private host-data + shared agent-files, no published port", () => {
  const compose = readFileSync(join(ROOT, "docker-compose.yml"), "utf8");
  const serverBlock = compose.slice(compose.indexOf("  agent-server:"), compose.indexOf("  agent-host:"));
  const hostBlock = readHostBlock(compose);
  // Host must never mount the server data volume (which holds data.db and secrets).
  expect(hostBlock).not.toContain("agent-data:/data");
  expect(hostBlock).not.toMatch(/\bagent-data:/);
  expect(hostBlock).toContain("agent-host-data:/data");
  expect(hostBlock).toContain("agent-files:/data/files");
  expect(hostBlock).not.toContain("ports:");
  expect(hostBlock).toContain("expose:");
  expect(hostBlock).toContain("no-new-privileges:true");
  expect(hostBlock).toContain("read_only: true");
  // Server keeps the DB volume and shares only files with the host.
  expect(serverBlock).toContain("agent-data:/data");
  expect(serverBlock).toContain("agent-files:/data/files");
  expect(serverBlock).not.toContain("agent-host-data");
  // Volumes are declared and agent-data is server-only.
  const volumesTail = compose.slice(compose.lastIndexOf("\nvolumes:"));
  expect(volumesTail).toContain("agent-data:");
  expect(volumesTail).toContain("agent-host-data:");
  expect(volumesTail).toContain("agent-files:");
  // Only agent-server carries Traefik labels; host has no public routing.
  expect(serverBlock).toContain("traefik.enable=true");
  expect(hostBlock).not.toContain("traefik.");
});

test("compose backup service is ops-profile only, mounts server data + read-only files, no public port or extra secrets", () => {
  const compose = readFileSync(join(ROOT, "docker-compose.yml"), "utf8");
  const backupBlock = readServiceBlock(compose, "backup");
  expect(backupBlock).toMatch(/profiles:\s*(\["ops"\]|\n\s*-\s*"ops")/);
  expect(backupBlock).toContain("agent-data:/data");
  expect(backupBlock).toContain("agent-files:/data/files:ro");
  expect(backupBlock).not.toContain("agent-host-data");
  expect(backupBlock).toContain("src/observability/backup.ts");
  expect(backupBlock).toContain("env_file:");
  expect(backupBlock).toContain("- .env");
  expect(backupBlock).toContain("DATA_DIR: /data");
  expect(backupBlock).toContain("FILES_DIR: /data/files");
  // No published/exposed port and no public Traefik routing.
  expect(backupBlock).not.toContain("ports:");
  expect(backupBlock).not.toContain("expose:");
  expect(backupBlock).not.toContain("traefik.");
  expect(backupBlock).toContain("network_mode: none");
  // Least privilege: read-only root, tmpfs, dropped caps, no new privileges.
  expect(backupBlock).toContain("read_only: true");
  expect(backupBlock).toContain("no-new-privileges:true");
  expect(backupBlock).toContain("cap_drop:");
  expect(backupBlock).toContain("- ALL");
  expect(backupBlock).toContain("tmpfs:");
  expect(backupBlock).toContain("/tmp:");
  // No extra server secrets in the backup service itself; config comes from .env.
  expect(backupBlock).not.toContain("HOST_INTERNAL_SECRET");
  expect(backupBlock).not.toContain("SERVER_MODEL_KEY");
  expect(backupBlock).not.toContain("AUTO_REVIEW_KEY");
  expect(backupBlock).not.toContain("GENERIC_SECRET_KEY");
  expect(backupBlock).not.toContain("APPROVAL_HMAC_KEY");
});

test("Dockerfile installs bubblewrap and documents fail-closed sandboxing", () => {
  const dockerfile = readFileSync(join(ROOT, "Dockerfile"), "utf8");
  expect(dockerfile).toMatch(/apt-get install[^\n]*bubblewrap/);
  expect(dockerfile).toContain("/data/files");
  expect(dockerfile).toContain("host_sandbox_unavailable");
  expect(dockerfile).toMatch(/no\s+unsandboxed fallback/i);
  expect(dockerfile).not.toContain("not enabled by default");
  expect(dockerfile).toContain("USER bun");
});

test(".env.example and README document shared files/env split and 2GB meeting cap", () => {
  const env = readFileSync(join(ROOT, ".env.example"), "utf8");
  expect(env).toContain("FILES_DIR=/data/files");
  expect(env).toContain("MEETING_MAX_BYTES=");
  const readme = readFileSync(join(ROOT, "README.md"), "utf8");
  expect(readme).toContain("agent-host-data");
  expect(readme).toContain("agent-files");
  expect(readme).toContain("host_sandbox_unavailable");
  expect(readme).toContain("bubblewrap");
  expect(readme).not.toContain("shares the `agent-data:/data` volume");
});
