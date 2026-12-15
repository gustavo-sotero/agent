package com.past9.phoneaos

import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.habits.HabitMark
import com.past9.phoneaos.triggers.QuietHours
import com.past9.phoneaos.triggers.QuietState
import com.past9.phoneaos.ui.DigestItem
import com.past9.phoneaos.ui.DigestKeys
import com.past9.phoneaos.ui.digest
import com.past9.phoneaos.ui.screens.HabitMarks
import com.past9.phoneaos.ui.screens.HomeState
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

/** A.5: the four numbers under Home come from rows only, so they can be checked without a screen. */
class HomeDigestTest {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val day = LocalDate.of(2026, 3, 2)
    private val now = ZonedDateTime.of(2026, 3, 2, 10, 30, 0, 0, zone).toInstant().toEpochMilli()

    private fun water() = HabitRow(
        id = 1,
        title = "Water",
        frequency = "daily",
        preferredTime = "08:00",
        windowEnd = "22:00",
        everyMin = 120,
        dailyTarget = 8,
        unit = "glasses",
        createdAt = 0,
    )

    private fun walk() = HabitRow(
        id = 2,
        title = "Walk",
        frequency = "daily",
        preferredTime = "18:00",
        dailyTarget = 1,
        createdAt = 0,
    )

    private fun byKey(items: List<DigestItem>) = items.associateBy { it.key }

    private fun state(tasks: List<TaskRow>, habits: List<HabitRow>, marks: HabitMarks) = HomeState(
        tasks = tasks,
        habits = habits,
        habitMarks = marks,
        now = now,
    )

    @Test fun countsOpenAndOverdueTasks() {
        val tasks = listOf(
            TaskRow(id = 1, title = "Late", owner = "user", status = "todo", dueAt = now - 3_600_000L, createdAt = 0),
            TaskRow(id = 2, title = "Soon", owner = "user", status = "todo", dueAt = now + 3_600_000L, createdAt = 0),
            TaskRow(id = 3, title = "No date", owner = "user", status = "todo", createdAt = 0),
            TaskRow(id = 4, title = "Done", owner = "user", status = "done", dueAt = now - 7_200_000L, createdAt = 0),
        )
        val items = byKey(digest(state(tasks, emptyList(), emptyMap()), emptyList(), emptyMap(), day))
        assertEquals(3, items.getValue(DigestKeys.TASKS).value)
        assertEquals(1, items.getValue(DigestKeys.OVERDUE).value)
    }

    @Test fun habitsCountWhatIsReachedAndTheNextSlotStaysAhead() {
        val marks: HabitMarks = mapOf(
            1L to mapOf(day to HabitMark("partial", 1)),
            2L to mapOf(day to HabitMark("done", 1)),
        )
        val habits = listOf(water(), walk())
        val items = byKey(digest(state(emptyList(), habits, marks), habits, marks, day))
        val habitsItem = items.getValue(DigestKeys.HABITS)
        assertEquals(1, habitsItem.value)
        assertEquals(2, habitsItem.target)
        // Water's 08:00, 10:00 and 12:00 slots: only 12:00 is still ahead of 10:30.
        assertEquals(12 * 60, items.getValue(DigestKeys.NEXT).value)
    }

    @Test fun anEmptyDaySaysZeroAndNoReminder() {
        val items = digest(state(emptyList(), emptyList(), emptyMap()), emptyList(), emptyMap(), day)
        assertEquals(listOf(DigestKeys.TASKS, DigestKeys.OVERDUE, DigestKeys.HABITS, DigestKeys.NEXT), items.map { it.key })
        assertEquals(0, items.first { it.key == DigestKeys.TASKS }.value)
        assertEquals(0, items.first { it.key == DigestKeys.OVERDUE }.value)
        assertEquals(0, items.first { it.key == DigestKeys.HABITS }.value)
        assertEquals(0, items.first { it.key == DigestKeys.HABITS }.target)
        assertEquals(-1, items.first { it.key == DigestKeys.NEXT }.value)
    }

    /** A.5: the digest's next reminder is the slot the scheduler would really arm, quiet hours included. */
    @Test fun theNextSlotRespectsTheQuietHoursTheSettingsCarry() {
        val habits = listOf(water())
        val quiet = QuietHours(LocalTime.of(23, 0), LocalTime.of(13, 0))
        val s = state(emptyList(), habits, emptyMap()).copy(quiet = QuietState(quiet))
        val items = byKey(digest(s, habits, emptyMap(), day))
        // 12:00 would be the next slot, but it sits inside quiet hours, so the digest names 14:00.
        assertEquals(14 * 60, items.getValue(DigestKeys.NEXT).value)
    }

    @Test fun aHabitThatDoesNotApplyTodayIsNotInTheDenominator() {
        val mondayOnly = water().copy(daysOfWeek = "1", frequency = "weekly")
        val marks: HabitMarks = emptyMap()
        // Tuesday 3 March: the Monday habit does not apply, so the day asks for nothing.
        val tuesday = LocalDate.of(2026, 3, 3)
        val items = byKey(digest(state(emptyList(), listOf(mondayOnly), marks), listOf(mondayOnly), marks, tuesday))
        assertEquals(0, items.getValue(DigestKeys.HABITS).target)
        assertEquals(-1, items.getValue(DigestKeys.NEXT).value)
    }
}
