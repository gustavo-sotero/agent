package com.past9.phoneaos

import com.past9.phoneaos.people.Person
import com.past9.phoneaos.ui.screens.peopleBuckets
import org.junit.Assert.assertEquals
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
}
