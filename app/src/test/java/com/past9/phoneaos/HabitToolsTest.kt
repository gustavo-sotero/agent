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
}
