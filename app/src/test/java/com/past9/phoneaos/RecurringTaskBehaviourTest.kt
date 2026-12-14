package com.past9.phoneaos

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.remote.DataOps
import com.past9.phoneaos.system.ChatOnScreen
import com.past9.phoneaos.tasks.findInserted
import com.past9.phoneaos.tasks.planCompletion
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/**
 * A repeating task completed from any of the three places that can complete it leaves one done occurrence and one
 * open occurrence at the next date; Undo puts the original row back and removes the occurrence it created.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecurringTaskBehaviourTest {
    private lateinit var ctx: Application
    private val zone = ZoneId.systemDefault()

    private val db get() = App.graph(ctx).db

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).edit().clear().commit()
        ChatOnScreen.resumed = false
    }

    @After fun tearDown() { ChatOnScreen.resumed = false }

    private fun at(day: Int, hour: Int = 9): Long =
        LocalDateTime.of(2026, 1, day, hour, 0).atZone(zone).toInstant().toEpochMilli()

    /** `DataOps` writes on its own scope, so a test waits for the row to land instead of assuming it already did. */
    private suspend fun await(condition: suspend () -> Boolean) =
        kotlinx.coroutines.withTimeout(5_000) { while (!condition()) kotlinx.coroutines.delay(10) }

    private fun open(repeat: String = "daily", due: Long = at(10)): Long = runBlocking {
        db.tasks().insertTask(
            TaskRow(
                title = "Water the plants",
                owner = "user",
                dueAt = due,
                reminder = ReminderEscalation.NORMAL,
                repeatRule = repeat,
                createdAt = due,
                updatedAt = due,
            )
        )
    }

    /** The screen path: what `MainActivity.setStatus` hands to `DataOps` once it has a plan. */
    @Test
    fun theScreenPathWritesTheDoneOccurrenceAndTheNextOne() = runBlocking(Dispatchers.IO) {
        val id = open()
        val before = db.tasks().task(id)!!
        val now = at(10, 12)
        val plan = planCompletion(before, now, zone)
        assertNotNull(plan.next)

        DataOps(ctx, null, this).completeTask(plan)
        await { db.tasks().task(id)!!.status == "done" }

        val done = db.tasks().task(id)!!
        assertEquals("done", done.status)
        assertTrue(done.seriesId.isNotBlank())

        val rows = db.tasks().allTasks()
        val next = findInserted(plan, rows)
        assertNotNull(next)
        assertEquals("todo", next!!.status)
        assertEquals(at(11), next.dueAt)
        assertEquals(done.seriesId, next.seriesId)
        assertEquals("Water the plants", next.title)
        assertEquals(ReminderEscalation.NORMAL, next.reminder)
        // Exactly one open occurrence, not one per completion.
        assertEquals(1, rows.count { it.status != "done" && it.title == "Water the plants" })
    }

    @Test
    fun undoRemovesTheOccurrenceAndPutsTheOriginalBack() = runBlocking(Dispatchers.IO) {
        val id = open()
        val before = db.tasks().task(id)!!
        val plan = planCompletion(before, at(10, 12), zone)
        val ops = DataOps(ctx, null, this)
        ops.completeTask(plan)
        await { findInserted(plan, db.tasks().allTasks()) != null }
        val inserted = findInserted(plan, db.tasks().allTasks())!!

        ops.undoCompletion(plan, inserted.id)
        await { db.tasks().task(id)?.status == "todo" }

        val rows = db.tasks().allTasks().filter { it.title == "Water the plants" }
        assertEquals(1, rows.size)
        assertEquals(before, rows.single())
        assertEquals("todo", rows.single().status)
        assertEquals(at(10), rows.single().dueAt)
    }

    /** The reminder path arms the next occurrence itself, because a background process may have no collector. */
    @Test
    fun theReminderPathLeavesTheNextOccurrence() = runBlocking {
        val id = open(due = System.currentTimeMillis() - 60_000)
        Reminders.finish(ctx, id)

        val rows = db.tasks().allTasks().filter { it.title == "Water the plants" }
        assertEquals(2, rows.size)
        assertEquals("done", db.tasks().task(id)!!.status)
        val next = rows.single { it.id != id }
        assertEquals("todo", next.status)
        assertTrue(Math.abs(next.dueAt!! - (System.currentTimeMillis() + 86_400_000)) < 120_000)

        // A second finish on the already-done row adds nothing.
        Reminders.finish(ctx, id)
        assertEquals(2, db.tasks().allTasks().count { it.title == "Water the plants" })
    }

    @Test
    fun aNonRecurringCompletionAddsNoRow() = runBlocking(Dispatchers.IO) {
        val id = open(repeat = "none")
        val before = db.tasks().task(id)!!
        val plan = planCompletion(before, at(10, 12), zone)
        assertNull(plan.next)

        DataOps(ctx, null, this).completeTask(plan)
        await { db.tasks().task(id)!!.status == "done" }

        assertEquals("done", db.tasks().task(id)!!.status)
        assertEquals(1, db.tasks().allTasks().count { it.title == "Water the plants" })
    }
}
