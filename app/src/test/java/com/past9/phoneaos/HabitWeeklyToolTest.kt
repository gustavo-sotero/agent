package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitSchedule
import com.past9.phoneaos.tools.HabitAddTool
import com.past9.phoneaos.tools.HabitUpdateTool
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

/**
 * The sheet refuses a weekly habit with no day; the tools did not, so the agent could save a row that never rings.
 * Both doors now refuse it and write nothing (plan step 3).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HabitWeeklyToolTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db
    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun clean() = runBlocking { db.habits().all().forEach { db.habits().archive(it.id, System.currentTimeMillis()) } }
    @After fun clear() = runBlocking { db.habits().all().forEach { db.habits().archive(it.id, System.currentTimeMillis()) } }

    @Test fun addRefusesAWeeklyHabitWithNoDayAndInsertsNothing() = runBlocking {
        val before = db.habits().active().size
        val out = JSONObject(HabitAddTool(ctx).run(JSONObject().put("title", "Walk").put("frequency", "weekly"), toolCtx))
        assertTrue(out.has("error"))
        assertTrue(out.getString("error").contains("days_of_week"))
        assertEquals(before, db.habits().active().size)
    }

    @Test fun addAcceptsAWeeklyHabitWithAValidDay() = runBlocking {
        val out = JSONObject(HabitAddTool(ctx).run(JSONObject().put("title", "Walk").put("frequency", "weekly").put("days_of_week", "1,3"), toolCtx))
        assertTrue(out.has("id"))
        assertEquals("1,3", db.habits().habit(out.getLong("id"))!!.daysOfWeek)
    }

    @Test fun addAndUpdateIgnoreInvalidDayTokensInTheCheck() = runBlocking {
        assertTrue(HabitSchedule.daysOfWeek(" 1, x, 9, ,7 ,3").containsAll(setOf(1, 3, 7)))
        assertEquals(setOf(3), HabitSchedule.daysOfWeek("3,9,x"))
        val out = JSONObject(HabitAddTool(ctx).run(JSONObject().put("title", "Walk").put("frequency", "weekly").put("days_of_week", "1,9"), toolCtx))
        assertTrue("a valid ISO day among junk counts", out.has("id"))
    }

    @Test fun updateRefusesToLeaveAWeeklyHabitWithoutADay() = runBlocking {
        val id = db.habits().insert(HabitRow(title = "Walk", frequency = "weekly", daysOfWeek = "1,3", createdAt = System.currentTimeMillis()))
        val out = JSONObject(HabitUpdateTool(ctx).run(JSONObject().put("habit_id", id).put("days_of_week", "8"), toolCtx))
        assertTrue(out.has("error"))
        assertEquals("1,3", db.habits().habit(id)!!.daysOfWeek)
    }

    @Test fun updateDailyToWeeklyWithoutDaysIsRefusedAndLeavesItDaily() = runBlocking {
        val id = db.habits().insert(HabitRow(title = "Read", frequency = "daily", createdAt = System.currentTimeMillis()))
        val out = JSONObject(HabitUpdateTool(ctx).run(JSONObject().put("habit_id", id).put("frequency", "weekly"), toolCtx))
        assertTrue(out.has("error"))
        assertTrue(out.getString("error").contains("days_of_week"))
        assertEquals("daily", db.habits().habit(id)!!.frequency)
    }

    @Test fun updateWeeklyWithEmptyDaysIsRefusedAndKeepsItsDays() = runBlocking {
        val id = db.habits().insert(HabitRow(title = "Walk", frequency = "weekly", daysOfWeek = "1,3", createdAt = System.currentTimeMillis()))
        val out = JSONObject(HabitUpdateTool(ctx).run(JSONObject().put("habit_id", id).put("days_of_week", ""), toolCtx))
        assertTrue(out.has("error"))
        assertEquals("1,3", db.habits().habit(id)!!.daysOfWeek)
    }

    @Test fun updateAcceptsADayAndKeepsTheWeeklyShape() = runBlocking {
        val id = db.habits().insert(HabitRow(title = "Walk", frequency = "weekly", daysOfWeek = "1", createdAt = System.currentTimeMillis()))
        val out = JSONObject(HabitUpdateTool(ctx).run(JSONObject().put("habit_id", id).put("days_of_week", "2,5"), toolCtx))
        assertTrue(!out.has("error"))
        assertEquals("2,5", db.habits().habit(id)!!.daysOfWeek)
    }

    @Test fun aDailyHabitNeedsNoDay() = runBlocking {
        val out = JSONObject(HabitAddTool(ctx).run(JSONObject().put("title", "Read").put("frequency", "daily"), toolCtx))
        assertTrue(out.has("id"))
    }
}
