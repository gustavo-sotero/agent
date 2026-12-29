package com.past9.phoneaos.data

import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Why a memory write or delete did not happen. The screen maps each to one localized sentence. */
enum class MemoryFailure { LOCAL_WRITE, REMOTE_WRITE, NO_REMOTE_ID, CONFLICT }

sealed interface MemorySaveResult {
    data class Saved(val row: MemoryRow) : MemorySaveResult
    /** A different page already holds this title; nothing was written until the user chooses. */
    data class Collision(val matches: List<MemoryRow>) : MemorySaveResult
    data class Failed(val reason: MemoryFailure) : MemorySaveResult
}

sealed interface MemoryDeleteResult {
    data class Deleted(val rows: List<MemoryRow>, val undo: () -> Unit) : MemoryDeleteResult
    data class Permanent(val count: Int) : MemoryDeleteResult
    /** A selected row disappeared since the list was read: the exact count no longer holds, so nothing was deleted. */
    data class StaleSelection(val expected: Int, val actual: Int) : MemoryDeleteResult
    data class UnsupportedLinked(val reason: String) : MemoryDeleteResult
    data class Failed(val reason: MemoryFailure) : MemoryDeleteResult
}

/** What an undo actually put back, so a conflict is reported rather than silently swallowed. */
data class MemoryRestoreResult(val restored: Int, val conflicts: Int)

/**
 * The Memory writes that must be exact: a title collision is a result, a selected count is verified inside one
 * transaction, and an undo inserts only ids that are still free. No row is ever overwritten by an undo.
 */
object MemoryMutations {

    /**
     * The single revision/clock choke point for every page save (user screens and linked writes): an update always
     * increments the stored revision and moves updatedAt at least 1 ms forward, so an agent holding an older
     * revision gets a conflict and recency ordering stays deterministic even inside one millisecond.
     */
    fun revised(row: MemoryRow, existing: MemoryRow?, now: Long = System.currentTimeMillis()): MemoryRow =
        if (existing == null) row.copy(
            revision = maxOf(row.revision, 1),
            updatedAt = maxOf(row.updatedAt, now),
        ) else row.copy(
            createdAt = existing.createdAt,
            source = existing.source.ifBlank { row.source },
            updatedAt = maxOf(now, existing.updatedAt + 1, row.updatedAt),
            revision = maxOf(row.revision, existing.revision) + 1,
        )

    suspend fun save(row: MemoryRow, allowDuplicate: Boolean, db: AppDb): MemorySaveResult {
        val title = row.title.trim()
        val body = row.body.trim()
        if (title.isEmpty() || body.isEmpty()) return MemorySaveResult.Failed(MemoryFailure.LOCAL_WRITE)
        val dao = db.memory()
        return try {
            val matches = dao.titleMatches(title, MemoryLimits.TITLE_MATCHES).filter { it.id != row.id }
            if (matches.isNotEmpty() && !allowDuplicate) return MemorySaveResult.Collision(matches)
            val normalized = row.copy(title = title, body = body)
            var saved: MemoryRow? = null
            val id = db.withTransaction {
                if (row.id == 0L) {
                    val next = revised(normalized, null)
                    val newId = dao.insert(next)
                    saved = next.copy(id = newId)
                    newId
                } else {
                    val existing = dao.get(row.id)
                    val next = revised(normalized, existing)
                    saved = next
                    dao.update(next)
                    row.id
                }
            }
            MemorySaveResult.Saved((saved ?: normalized).copy(id = id))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            MemorySaveResult.Failed(MemoryFailure.LOCAL_WRITE)
        }
    }

    /**
     * Deletes exactly the selected ids when the live count still matches: a row that vanished since the list was
     * read aborts the whole delete instead of removing a different set. Up to [MemoryLimits.UNDO_MAX] rows come back
     * with an undo; more than that is permanent and the caller confirms the exact count first.
     */
    suspend fun delete(ids: List<Long>, expectedCount: Int, db: AppDb, undoScope: CoroutineScope? = null): MemoryDeleteResult {
        val wanted = ids.distinct()
        if (wanted.isEmpty()) return MemoryDeleteResult.Failed(MemoryFailure.LOCAL_WRITE)
        val dao = db.memory()
        return try {
            val rows = dao.byIds(wanted)
            if (rows.size != expectedCount || expectedCount != wanted.size) {
                return MemoryDeleteResult.StaleSelection(expectedCount, rows.size)
            }
            db.withTransaction { rows.forEach { dao.delete(it.id) } }
            if (rows.size <= MemoryLimits.UNDO_MAX) {
                MemoryDeleteResult.Deleted(rows) { undoScope?.launch { restore(rows, db) } }
            } else MemoryDeleteResult.Permanent(rows.size)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            MemoryDeleteResult.Failed(MemoryFailure.LOCAL_WRITE)
        }
    }

    /**
     * Re-inserts only the ids that are still absent, in one transaction. A row created or edited into the same id is
     * newer work and is reported as a conflict, never overwritten. Shares the id rule of `DataOps.restoreMemory`.
     */
    suspend fun restore(rows: List<MemoryRow>, db: AppDb): MemoryRestoreResult {
        if (rows.isEmpty()) return MemoryRestoreResult(0, 0)
        val dao = db.memory()
        var restored = 0
        var conflicts = 0
        db.withTransaction {
            for (row in rows) {
                if (dao.get(row.id) != null) conflicts++ else { dao.insert(row); restored++ }
            }
        }
        return MemoryRestoreResult(restored, conflicts)
    }
}
