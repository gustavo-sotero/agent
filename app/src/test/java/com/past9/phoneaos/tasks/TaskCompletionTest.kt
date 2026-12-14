package com.past9.phoneaos.tasks

import com.past9.phoneaos.data.TaskRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class TaskCompletionTest {
    private val zone: ZoneId = ZoneId.of("Europe/Lisbon")

    private fun at(year: Int, month: Int, day: Int, hour: Int = 9): Long =
        ZonedDateTime.of(year, month, day, hour, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun task(
        status: String = "todo",
        repeatRule: String = "none",
        seriesId: String = "",
        dueAt: Long? = at(2026, 1, 10),
    ) = TaskRow(
        id = 7,
        goalId = 3,
        title = "Water the plants",
        notes = "the big one",
        status = status,
        dueAt = dueAt,
        owner = "user",
        blocker = "no water",
        createdAt = 100,
        updatedAt = 100,
        urgent = true,
        reminder = "gentle",
        reminderSound = "soft",
        reminderRepeatMin = 10,
        reminderMaxTries = 3,
        reminderRingMs = 2_000,
        estimateMin = 15,
        difficulty = "easy",
        prereq = "buy water",
        order = 4,
        priority = "high",
        scheduledAt = at(2026, 1, 10, hour = 8),
        repeatRule = repeatRule,
        seriesId = seriesId,
        source = "you",
        sourceRef = "",
    )

    private fun plan(row: TaskRow) = planCompletion(row, now = at(2026, 1, 10, hour = 12), zone = zone) { "series-1" }

    @Test
    fun aDailyTaskLeavesADoneRowAndOneOpenOccurrence() {
        val result = plan(task(repeatRule = "daily"))
        assertEquals("done", result.done.status)
        assertEquals(7L, result.done.id)
        assertEquals(at(2026, 1, 10), result.done.dueAt)
        assertEquals(100L, result.done.createdAt)

        val next = result.next!!
        assertEquals(0L, next.id)
        assertEquals("todo", next.status)
        assertEquals(at(2026, 1, 11), next.dueAt)
        assertEquals(at(2026, 1, 10, hour = 12), next.createdAt)
        assertEquals(at(2026, 1, 10, hour = 12), next.updatedAt)
    }

    @Test
    fun theOccurrencesShareOneSeriesId() {
        val result = plan(task(repeatRule = "daily"))
        assertEquals("series-1", result.done.seriesId)
        assertEquals("series-1", result.next!!.seriesId)
    }

    @Test
    fun anExistingSeriesIsKept() {
        val result = plan(task(repeatRule = "daily", seriesId = "series-9"))
        assertEquals("series-9", result.done.seriesId)
        assertEquals("series-9", result.next!!.seriesId)
    }

    @Test
    fun theNextOccurrenceKeepsWhatRepeatsAndClearsWhatDoesNot() {
        val next = plan(task(repeatRule = "daily")).next!!
        assertEquals("Water the plants", next.title)
        assertEquals("the big one", next.notes)
        assertEquals("user", next.owner)
        assertEquals(3L, next.goalId)
        assertEquals(true, next.urgent)
        assertEquals("gentle", next.reminder)
        assertEquals("soft", next.reminderSound)
        assertEquals(10, next.reminderRepeatMin)
        assertEquals(3, next.reminderMaxTries)
        assertEquals(2_000, next.reminderRingMs)
        assertEquals(15, next.estimateMin)
        assertEquals("easy", next.difficulty)
        assertEquals(4, next.order)
        assertEquals("high", next.priority)
        assertEquals("daily", next.repeatRule)
        assertEquals("you", next.source)
        assertEquals("", next.sourceRef)
        assertEquals("", next.blocker)
        assertEquals("", next.prereq)
        assertNull(next.scheduledAt)
    }

    @Test
    fun aNonRepeatingTaskOnlyChangesItsOwnRow() {
        val result = plan(task())
        assertEquals("done", result.done.status)
        assertNull(result.next)
        assertEquals("", result.done.seriesId)
    }

    @Test
    fun aRepeatingTaskWithoutADueDateDoesNotRepeat() {
        assertNull(plan(task(repeatRule = "daily", dueAt = null)).next)
    }

    @Test
    fun anAlreadyDoneRowIsLeftAlone() {
        val row = task(status = "done", repeatRule = "daily")
        val result = plan(row)
        assertSame(row, result.done)
        assertNull(result.next)
    }

    @Test
    fun findInsertedMatchesTheOpenRowBySeriesAndDueDate() {
        val result = plan(task(repeatRule = "daily"))
        val stale = result.next!!.copy(id = 8, dueAt = at(2026, 1, 12))
        val done = result.done.copy(id = 9, dueAt = result.next.dueAt)
        val fresh = result.next.copy(id = 10)
        assertEquals(10L, findInserted(result, listOf(stale, done, fresh))?.id)
    }

    @Test
    fun findInsertedFindsNothingBeforeTheInsertLands() {
        val result = plan(task(repeatRule = "daily"))
        assertNull(findInserted(result, listOf(result.done)))
    }

    @Test
    fun aDifferentOpenRowIsNotMistakenForTheInsert() {
        val result = plan(task(repeatRule = "daily"))
        val stranger = task(status = "todo", seriesId = "other", dueAt = result.next!!.dueAt).copy(id = 11)
        assertNull(findInserted(result, listOf(result.done, stranger)))
        assertNotEquals(result.next.id, stranger.id)
    }
}
