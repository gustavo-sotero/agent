/**
 * Ephemeral in-memory relay for vault fill payloads. Secrets live only in memory for
 * the duration of a single request; nothing here persists, logs or audits values.
 */

interface EphemeralEntry {
  userId: string;
  payload: Buffer;
  createdAtMs: number;
}

const ephemeral = new Map<string, EphemeralEntry>();
const EPHEMERAL_TTL_MS = 120_000;

function cleanup(nowMs: number = Date.now()): void {
  for (const [grantId, entry] of ephemeral) {
    if (nowMs - entry.createdAtMs > EPHEMERAL_TTL_MS) {
      entry.payload.fill(0);
      ephemeral.delete(grantId);
    }
  }
}

export function putEphemeralPayload(grantId: string, userId: string, payload: Buffer | Uint8Array | string): number {
  cleanup();
  const buf = typeof payload === "string" ? Buffer.from(payload, "utf8") : Buffer.from(payload);
  try {
    const copy = Buffer.from(buf);
    ephemeral.set(grantId, { userId, payload: copy, createdAtMs: Date.now() });
    return copy.byteLength;
  } finally {
    // Zero the transient copy so the secret is not left in a second heap buffer.
    buf.fill(0);
  }
}

export function takeEphemeralPayload(grantId: string, userId: string): Buffer | null {
  cleanup();
  const entry = ephemeral.get(grantId);
  if (!entry) return null;
  if (entry.userId !== userId) return null;
  ephemeral.delete(grantId);
  return entry.payload;
}

export function clearEphemeralPayload(grantId: string): void {
  const entry = ephemeral.get(grantId);
  if (!entry) return;
  entry.payload.fill(0);
  ephemeral.delete(grantId);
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
