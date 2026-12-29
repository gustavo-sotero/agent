package com.past9.phoneaos.remote

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.past9.phoneaos.App
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.MemoryDeleteResult
import com.past9.phoneaos.data.MemoryFailure
import com.past9.phoneaos.data.MemoryLimits
import com.past9.phoneaos.data.MemoryMutations
import com.past9.phoneaos.data.MemoryRestoreResult
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.MemorySaveResult
import com.past9.phoneaos.data.ListItemRow
import com.past9.phoneaos.data.ListRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.tasks.CompletionPlan
import com.past9.phoneaos.triggers.Routines
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * A linked computer's memory store, without the socket: production wraps the [RemoteSession]; tests hand in a fake
 * so the acknowledged-write rule is proved without a network.
 */
interface MemoryGateway {
    val db: AppDb
    val ids: RemoteIds
    suspend fun call(method: String, args: List<Any?>): Any?
}

/**
 * Edits made on the phone's screens (tick a task, save a memory page, switch a routine). Unlinked they go to the
 * phone's own database exactly as before; linked they go to the computer, and its answer comes back into the copy.
 * Memory writes complete with a typed result: the screen can tell a save that happened from one that did not.
 */
class DataOps(
    private val context: Context,
    private val remote: RemoteSession?,
    private val scope: CoroutineScope,
    /** Tests only: a linked gateway with no socket. Production leaves it null and uses [remote]. */
    private val gateway: MemoryGateway? = null,
) {
    private val g get() = App.graph(context)
    private val link: MemoryGateway? get() = gateway ?: remote?.let(::SessionGateway)

    fun updateTask(t: TaskRow) {
        val r = remote ?: run { scope.launch { g.db.tasks().updateTask(t) }; return }
        scope.launch { r.db.tasks().updateTask(t) }
        r.upsert("task", RemoteRows.taskInput(t, r.ids))
    }

    /** Insert one task. [onError] hears about a write that did not land: a next occurrence must never vanish silently. */
    fun insertTask(t: TaskRow, onError: (Throwable) -> Unit = {}) {
        val r = remote
        if (r == null) {
            scope.launch {
                runCatching { g.db.tasks().insertTask(t) }
                    .onFailure { Log.w("TaskComplete", "insert failed task=${t.id}", it); onError(it) }
            }
            return
        }
        runCatching {
            r.upsert("task", RemoteRows.taskInput(t, r.ids)) { row -> r.db.tasks().let { d -> RemoteRows.task(row, r.ids).let { if (d.task(it.id) == null) d.insertTask(it) else d.updateTask(it) } } }
        }.onFailure(onError)
    }

    /**
     * Write a completion: the done occurrence and its next one land together, or neither does. Linked, only the row
     * changes — the desktop protocol cannot store recurrence yet, so no next occurrence is invented there (plan D31).
     */
    fun completeTask(plan: CompletionPlan, onError: (Throwable) -> Unit = {}) {
        val r = remote
        if (r == null) {
            scope.launch {
                runCatching { g.db.tasks().applyCompletion(plan.done, plan.next) }
                    .onFailure { Log.w("TaskComplete", "completion failed task=${plan.done.id}", it); onError(it) }
            }
            return
        }
        updateTask(plan.done)
    }

    /** Put the task back exactly as it was and, when it is known, remove the occurrence the completion inserted. */
    fun undoCompletion(plan: CompletionPlan, insertedId: Long?, onError: (Throwable) -> Unit = {}) {
        val r = remote
        if (r == null) {
            scope.launch {
                runCatching {
                    g.db.withTransaction {
                        insertedId?.let { g.db.tasks().deleteTask(it) }
                        g.db.tasks().updateTask(plan.before)
                    }
                }.onFailure { Log.w("TaskComplete", "undo failed task=${plan.before.id}", it); onError(it) }
            }
            return
        }
        updateTask(plan.before)
    }

    fun deleteTask(id: Long) {
        val r = remote ?: run { scope.launch { g.db.tasks().deleteTask(id) }; return }
        r.remove("task", id)
        scope.launch { r.db.tasks().deleteTask(id) }
    }

    /**
     * Put a deleted task back as it was. The same write as [insertTask], named for the undo so the caller reads as the
     * reverse of [deleteTask]; a linked computer is told again because [deleteTask] told it to drop the row.
     */
    fun restoreTask(t: TaskRow, onError: (Throwable) -> Unit = {}) = insertTask(t, onError)

    /**
     * Put a deleted list and its items back in one transaction, so a crash cannot leave a list with no rows. Lists are
     * phone-only (plan D32), so there is no computer to tell. Returns false when the ids were taken in the meantime.
     */
    suspend fun restoreList(row: ListRow, items: List<ListItemRow>): Boolean = try {
        g.db.withTransaction {
            g.db.listDao().insertList(row)
            items.forEach { g.db.listDao().insertItem(it) }
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("ListDelete", "restore failed list=${row.id}", e)
        false
    }

    /**
     * Save a page. Unlinked it is one local transaction; linked the computer must acknowledge it before the mirror
     * changes, and a title collision is asked about first. Cancellation is never reported as a write failure.
     */
    suspend fun saveMemory(m: MemoryRow, allowDuplicate: Boolean = false): MemorySaveResult {
        val linked = link ?: return MemoryMutations.save(m, allowDuplicate, g.db)
        return try {
            val mirror = linked.db.memory()
            val existing = if (m.id == 0L) null else mirror.get(m.id)
            val next = MemoryMutations.revised(m.copy(title = m.title.trim(), body = m.body.trim()), existing)
            if (!allowDuplicate) {
                val matches = mirror.titleMatches(next.title, MemoryLimits.TITLE_MATCHES).filter { it.id != next.id }
                if (matches.isNotEmpty()) return MemorySaveResult.Collision(matches)
            }
            val answered = linked.call("data.upsert", listOf("memory", RemoteRows.memoryInput(next, linked.ids))) as? JSONObject
                ?: return MemorySaveResult.Failed(MemoryFailure.REMOTE_WRITE)
            // Throws when the answer has no id: a row nobody can address is not a saved row.
            val local = RemoteRows.memory(answered, linked.ids)
            withContext(Dispatchers.IO) {
                if (mirror.get(local.id) == null) mirror.insert(local) else mirror.update(local)
            }
            MemorySaveResult.Saved(local)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MemorySaveResult.Failed(MemoryFailure.REMOTE_WRITE)
        }
    }

    /**
     * Delete one page. Unlinked it is exact and reversible; linked it needs the computer's own id and confirms as a
     * permanent delete, because there is no atomic remote undo.
     */
    suspend fun deleteMemory(id: Long): MemoryDeleteResult {
        val linked = link ?: return MemoryMutations.delete(listOf(id), 1, g.db, scope)
        val remoteId = linked.ids.remote(id) ?: return MemoryDeleteResult.Failed(MemoryFailure.NO_REMOTE_ID)
        return try {
            linked.call("data.remove", listOf("memory", remoteId))
            withContext(Dispatchers.IO) { linked.db.memory().delete(id) }
            MemoryDeleteResult.Permanent(1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MemoryDeleteResult.Failed(MemoryFailure.REMOTE_WRITE)
        }
    }

    /** Bulk delete is a phone-only operation: linked it is refused instead of pretending a remote rollback exists. */
    suspend fun deleteMemories(ids: List<Long>, expectedCount: Int): MemoryDeleteResult {
        if (link != null) return MemoryDeleteResult.UnsupportedLinked("bulk delete needs a local database")
        return MemoryMutations.delete(ids, expectedCount, g.db, scope)
    }

    /** Put back a set of deleted rows (local bulk undo); every row whose id is taken again is a reported conflict. */
    suspend fun restoreMemories(rows: List<MemoryRow>): MemoryRestoreResult {
        val linked = link ?: return MemoryMutations.restore(rows, g.db)
        val mirror = linked.db.memory()
        var restored = 0
        var conflicts = 0
        for (row in rows) {
            if (mirror.get(row.id) != null) { conflicts++; continue }
            mirror.insert(row)
            linked.call("data.upsert", listOf("memory", RemoteRows.memoryInput(row, linked.ids)))
            restored++
        }
        return MemoryRestoreResult(restored, conflicts)
    }

    /**
     * Put a forgotten page back, for the undo of a delete. The captured id is the identity: a row that already
     * exists there is reported as a conflict instead of being overwritten, because the undo must never replace
     * newer work (a page edited or re-created in the meantime).
     */
    suspend fun restoreMemory(row: MemoryRow): Boolean {
        val db = link?.db ?: g.db
        val there = db.memory().get(row.id)
        if (there != null) return there == row
        db.memory().insert(row)
        link?.let { l -> l.call("data.upsert", listOf("memory", RemoteRows.memoryInput(row, l.ids))) }
        return true
    }

    /** Push a phone routine's definition to a configured personal server (no-op without one; never blocks the UI). */
    private fun syncRoutineToServer(row: TriggerRow) {
        if (remote != null) return
        scope.launch(Dispatchers.IO) {
            runCatching { com.past9.phoneaos.server.RoutineSync.push(com.past9.phoneaos.server.ServerLink(g.settings), row) }
                .onFailure { Log.w("RoutineSync", "push routine ${row.id} failed: ${it.message}") }
        }
    }

    private fun syncRoutineDeleteToServer(id: Long) {
        if (remote != null) return
        scope.launch(Dispatchers.IO) {
            runCatching { com.past9.phoneaos.server.RoutineSync.delete(com.past9.phoneaos.server.ServerLink(g.settings), id) }
                .onFailure { Log.w("RoutineSync", "delete routine $id failed: ${it.message}") }
        }
    }

    /**
     * Put a deleted routine back and schedule it again. Unlinked it is scheduled on this phone; linked the computer
     * runs it, so the row is upserted there like any other edit. A routine that already owns the id is a conflict.
     */
    suspend fun restoreRoutine(row: TriggerRow): Boolean {
        val db = remote?.db ?: g.db
        if (db.triggers().get(row.id) != null) return false
        val id = db.triggers().upsert(row)
        // The row is what the undo restores; a reschedule that cannot run right now is picked up by the boot and
        // update re-arm, so it must not be reported as a failed undo.
        if (remote == null) {
            runCatching { Routines.schedule(context, row.copy(id = id)) }
            syncRoutineToServer(row.copy(id = id))
        } else remote.upsert("trigger", RemoteRows.triggerInput(row, remote.ids))
        return true
    }

    /** Save or switch a routine. On the phone it is scheduled here; linked, the computer runs it. */
    fun saveRoutine(t: TriggerRow) {
        val r = remote ?: run {
            scope.launch {
                val id = g.db.triggers().upsert(t)
                Routines.schedule(context, t.copy(id = id))
                syncRoutineToServer(t.copy(id = id))
            }
            return
        }
        if (t.id != 0L) scope.launch { r.db.triggers().upsert(t) }
        r.upsert("trigger", RemoteRows.triggerInput(t, r.ids)) { row -> r.db.triggers().upsert(RemoteRows.trigger(row, r.ids)) }
    }

    fun runRoutine(id: Long) {
        val r = remote ?: run { Routines.runNow(context, id); return }
        val rid = r.ids.remote(id) ?: return
        scope.launch { runCatching { r.call("routines.runNow", listOf(rid)) } }
    }

    fun deleteRoutine(id: Long) {
        val r = remote ?: run {
            scope.launch {
                g.db.triggers().delete(id)
                Routines.cancel(context, id)
                syncRoutineDeleteToServer(id)
            }
            return
        }
        r.remove("trigger", id)
        scope.launch { r.db.triggers().delete(id) }
    }

    private class SessionGateway(private val s: RemoteSession) : MemoryGateway {
        override val db: AppDb get() = s.db
        override val ids: RemoteIds get() = s.ids
        override suspend fun call(method: String, args: List<Any?>): Any? = s.call(method, args)
    }
}
