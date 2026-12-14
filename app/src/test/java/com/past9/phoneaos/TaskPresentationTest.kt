package com.past9.phoneaos

import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.Lateness
import com.past9.phoneaos.ui.Snooze
import com.past9.phoneaos.ui.SubField
import com.past9.phoneaos.ui.TaskFilter
import com.past9.phoneaos.ui.filterTasks
import com.past9.phoneaos.ui.lateness
import com.past9.phoneaos.ui.nextWindow
import com.past9.phoneaos.ui.subFields
import com.past9.phoneaos.ui.undoCompletion
import com.past9.phoneaos.ui.whenLabel
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The one place a task's lateness, sub-line and order are decided; every screen reads it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskPresentationTest {

    private val context get() = RuntimeEnvironment.getApplication()

    @org.junit.Before fun useA24HourClock() {
        android.provider.Settings.System.putString(
            context.contentResolver,
            android.provider.Settings.System.TIME_12_24,
            "24",
        )
    }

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

    /** D8: the snooze the person chose is on the screen, and it lands on that exact minute. */
    @Test
    fun snoozeLabelShowsChosenTime() {
        assertEquals("10 min", Snooze.label(10))
        assertEquals("1 hour", Snooze.label(60))
        assertEquals("2 hours", Snooze.label(120))
        assertEquals("1 h 30 min", Snooze.label(90))
        // The choice becomes one instant; nothing rounds it to the next hour.
        assertEquals(now + 10 * 60_000L, Snooze.until(now, 10))
        assertEquals(now + 60 * 60_000L, Snooze.until(now, 60))
    }

    @Test
    fun aSnoozeIsBoundedToOneDay() {
        assertEquals(1, Snooze.clamp(0))
        assertEquals(Snooze.MAX_MINUTES, Snooze.clamp(10_000))
        assertEquals(now + Snooze.MAX_MINUTES * 60_000L, Snooze.until(now, 10_000))
    }

    /**
     * Undo puts the row back exactly as it was - a task that was in progress stays in progress - and only while the
     * task is still done, so a row the agent moved on keeps its newer state.
     */
    @Test
    fun undoRestoresThePreviousStatus() {
        val doing = TaskRow(id = 3, title = "Send the form", status = "doing")
        val done = doing.copy(status = "done")
        assertEquals(doing, undoCompletion(doing, done, done))
        assertEquals("doing", undoCompletion(doing, done, done)?.status)
        assertEquals("blocked", undoCompletion(doing.copy(status = "blocked"), done, done)?.status)
        assertEquals(null, undoCompletion(doing, done, doing))
        assertEquals(null, undoCompletion(doing, done, null))
    }

    /**
     * A concurrent edit that leaves the task done is newer work, not the row this completion wrote: the undo must
     * not fire and overwrite it.
     */
    @Test
    fun undoRejectsAnyRowOtherThanTheOneCompletionWrote() {
        val todo = TaskRow(id = 4, title = "Renew the passport", dueAt = 1_000L, status = "todo")
        val done = todo.copy(status = "done", updatedAt = 10L)
        assertNull(undoCompletion(todo, done, done.copy(title = "Renew the passport for Ana")))
        assertNull(undoCompletion(todo, done, done.copy(dueAt = 2_000L)))
        assertNull(undoCompletion(todo, done, done.copy(reminderRingMs = 20_000)))
        assertNull(undoCompletion(todo, done, done.copy(updatedAt = 11L)))
        assertEquals(todo, undoCompletion(todo, done, done))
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

    /** A3: the one date row names today and tomorrow, keeps the hour, and never invents a preset. */
    @Test
    fun whenLabelNamesTheNearDaysAndKeepsTheHour() {
        val at = ZonedDateTime.of(2026, 3, 2, 12, 0, 0, 0, zone)
        assertEquals("No date", whenLabel(context, null, at))
        assertTrue(whenLabel(context, today, at).startsWith("Today, "))
        assertTrue(whenLabel(context, today, at).endsWith(", 09:00"))
        assertTrue(whenLabel(context, tomorrow, at).startsWith("Tomorrow, "))
        val other = whenLabel(context, later, at)
        assertTrue("the day is the stored one", other.contains("5"))
        assertTrue("a quarter-past style time survives", other.endsWith(", 09:00"))
    }
}
