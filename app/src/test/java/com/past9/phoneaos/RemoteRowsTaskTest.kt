package com.past9.phoneaos

import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.remote.RemoteIds
import com.past9.phoneaos.remote.RemoteRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A task that goes to a linked computer and comes back must be the same task: the round-trip carries every field, and
 * the ones the computer does not know arrive with safe defaults instead of shifting the row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteRowsTaskTest {
    private fun row() = TaskRow(
        id = 42, goalId = null, title = "Water the plants", notes = "Balcony", status = "doing",
        dueAt = 1_788_000_000_000, owner = "user", blocker = "", createdAt = 1_700_000_000_000,
        updatedAt = 1_700_000_100_000, urgent = true, reminder = "insistent", reminderSound = "alarm",
        reminderRepeatMin = 7, reminderMaxTries = 4, reminderRingMs = 5_000, estimateMin = 15,
        difficulty = "medium", prereq = "watering can", order = 3, priority = "high",
        scheduledAt = 1_788_000_500_000, repeatRule = "every:3", seriesId = "series-1",
        source = "capture", sourceRef = "inbox-7",
    )

    private fun roundTrip(task: TaskRow): TaskRow {
        val out = RemoteIds(); out.learn("task-1", task.id)
        val json = RemoteRows.taskInput(task, out)
        // The same id table the app keeps: a known remote id reads back as the local row it stands for.
        return RemoteRows.task(json, out)
    }

    @Test fun everyFieldSurvivesTheRoundTrip() {
        val before = row()
        val after = roundTrip(before)
        assertEquals(before.id, after.id)
        assertEquals(before.title, after.title)
        assertEquals(before.notes, after.notes)
        assertEquals(before.status, after.status)
        assertEquals(before.dueAt, after.dueAt)
        assertEquals(before.owner, after.owner)
        assertEquals(before.urgent, after.urgent)
        assertEquals(before.reminder, after.reminder)
        assertEquals(before.reminderSound, after.reminderSound)
        assertEquals(before.reminderRepeatMin, after.reminderRepeatMin)
        assertEquals(before.reminderMaxTries, after.reminderMaxTries)
        assertEquals(before.reminderRingMs, after.reminderRingMs)
        assertEquals(before.estimateMin, after.estimateMin)
        assertEquals(before.difficulty, after.difficulty)
        assertEquals(before.prereq, after.prereq)
        assertEquals(before.order, after.order)
        assertEquals(before.priority, after.priority)
        assertEquals(before.scheduledAt, after.scheduledAt)
        assertEquals(before.repeatRule, after.repeatRule)
        assertEquals(before.seriesId, after.seriesId)
        assertEquals(before.source, after.source)
        assertEquals(before.sourceRef, after.sourceRef)
    }

    @Test fun aRowWithoutTheNewFieldsGetsSafeDefaults() {
        val out = RemoteIds(); out.learn("task-2", 9)
        val json = RemoteRows.taskInput(TaskRow(id = 9, title = "Plain"), out)
        json.remove("estimateMin"); json.remove("difficulty"); json.remove("scheduledAt")
        json.remove("repeatRule"); json.remove("seriesId"); json.remove("source"); json.remove("sourceRef")
        val back = RemoteRows.task(json, RemoteIds())
        assertNull(back.estimateMin)
        assertNull(back.difficulty)
        assertNull(back.scheduledAt)
        assertEquals("none", back.repeatRule)
        assertEquals("", back.seriesId)
        assertEquals("", back.source)
        assertEquals("", back.sourceRef)
        assertEquals("normal", back.priority)
    }

    @Test fun anUnknownRuleFromTheComputerReadsAsNonRecurring() {
        val out = RemoteIds(); out.learn("task-3", 11)
        val json = RemoteRows.taskInput(TaskRow(id = 11, title = "Pills", repeatRule = "daily"), out)
        json.put("repeatRule", "fortnightly-ish")
        assertEquals("none", RemoteRows.task(json, RemoteIds()).repeatRule)
    }
}
