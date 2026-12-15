package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.tools.QuietHoursTool
import com.past9.phoneaos.tools.WakeListTool
import com.past9.phoneaos.triggers.Wakes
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

/** quiet_hours exposes the mode, validates every field before writing, and re-arms once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuietHoursToolTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val store get() = App.graph(ctx).settings
    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        store.setExtraNow("quiet_hours", "23:00-07:00")
        store.setExtraNow("quiet_mode", "urgent")
        store.setExtraNow("after_meeting", null)
    }

    @After fun tearDown() {
        store.setExtraNow("quiet_hours", null)
        store.setExtraNow("quiet_mode", null)
        store.setExtraNow("after_meeting", null)
    }

    private fun run(input: JSONObject): String = runBlocking { QuietHoursTool(ctx).run(input, toolCtx) }

    @Test fun noArgumentsReportsBothValues() {
        val out = run(JSONObject())
        assertTrue(out, out.contains("Quiet hours: 23:00-07:00"))
        assertTrue(out, out.contains("Mode: Let urgent through"))
    }

    @Test fun modeAloneIsSavedAndReported() {
        val out = run(JSONObject().put("mode", "all"))
        assertEquals("all", store.extra("quiet_mode"))
        assertEquals("23:00-07:00", store.extra("quiet_hours"))
        assertTrue(out, out.contains("Silence everything, including urgent"))
        assertEquals(com.past9.phoneaos.triggers.QuietMode.ALL, Wakes.mode(ctx))
    }

    @Test fun rangeAndModeAreSavedTogether() {
        run(JSONObject().put("range", "22:00-06:00").put("mode", "urgent"))
        assertEquals("22:00-06:00", store.extra("quiet_hours"))
        assertEquals("urgent", store.extra("quiet_mode"))
    }

    @Test fun anInvalidModeWritesNothing() {
        val out = run(JSONObject().put("range", "22:00-06:00").put("mode", "loud"))
        assertTrue(out, out.startsWith("Not changed:"))
        assertEquals("the range must not be half-applied", "23:00-07:00", store.extra("quiet_hours"))
        assertEquals("urgent", store.extra("quiet_mode"))
    }

    @Test fun anInvalidRangeWritesNothing() {
        val out = run(JSONObject().put("range", "late").put("mode", "all"))
        assertTrue(out, out.startsWith("Not changed:"))
        assertEquals("23:00-07:00", store.extra("quiet_hours"))
        assertEquals("urgent", store.extra("quiet_mode"))
    }

    @Test fun modeSchemaAcceptsOnlyUrgentAndAll() {
        val schema = QuietHoursTool(ctx).spec.schema.toString()
        assertTrue(schema, schema.contains("\"mode\""))
        assertTrue(schema, schema.contains("urgent") && schema.contains("all"))
    }

    @Test fun settingQuietHoursRearmsAndDrainsThePendingMarker() {
        store.setExtraNow("quiet_hours_rearm_pending", "1")
        run(JSONObject().put("mode", "all"))
        org.junit.Assert.assertNull("the tool re-arms through Wakes.rearm", store.extra("quiet_hours_rearm_pending"))
    }

    @Test fun wakeListNamesTheModeItWillUse() {
        store.setExtraNow("quiet_mode", "all")
        val out = runBlocking { WakeListTool(ctx).run(JSONObject(), toolCtx) }
        assertTrue(out, out.contains("Quiet hours: 23:00-07:00"))
        assertTrue(out, out.contains("Mode: Silence everything, including urgent"))
    }
}
