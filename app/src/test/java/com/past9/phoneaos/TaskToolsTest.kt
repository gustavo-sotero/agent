package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.tools.ReminderSetTool
import com.past9.phoneaos.tools.TaskAddTool
import com.past9.phoneaos.tools.TaskUpdateTool
import com.past9.phoneaos.triggers.ReminderEscalation
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the model can write through the task and reminder tools must already be in range. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskToolsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db
    private val minute = 60_000L
    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun task(reminder: String = ReminderEscalation.NORMAL, due: Long? = System.currentTimeMillis() - minute): Long = runBlocking {
        db.tasks().insertTask(TaskRow(title = "Pills", owner = "user", dueAt = due, reminder = reminder))
    }

    @Test fun taskAddStoresClampedReminder() {
        runBlocking {
            TaskAddTool(db.tasks()).run(JSONObject()
                .put("title", "Pills").put("owner", "user").put("reminder", "insistent")
                .put("urgent", true).put("sound", "alarm").put("repeat_min", 999).put("max_tries", 0), toolCtx)
        }
        val t = runBlocking { db.tasks().openTasks() }.single { it.title == "Pills" }
        assertEquals(ReminderEscalation.INSISTENT, t.reminder)
        assertEquals(60, t.reminderRepeatMin)
        assertEquals(1, t.reminderMaxTries)
        assertEquals("alarm", t.reminderSound)
        assertEquals(true, t.urgent)
    }

    @Test fun taskAddStoresTheStepFields() {
        runBlocking {
            TaskAddTool(db.tasks()).run(JSONObject().put("title", "Separar caixas").put("owner", "user")
                .put("estimate_min", 10).put("difficulty", "easy").put("prereq", " carro ").put("order", 2), toolCtx)
        }
        val t = runBlocking { db.tasks().openTasks() }.single { it.title == "Separar caixas" }
        assertEquals(10, t.estimateMin)
        assertEquals("easy", t.difficulty)
        assertEquals("carro", t.prereq)
        assertEquals(2, t.order)
    }

    @Test fun taskUpdateCanClearAStepField() {
        val id = runBlocking {
            db.tasks().insertTask(TaskRow(title = "Caixas", owner = "user", estimateMin = 10, difficulty = "hard", prereq = "carro", order = 3))
        }
        runBlocking {
            TaskUpdateTool(db.tasks()).run(JSONObject().put("id", id).put("estimate_min", 0).put("difficulty", "none").put("prereq", ""), toolCtx)
        }
        val t = runBlocking { db.tasks().task(id) }!!
        assertNull(t.estimateMin)
        assertNull(t.difficulty)
        assertEquals("", t.prereq)
        assertEquals(3, t.order)
    }

    @Test fun taskUpdateNoneKeepsDueAt() {
        val due = System.currentTimeMillis() + 30 * minute
        val id = task(due = due)
        runBlocking { TaskUpdateTool(db.tasks()).run(JSONObject().put("id", id).put("reminder", "none"), toolCtx) }
        val t = runBlocking { db.tasks().task(id) }!!
        assertEquals(ReminderEscalation.OFF, t.reminder)
        assertEquals(due, t.dueAt)
    }

    @Test fun reminderSetSnoozeMovesNextAtOnly() {
        val due = System.currentTimeMillis() - minute
        val id = task(due = due)
        val now = System.currentTimeMillis()
        runBlocking { ReminderSetTool(ctx).run(JSONObject().put("task_id", id).put("snooze_min", 10), toolCtx) }
        val row = runBlocking { db.reminders().state(id) }!!
        assertEquals(due, runBlocking { db.tasks().task(id) }!!.dueAt)
        org.junit.Assert.assertTrue(row.nextAt!! in (now + 9 * minute)..(now + 11 * minute))
        assertEquals("todo", runBlocking { db.tasks().task(id) }!!.status)
    }

    @Test fun reminderSetStopKeepsTaskOpen() {
        val id = task()
        runBlocking { ReminderSetTool(ctx).run(JSONObject().put("task_id", id).put("snooze_min", 10), toolCtx) }
        runBlocking { ReminderSetTool(ctx).run(JSONObject().put("task_id", id).put("stop", true), toolCtx) }
        val row = runBlocking { db.reminders().state(id) }!!
        assertEquals(ReminderEscalation.ACK_EXHAUSTED, row.ack)
        assertNull(row.nextAt)
        assertEquals("todo", runBlocking { db.tasks().task(id) }!!.status)
    }

    @Test fun taskAddStoresRepeatPriorityScheduleAndOrigin() {
        val due = java.time.LocalDate.now().plusDays(1)
        runBlocking {
            TaskAddTool(db.tasks()).run(JSONObject().put("title", "Water plants").put("owner", "user")
                .put("due", due.toString()).put("repeat", "daily").put("priority", "high")
                .put("scheduled_at", due.toString()).put("source", "capture"), toolCtx)
        }
        val t = runBlocking { db.tasks().openTasks() }.single { it.title == "Water plants" }
        assertEquals("daily", t.repeatRule)
        assertEquals("high", t.priority)
        assertEquals(t.dueAt, t.scheduledAt)
        assertEquals("capture", t.source)
    }

    @Test fun taskAddDefaultsTheOriginToTheAgent() {
        runBlocking { TaskAddTool(db.tasks()).run(JSONObject().put("title", "Draft the reply").put("owner", "agent"), toolCtx) }
        assertEquals("agent", runBlocking { db.tasks().openTasks() }.single { it.title == "Draft the reply" }.source)
    }

    @Test fun aRepeatingTaskCannotBeAddedWithoutADate() {
        val answer = runBlocking {
            TaskAddTool(db.tasks()).run(JSONObject().put("title", "Water plants").put("owner", "user").put("repeat", "daily"), toolCtx)
        }
        org.junit.Assert.assertTrue(answer.startsWith("Not added:"))
        assertNull(runBlocking { db.tasks().openTasks() }.firstOrNull { it.title == "Water plants" })
    }

    @Test fun completingARepeatingTaskThroughTheToolInsertsTheNextOccurrence() {
        val due = java.time.LocalDate.now().plusDays(1).atTime(9, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val id = runBlocking { db.tasks().insertTask(TaskRow(title = "Pills", owner = "user", dueAt = due, repeatRule = "daily")) }
        val answer = runBlocking { TaskUpdateTool(db.tasks()).run(JSONObject().put("id", id).put("status", "done"), toolCtx) }
        val done = runBlocking { db.tasks().task(id) }!!
        val next = runBlocking { db.tasks().openTasks() }.single { it.title == "Pills" }
        assertEquals("done", done.status)
        assertEquals("todo", next.status)
        assertEquals(done.seriesId, next.seriesId)
        org.junit.Assert.assertTrue(next.dueAt!! > due)
        assertEquals(true, answer.contains("next"))
        // A second completion of the same row changes nothing.
        runBlocking { TaskUpdateTool(db.tasks()).run(JSONObject().put("id", id).put("status", "done"), toolCtx) }
        assertEquals(1, runBlocking { db.tasks().openTasks() }.count { it.title == "Pills" })
    }

    @Test fun theLinkedGuardRejectsRepeatAndOrigin() {
        val answer = runBlocking {
            TaskAddTool(db.tasks(), isLinked = { true })
                .run(JSONObject().put("title", "Pills").put("owner", "user").put("repeat", "daily"), toolCtx)
        }
        org.junit.Assert.assertTrue(answer.startsWith("Not added:"))
        org.junit.Assert.assertTrue(answer.contains("local mode"))
        assertNull(runBlocking { db.tasks().openTasks() }.firstOrNull { it.title == "Pills" })
    }

    @Test fun theLinkedGuardAlsoRejectsARecurringCompletionNextRow() {
        val due = java.time.LocalDate.now().plusDays(1).atTime(9, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val id = runBlocking { db.tasks().insertTask(TaskRow(title = "Pills", owner = "user", dueAt = due, repeatRule = "daily")) }
        runBlocking { TaskUpdateTool(db.tasks(), isLinked = { true }).run(JSONObject().put("id", id).put("status", "done"), toolCtx) }
        assertEquals("done", runBlocking { db.tasks().task(id) }!!.status)
        assertEquals(0, runBlocking { db.tasks().openTasks() }.count { it.title == "Pills" })
    }
}
