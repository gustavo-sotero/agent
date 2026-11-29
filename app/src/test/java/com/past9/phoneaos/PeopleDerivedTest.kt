package com.past9.phoneaos

import com.past9.phoneaos.people.Person
import com.past9.phoneaos.ui.screens.peopleBuckets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.temporal.ChronoUnit

/** The quiet/rest split is a pure derivation now, keyed on the minute instead of on every recomposition. */
class PeopleDerivedTest {
    private val now = Instant.parse("2026-11-24T12:00:00Z").toEpochMilli()
    private fun ago(days: Long) = Instant.ofEpochMilli(now).minus(days, ChronoUnit.DAYS).toEpochMilli()
    private fun person(id: Long, name: String, lastLogAt: Long?) = Person(id = id, name = name, lastLogAt = lastLogAt)

    @Test fun theQuietOnesComeFirstMostQuietFirstAndTheRestStayAlphabetical() {
        val people = listOf(
            person(1, "Bella", ago(2)),
            person(2, "Ada", ago(40)),
            person(3, "Cleo", null),
            person(4, "Ari", ago(1)),
        )
        val (days, quiet, rest) = peopleBuckets(people, now)
        assertEquals(listOf(3L, 2L), quiet.map { it.id })
        assertEquals(listOf(4L, 1L), rest.map { it.id })
        assertEquals(40L, days[2L])
    }

    @Test fun aPersonSpokenToInsideTheQuietWindowIsRestAndTheBoundaryFlips() {
        val justInside = person(1, "A", ago(29))
        val atTheBoundary = person(2, "B", ago(30))
        val (_, quiet, rest) = peopleBuckets(listOf(justInside, atTheBoundary), now)
        assertEquals(listOf(2L), quiet.map { it.id })
        assertEquals(listOf(1L), rest.map { it.id })
    }

    @Test fun fiftyRowPagesPreserveQuerySortAndFavoriteState() {
        val people = (1..500).map { Person(id = it.toLong(), name = "Person %03d".format(it), lastLogAt = ago((it % 40).toLong()), favorite = it % 3 == 0) }
        val filtered = com.past9.phoneaos.ui.screens.peopleView(people, query = "", sort = com.past9.phoneaos.ui.screens.PeopleSort.RECENT,
            favoritesOnly = true, now = now, total = people.size)
        // The view is derived once from the whole bounded read; a page slice never changes the query, order or filter.
        val firstPage = (filtered.quiet + filtered.rest).take(com.past9.phoneaos.ui.screens.PEOPLE_PAGE)
        val secondPage = (filtered.quiet + filtered.rest).drop(com.past9.phoneaos.ui.screens.PEOPLE_PAGE)
        assertTrue(filtered.matches > secondPage.size)
        assertTrue("the newest favorites come first inside the recent bucket",
            filtered.rest.zipWithNext().all { (a, b) -> (a.lastLogAt ?: 0) >= (b.lastLogAt ?: 0) })
        assertTrue(secondPage.isNotEmpty())
        assertEquals("no id repeats across the page boundary", emptySet<Long>(), firstPage.map { it.id }.intersect(secondPage.map { it.id }.toSet()))
        assertTrue("the favorite filter is applied", (firstPage + secondPage).all { it.favorite })
    }

    @Test fun nameOnlySearchAndSortsAreAppliedInsideBothBuckets() {
        val people = listOf(
            Person(id = 1, name = "Zanele", email = "sam@acme.example", lastLogAt = ago(50)),
            Person(id = 2, name = "Sam", email = "zanele@acme.example", lastLogAt = ago(40)),
            Person(id = 3, name = "Sam Junior", lastLogAt = ago(1)),
        )
        val byName = com.past9.phoneaos.ui.screens.peopleView(people, "sam", com.past9.phoneaos.ui.screens.PeopleSort.NAME, false, now)
        assertEquals("Sam", (byName.quiet + byName.rest).first().name)
        assertEquals("emails never match a name search", 2, byName.matches)
        val quietest = com.past9.phoneaos.ui.screens.peopleView(people, "", com.past9.phoneaos.ui.screens.PeopleSort.QUIET, false, now)
        assertEquals("Zanele", (quietest.quiet + quietest.rest).first().name)
    }
}
