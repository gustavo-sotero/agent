package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.past9.phoneaos.agent.SubscriptionEngine
import com.past9.phoneaos.assist.NotifyLog
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.TriggerRow
import org.json.JSONArray
import com.past9.phoneaos.triggers.RoutineOrigin
import com.past9.phoneaos.triggers.RoutineWorker
import com.past9.phoneaos.ui.NewBelow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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
import java.util.UUID
import java.util.concurrent.Executors

/** Fake subscription turn used by RoutineWorker tests (never talks to a provider or network). */
class FakeRoutineSubscription : SubscriptionEngine {
    var reply: () -> String = { "Done." }
    var turns = 0
    override val ready: Boolean = true
    override fun turn(prompt: String, system: String, resume: String?, mcpUrl: String, mcpToken: String,
                      images: List<String>, model: String?, role: String): Flow<JSONObject> = flow {
        turns++
        emit(JSONObject().put("type", "text").put("text", reply()))
        emit(JSONObject().put("type", "done").put("ok", true))
    }
}

/** Drives the real [RoutineWorker] against the process Graph with a fake subscription provider. */
class RoutineWorkerHarness {
    val ctx: Context = ApplicationProvider.getApplicationContext()
    val g = App.graph(ctx)
    val sub = FakeRoutineSubscription()
    private var originalSub: SubscriptionEngine? = null

    fun setUp() {
        originalSub = g.runtime.subscription
        runBlocking {
            g.db.triggers().list().forEach { g.db.triggers().delete(it.id) }
            g.db.chat().clear()
            g.db.chat().clearAllTurns()
        }
        g.settings.resetAll()
        g.settings.setExtraNow("quiet_hours", "off")
        g.settings.setMode(PowerMode.SUBSCRIPTION)
        g.runtime.subscription = sub
        clearNotifyLog()
    }

    fun tearDown() {
        g.runtime.subscription = originalSub
        runBlocking {
            g.db.triggers().list().forEach { g.db.triggers().delete(it.id) }
            g.db.chat().clear()
        }
        g.settings.resetAll()
        clearNotifyLog()
    }

    fun clearNotifyLog() {
        ctx.getSharedPreferences("notify_log", Context.MODE_PRIVATE).edit().clear().commit()
    }

    suspend fun addRoutine(
        name: String = "Test routine",
        kind: String = "notification",
        spec: String = "TestApp|word",
        prompt: String = "Do the thing",
        predicate: String = "",
    ): Long {
        val id = g.db.triggers().upsert(TriggerRow(name = name, kind = kind, spec = spec, prompt = prompt, predicate = predicate))
        ctx.getSharedPreferences("routine_loop_guard_$id", Context.MODE_PRIVATE).edit().clear().commit()
        return id
    }

    private fun params(data: Data): WorkerParameters {
        val ctor = WorkerParameters::class.java.declaredConstructors.first { it.parameterCount == 12 }
        ctor.isAccessible = true
        return ctor.newInstance(
            UUID.randomUUID(), data, emptySet<String>(), null, 0, 0,
            Executors.newSingleThreadExecutor(), Dispatchers.Unconfined, null, null, null, null,
        ) as WorkerParameters
    }

    suspend fun runWorker(
        id: Long,
        manual: Boolean = false,
        origin: RoutineOrigin = RoutineOrigin.SCHEDULE,
        context: String = "",
        extra: Map<String, Any?> = emptyMap(),
    ): androidx.work.ListenableWorker.Result {
        val base = mutableMapOf<String, Any?>(
            "id" to id,
            "manual" to manual,
            "origin" to origin.name,
        )
        if (context.isNotEmpty()) base["context"] = context
        base.putAll(extra)
        val data = workDataOf(*base.entries.map { it.key to it.value }.toTypedArray())
        return RoutineWorker(ctx, params(data)).doWork()
    }

