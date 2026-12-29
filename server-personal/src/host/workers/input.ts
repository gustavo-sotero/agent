import { lstatSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { isWithinDir, resolveConfined } from "../../security/paths";

/**
 * Host workers never receive server keys or DB paths. Large files are referenced by their
 * path inside the shared `DATA_DIR/files` volume (docker-compose mounts agent-files in both
 * containers) instead of being embedded base64 in the internal request body.
 */
export function resolveHostFileInput(dataDir: string | undefined, filePath: unknown): string {
  if (!dataDir) throw new Error("file_input_unavailable: dataDir is not configured");
  if (typeof filePath !== "string" || filePath.trim() === "" || filePath.includes("\0")) {
    throw new Error("invalid_file_path");
  }
  if (filePath.startsWith("/") || filePath.startsWith("\\") || /^[A-Za-z]:/.test(filePath)) {
    throw new Error("invalid_file_path");
  }
  if (filePath.split(/[\\/]+/).some((segment) => segment === ".." || segment === "")) {
    throw new Error("invalid_file_path");
  }
  const root = join(dataDir, "files");
  let abs: string;
  try {
    abs = resolveConfined(root, filePath);
  } catch {
    throw new Error("invalid_file_path");
  }
  if (!isWithinDir(root, abs)) throw new Error("invalid_file_path");
  let st: ReturnType<typeof lstatSync>;
  try {
    st = lstatSync(abs);
  } catch {
    throw new Error("file_not_found");
  }
  if (st.isSymbolicLink() || !st.isFile()) throw new Error("invalid_file_path");
  return abs;
}

export function readHostFileInput(dataDir: string | undefined, filePath: unknown): Buffer {
  return readFileSync(resolveHostFileInput(dataDir, filePath));
}
