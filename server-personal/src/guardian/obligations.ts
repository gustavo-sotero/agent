import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { withTransaction } from "../db/Db";
import { writeHandoffResult } from "../jobs/handoffResult";
import { insertChange } from "../sync/changes";

export interface ObligationView {
  id: string;
  kind: string;
  title: string;
  dueAt: string;
  status: string;
  remindedAt: string | null;
  snoozedUntil: string | null;
  subscriptionId: string | null;
  receiptId: string | null;
  source: { kind: string | null; id: string | null };
  createdAt: string;
  updatedAt: string;
}

function mapObligation(row: any): ObligationView {
  return {
    id: row.id,
    kind: row.kind,
    title: row.title,
    dueAt: row.due_at,
    status: row.status,
    remindedAt: row.reminded_at ?? null,
    snoozedUntil: row.snoozed_until ?? null,
    subscriptionId: row.subscription_id ?? null,
    receiptId: row.receipt_id ?? null,
    source: { kind: row.source_kind ?? null, id: row.source_id ?? null },
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function createObligation(
  db: Database,
  userId: string,
  input: {
    kind: string;
    title: string;
    dueAt: string;
    subscriptionId?: string | null;
    receiptId?: string | null;
    sourceKind?: string | null;
    sourceId?: string | null;
  },
  now: Date = new Date(),
): ObligationView {
  const due = new Date(input.dueAt);
  if (Number.isNaN(due.getTime())) throw new HttpError(422, "validation_error", "dueAt must be an ISO timestamp");
  const id = newId("obl");
  const ts = now.toISOString();
  db.query(
    `INSERT INTO obligations (id, user_id, receipt_id, subscription_id, kind, title, due_at, status, source_kind, source_id, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, 'open', ?, ?, ?, ?)`,
  ).run(
    id,
    userId,
    input.receiptId ?? null,
    input.subscriptionId ?? null,
    input.kind,
    input.title.slice(0, 256),
    due.toISOString(),
    input.sourceKind ?? null,
    input.sourceId ?? null,
    ts,
    ts,
  );
  const row = db.query("SELECT * FROM obligations WHERE id = ?").get(id) as any;
  Audit.record(db, { userId, event: "guardian.obligation_created", target: id, meta: { kind: input.kind, dueAt: row.due_at } }, now);
  try {
    insertChange(
      db,
      userId,
      {
        entity: "obligation",
        id,
        deleted: false,
        stamp: ts,
        payload: { id, kind: input.kind, dueAt: row.due_at, title: row.title, status: "open", updatedAt: ts },
      },
      now,
    );
  } catch {
    // ignore
  }
  return mapObligation(row);
}

export function listObligations(db: Database, userId: string, opts: { status?: string } = {}): ObligationView[] {
  const rows = opts.status
    ? (db.query("SELECT * FROM obligations WHERE user_id = ? AND status = ? ORDER BY due_at ASC, id ASC").all(userId, opts.status) as any[])
    : (db.query("SELECT * FROM obligations WHERE user_id = ? ORDER BY due_at ASC, id ASC").all(userId) as any[]);
  return rows.map(mapObligation);
}

export function getObligation(db: Database, userId: string, id: string): ObligationView | null {
  const row = db.query("SELECT * FROM obligations WHERE id = ? AND user_id = ?").get(id, userId) as any;
  return row ? mapObligation(row) : null;
}

export function ackObligation(
  db: Database,
  userId: string,
  id: string,
  opts: { now?: Date; metrics?: Metrics } = {},
): { ok: true; duplicate: boolean; obligation: ObligationView } {
  const now = opts.now ?? new Date();
  const row = db.query("SELECT * FROM obligations WHERE id = ? AND user_id = ?").get(id, userId) as any;
  if (!row) throw new HttpError(404, "obligation_not_found", "Obligation not found");
  if (row.status === "done") return { ok: true, duplicate: true, obligation: mapObligation(row) };
  if (row.status === "cancelled") throw new HttpError(409, "obligation_cancelled", "Obligation is cancelled");
  db.query("UPDATE obligations SET status = 'done', updated_at = ? WHERE id = ? AND user_id = ? AND status IN ('open','snoozed')").run(
    now.toISOString(),
    id,
    userId,
  );
  const fresh = db.query("SELECT * FROM obligations WHERE id = ?").get(id) as any;
  Audit.record(db, { userId, event: "guardian.obligation_acked", target: id, meta: { kind: row.kind } }, now);
  opts.metrics?.inc("guardian_obligations_acked_total");
  try {
    insertChange(db, userId, { entity: "obligation", id, deleted: false, stamp: now.toISOString(), payload: { ...mapObligation(fresh) } }, now);
  } catch {
    // ignore
  }
  return { ok: true, duplicate: false, obligation: mapObligation(fresh) };
}

export function snoozeObligation(
  db: Database,
  userId: string,
  id: string,
  input: { until?: unknown; snoozeUntil?: unknown; days?: unknown },
  opts: { now?: Date; metrics?: Metrics } = {},
): { ok: true; duplicate: boolean; obligation: ObligationView } {
  const now = opts.now ?? new Date();
  const row = db.query("SELECT * FROM obligations WHERE id = ? AND user_id = ?").get(id, userId) as any;
  if (!row) throw new HttpError(404, "obligation_not_found", "Obligation not found");
  if (row.status === "done" || row.status === "cancelled") throw new HttpError(409, "obligation_closed", `Obligation is ${row.status}`);
  let untilRaw = input.until ?? input.snoozeUntil;
  let until: Date;
  if (typeof untilRaw === "string" || typeof untilRaw === "number") {
    until = new Date(untilRaw);
  } else if (typeof input.days === "number" && input.days > 0) {
    until = new Date(now.getTime() + input.days * 24 * 60 * 60 * 1000);
  } else {
    until = new Date(now.getTime() + 24 * 60 * 60 * 1000);
  }
  if (Number.isNaN(until.getTime()) || until.getTime() <= now.getTime()) {
    throw new HttpError(422, "validation_error", "snooze until must be a future timestamp");
  }
  const iso = until.toISOString();
  if (row.status === "snoozed" && row.snoozed_until === iso) {
    return { ok: true, duplicate: true, obligation: mapObligation(row) };
  }
  const res = withTransaction(db, () =>
    db
      .query("UPDATE obligations SET status = 'snoozed', snoozed_until = ?, updated_at = ? WHERE id = ? AND user_id = ? AND status IN ('open','snoozed')")
      .run(iso, now.toISOString(), id, userId),
  );
  if (res.changes !== 1) throw new HttpError(409, "obligation_conflict", "Obligation state changed");
  const fresh = db.query("SELECT * FROM obligations WHERE id = ?").get(id) as any;
  Audit.record(db, { userId, event: "guardian.obligation_snoozed", target: id, meta: { until: iso } }, now);
  opts.metrics?.inc("guardian_obligations_snoozed_total");
  return { ok: true, duplicate: false, obligation: mapObligation(fresh) };
}

export function dispatchDueObligationReminders(
  db: Database,
  opts: { now?: Date; metrics?: Metrics; windowDays?: number; notifier?: any } = {},
): { reminded: string[] } {
  const users = db
    .query("SELECT DISTINCT user_id FROM obligations WHERE status IN ('open','snoozed') AND reminded_at IS NULL")
    .all() as { user_id: string }[];
  const reminded: string[] = [];
  for (const u of users) {
    reminded.push(...dispatchObligationReminders(db, u.user_id, opts).reminded);
  }
  return { reminded };
}

export function dispatchObligationReminders(
  db: Database,
  userId: string,
  opts: { now?: Date; metrics?: Metrics; windowDays?: number; notifier?: any } = {},
): { reminded: string[] } {
  const now = opts.now ?? new Date();
  const windowMs = (opts.windowDays ?? 7) * 24 * 60 * 60 * 1000;
  const dueBy = new Date(now.getTime() + windowMs).toISOString();
  const rows = db
    .query(
      `SELECT * FROM obligations WHERE user_id = ? AND status IN ('open','snoozed') AND due_at <= ? AND reminded_at IS NULL
       AND (snoozed_until IS NULL OR snoozed_until <= ?) ORDER BY due_at ASC LIMIT 100`,
    )
    .all(userId, dueBy, now.toISOString()) as any[];
  const reminded: string[] = [];
  for (const row of rows) {
    // Claim the reminder atomically before writing handoff/notification derivatives so
    // overlapping scheduler ticks cannot emit duplicate reminders for the same obligation.
    const claimed = withTransaction(db, () => {
      const res = db
        .query(
          `UPDATE obligations SET reminded_at = ?, updated_at = ?
           WHERE id = ? AND user_id = ? AND reminded_at IS NULL AND status IN ('open','snoozed')`,
        )
        .run(now.toISOString(), now.toISOString(), row.id, userId);
      if (res.changes !== 1) return false;
      const handoff = writeHandoffResult(
        db,
        userId,
        {
          jobId: `obligation_${row.id}`,
          ref: row.id,
          title: row.title,
          state: "done",
          result: JSON.stringify({ type: "guardian_obligation_reminder", obligationId: row.id, kind: row.kind, dueAt: row.due_at, title: row.title }),
          host: "server",
          endedAt: now,
        },
        { now, metrics: opts.metrics, notifier: opts.notifier },
      );
      try {
        insertChange(
          db,
          userId,
          {
            entity: "notification",
            id: `obligation_notify_${row.id}`,
            deleted: false,
            stamp: now.toISOString(),
            payload: { id: `obligation_notify_${row.id}`, title: row.title, body: `Due ${row.due_at}`, source: "guardian", obligationId: row.id, createdAt: now.toISOString() },
          },
          now,
        );
      } catch {
        // ignore
      }
      Audit.record(
        db,
        { userId, event: "guardian.obligation_reminder", target: row.id, meta: { kind: row.kind, dueAt: row.due_at, handoffSeq: handoff.seq } },
        now,
      );
      return true;
    });
    if (claimed) reminded.push(row.id);
  }
  if (reminded.length) opts.metrics?.inc("guardian_obligation_reminders_total", {}, reminded.length);
  return { reminded };
}
