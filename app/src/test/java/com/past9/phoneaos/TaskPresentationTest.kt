package com.past9.phoneaos

import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.Lateness
import com.past9.phoneaos.ui.SubField
import com.past9.phoneaos.ui.TaskFilter
import com.past9.phoneaos.ui.filterTasks
import com.past9.phoneaos.ui.lateness
import com.past9.phoneaos.ui.nextWindow
import com.past9.phoneaos.ui.subFields
import com.past9.phoneaos.ui.undoCompletion
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

/** The one place a task's lateness, sub-line and order are decided; every screen reads it. */
class TaskPresentationTest {

    private val zone = ZoneId.of("UTC")

    /** Monday 2 March 2026, noon UTC. */
    private val now = Instant.parse("2026-03-02T12:00:00Z").toEpochMilli()
    private val late = Instant.parse("2026-03-01T09:00:00Z").toEpochMilli()
    private val today = Instant.parse("2026-03-02T09:00:00Z").toEpochMilli()
    private val tomorrow = Instant.parse("2026-03-03T09:00:00Z").toEpochMilli()
    private val later = Instant.parse("2026-03-05T09:00:00Z").toEpochMilli()

    @Test
    fun latenessLateTodayTomorrowNone() {
        assertEquals(Lateness.LATE, lateness(late, now, zone))
        assertEquals(Lateness.TODAY, lateness(today, now, zone))
        assertEquals(Lateness.TOMORROW, lateness(tomorrow, now, zone))
        assertEquals(Lateness.NONE, lateness(later, now, zone))
        assertEquals(Lateness.NONE, lateness(null, now, zone))
    }

    @Test
    fun lateReplacesTheDueDateInSubFields() {
        val lateTask = TaskRow(title = "Send the form", dueAt = late)
        assertEquals(listOf(SubField.LATE), subFields(lateTask, now, zone))

        val dueSoon = TaskRow(title = "Send the form", dueAt = today)
        assertEquals(listOf(SubField.DUE), subFields(dueSoon, now, zone))
    }

    @Test
    fun subFieldsOrderIsFixed() {
        val t = TaskRow(title = "Send the form", notes = "attach the invoice", status = "blocked", blocker = "needs the key", dueAt = late, goalId = 7L, owner = "user")
        assertEquals(listOf(SubField.BLOCKED, SubField.LATE, SubField.NOTES, SubField.YOURS), subFields(t, now, zone))
    }

    @Test
    fun yoursOnlyForUserTasksInAGoal() {
        assertEquals(emptyList<SubField>(), subFields(TaskRow(title = "a", goalId = 1L, owner = "agent"), now, zone))
        assertEquals(emptyList<SubField>(), subFields(TaskRow(title = "b"), now, zone))
        assertEquals(listOf(SubField.YOURS), subFields(TaskRow(title = "c", goalId = 1L, owner = "user"), now, zone))
    }

    @Test
    fun filterKeepsOrderAndMatchesTitleOrNotes() {
        val a = TaskRow(id = 1, title = "Buy stamps", dueAt = later, createdAt = 10)
        val b = TaskRow(id = 2, title = "Call Ana", notes = "about the stamps", dueAt = today, createdAt = 20)
        val c = TaskRow(id = 3, title = "No date", dueAt = null, createdAt = 5)
        val done = TaskRow(id = 4, title = "Old stamps", status = "done", updatedAt = 99)
        val all = listOf(a, b, c, done)

        assertEquals(listOf(2L, 1L, 3L), filterTasks(all, TaskFilter.OPEN, "", now, zone).map { it.id })
        assertEquals(listOf(2L, 1L), filterTasks(all, TaskFilter.OPEN, "STAMPS", now, zone).map { it.id })
        assertEquals(listOf(2L), filterTasks(all, TaskFilter.TODAY, "", now, zone).map { it.id })
        assertEquals(listOf(4L), filterTasks(all, TaskFilter.DONE, "stamps", now, zone).map { it.id })
    }

    @Test
    fun nextWindowStopsAtTotal() {
        assertEquals(30, nextWindow(0, 45))
        assertEquals(45, nextWindow(30, 45))
        assertEquals(45, nextWindow(45, 45))
    }

    /**
     * Undo puts the row back exactly as it was - a task that was in progress stays in progress - and only while the
     * task is still done, so a row the agent moved on keeps its newer state.
     */
    @Test
    fun undoRestoresThePreviousStatus() {
        val doing = TaskRow(id = 3, title = "Send the form", status = "doing")
        val done = doing.copy(status = "done")
        assertEquals(doing, undoCompletion(doing, done))
        assertEquals("doing", undoCompletion(doing, done)?.status)
        assertEquals("blocked", undoCompletion(doing.copy(status = "blocked"), done)?.status)
        assertEquals(null, undoCompletion(doing, doing))
        assertEquals(null, undoCompletion(doing, null))
    }

    /**
     * Home draws at noon, the list at `System.currentTimeMillis()` and the sheet when it is opened: three different
     * instants, one answer. A row must not turn late while the day goes on.
     */
    @Test
    fun latenessIsTheSameInEveryRendering() {
        val t = TaskRow(id = 9, title = "Send the form", dueAt = late)
        val morning = Instant.parse("2026-03-02T06:00:00Z").toEpochMilli()
        val endOfDay = Instant.parse("2026-03-02T23:59:00Z").toEpochMilli()

        val home = lateness(t.dueAt, morning, zone) to subFields(t, morning, zone)
        val list = lateness(t.dueAt, now, zone) to subFields(t, now, zone)
        val sheet = lateness(t.dueAt, endOfDay, zone) to subFields(t, endOfDay, zone)

        assertEquals(home, list)
        assertEquals(home, sheet)
        assertEquals(Lateness.LATE, home.first)
        assertEquals(listOf(SubField.LATE), home.second)
        // The late filter selects the same rows the colour marks, never a different set.
        assertEquals(listOf(9L), filterTasks(listOf(t), TaskFilter.LATE, "", now, zone).map { it.id })
    }
}