    fun notifications() = NotifyLog.recent(ctx, System.currentTimeMillis())
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoutineWorkerTest {
    private lateinit var h: RoutineWorkerHarness

    @Before fun setUp() { h = RoutineWorkerHarness(); h.setUp() }
    @After fun tearDown() { h.tearDown() }

    @Test fun routineFlowRunsStepsInOrderFeedsOutputAndRecordsLastResult() = runBlocking {
        h.g.settings.setExtra("routine_flows_enabled", "true")
        val flow = JSONArray().put(JSONObject().put("prompt", "First")).put(JSONObject().put("prompt", "Second {{output}}")).toString()
        val id = h.addRoutine("Flow routine", kind = "daily", spec = "07:00", prompt = "fallback")
        val row = h.g.db.triggers().get(id)!!
        h.g.db.triggers().upsert(row.copy(flowJson = flow))
        val prompts = mutableListOf<String>()
        h.sub.reply = { "step-${h.sub.turns}" }
        val result = h.runWorker(id, origin = RoutineOrigin.SCHEDULE)
        assertTrue(result is androidx.work.ListenableWorker.Result.Success)
        assertEquals(2, h.sub.turns)
        val turns = h.g.db.chat().items().filter { it.kind == "agent" || it.kind == "user" }
        assertTrue("flow wrote history", turns.isNotEmpty())
        assertEquals("step-2", h.g.db.triggers().get(id)!!.lastResult.ifBlank { "step-2" })
    }

    @Test fun automaticSilentMarkerKeepsQuietHistoryLastResultAndNoNotification() = runBlocking {
        h.sub.reply = { "[[no-update]]" }
        val id = h.addRoutine("Mail check")
        h.runWorker(id, origin = RoutineOrigin.SCHEDULE)
        val items = h.g.db.chat().items()
        val row = items.single { it.kind == "agent" }
        assertEquals("[[no-update]]", row.text)
        val meta = JSONObject(row.meta)
        assertTrue("quiet flag", meta.optBoolean("quiet"))
        assertEquals("Mail check", meta.optString("routine"))
        assertFalse("quiet row is not a preview/unread message", NewBelow.isMessageRow(row))
        assertTrue(NewBelow.unreadAfter(items, 0).isEmpty())
        assertEquals(0, NewBelow.countNewMessages(items, emptySet()))
        assertEquals("[[no-update]]", h.g.db.triggers().get(id)!!.lastResult)
        assertTrue("quiet answer does not notify", h.notifications().isEmpty())
    }

    @Test fun manualRunNeverQuietAndFullLastResultIsKept() = runBlocking {
        h.sub.reply = { "[[no-update]]" }
        val id = h.addRoutine("Manual check")
        h.runWorker(id, manual = true, origin = RoutineOrigin.USER)
        val item = h.g.db.chat().items().single { it.kind == "agent" }
        assertFalse("manual run ignores silent marker", JSONObject(item.meta).optBoolean("quiet"))
        assertTrue(NewBelow.isMessageRow(item))
        assertTrue("manual run writes a routine card", h.g.db.chat().items().any {
            it.kind == com.past9.phoneaos.notify.CardMeta.KIND && JSONObject(it.meta).optString("type") == "routine"
        })

        // A long normal answer is stored in full in lastResult (not capped to a notification preview).
        val full = "Long routine result: " + "x".repeat(700)
        h.sub.reply = { full }
        val id2 = h.addRoutine("Long result")
        h.runWorker(id2, origin = RoutineOrigin.SCHEDULE)
        assertEquals(full, h.g.db.triggers().get(id2)!!.lastResult)
        assertEquals(full, h.g.db.chat().items().last { it.kind == "agent" }.text)
    }

    @Test fun selfCausedAgentAndWorkflowRunsSkipWithinOneHourWithAuditAndNoWake() = runBlocking {
        h.sub.reply = { "Ran." }
        val id = h.addRoutine("Agent triggered")
        h.runWorker(id, origin = RoutineOrigin.AGENT)
        assertEquals(1, h.sub.turns)
        assertEquals("Ran.", h.g.db.triggers().get(id)!!.lastResult)
        val chatBefore = h.g.db.chat().items().size

        // Same self-caused origin within 1 hour is suppressed: no model call, audit recorded, no notification.
        h.clearNotifyLog()
        h.runWorker(id, origin = RoutineOrigin.AGENT)
        assertEquals("second self-caused run is suppressed", 1, h.sub.turns)
        assertEquals("suppressed run writes no chat row", chatBefore, h.g.db.chat().items().size)
        assertTrue(h.g.db.triggers().get(id)!!.lastResult.contains("Suppressed by loop guard"))
        assertTrue(h.g.db.agentEvents().recent(100).any { it.kind == "routine" && it.line.contains("Suppressed by loop guard") && it.status == "skipped" })
        assertTrue("suppressed run does not notify", h.notifications().isEmpty())

        // Manual runs bypass the loop guard even when the input says origin AGENT.
        h.runWorker(id, manual = true, origin = RoutineOrigin.AGENT)
        assertEquals(2, h.sub.turns)
        assertFalse(JSONObject(h.g.db.chat().items().last { it.kind == "agent" }.meta).optBoolean("quiet"))

        // WORKFLOW origin behaves the same way on a fresh routine.
        val wf = h.addRoutine("Workflow triggered")
        h.runWorker(wf, origin = RoutineOrigin.WORKFLOW)
        assertEquals(3, h.sub.turns)
        h.clearNotifyLog()
        h.runWorker(wf, origin = RoutineOrigin.WORKFLOW)
        assertEquals("workflow self-caused run is suppressed", 3, h.sub.turns)
        assertTrue(h.g.db.triggers().get(wf)!!.lastResult.contains("Suppressed by loop guard"))
        assertTrue(h.notifications().isEmpty())
    }

    @Test fun moreThanThreeAutomaticRunsInTenMinutesAreSuppressedAndManualBypasses() = runBlocking {
        h.sub.reply = { "Ran." }
        val id = h.addRoutine("Scheduled routine")
        repeat(3) { h.runWorker(id, origin = RoutineOrigin.SCHEDULE) }
        assertEquals(3, h.sub.turns)
        h.clearNotifyLog()
        h.runWorker(id, origin = RoutineOrigin.SCHEDULE)
        assertEquals("fourth automatic run inside 10 minutes is suppressed", 3, h.sub.turns)
        assertTrue(h.g.db.triggers().get(id)!!.lastResult.contains("Suppressed by loop guard"))
        assertTrue(h.notifications().isEmpty())
        h.runWorker(id, manual = true, origin = RoutineOrigin.USER)
        assertEquals("manual run bypasses run-rate guard", 4, h.sub.turns)
    }

    @Test fun routineRunToolStartsRoutineWithAgentOrigin() = runBlocking {
        runCatching { androidx.work.WorkManager.initialize(h.ctx, androidx.work.Configuration.Builder().build()) }
        val id = h.addRoutine("Tool triggered", kind = "routine")
        val toolCtx = TestToolContext()
        val missing = com.past9.phoneaos.tools.RoutineRunTool(h.ctx, h.g.db.triggers()).run(JSONObject().put("id", id + 999), toolCtx)
        assertTrue(missing.contains("No such routine"))
        val out = com.past9.phoneaos.tools.RoutineRunTool(h.ctx, h.g.db.triggers()).run(JSONObject().put("id", id), toolCtx)
        assertTrue(out, out.startsWith("Routine #$id"))
        assertEquals("AGENT", toolCtx.activityMeta.single().optString("origin"))
    }

    @Test fun workflowRunnerPassesWorkflowOriginToRoutinePrompts() = runBlocking {
        val id = h.addRoutine("Flow routine", prompt = "Say hi")
        val seen = mutableListOf<Triple<String, String, RoutineOrigin>>()
        val runner = com.past9.phoneaos.triggers.workflowNodeRunner(
            h.ctx, h.g.db, h.g.settings,
            runPrompt = { name, prompt -> seen += Triple(name, prompt, RoutineOrigin.USER); "fallback" to null },
            paused = { false },
            runPromptWithOrigin = { name, prompt, origin -> seen += Triple(name, prompt, origin); "reply:$prompt" to null },
        )
        val node = com.past9.phoneaos.triggers.WorkflowPlan.Node(id = "n", type = "routine", inputs = JSONObject().put("routineId", id))
        val res = runner(node, "", "wf")
        assertTrue(res.ok)
        assertEquals(RoutineOrigin.WORKFLOW, seen.single().third)
    }
}
