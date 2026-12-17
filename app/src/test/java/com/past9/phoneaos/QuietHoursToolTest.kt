package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.tools.QuietHoursTool
import com.past9.phoneaos.tools.WakeListTool
import com.past9.phoneaos.tools.WakeScheduleTool
import com.past9.phoneaos.triggers.Wakes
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

    private fun clearWakes() = runBlocking {
        App.graph(ctx).db.triggers().list().filter { it.kind == Wakes.KIND }.forEach { App.graph(ctx).db.triggers().delete(it.id) }
    }

    @Before fun setUp() {
        store.setExtraNow("quiet_hours", "23:00-07:00")
        store.setExtraNow("quiet_mode", "urgent")
        store.setExtraNow("after_meeting", null)
        clearWakes()
    }

    @After fun tearDown() {
        store.setExtraNow("quiet_hours", null)
        store.setExtraNow("quiet_mode", null)
        store.setExtraNow("after_meeting", null)
        clearWakes()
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

    @Test fun wakeScheduleWarnsAndListShowsEffectiveTime() = runBlocking {
        store.setExtraNow("quiet_mode", "all")
        val out = WakeScheduleTool(ctx).run(JSONObject().put("reason", "Night check").put("job", "Check it")
            .put("at", "2027-12-15T23:30").put("check", "none").put("urgent", true), toolCtx)
        assertTrue(out, out.contains("This wake-up will wait until 2027-12-16 07:00: quiet hours 23:00-07:00 are active and the mode is Silence everything, including urgent."))
        val stored = Wakes.Store(ctx).all().single()
        assertEquals("2027-12-15T23:30", java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(stored.at), java.time.ZoneId.systemDefault()).toString().take(16))
        val list = WakeListTool(ctx).run(JSONObject(), toolCtx)
        assertTrue(list, list.contains("2027-12-16 07:00") && list.contains("(deferred from 2027-12-15 23:30)"))
    }

    @Test fun wakeScheduleWarnsOnlyWhenQuietHoldsTheWake() = runBlocking {
        store.setExtraNow("quiet_mode", "urgent")
        val allowedUrgent = WakeScheduleTool(ctx).run(JSONObject().put("reason", "Urgent").put("job", "Go")
            .put("at", "2027-12-15T23:30").put("check", "none").put("urgent", true), toolCtx)
        assertFalse(allowedUrgent, allowedUrgent.contains("will wait until"))
        val heldNonUrgent = WakeScheduleTool(ctx).run(JSONObject().put("reason", "Gentle").put("job", "Go")
            .put("at", "2027-12-15T23:40").put("check", "none").put("urgent", false), toolCtx)
        assertTrue(heldNonUrgent, heldNonUrgent.contains("This wake-up will wait until 2027-12-16 07:00: quiet hours 23:00-07:00 are active and the mode is Let urgent through."))
        val list = WakeListTool(ctx).run(JSONObject(), toolCtx)
        assertTrue(list, list.lines().any { it.contains("Gentle") && it.contains("2027-12-16 07:00") && it.contains("(deferred from 2027-12-15 23:40)") })
        assertTrue(list, list.lines().any { it.contains("Urgent") && !it.contains("deferred from") })
    }
}
