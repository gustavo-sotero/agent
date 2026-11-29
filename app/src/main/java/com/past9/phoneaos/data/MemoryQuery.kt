package com.past9.phoneaos.data

import com.past9.phoneaos.tools.Recall
import com.past9.phoneaos.tools.linksIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.PriorityQueue

/** What the Memory list is showing: a kind, the unsorted bucket, and what the user typed. */
data class MemoryFilter(val kind: String? = null, val unsortedOnly: Boolean = false, val query: String = "")

/** Where a keyset page stopped: all three ordering keys, so pins and equal timestamps cannot loop. */
data class MemoryCursor(val pinned: Boolean, val updatedAt: Long, val id: Long)

data class MemoryPage(val rows: List<MemoryRow>, val total: Int, val next: MemoryCursor?)

/**
 * A ranked search. [matchCount] is exact only when every filtered row was scanned; past the ceiling it is null and
 * the UI says how far it looked instead of inventing a number.
 */
data class MemorySearchPage(
    val rows: List<MemoryRow>,
    val matchCount: Int?,
    val scannedCount: Int,
    val totalCount: Int,
    val capped: Boolean,
    val hasMore: Boolean,
)

/** The bounds the audit fixes; the tests read them instead of hard-coded numbers. */
object MemoryLimits {
    const val PAGE = 200
    const val SCAN = 20_000
    const val BACKLINK_PAGE = 50
    const val TITLE_MATCHES = 20
    const val PREVIEW = 6
    /** A bulk delete of this many rows or fewer is reversible for ten seconds. */
    const val UNDO_MAX = 20
}

/**
 * The Memory route's only read model: exact filtered counts, 200-row keyset pages, a search that walks at most
 * [MemoryLimits.SCAN] rows while keeping only the best `offset + limit`, and narrow title/backlink lookups.
 */
interface MemoryQueryStore {
    suspend fun page(filter: MemoryFilter, after: MemoryCursor?, limit: Int = MemoryLimits.PAGE): MemoryPage
    suspend fun search(filter: MemoryFilter, offset: Int = 0, limit: Int = MemoryLimits.PAGE): MemorySearchPage
    suspend fun preview(limit: Int = MemoryLimits.PREVIEW): MemoryPage
    suspend fun countUpdatedSince(from: Long): Int
    suspend fun titlesFor(page: MemoryRow): Set<String>
    suspend fun backlinks(page: MemoryRow, afterId: Long, limit: Int = MemoryLimits.BACKLINK_PAGE): MemoryPage
    suspend fun titleMatches(title: String, limit: Int = MemoryLimits.TITLE_MATCHES): List<MemoryRow>
}

class RoomMemoryQueryStore(
    private val dao: MemoryDao,
    private val clock: () -> Long = System::currentTimeMillis,
) : MemoryQueryStore {

    override suspend fun page(filter: MemoryFilter, after: MemoryCursor?, limit: Int): MemoryPage {
        val capped = limit.coerceIn(1, MemoryLimits.PAGE)
        val raw = rawPage(filter, after, capped + 1)
        val rows = raw.take(capped)
        val last = rows.lastOrNull()
        return MemoryPage(rows, count(filter), if (raw.size > capped && last != null) MemoryCursor(last.pinned, last.updatedAt, last.id) else null)
    }

    override suspend fun search(filter: MemoryFilter, offset: Int, limit: Int): MemorySearchPage = withContext(Dispatchers.Default) {
        val take = limit.coerceIn(1, MemoryLimits.PAGE)
        val skip = offset.coerceAtLeast(0)
        val total = count(filter)
        val query = filter.query.trim()
        // A query made only of stop words has nothing to score: page order is the answer, as Recall.rank does.
        val ordered = Recall.terms(query).isEmpty()
        val now = clock()
        // The best `skip + take` rows only: memory stays bounded however long the table is.
        val keep = skip + take
        val heap = PriorityQueue<Scored>(keep) { a, b ->
            // The weakest is at the head: lower score, and for a tie the later row (page order breaks ties).
            if (a.score != b.score) a.score.compareTo(b.score) else b.index.compareTo(a.index)
        }
        val orderedRows = mutableListOf<MemoryRow>()
        var scanned = 0
        var matches = 0
        var index = 0
        var cursor: MemoryCursor? = null
        while (scanned < MemoryLimits.SCAN && scanned < total) {
            val page = rawPage(filter, cursor, MemoryLimits.PAGE)
            if (page.isEmpty()) break
            for (row in page) {
                scanned++
                if (ordered) {
                    matches++
                    if (index >= skip && orderedRows.size < take) orderedRows += row
                } else {
                    val score = Recall.score(query, row, now)
                    if (score >= 1.0) {
                        matches++
                        heap.add(Scored(row, score, index))
                        if (heap.size > keep) heap.poll()
                    }
                }
                index++
            }
            cursor = if (page.size < MemoryLimits.PAGE) null else page.last().let { MemoryCursor(it.pinned, it.updatedAt, it.id) }
            if (cursor == null) break
        }
        val rows = if (ordered) orderedRows else heap.toList()
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.index }).drop(skip).take(take).map { it.row }
        val capped = scanned < total
        MemorySearchPage(
            rows = rows,
            matchCount = if (capped) null else matches,
            scannedCount = scanned,
            totalCount = total,
            capped = capped,
            hasMore = matches > skip + take,
        )
    }

    override suspend fun preview(limit: Int): MemoryPage {
        val capped = limit.coerceIn(1, MemoryLimits.PREVIEW)
        return MemoryPage(rawPage(MemoryFilter(), null, capped), dao.count(), null)
    }

    override suspend fun countUpdatedSince(from: Long): Int = dao.countUpdatedSince(if (from <= 0L) 0L else from)

    override suspend fun titlesFor(page: MemoryRow): Set<String> =
        linksIn(page.body).mapNotNull { target -> dao.byTitle(target)?.title }.toSet()

    override suspend fun backlinks(page: MemoryRow, afterId: Long, limit: Int): MemoryPage {
        val capped = limit.coerceIn(1, MemoryLimits.BACKLINK_PAGE)
        val found = mutableListOf<MemoryRow>()
        var after = afterId
        var total = 0
        while (true) {
            val candidates = dao.backlinkCandidates(page.id, after, "%${escaped(page.title)}]]%", "%${escaped(page.title)}|%", MemoryLimits.PAGE)
            if (candidates.isEmpty()) break
            for (row in candidates) {
                after = row.id
                if (linksIn(row.body).any { it.equals(page.title, true) }) {
                    total++
                    if (found.size < capped) found += row
                }
            }
            if (candidates.size < MemoryLimits.PAGE) break
        }
        val last = found.lastOrNull()
        return MemoryPage(found, total, if (total > found.size && last != null) MemoryCursor(false, 0L, last.id) else null)
    }

    override suspend fun titleMatches(title: String, limit: Int): List<MemoryRow> =
        dao.titleMatches(title.trim(), limit.coerceIn(1, MemoryLimits.TITLE_MATCHES))

    private suspend fun rawPage(filter: MemoryFilter, after: MemoryCursor?, limit: Int): List<MemoryRow> = dao.pageFiltered(
        filter.kind, if (filter.unsortedOnly) 1 else 0, after?.id ?: 0L,
        if (after?.pinned == true) 1 else 0, after?.updatedAt ?: 0L, limit,
    )

    private suspend fun count(filter: MemoryFilter): Int = dao.countFiltered(filter.kind, if (filter.unsortedOnly) 1 else 0)

    private fun escaped(title: String) = title.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private data class Scored(val row: MemoryRow, val score: Double, val index: Int)
}
