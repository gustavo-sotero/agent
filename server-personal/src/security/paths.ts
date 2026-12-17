import { isAbsolute, relative, resolve } from "node:path";

/** Resolves a relative path inside rootDir and rejects traversal/absolute escapes. */
export function resolveConfined(rootDir: string, relativePath: string): string {
  const root = resolve(rootDir);
  if (typeof relativePath !== "string" || relativePath.includes("\0")) {
    throw new Error("invalid path");
  }
  const target = resolve(root, relativePath);
  const rel = relative(root, target);
  if (rel.startsWith("..") || isAbsolute(rel)) {
    throw new Error("path escapes confined root");
  }
  return target;
}

export function isWithinDir(rootDir: string, targetPath: string): boolean {
  const root = resolve(rootDir);
  const target = resolve(targetPath);
  const rel = relative(root, target);
  return rel === "" || (!rel.startsWith("..") && !isAbsolute(rel));
}

export function validateSafeId(id: unknown, label = "id"): string {
  if (typeof id !== "string" || !/^[A-Za-z0-9_-]{1,128}$/.test(id)) {
    throw new Error(`${label} must match [A-Za-z0-9_-]{1,128}`);
  }
  return id;
}
