package com.past9.phoneaos

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.MemoryFilter
import com.past9.phoneaos.data.MemoryLimits
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.RoomMemoryQueryStore
import com.past9.phoneaos.tools.Recall
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Memory route's read model: exact filtered counts, stable keyset pages, a disclosed search ceiling, and only
 * the title/backlink lookups the page on screen needs. No test here draws anything.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MemoryReadTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val now = 1_800_000_000_000L

    private fun db() = AppDb.inMemory(ctx)
    private fun store(db: AppDb) = RoomMemoryQueryStore(db.memory()) { now }

    @Test fun keysetPagesAndSearchLimitsStayStable() = runBlocking {
        val db = db()
        val dao = db.memory()
        // 201 rows: one pinned, the rest newest-first, so the cursor has to carry all three keys.
        db.withTransaction {
            for (i in 1..201) dao.insert(MemoryRow(title = "Page $i", body = "body $i", updatedAt = 1_000L + i, createdAt = 1_000L + i,
                pinned = i == 201, source = if (i == 7) "import" else "agent"))
        }
        val s = store(db)
        val first = s.page(MemoryFilter(), null)
        assertEquals(MemoryLimits.PAGE, first.rows.size)
        assertEquals("the exact filtered count, not just the page", 201, first.total)
        assertEquals("a pinned page comes first", "Page 201", first.rows.first().title)
        assertNotNull("201 rows means another page", first.next)
        val second = s.page(MemoryFilter(), first.next)
        assertEquals(1, second.rows.size)
        assertNull(second.next)
        assertEquals("no id repeats across the cursor", 0, first.rows.map { it.id }.intersect(second.rows.map { it.id }.toSet()).size)

        // Filters have their own exact count, and never leak rows from another kind.
        val kinds = s.page(MemoryFilter(kind = "fact"), null)
        assertEquals(201, kinds.total)
        assertEquals(201, kinds.rows.size + (if (kinds.next != null) 1 else 0))
        assertEquals(0, s.page(MemoryFilter(kind = "person"), null).total)
    }

    @Test fun searchIsExactUntilTheCeilingIsDisclosed() = runBlocking {
        val db = db()
        val dao = db.memory()
        db.withTransaction {
            for (i in 1..201) dao.insert(MemoryRow(title = "Lighthouse $i", body = "the lighthouse keeper $i", updatedAt = 5_000L + i))
            for (i in 1..20) dao.insert(MemoryRow(title = "Other $i", body = "nothing to find here", updatedAt = 1L))
        }
        val s = store(db)
        val page = s.search(MemoryFilter(query = "lighthouse"), 0, 200)
        assertEquals("every matching row was scanned, so the count is exact", 201, page.matchCount)
        assertFalse(page.capped)
        assertEquals(200, page.rows.size)
        assertTrue("more ranked rows exist inside the scanned scope", page.hasMore)
        val rest = s.search(MemoryFilter(query = "lighthouse"), 200, 200)
        assertEquals(1, rest.rows.size)
        assertFalse(rest.hasMore)
    }

    @Test fun twentyThousandOneFilteredRowsDiscloseTheScanCap() = runBlocking {
        val db = db()
        val dao = db.memory()
        db.withTransaction {
            for (i in 1..20_001) dao.insert(MemoryRow(title = "Row $i", body = "plain page $i", updatedAt = 10_000L + i))
        }
        val s = store(db)
        assertEquals(20_001, s.preview().total)
        val page = s.search(MemoryFilter(query = "plain"), 0, 200)
        assertNull("past the ceiling an exact match count would be a guess", page.matchCount)
        assertTrue(page.capped)
        assertEquals(MemoryLimits.SCAN, page.scannedCount)
        assertEquals(20_001, page.totalCount)
    }

    @Test fun searchOrderMatchesTheDeliveredRecallRanking() = runBlocking {
        val db = db()
        val dao = db.memory()
        val rows = listOf(
            MemoryRow(title = "Corolla", body = "Service due in March at the Toyota dealer.", topics = "car,vehicle,auto", updatedAt = now - 1_000),
            MemoryRow(title = "Car insurance", body = "Renews every March with Discovery.", topics = "car,vehicle,insurance", updatedAt = now - 2_000),
            MemoryRow(title = "Gym", body = "Tuesdays at 6am.", topics = "fitness", updatedAt = now - 3_000),
            MemoryRow(title = "Café Zürich", body = "Where we met for coffee in März.", topics = "zürich,kaffee", updatedAt = now - 4_000),
            MemoryRow(title = "Truck", body = "The bakkie is a 2014 Hilux.", topics = "vehicle", pinned = true, updatedAt = now - 5_000),
        )
        db.withTransaction { rows.forEach { dao.insert(it) } }
        val stored = dao.list()
        val s = store(db)
        // Raw word, stem/plural, a whole tag, Unicode and a stop-word-only query.
        for (q in listOf("vehicle", "cars", "auto insurance", "März", "zürich", "tuesdays fitness", "the of and")) {
            val expected = Recall.rankAt(q, stored, 3, now).map { it.id }
            val got = s.search(MemoryFilter(query = q), 0, 3).rows.map { it.id }
            if (Recall.terms(q).isEmpty()) {
                // Nothing to score: page order, exactly as Recall.rank takes the first rows.
                assertEquals("stop words keep page order", s.page(MemoryFilter(), null).rows.take(3).map { it.id }, got)
            } else {
                assertEquals("ranking for \"$q\"", expected, got)
            }
        }
    }

    @Test fun duplicateTitlesOfferEveryMatchAndWikiTargetsStayOnThePage() = runBlocking {
        val db = db()
        val dao = db.memory()
        val acme = dao.insert(MemoryRow(title = "Acme", body = "Where Lerato works.", updatedAt = now))
        val hub = dao.insert(MemoryRow(title = "Hub", body = "See [[Acme]] and [[Ghost]] for more.", updatedAt = now + 1))
        dao.insert(MemoryRow(title = "Same", body = "first", updatedAt = now + 2))
        dao.insert(MemoryRow(title = "same", body = "second", updatedAt = now + 3))
        val s = store(db)
        val matches = s.titleMatches("  sAmE  ")
        assertEquals(2, matches.size)
        assertEquals(listOf("first", "second"), matches.map { it.body })
        assertEquals("only targets that exist resolve", setOf("Acme"), s.titlesFor(dao.get(hub)!!))
        assertEquals(0, s.titlesFor(dao.get(acme)!!).size)
    }

    @Test fun backlinksPageFiftyAtATime() = runBlocking {
        val db = db()
        val dao = db.memory()
        val hub = dao.insert(MemoryRow(title = "Hub", body = "The centre of it all.", updatedAt = now))
        db.withTransaction {
            for (i in 1..51) dao.insert(MemoryRow(title = "Spoke $i", body = "Leads back to [[Hub]] at $i.", updatedAt = now - i))
        }
        dao.insert(MemoryRow(title = "Not a backlink", body = "Mentions [[Hub|the hub]] in a link with a label.", updatedAt = now - 99))
        val s = store(db)
        val page = s.backlinks(dao.get(hub)!!, 0L)
        assertEquals(50, page.rows.size)
        assertEquals("every true backlink is counted", 52, page.total)
        assertNotNull(page.next)
        val rest = s.backlinks(dao.get(hub)!!, page.next!!.id)
        assertEquals(2, rest.rows.size)
        assertTrue(rest.rows.all { com.past9.phoneaos.tools.linksIn(it.body).any { t -> t.equals("Hub", true) } })
    }

    @Test fun unsortedAndKindFiltersAreCountedExactly() = runBlocking {
        val db = db()
        val dao = db.memory()
        dao.insert(MemoryRow(title = "A", body = "a", kind = "person", topics = "imported,unsorted", updatedAt = 2_000_000_000_000L))
        dao.insert(MemoryRow(title = "B", body = "b", kind = "person", topics = "imported", updatedAt = 2_000_000_000_001L))
        dao.insert(MemoryRow(title = "C", body = "c", kind = "fact", topics = "unsorted", updatedAt = 1_000L))
        val s = store(db)
        assertEquals(2, s.page(MemoryFilter(unsortedOnly = true), null).total)
        assertEquals(2, s.page(MemoryFilter(kind = "person"), null).total)
        assertEquals(1, s.page(MemoryFilter(kind = "person", unsortedOnly = true), null).total)
        assertEquals("preview reads pinned-first and its exact total", 3, s.preview(6).total)
        assertEquals("all time is from 0", 3, s.countUpdatedSince(0))
        assertEquals(2, s.countUpdatedSince(1_000_000_000_000L))
    }
}
