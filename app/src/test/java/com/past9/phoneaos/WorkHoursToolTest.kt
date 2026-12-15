package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.tools.WorkHoursTool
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
import java.time.LocalTime

/** work_hours is the only door to the planner's window; a bad range changes nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkHoursToolTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val store get() = App.graph(ctx).settings
    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() = store.setWorkHours(LocalTime.of(9, 0), LocalTime.of(18, 0))
    @After fun reset() = store.setWorkHours(LocalTime.of(9, 0), LocalTime.of(18, 0))

    private fun run(input: JSONObject) = runBlocking { WorkHoursTool(ctx).run(input, toolCtx) }

    @Test fun blankReportsTheCurrentWindow() {
        assertTrue(run(JSONObject()).contains("09:00-18:00"))
    }

    @Test fun aValidRangeIsSaved() {
        val out = run(JSONObject().put("range", "08:30-17:45"))
        assertTrue(out.contains("08:30-17:45"))
        assertEquals(LocalTime.of(8, 30) to LocalTime.of(17, 45), store.workHours())
        assertTrue(run(JSONObject()).contains("08:30-17:45"))
    }

    @Test fun aMalformedOrBackwardsRangeChangesNothing() {
        listOf("9-18", "09:00-24:00", "25:00-26:00", "18:00-09:00", "09:00-09:00", "noon-midnight", "09:00 - 18:00").forEach {
            val out = run(JSONObject().put("range", it))
            assertTrue("$it was accepted: $out", out.startsWith("Not changed:"))
        }
        assertEquals(LocalTime.of(9, 0) to LocalTime.of(18, 0), store.workHours())
    }
}
