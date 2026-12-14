package com.past9.phoneaos

import android.app.AlarmManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.focus.FocusPlan
import com.past9.phoneaos.tools.FocusExtendTool
import com.past9.phoneaos.tools.FocusStartTool
import com.past9.phoneaos.tools.FocusStatusTool
import com.past9.phoneaos.tools.FocusStopTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** The three focus tools answer with the machine's own words. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FocusToolsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db
    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        runBlocking {
            db.focus().running()?.let { db.focus().update(it.copy(state = "abandoned", endedAt = System.currentTimeMillis(), pausedAt = null)) }
        }
    }

    @Test fun aStaleRowIsExpiredInsteadOfReportedAsRunning() = runBlocking {
        val old = db.focus().insert(FocusPlan.start("antigo", 25, System.currentTimeMillis() - 26 * 60_000L))
        val status = JSONObject(FocusStatusTool(ctx).run(JSONObject(), toolCtx))
        assertEquals("idle", status.getString("state"))
        assertEquals("done", db.focus().session(old)!!.state)
    }

    @Test fun startThenStatusThenStop() = runBlocking {
        val started = JSONObject(FocusStartTool(ctx).run(JSONObject().put("label", "estudo").put("minutes", 25), toolCtx))
        val id = started.getLong("id")
        assertEquals(25, started.getInt("planned_min"))
        assertEquals(id, db.focus().running()!!.id)

        val running = JSONObject(FocusStatusTool(ctx).run(JSONObject(), toolCtx))
        assertEquals("running", running.getString("state"))
        assertEquals("estudo", running.getString("label"))

        val stopped = JSONObject(FocusStopTool(ctx).run(JSONObject().put("outcome", "advanced"), toolCtx))
        assertEquals(true, stopped.getBoolean("ok"))
        assertEquals("done", db.focus().session(id)!!.state)
        assertEquals("advanced", db.focus().session(id)!!.outcome)

        val idle = JSONObject(FocusStatusTool(ctx).run(JSONObject(), toolCtx))
        assertEquals("idle", idle.getString("state"))
    }

    @Test fun aSecondStartIsRefused() = runBlocking {
        FocusStartTool(ctx).run(JSONObject().put("label", "estudo").put("minutes", 25), toolCtx)
        val again = JSONObject(FocusStartTool(ctx).run(JSONObject().put("label", "outra").put("minutes", 50), toolCtx))
        assertEquals("A session is already running.", again.getString("error"))
    }

    @Test fun stopWithoutAnOutcomeIsAbandoned() = runBlocking {
        FocusStartTool(ctx).run(JSONObject().put("label", "estudo").put("minutes", 25), toolCtx)
        val stopped = JSONObject(FocusStopTool(ctx).run(JSONObject(), toolCtx))
        assertEquals("abandoned", stopped.getString("outcome"))
        assertEquals("abandoned", db.focus().running()?.state ?: "abandoned")
    }

    @Test fun aBadOutcomeIsRefused() = runBlocking {
        FocusStartTool(ctx).run(JSONObject().put("label", "estudo").put("minutes", 25), toolCtx)
        val bad = JSONObject(FocusStopTool(ctx).run(JSONObject().put("outcome", "done"), toolCtx))
        assertEquals("outcome is advanced, stuck or partial.", bad.getString("error"))
        assertEquals("running", db.focus().running()!!.state)
    }

    @Test fun startClampsTheSize() = runBlocking {
        val started = JSONObject(FocusStartTool(ctx).run(JSONObject().put("label", "estudo").put("minutes", 999), toolCtx))
        assertEquals(FocusPlan.MAX_MINUTES, started.getInt("planned_min"))
    }

    /** D3: the model can grow a block by five, and is told when 120 leaves no room. */
    @Test fun extendAddsFiveAndStopsAtTheCeiling() = runBlocking {
        FocusStartTool(ctx).run(JSONObject().put("label", "estudo").put("minutes", 25), toolCtx)
        val one = JSONObject(FocusExtendTool(ctx).run(JSONObject(), toolCtx))
        assertEquals(true, one.getBoolean("ok"))
        assertEquals(30, one.getInt("planned_min"))
        // A 120-minute block has no +5 left: the tool says so instead of a silent no-op.
        db.focus().running()?.let { db.focus().update(it.copy(state = "abandoned", endedAt = 1, pausedAt = null)) }
        FocusStartTool(ctx).run(JSONObject().put("label", "longo").put("minutes", 120), toolCtx)
        val ceiling = JSONObject(FocusExtendTool(ctx).run(JSONObject(), toolCtx))
        assertEquals(true, ceiling.getBoolean("at_ceiling"))
        assertEquals(120, db.focus().running()!!.plannedMin)
    }
}

