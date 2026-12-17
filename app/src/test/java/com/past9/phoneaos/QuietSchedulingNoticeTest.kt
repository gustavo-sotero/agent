package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.tools.ScheduleCreateTool
import com.past9.phoneaos.tools.ScheduleUpdateTool
import com.past9.phoneaos.tools.TaskAddTool
import com.past9.phoneaos.tools.TaskUpdateTool
import com.past9.phoneaos.triggers.QuietHours
import com.past9.phoneaos.triggers.QuietMode
import com.past9.phoneaos.triggers.QuietState
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Scheduling tools warn from the same pure quiet-state rules and never change the requested time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuietSchedulingNoticeTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val hour = QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 0))
    private val all = QuietState(hour, QuietMode.ALL)
    private val urgent = QuietState(hour, QuietMode.URGENT)
    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Test fun taskAddWarnsWhenDeferredAndStaysSilentWhenAllowed() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val deferred = TaskAddTool(db.tasks(), quiet = { all }).run(JSONObject()
            .put("title", "Night pills").put("owner", "user").put("due", "2026-12-15T23:30")
            .put("reminder", "insistent").put("urgent", true), toolCtx)
        assertTrue(deferred, deferred.contains("This reminder will wait until 2026-12-16 07:00: quiet hours 23:00-07:00 are active and the mode is Silence everything, including urgent."))
        assertTrue("stored time is unchanged", runBlocking { db.tasks().openTasks() }.single().dueAt == java.time.LocalDateTime.of(2026, 12, 15, 23, 30).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
        val allowed = TaskAddTool(db.tasks(), quiet = { urgent }).run(JSONObject()
            .put("title", "Allowed urgent").put("owner", "user").put("due", "2026-12-15T23:30")
            .put("reminder", "insistent").put("urgent", true), toolCtx)
        assertFalse(allowed, allowed.contains("will wait until"))
    }

    @Test fun routineCreateWarnsOnlyWhenActiveAndReminded() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val deferred = ScheduleCreateTool(db.triggers(), quiet = { all }) { }.run(JSONObject()
            .put("name", "Night alert").put("kind", "at").put("spec", "2027-12-15T23:30")
            .put("prompt", "Check").put("reminder", "normal").put("urgent", true), toolCtx)
        assertTrue(deferred, deferred.contains("This routine alert will wait until 2027-12-16 07:00: quiet hours 23:00-07:00 are active and the mode is Silence everything, including urgent."))
        val id = db.triggers().list().single { it.name == "Night alert" }.id
        val paused = ScheduleUpdateTool(db.triggers(), quiet = { all }) { }.run(JSONObject()
            .put("id", id).put("enabled", false), toolCtx)
        assertTrue(paused, paused.endsWith("(paused)."))
        assertFalse(paused, paused.contains("will wait until"))
    }

    @Test fun taskUpdateWarnsForOpenAndRepeatingOccurrencesAndSkipsAgentTasks() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val zone = ZoneId.systemDefault()
        val quietDateTime = LocalDate.now().plusDays(1).atTime(23, 30)
        val due = quietDateTime.atZone(zone).toInstant().toEpochMilli()
        val iso = quietDateTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"))
        val id = db.tasks().insertTask(TaskRow(title = "Night", owner = "user", dueAt = due, reminder = "gentle"))
        val updated = TaskUpdateTool(db.tasks(), quiet = { all }).run(JSONObject()
            .put("id", id).put("reminder", "insistent").put("urgent", true), toolCtx)
        assertTrue(updated, updated.contains("This reminder will wait until "))
        assertTrue(updated, updated.contains("quiet hours 23:00-07:00 are active and the mode is Silence everything, including urgent."))
        assertTrue("stored time is unchanged", due == db.tasks().task(id)!!.dueAt)

        val repeatId = db.tasks().insertTask(TaskRow(title = "Night repeat", owner = "user", dueAt = due, reminder = "gentle", repeatRule = "daily"))
        val completed = TaskUpdateTool(db.tasks(), quiet = { all }).run(JSONObject().put("id", repeatId).put("status", "done"), toolCtx)
        assertTrue(completed, completed.contains("will wait until "))
        assertTrue(db.tasks().openTasks().any { it.title == "Night repeat" })

        val agentOut = TaskAddTool(db.tasks(), quiet = { all }).run(JSONObject()
            .put("title", "Agent step").put("owner", "agent").put("due", iso).put("reminder", "normal"), toolCtx)
        assertFalse(agentOut, agentOut.contains("will wait until"))
        val agentId = db.tasks().openTasks().single { it.title == "Agent step" }.id
        val agentUpdate = TaskUpdateTool(db.tasks(), quiet = { all }).run(JSONObject()
            .put("id", agentId).put("reminder", "normal"), toolCtx)
        assertFalse(agentUpdate, agentUpdate.contains("will wait until"))
    }

    @Test fun routineUpdateWarnsOnlyWhenActiveAndQuietHoldsItsNextRun() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val id = db.triggers().upsert(com.past9.phoneaos.data.TriggerRow(name = "Night alert", kind = "at",
            spec = "2027-12-15T23:30", prompt = "Check", reminder = "none"))
        val active = ScheduleUpdateTool(db.triggers(), quiet = { all }) { }.run(JSONObject()
            .put("id", id).put("reminder", "normal").put("urgent", true), toolCtx)
        assertTrue(active, active.contains("This routine alert will wait until 2027-12-16 07:00: quiet hours 23:00-07:00 are active and the mode is Silence everything, including urgent."))
        val allowedUrgent = ScheduleUpdateTool(db.triggers(), quiet = { urgent }) { }.run(JSONObject()
            .put("id", id).put("urgent", true), toolCtx)
        assertFalse(allowedUrgent, allowedUrgent.contains("will wait until"))
        val heldNonUrgent = ScheduleUpdateTool(db.triggers(), quiet = { urgent }) { }.run(JSONObject()
            .put("id", id).put("urgent", false), toolCtx)
        assertTrue(heldNonUrgent, heldNonUrgent.contains("the mode is Let urgent through."))
        val off = ScheduleUpdateTool(db.triggers(), quiet = { all }) { }.run(JSONObject()
            .put("id", id).put("reminder", "none"), toolCtx)
        assertFalse(off, off.contains("will wait until"))

        val eventId = db.triggers().upsert(com.past9.phoneaos.data.TriggerRow(name = "Event alert", kind = "notification",
            spec = "Gmail|bank", prompt = "Check", reminder = "normal", urgent = true))
        val eventOut = ScheduleUpdateTool(db.triggers(), quiet = { all }) { }.run(JSONObject().put("id", eventId), toolCtx)
        assertFalse(eventOut, eventOut.contains("will wait until"))
    }
}
