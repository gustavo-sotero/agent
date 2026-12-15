package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.tools.CommitmentDefaultsTool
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

/** The default prep and travel minutes are settable; a per-event override is never touched, and 0 is allowed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommitmentDefaultsToolTest {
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
        store.setPrepMinutes(20)
        store.setTravelMinutes(25)
        store.setExtra("prep_min:7", "45")
    }
    @After fun reset() {
        store.setPrepMinutes(20)
        store.setTravelMinutes(25)
        store.setExtra("prep_min:7", null)
    }

    private fun run(input: JSONObject) = runBlocking { CommitmentDefaultsTool(ctx).run(input, toolCtx) }

    @Test fun blankReportsBothDefaults() {
        val out = run(JSONObject())
        assertTrue(out.contains("get ready 20"))
        assertTrue(out.contains("leave 25"))
    }

    @Test fun aValueInRangeIsSavedAndZeroTurnsTheMarkOff() {
        run(JSONObject().put("prep_minutes", 0).put("travel_minutes", 40))
        assertEquals(0, store.prepMinutes())
        assertEquals(40, store.travelMinutes())
        assertTrue(run(JSONObject()).contains("get ready 0"))
        run(JSONObject().put("prep_minutes", 240).put("travel_minutes", 240))
        assertEquals(240, store.prepMinutes())
        assertEquals(240, store.travelMinutes())
    }

    @Test fun anOutOfRangeValueChangesNeitherField() {
        val out = run(JSONObject().put("prep_minutes", 241).put("travel_minutes", 10))
        assertTrue(out.startsWith("Not changed:"))
        assertEquals("a valid field next to an invalid one is not saved either", 20, store.prepMinutes())
        assertEquals(25, store.travelMinutes())
        assertTrue(run(JSONObject().put("travel_minutes", -1)).startsWith("Not changed:"))
    }

    @Test fun aNonIntValueChangesNeitherField() {
        listOf(
            10.5,
            "10",
            true,
            JSONObject.NULL,
        ).forEach { bad ->
            val out = run(JSONObject().put("prep_minutes", 10).put("travel_minutes", bad))
            assertTrue("$bad must be rejected", out.startsWith("Not changed:"))
            assertEquals("$bad must not save the valid field beside it", 20, store.prepMinutes())
            assertEquals("$bad must not change travel", 25, store.travelMinutes())
        }
        assertEquals("the exact error message is stable", "Not changed: prep_minutes and travel_minutes must be between 0 and 240.", run(JSONObject().put("prep_minutes", "x")))
    }

    @Test fun aPerEventOverrideSurvives() {
        run(JSONObject().put("prep_minutes", 0))
        assertEquals(45, store.prepMinutesFor(7))
        assertEquals(0, store.prepMinutes())
    }
}
