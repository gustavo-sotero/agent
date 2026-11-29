package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.tools.HabitAddTool
import com.past9.phoneaos.tools.HabitCheckinTool
import com.past9.phoneaos.tools.HabitListTool
import com.past9.phoneaos.tools.HabitUpdateTool
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HabitToolsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db

    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun clean() = runBlocking {
        db.habits().all().forEach { db.habits().archive(it.id, System.currentTimeMillis()) }
        db.habits().checkinsSince("0000-01-01").forEach { db.habits().deleteCheckin(it.habitId, it.date) }
    }

    @After fun clear() = runBlocking {
        db.habits().all().forEach { db.habits().archive(it.id, System.currentTimeMillis()) }
    }

    @Test fun addStoresTheSchedule() = runBlocking {
        val json = JSONObject(HabitAddTool(ctx).run(JSONObject().put("title", "Correr").put("frequency", "weekly")
            .put("days_of_week", "1,3,5").put("preferred_time", "07:15").put("intensity", "gentle"), toolCtx))
        val id = json.getLong("id")
        val row = db.habits().habit(id)!!
        assertEquals("Correr", row.title)
        assertEquals("weekly", row.frequency)
        assertEquals("1,3,5", row.daysOfWeek)
        assertEquals("07:15", row.preferredTime)
        assertEquals("gentle", row.reminderIntensity)
    }

    @Test fun checkinRecordsDoneForToday() = runBlocking {
        val id = db.habits().insert(HabitRow(title = "Ler", frequency = "daily", createdAt = System.currentTimeMillis()))
        HabitCheckinTool(ctx).run(JSONObject().put("habit_id", id), toolCtx)
        val today = LocalDate.now().toString()
        assertEquals("done", db.habits().checkins(id, today).single().state)
    }

    @Test fun updateChangesOnlyWhatItIsGiven() = runBlocking {
        val id = db.habits().insert(HabitRow(title = "Ler", frequency = "daily", preferredTime = "08:00", createdAt = System.currentTimeMillis()))
        HabitUpdateTool(ctx).run(JSONObject().put("habit_id", id).put("intensity", "insistent"), toolCtx)
        val row = db.habits().habit(id)!!
        assertEquals("Ler", row.title)
        assertEquals("08:00", row.preferredTime)
        assertEquals("insistent", row.reminderIntensity)
    }

    @Test fun addNeedsATitle() = runBlocking {
        val json = JSONObject(HabitAddTool(ctx).run(JSONObject(), toolCtx))
        assertEquals("title is required", json.getString("error"))
        assertTrue(HabitListTool(ctx).run(JSONObject(), toolCtx).contains("items"))
    }

    @Test fun urgencyIsOnlyKeptForTheInsistentProfile() = runBlocking {
        val id = JSONObject(HabitAddTool(ctx).run(JSONObject().put("title", "Correr").put("intensity", "gentle")
            .put("urgent", true), toolCtx)).getLong("id")
        // A gentle promise cannot pierce quiet hours, so the flag is not stored at all.
        assertFalse(db.habits().habit(id)!!.urgent)
        HabitUpdateTool(ctx).run(JSONObject().put("habit_id", id).put("intensity", "insistent").put("urgent", true), toolCtx)
        assertTrue(db.habits().habit(id)!!.urgent)
        val listed = JSONObject(HabitListTool(ctx).run(JSONObject(), toolCtx)).getJSONArray("items")
        val row = (0 until listed.length()).map { listed.getJSONObject(it) }.first { it.getLong("id") == id }
        assertTrue(row.getBoolean("urgent"))
    }

    @Test fun aTargetWindowAndCadenceRoundTrip() = runBlocking {
        val json = JSONObject(HabitAddTool(ctx).run(JSONObject().put("title", "Água").put("preferred_time", "08:00")
            .put("window_end", "22:00").put("every_min", 120).put("daily_target", 8).put("unit", "copos")
            .put("max_per_day", 10), toolCtx))
        val row = db.habits().habit(json.getLong("id"))!!
        assertEquals("22:00", row.windowEnd)
        assertEquals(120, row.everyMin)
        assertEquals(8, row.dailyTarget)
        assertEquals("copos", row.unit)
        assertEquals(10, row.maxPerDay)
        val listed = JSONObject(HabitListTool(ctx).run(JSONObject(), toolCtx)).getJSONArray("items")
        val first = (0 until listed.length()).map { listed.getJSONObject(it) }.first { it.getString("title") == "Água" }
        assertEquals(8, first.getInt("daily_target"))
        assertEquals("22:00", first.getString("window_end"))
        assertEquals(120, first.getInt("every_min"))
        assertEquals("copos", first.getString("unit"))
        assertEquals(10, first.getInt("max_per_day"))
    }

    @Test fun editingAToolMadeHabitKeepsItsWindow() = runBlocking {
        val id = JSONObject(HabitAddTool(ctx).run(JSONObject().put("title", "Água").put("preferred_time", "08:00")
            .put("window_end", "22:00").put("every_min", 120).put("daily_target", 8).put("unit", "copos"), toolCtx)).getLong("id")
        HabitUpdateTool(ctx).run(JSONObject().put("habit_id", id).put("title", "Água com limão"), toolCtx)
        val row = db.habits().habit(id)!!
        assertEquals("Água com limão", row.title)
        assertEquals("22:00", row.windowEnd)
        assertEquals(120, row.everyMin)
        assertEquals(8, row.dailyTarget)
        assertEquals("copos", row.unit)
    }

    @Test fun aWindowMustEndAfterItStartsAndACadenceHasABound() = runBlocking {
        val backwards = JSONObject(HabitAddTool(ctx).run(JSONObject().put("title", "Água").put("preferred_time", "18:00")
            .put("window_end", "09:00").put("every_min", 60), toolCtx))
        assertEquals("window_end must be after preferred_time", backwards.getString("error"))
        val tooFine = JSONObject(HabitAddTool(ctx).run(JSONObject().put("title", "Água").put("preferred_time", "08:00")
            .put("window_end", "22:00").put("every_min", 10), toolCtx))
        assertEquals("every_min is 0 or 15..720", tooFine.getString("error"))
        val id = db.habits().insert(HabitRow(title = "Ler", frequency = "daily", preferredTime = "08:00", windowEnd = "22:00", everyMin = 60, createdAt = 1))
        val update = JSONObject(HabitUpdateTool(ctx).run(JSONObject().put("habit_id", id).put("daily_target", 0), toolCtx))
        assertEquals("daily_target is 1..99", update.getString("error"))
    }
}
