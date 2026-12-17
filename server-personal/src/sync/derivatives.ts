import type { Database } from "bun:sqlite";

export interface DerivativeTarget {
  entity: string;
  id: string;
}

/**
 * Removes sync/handoff/notification derivatives for deleted entities while preserving
 * explicit deleted tombstones that clients may still need to observe. Handoff/notification
 * rows whose payload mentions a deleted id are removed so deleted content does not linger.
 */
export function purgeDerivativesForTargets(
  db: Database,
  userId: string,
  targets: DerivativeTarget[],
  opts: { removeTombstones?: boolean } = {},
): { syncRemoved: number; handoffRemoved: number; notificationRemoved: number } {
  let syncRemoved = 0;
  let handoffRemoved = 0;
  let notificationRemoved = 0;
  const ids = new Set<string>();
  for (const target of targets) {
    if (!target?.entity || !target?.id) continue;
    ids.add(target.id);
    try {
      const sql = opts.removeTombstones
        ? "DELETE FROM sync_changes WHERE user_id = ? AND entity = ? AND id = ?"
        : "DELETE FROM sync_changes WHERE user_id = ? AND entity = ? AND id = ? AND deleted = 0";
      syncRemoved += db.query(sql).run(userId, target.entity, target.id).changes;
    } catch {
      // sync_changes may be absent in isolated schemas
    }
  }
  for (const id of ids) {
    if (id.length < 3) continue;
    const like = `%${id.replace(/[%_]/g, (c) => `\\${c}`)}%`;
    try {
      handoffRemoved += db
        .query("DELETE FROM sync_changes WHERE user_id = ? AND entity = 'handoff' AND payload LIKE ? ESCAPE '\\'")
        .run(userId, like).changes;
      notificationRemoved += db
        .query("DELETE FROM sync_changes WHERE user_id = ? AND entity = 'notification' AND payload LIKE ? ESCAPE '\\'")
        .run(userId, like).changes;
    } catch {
      // ignore
    }
  }
  return { syncRemoved, handoffRemoved, notificationRemoved };
}

/** Removes all guardian/sensitive derivatives for a user (forget-all). */
export function purgeGuardianDerivatives(
  db: Database,
  userId: string,
  opts: { all?: boolean; sourceIds?: string[] } = {},
): number {
  let removed = 0;
  try {
    removed += db
      .query(
        "DELETE FROM sync_changes WHERE user_id = ? AND entity IN ('receipt','subscription','obligation')",
      )
      .run(userId).changes;
    if (opts.all) {
      removed += db
        .query(
          "DELETE FROM sync_changes WHERE user_id = ? AND entity IN ('handoff','notification') AND (payload LIKE '%receipt%' OR payload LIKE '%subscription%' OR payload LIKE '%obligation%' OR payload LIKE '%guardian%')",
        )
        .run(userId).changes;
    } else {
      for (const id of opts.sourceIds ?? []) {
        if (!id || id.length < 3) continue;
        const like = `%${id.replace(/[%_]/g, (c) => `\\${c}`)}%`;
        removed += db
          .query("DELETE FROM sync_changes WHERE user_id = ? AND entity IN ('handoff','notification') AND payload LIKE ? ESCAPE '\\'")
          .run(userId, like).changes;
      }
    }
  } catch {
    // ignore
  }
  return removed;
}
