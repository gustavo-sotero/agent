import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { createCommand } from "../commands/commands";
import type { Metrics } from "../observability/metrics";

export const APP_DATA_KINDS = ["tasks", "people", "calendar", "inbox", "notes"] as const;

export interface AppDataSnapshotView {
  id: string;
  kind: string;
  payload: unknown;
  expiresAt: string;
  createdAt: string;
}

export function storeAppDataSnapshot(
  db: Database,
  userId: string,
  kind: string,
  payload: unknown,
  opts: { ttlSeconds?: number; now?: Date; snapshotId?: string } = {},
): AppDataSnapshotView {
  if (!APP_DATA_KINDS.includes(kind as any)) throw new HttpError(422, "validation_error", "app data kind is invalid");
  const now = opts.now ?? new Date();
  const ttlSeconds = Math.max(1, Math.min(7 * 24 * 3600, Math.trunc(opts.ttlSeconds ?? 300)));
  const id = opts.snapshotId ?? newId("snap");
  const expiresAt = new Date(now.getTime() + ttlSeconds * 1000).toISOString();
  db.query(
    `INSERT INTO app_data_snapshots (id, user_id, kind, payload_json, expires_at, created_at) VALUES (?, ?, ?, ?, ?, ?)
     ON CONFLICT(id) DO UPDATE SET user_id = excluded.user_id, kind = excluded.kind, payload_json = excluded.payload_json,
       expires_at = excluded.expires_at, created_at = excluded.created_at`,
  ).run(id, userId, kind, JSON.stringify(payload ?? null), expiresAt, now.toISOString());
  return { id, kind, payload: payload ?? null, expiresAt, createdAt: now.toISOString() };
}

export function getAppDataSnapshot(
  db: Database,
  userId: string,
  kind: string,
  opts: { now?: Date; maxAgeSeconds?: number } = {},
): { available: boolean; source: "snapshot"; stale: boolean; payload?: unknown; expiresAt?: string; createdAt?: string; reason?: string } {
  const now = opts.now ?? new Date();
  const row = db
    .query("SELECT * FROM app_data_snapshots WHERE user_id = ? AND kind = ? ORDER BY created_at DESC, id DESC LIMIT 1")
    .get(userId, kind) as any;
  // Expired snapshots are deleted on read (and by retention) instead of lingering with payloads,
  // while still reporting stale:true to the caller that observed the expiry.
  const purgeExpired = () => {
    db.query("DELETE FROM app_data_snapshots WHERE user_id = ? AND expires_at <= ?").run(userId, now.toISOString());
  };
  if (!row) {
    purgeExpired();
    return { available: false, source: "snapshot", stale: false, reason: "no_snapshot" };
  }
  if (now.getTime() >= Date.parse(row.expires_at)) {
    db.query("DELETE FROM app_data_snapshots WHERE id = ?").run(row.id);
    purgeExpired();
    return { available: false, source: "snapshot", stale: true, reason: "snapshot_expired", expiresAt: row.expires_at };
  }
  if (opts.maxAgeSeconds !== undefined && Number.isFinite(opts.maxAgeSeconds)) {
    const ageMs = now.getTime() - Date.parse(row.created_at);
    if (ageMs > Math.max(1, opts.maxAgeSeconds) * 1000) {
      db.query("DELETE FROM app_data_snapshots WHERE id = ?").run(row.id);
      purgeExpired();
      return { available: false, source: "snapshot", stale: true, reason: "snapshot_expired", expiresAt: row.expires_at };
    }
  }
  purgeExpired();
  let payload: unknown = null;
  try {
    payload = JSON.parse(row.payload_json);
  } catch {
    payload = row.payload_json;
  }
  return { available: true, source: "snapshot", stale: false, payload, expiresAt: row.expires_at, createdAt: row.created_at };
}

export async function requestAppDataCommand(
  db: Database,
  config: Config,
  userId: string,
  kind: string,
  opts: { now?: Date; metrics?: Metrics; commandId?: string; expiresInSeconds?: number } = {},
): Promise<{ queued: true; commandId: string; state: string }> {
  if (!APP_DATA_KINDS.includes(kind as any)) throw new HttpError(422, "validation_error", "app data kind is invalid");
  const now = opts.now ?? new Date();
  const commandId = opts.commandId ?? `mcp_app_${kind}_${now.getTime()}`;
  const created = await createCommand(
    db,
    config,
    userId,
    {
      commandId,
      prompt: `Read app data (${kind}) and send a snapshot`,
      dueAt: now.toISOString(),
      expiresAt: new Date(now.getTime() + Math.max(30, opts.expiresInSeconds ?? 900) * 1000).toISOString(),
      payload: { type: "app_data_read", dataType: kind, reason: "mcp_read", untrusted: false },
    },
    {
      now,
      metrics: opts.metrics,
      gate: () => ({
        decision: "allow",
        status: "allowed",
        ruleId: "internal_app_data_command",
        reason: "internal_app_data_command",
        approvalRequired: false,
      }),
    },
  );
  if (!created.ok) throw new HttpError(403, "command_denied", "App data command was denied");
  return { queued: true, commandId, state: created.command?.state ?? "pending" };
}

export async function readAppDataForMcp(
  db: Database,
  config: Config,
  userId: string,
  kind: string,
  args: { maxAgeSeconds?: number } = {},
  opts: { now?: Date; metrics?: Metrics } = {},
): Promise<Record<string, unknown>> {
  if (!APP_DATA_KINDS.includes(kind as any)) throw new HttpError(422, "validation_error", "app data kind is invalid");
  const now = opts.now ?? new Date();
  const snap = getAppDataSnapshot(db, userId, kind, { now, maxAgeSeconds: args.maxAgeSeconds });
  if (snap.available) {
    return {
      available: true,
      source: "snapshot",
      stale: false,
      kind,
      payload: snap.payload,
      expiresAt: snap.expiresAt,
      createdAt: snap.createdAt,
    };
  }
  const queued = await requestAppDataCommand(db, config, userId, kind, { now, metrics: opts.metrics });
  return {
    available: false,
    source: "command_queue",
    stale: snap.stale,
    reason: snap.reason,
    kind,
    queued: true,
    commandId: queued.commandId,
    status: queued.state,
    message: "Phone data is not cached; a read command was queued. Never claim this is fresh.",
  };
}
