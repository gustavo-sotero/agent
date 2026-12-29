/**
 * Ephemeral in-memory relay for vault fill payloads. Secrets live only in memory for
 * the duration of a single request; nothing here persists, logs or audits values.
 */

interface EphemeralEntry {
  grantId: string;
  userId: string;
  payload: Buffer;
  createdAtMs: number;
}

const ephemeral = new Map<string, EphemeralEntry>();
const EPHEMERAL_TTL_MS = 120_000;

/** Composite key: grant ids are server-generated, but user scoping prevents cross-account reads/overwrites anyway. */
function entryKey(grantId: string, userId: string): string {
  return `${userId}\u0000${grantId}`;
}

function cleanup(nowMs: number = Date.now()): void {
  for (const [key, entry] of ephemeral) {
    if (nowMs - entry.createdAtMs > EPHEMERAL_TTL_MS) {
      entry.payload.fill(0);
      ephemeral.delete(key);
    }
  }
}

export function putEphemeralPayload(grantId: string, userId: string, payload: Buffer | Uint8Array | string): number {
  cleanup();
  const key = entryKey(grantId, userId);
  if (ephemeral.has(key)) {
    // Never overwrite an existing in-flight secret (same user or cross-user probe).
    return 0;
  }
  const buf = typeof payload === "string" ? Buffer.from(payload, "utf8") : Buffer.from(payload);
  try {
    const copy = Buffer.from(buf);
    ephemeral.set(key, { grantId, userId, payload: copy, createdAtMs: Date.now() });
    return copy.byteLength;
  } finally {
    // Zero the transient copy so the secret is not left in a second heap buffer.
    buf.fill(0);
  }
}

export function takeEphemeralPayload(grantId: string, userId: string): Buffer | null {
  cleanup();
  const key = entryKey(grantId, userId);
  const entry = ephemeral.get(key);
  if (!entry) return null;
  ephemeral.delete(key);
  return entry.payload;
}

export function clearEphemeralPayload(grantId: string, userId?: string): void {
  if (typeof userId === "string") {
    const key = entryKey(grantId, userId);
    const entry = ephemeral.get(key);
    if (!entry) return;
    entry.payload.fill(0);
    ephemeral.delete(key);
    return;
  }
  for (const [key, entry] of ephemeral) {
    if (entry.grantId === grantId) {
      entry.payload.fill(0);
      ephemeral.delete(key);
    }
  }
}

export function ephemeralPayloadCount(): number {
  cleanup();
  return ephemeral.size;
}

export function clearAllEphemeralPayloads(): void {
  for (const entry of ephemeral.values()) entry.payload.fill(0);
  ephemeral.clear();
}

/** Direct in-memory relay helper used by tests/fakes; zeroes the buffer in finally. */
export async function relayEphemeralPayload<T>(
  payload: Buffer,
  send: (buf: Buffer) => Promise<T>,
): Promise<T> {
  try {
    return await send(payload);
  } finally {
    try {
      payload.fill(0);
    } catch {
      // ignore
    }
  }
}
