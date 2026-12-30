package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.tools.ReminderSetTool
import com.past9.phoneaos.tools.TaskAddTool
import com.past9.phoneaos.tools.TaskListTool
import com.past9.phoneaos.tools.TaskUpdateTool
import com.past9.phoneaos.triggers.ReminderEscalation
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun taskListFiltersStatusQueryAndLimit() = runBlocking {
        val list = TaskListTool(db.tasks())
        val gOld = db.tasks().insertGoal(GoalRow(title = "Move house", why = "More space", createdAt = 100))
        val gNew = db.tasks().insertGoal(GoalRow(title = "Old goal", why = "Done", status = "achieved", createdAt = 200))
        val t1 = db.tasks().insertTask(TaskRow(goalId = gOld, title = "Pack boxes", status = "done", createdAt = 100))
        val t2 = db.tasks().insertTask(TaskRow(goalId = gOld, title = "Hire movers", notes = "ask Sam for a quote", status = "todo", createdAt = 200))
        val t3 = db.tasks().insertTask(TaskRow(goalId = gNew, title = "Book van", status = "done", createdAt = 300))

        val open = list.run(JSONObject(), toolCtx)
        assertTrue(open, open.contains("Goal #$gOld: Move house"))
        assertTrue(open.contains("Hire movers"))
        assertFalse(open.contains("Pack boxes"))
        assertFalse(open.contains("Book van"))
        assertFalse(open.contains("Old goal"))

        val done = list.run(JSONObject().put("status", "done"), toolCtx)
        assertTrue(done, done.contains("Goal #$gNew: Old goal"))
        assertTrue(done, done.contains("#$t3 [done] Book van"))
        assertTrue("newest done first", done.indexOf("Book van") < done.indexOf("Pack boxes"))
        assertTrue(done.contains("#$t1 [done] Pack boxes"))
        assertFalse(done.contains("Hire movers"))
        assertFalse(done.contains("Move house"))

        val all = list.run(JSONObject().put("status", "all"), toolCtx)
        assertTrue(all, all.contains("Hire movers"))
        assertTrue(all.contains("[done] Book van"))
        assertTrue(all.contains("Goal #$gOld: Move house"))

        val byNotes = list.run(JSONObject().put("query", "ASK SAM"), toolCtx)
        assertTrue(byNotes, byNotes.contains("Hire movers"))
        assertTrue("goal kept because a matching task belongs to it", byNotes.contains("Goal #$gOld: Move house"))
        assertFalse(byNotes.contains("Pack boxes"))
        assertFalse(byNotes.contains("Book van"))

        val byGoalWhy = list.run(JSONObject().put("query", "more space"), toolCtx)
        assertTrue(byGoalWhy, byGoalWhy.contains("Goal #$gOld: Move house"))
        assertFalse(byGoalWhy.contains("Old goal"))

        val byTaskTitle = list.run(JSONObject().put("query", "BOOK VAN").put("status", "all"), toolCtx)
        assertTrue(byTaskTitle, byTaskTitle.contains("Book van"))
        assertFalse(byTaskTitle.contains("Hire movers"))

        val byGoalTitle = list.run(JSONObject().put("query", "move house"), toolCtx)
        assertTrue(byGoalTitle, byGoalTitle.contains("Goal #$gOld: Move house"))
        assertFalse(byGoalTitle.contains("Pack boxes"))

        assertTrue("all goals newest first", all.indexOf("Old goal") < all.indexOf("Move house"))
        assertTrue("all tasks newest first inside a goal", all.indexOf("Hire movers") < all.indexOf("Pack boxes"))

        val nothing = list.run(JSONObject().put("status", "done").put("query", "zzz"), toolCtx)
        assertEquals("No goals or tasks match.", nothing)

        val badStatus = JSONObject(list.run(JSONObject().put("status", "finished"), toolCtx))
        assertEquals("status must be open, done or all", badStatus.getString("error"))
        assertTrue(JSONObject(list.run(JSONObject().put("limit", "ten"), toolCtx)).has("error"))
    }

    @Test fun taskListLimitCountsGoalsAndTasksAndClampsTo200() = runBlocking {
        val g = db.tasks().insertGoal(GoalRow(title = "Big goal"))
        (1..205).forEach { i -> db.tasks().insertTask(TaskRow(goalId = g, title = "T$i", createdAt = i.toLong())) }
        val list = TaskListTool(db.tasks())
        val one = list.run(JSONObject().put("limit", 1), toolCtx).trim().lines()
        assertEquals(1, one.size)
        assertTrue(one.single().startsWith("Goal #$g:"))
        val two = list.run(JSONObject().put("limit", 2), toolCtx).trim().lines()
        assertEquals(2, two.size)
        val zero = list.run(JSONObject().put("limit", 0), toolCtx).trim().lines()
        assertEquals("limit below 1 clamps to 1", 1, zero.size)
        val negative = list.run(JSONObject().put("limit", -10), toolCtx).trim().lines()
        assertEquals(1, negative.size)
        val fallback = list.run(JSONObject(), toolCtx).trim().lines()
        assertEquals("default limit 50", 50, fallback.size)
        val capped = list.run(JSONObject().put("limit", 9999), toolCtx).trim().lines()
        assertEquals(200, capped.size)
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

    @Test fun reminderSetWarnsWhenQuietHoldsTheDueOrASnooze() {
        val settings = App.graph(ctx).settings
        try {
            val dueAt = java.time.LocalDate.now().plusDays(2).atTime(23, 30)
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val id = runBlocking {
                db.tasks().insertTask(TaskRow(title = "Night reminder", owner = "user", dueAt = dueAt, reminder = ReminderEscalation.GENTLE))
            }
            settings.setExtraNow("quiet_hours", "23:00-07:00")
            settings.setExtraNow("quiet_mode", "all")
            val out = runBlocking {
                ReminderSetTool(ctx).run(JSONObject().put("task_id", id).put("reminder", "normal").put("urgent", true), toolCtx)
            }
            org.junit.Assert.assertTrue(out, out.contains("This reminder will wait until "))
            org.junit.Assert.assertTrue(out, out.contains("Silence everything, including urgent"))
            assertEquals(dueAt, runBlocking { db.tasks().task(id) }!!.dueAt)

            settings.setExtraNow("quiet_mode", "urgent")
            val allowed = runBlocking { ReminderSetTool(ctx).run(JSONObject().put("task_id", id).put("urgent", true), toolCtx) }
            org.junit.Assert.assertFalse(allowed, allowed.contains("will wait until"))
            val nonUrgent = runBlocking { ReminderSetTool(ctx).run(JSONObject().put("task_id", id).put("urgent", false), toolCtx) }
            org.junit.Assert.assertTrue(nonUrgent, nonUrgent.contains("the mode is Let urgent through."))

            val target = java.time.ZonedDateTime.now().plusMinutes(10)
            val start = target.minusHours(1).toLocalTime().withSecond(0).withNano(0)
            val end = target.plusHours(1).toLocalTime().withSecond(0).withNano(0)
            settings.setExtraNow("quiet_hours", "$start-$end")
            settings.setExtraNow("quiet_mode", "all")
            val snoozed = runBlocking { ReminderSetTool(ctx).run(JSONObject().put("task_id", id).put("snooze_min", 10), toolCtx) }
            org.junit.Assert.assertTrue(snoozed, snoozed.contains("This reminder will wait until "))
            org.junit.Assert.assertTrue(snoozed, snoozed.contains("Silence everything, including urgent"))

            val agentId = runBlocking {
                db.tasks().insertTask(TaskRow(title = "Agent step", owner = "agent", dueAt = dueAt, reminder = ReminderEscalation.GENTLE))
            }
            settings.setExtraNow("quiet_hours", "23:00-07:00")
            val agent = runBlocking {
                ReminderSetTool(ctx).run(JSONObject().put("task_id", agentId).put("reminder", "normal"), toolCtx)
            }
            org.junit.Assert.assertFalse(agent, agent.contains("will wait until"))
        } finally {
            settings.setExtraNow("quiet_hours", "off")
            settings.setExtraNow("quiet_mode", null)
        }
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
