package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.HabitCheckinRow
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.data.TaskRow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Schema 5 is the shared ground of the backlog: defaults must hold and the checkin index must dedupe. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Schema5Test {
    @Test fun rowsRoundTripWithDefaults() = runBlocking {
        val db = AppDb.inMemory(ApplicationProvider.getApplicationContext())
        val id = db.tasks().insertTask(TaskRow(title = "t", status = "todo", owner = "user", createdAt = 1, updatedAt = 1, dueAt = null, blocker = ""))
        val t = db.tasks().task(id)!!
        assertEquals("normal", t.priority)
        assertEquals(0, t.order)
        assertNull(t.estimateMin)
        assertNull(t.difficulty)
        assertNull(t.scheduledAt)
        assertEquals("", t.prereq)
    }

    @Test fun checkinUniquePerHabitAndDay() = runBlocking {
        val db = AppDb.inMemory(ApplicationProvider.getApplicationContext())
        val habitId = db.habits().insert(HabitRow(title = "Water", frequency = "daily", createdAt = 1))
        db.habits().upsertCheckin(HabitCheckinRow(habitId = habitId, date = "2026-11-24", state = "done", at = 1))
        db.habits().upsertCheckin(HabitCheckinRow(habitId = habitId, date = "2026-11-24", state = "partial", at = 2))
        val rows = db.habits().checkins(habitId, from = "2026-01-01")
        assertEquals(1, rows.size)
        assertEquals("partial", rows.first().state)
    }
}
