import { readFileSync, statSync } from "node:fs";

export interface SecretFileDeps {
  stat?: (path: string) => { mode: number; isFile(): boolean };
  readFile?: (path: string) => string;
}

/**
 * Reads a secret file (e.g. SERVER_MODEL_KEY_FILE) enforcing 0600 permissions where the
 * platform exposes POSIX mode bits (or when stat is injected by tests).
 */
export function readSecretFile(path: string, name: string, deps: SecretFileDeps = {}): string {
  let st: { mode: number; isFile(): boolean };
  let content: string;
  try {
    st = deps.stat ? deps.stat(path) : statSync(path);
  } catch {
    throw new Error(`${name}: secret file ${path} does not exist or is not readable`);
  }
  if (!st.isFile()) throw new Error(`${name}: ${path} is not a regular file`);
  const enforceMode = Boolean(deps.stat) || process.platform !== "win32";
  if (enforceMode && (st.mode & 0o077) !== 0) {
    throw new Error(
      `${name}: secret file ${path} must have 0600 permissions (found ${(st.mode & 0o777).toString(8).padStart(4, "0")})`,
    );
  }
  try {
    content = deps.readFile ? deps.readFile(path) : readFileSync(path, "utf8");
  } catch {
    throw new Error(`${name}: could not read secret file ${path}`);
  }
  const trimmed = content.trim();
  if (trimmed.length < 8) throw new Error(`${name}: secret file ${path} is empty or too short`);
  return trimmed;
}

export function parseSecretFileMode(mode: number): string {
  return (mode & 0o777).toString(8).padStart(4, "0");
}
