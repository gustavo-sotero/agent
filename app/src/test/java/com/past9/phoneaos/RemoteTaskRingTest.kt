package com.past9.phoneaos

import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.remote.RemoteIds
import com.past9.phoneaos.remote.RemoteRows
import com.past9.phoneaos.triggers.ReminderEscalation
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A task's reminder has to survive the trip to the computer and back.
 *
 * The mirror used to carry only title/notes/status/due, so a reminder set on the phone came back with none of its
 * settings — and a ring length would have been lost twice over.
 */
class RemoteTaskRingTest {
    private val ids = RemoteIds()

    @Test
    fun theRingAndTheReminderSettingsRoundTrip() {
        val task = TaskRow(
            id = 41, title = "Stand-up", owner = "user", dueAt = 1_800_000_000_000L,
            urgent = true, reminder = ReminderEscalation.INSISTENT, reminderSound = ReminderEscalation.SOUND_ALARM,
            reminderRepeatMin = 10, reminderMaxTries = 6, reminderRingMs = 20_000,
        )
        val json = RemoteRows.taskInput(task, ids)
        // The computer echoes the row it stored, with its own id for it.
        val echoed = JSONObject(json.toString()).put("id", "r-41")
        val back = RemoteRows.task(echoed, ids)

        assertEquals(20_000, back.reminderRingMs)
        assertEquals(ReminderEscalation.INSISTENT, back.reminder)
        assertEquals(ReminderEscalation.SOUND_ALARM, back.reminderSound)
        assertEquals(10, back.reminderRepeatMin)
        assertEquals(6, back.reminderMaxTries)
        assertEquals(true, back.urgent)
        assertEquals(1_800_000_000_000L, back.dueAt)
    }

    @Test
    fun aRowWithoutTheNewFieldKeepsTheDeliveredRing() {
        val row = JSONObject()
            .put("id", "r-1").put("title", "Old task").put("createdAt", 1_700_000_000_000L)
        val back = RemoteRows.task(row, ids)
        assertEquals(3_500, back.reminderRingMs)
        assertEquals(ReminderEscalation.NORMAL, back.reminder)
        assertNull(back.reminderSound)
    }

    @Test
    fun anAbsurdRingFromTheComputerIsClamped() {
        val row = JSONObject()
            .put("id", "r-2").put("title", "Bad row").put("createdAt", 1_700_000_000_000L)
            .put("reminderRingMs", 10_000_000)
        assertEquals(120_000, RemoteRows.task(row, ids).reminderRingMs)
        val zero = JSONObject()
            .put("id", "r-3").put("title", "Bad row").put("createdAt", 1_700_000_000_000L)
            .put("reminderRingMs", 0)
        assertEquals(1, RemoteRows.task(zero, ids).reminderRingMs)
    }
}
