package com.past9.phoneaos.agent

import com.past9.phoneaos.data.MemoryDao
import com.past9.phoneaos.data.MemoryRow

/**
 * Per-turn memory mutations. Tools read through this overlay so a page saved earlier in the same turn is visible
 * to later reads, while the real database is only touched by [commit] once the turn finishes successfully. A failed
 * or cancelled turn simply drops the stage and leaves memory exactly as it was.
 */
interface MemoryStaging {
    suspend fun list(dao: MemoryDao): List<MemoryRow>
    suspend fun get(dao: MemoryDao, id: Long): MemoryRow?
    suspend fun byTitle(dao: MemoryDao, title: String): MemoryRow?
    suspend fun insert(dao: MemoryDao, row: MemoryRow): Long
    suspend fun update(dao: MemoryDao, row: MemoryRow)
    suspend fun delete(dao: MemoryDao, id: Long)
    suspend fun commit(): Unit
    fun discard()
}

/** In-memory staging buffer. Temporary ids for new rows are negative until commit assigns the real row id. */
class TurnMemoryStage : MemoryStaging {
    private val pending = LinkedHashMap<Long, MemoryRow?>()
    private var nextTemp = -1L
    private var dao: MemoryDao? = null

    private fun remember(dao: MemoryDao) { if (this.dao == null) this.dao = dao }

    private suspend fun view(dao: MemoryDao): Map<Long, MemoryRow> {
        remember(dao)
        val base = dao.list().associateBy { it.id }.toMutableMap()
        for ((key, row) in pending) {
            if (row == null) base.remove(key) else base[key] = if (key < 0) row.copy(id = key) else row
        }
        return base
    }

    override suspend fun list(dao: MemoryDao): List<MemoryRow> =
        view(dao).values.sortedWith(compareByDescending<MemoryRow> { it.pinned }.thenByDescending { it.updatedAt })

    override suspend fun get(dao: MemoryDao, id: Long): MemoryRow? = view(dao)[id]

    override suspend fun byTitle(dao: MemoryDao, title: String): MemoryRow? =
        view(dao).values.firstOrNull { it.title.equals(title, true) }

    override suspend fun insert(dao: MemoryDao, row: MemoryRow): Long {
        remember(dao)
        val id = nextTemp--
        pending[id] = row.copy(id = id)
        return id
    }

    override suspend fun update(dao: MemoryDao, row: MemoryRow) {
        remember(dao)
        pending[row.id] = row
    }

    override suspend fun delete(dao: MemoryDao, id: Long) {
        remember(dao)
        if (id < 0) pending.remove(id) else pending[id] = null
    }

    override suspend fun commit() {
        val dao = dao ?: return
        val entries = pending.entries.map { it.key to it.value }
        pending.clear()
        for ((key, row) in entries) when {
            row == null -> dao.delete(key)
            key < 0 -> dao.insert(row.copy(id = 0))
            else -> dao.update(row)
        }
    }

    override fun discard() {
        pending.clear()
    }
}
