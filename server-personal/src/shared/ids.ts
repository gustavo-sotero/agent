export function randomToken(bytes = 32): string {
  const buf = new Uint8Array(bytes);
  crypto.getRandomValues(buf);
  // Manual base64url encoding works uniformly across runtimes.
  return Buffer.from(buf).toString("base64url");
}

export function sha256Hex(input: string | Uint8Array): string {
  return new Bun.CryptoHasher("sha256").update(input).digest("hex");
}

export function hashToken(token: string): string {
  return sha256Hex(token);
}

export function constantTimeEqual(a: string, b: string): boolean {
  const ab = Buffer.from(a, "utf8");
  const bb = Buffer.from(b, "utf8");
  // Compare a fixed length derived from both inputs so length differences do not short-circuit.
  const len = Math.max(ab.length, bb.length);
  let diff = ab.length ^ bb.length;
  for (let i = 0; i < len; i++) {
    diff |= (ab[i] ?? 0) ^ (bb[i] ?? 0);
  }
  return diff === 0;
}

export function verifyToken(token: string, storedHash: string): boolean {
  if (!token || !storedHash) return false;
  return constantTimeEqual(hashToken(token), storedHash);
}

export function newId(prefix: string): string {
  return `${prefix}_${randomToken(16)}`;
}

export function nowIso(now: Date = new Date()): string {
  return now.toISOString();
}
