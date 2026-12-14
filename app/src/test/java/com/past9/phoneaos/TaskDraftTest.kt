package com.past9.phoneaos

import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.tasks.RepeatRule
import com.past9.phoneaos.ui.TaskDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One draft in, one row out: the new fields travel with the old ones and survive rotation and a reopened sheet. */
class TaskDraftTest {
    private val at = 1_788_000_000_000L

    private fun full() = TaskDraft(
        title = "  Water the plants  ",
        notes = " back and front ",
        dueAt = at,
        reminder = "insistent",
        reminderSound = "alarm",
        reminderMaxTries = 4,
        reminderRepeatMin = 10,
        reminderRingMs = 20_000,
        urgent = true,
        estimateMin = 30,
        difficulty = "easy",
        prereq = " can ",
        priority = "high",
        scheduledAt = at + 3_600_000,
        repeatRule = "every:3",
    )

    @Test fun aNewRowCarriesEveryField() {
        val row = full().toNewRow(now = 42)
        assertEquals("Water the plants", row.title)
        assertEquals("back and front", row.notes)
        assertEquals(at, row.dueAt)
        assertEquals("high", row.priority)
        assertEquals(at + 3_600_000, row.scheduledAt)
        assertEquals("every:3", row.repeatRule)
        assertEquals("you", row.source)
        assertEquals("", row.sourceRef)
        assertEquals(42, row.createdAt)
        assertEquals(42, row.updatedAt)
    }

    @Test fun theOriginIsGivenByTheCreatorAndNotByTheDraft() {
        val captured = full().toNewRow(now = 42, source = "capture", sourceRef = "widget")
        assertEquals("capture", captured.source)
        assertEquals("widget", captured.sourceRef)
    }

    @Test fun anEditedRowKeepsItsStoredOrigin() {
        val stored = TaskRow(id = 9, title = "Old", source = "routine", sourceRef = "morning")
        val edited = full().applyTo(stored, now = 50)
        assertEquals("routine", edited.source)
        assertEquals("morning", edited.sourceRef)
        assertEquals(9, edited.id)
        assertEquals("high", edited.priority)
        assertEquals("every:3", edited.repeatRule)
        assertEquals(50, edited.updatedAt)
    }

    @Test fun anUnknownRuleIsWrittenAsNonRecurring() {
        assertEquals("none", full().copy(repeatRule = "fortnightly").applyTo(TaskRow(title = "x")).repeatRule)
    }

    @Test fun aRepeatWithoutADateCannotBeSavedButADatedOneCan() {
        assertFalse(full().copy(dueAt = null).canCommit)
        // Only the repeat needs a date; a silent, undated task is still a task.
        assertTrue(full().copy(repeatRule = "none", dueAt = null, reminder = "none").canCommit)
    }

    @Test fun theSaverRestoresEveryFieldExactly() {
        val scope = androidx.compose.runtime.saveable.SaverScope { true }
        val saved = with(TaskDraft.Saver) { scope.save(full()) }
        val back = TaskDraft.Saver.restore(saved!!)
        assertEquals(full(), back)
    }

    @Test fun theJsonRoundTripKeepsEveryField() {
        assertEquals(full(), TaskDraft.fromJson(full().toJson()))
    }

    @Test fun theJsonFallsBackToAnEmptyDraft() {
        assertNull(TaskDraft.fromJson(""))
        assertNull(TaskDraft.fromJson("{not json"))
        assertEquals(TaskDraft(), TaskDraft.fromJson("{}"))
    }

    @Test fun fromReadsAStoredRowIncludingItsRule() {
        val row = TaskRow(id = 3, title = "Pills", priority = "low", scheduledAt = 5L, repeatRule = "monthly:31")
        val draft = TaskDraft.from(row)
        assertEquals("low", draft.priority)
        assertEquals(5L, draft.scheduledAt)
        assertEquals("monthly:31", draft.repeatRule)
        assertEquals(RepeatRule.Monthly(31), draft.repeat)
    }
}
