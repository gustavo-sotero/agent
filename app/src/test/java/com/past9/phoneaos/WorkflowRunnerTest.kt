package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.triggers.WorkflowPlan
import com.past9.phoneaos.triggers.Watchers
import com.past9.phoneaos.triggers.workflowNodeRunner
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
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
class WorkflowRunnerTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private val prompts = mutableListOf<Pair<String, String>>()

    @Before fun setUp() {
        db = AppDb.inMemory(ctx)
        settings = SettingsStore(ctx).also { it.resetAll() }
        prompts.clear()
    }

    @After fun tearDown() = db.close()

    private fun runner(
        paused: () -> Boolean = { false },
        reply: suspend (String, String) -> Pair<String, String?> = { _, p -> "reply:${p.length}" to null },
    ) = workflowNodeRunner(ctx, db, settings, { name, prompt ->
        prompts += name to prompt
        reply(name, prompt)
    }, paused)

    private fun node(type: String, inputs: JSONObject = JSONObject(), id: String = "n") =
        WorkflowPlan.Node(id = id, type = type, inputs = inputs)

    @Test fun pausedAgentRefusesEveryNodeBeforeRunningAnything() = runBlocking {
        val result = runner(paused = { true })(node("prompt", JSONObject().put("prompt", "hi")), "hi", "wf")
        assertFalse(result.ok)
        assertEquals("kill_switch: the agent is paused.", result.error)
        assertFalse(result.retryable)
        assertTrue(prompts.isEmpty())
    }

    @Test fun promptNodeRunsInjectedPromptAndPropagatesErrorsAsRetryable() = runBlocking {
        val ok = runner()(node("prompt", JSONObject().put("prompt", "Do a")), "Do a", "wf")
        assertTrue(ok.ok)
        assertEquals("reply:4", ok.output)
        assertEquals("Workflow wf: n" to "Do a", prompts.single())

        val failed = runner(reply = { _, _ -> "" to "provider offline" })(node("prompt"), "Do a", "wf")
        assertFalse(failed.ok)
        assertEquals("provider offline", failed.error)
        assertTrue(failed.retryable)
    }

    @Test fun routineNodeHandlesMissingPausedSimpleAndFlowRoutines() = runBlocking {
        val missing = runner()(node("routine", JSONObject().put("routineId", 999)), "", "wf")
        assertFalse(missing.ok)
        assertEquals("routine_not_found", missing.error)
        assertFalse(missing.retryable)

        val simpleId = db.triggers().upsert(TriggerRow(name = "Daily", kind = "interval", spec = "60", prompt = "Say hi"))
        val simple = runner()(node("routine", JSONObject().put("routineId", simpleId)), "", "wf")
        assertTrue(simple.ok)
        assertEquals("reply:6", simple.output)
        assertTrue(prompts.last().second.contains("Say hi"))

        // Routine paused by name or id is refused before its prompt runs.
        PolicyStore(settings).pause("routine", "Daily")
        prompts.clear()
        val pausedByName = runner()(node("routine", JSONObject().put("routineId", simpleId)), "", "wf")
        assertFalse(pausedByName.ok)
        assertEquals("kill_switch: that routine is paused.", pausedByName.error)
        assertFalse(pausedByName.retryable)
        assertTrue(prompts.isEmpty())
        PolicyStore(settings).resume("routine", "Daily")

        settings.setRoutineFlowsEnabled(true)
        val flowJson = JSONArray()
            .put(JSONObject().put("prompt", "Find it"))
            .put(JSONObject().put("prompt", "Use {{output}}"))
            .toString()
        val flowId = db.triggers().upsert(TriggerRow(name = "Flow", kind = "interval", spec = "60", prompt = "fallback", flowJson = flowJson))
        val flow = runner(reply = { _, p -> "out-$p" to null })(node("routine", JSONObject().put("routineId", flowId)), "", "wf")
        assertTrue(flow.ok)
        assertTrue(flow.output.contains("out-Use out-Find it"))
        assertEquals(2, prompts.size)

        settings.setRoutineFlowsEnabled(false)
        prompts.clear()
        val flowOff = runner()(node("routine", JSONObject().put("routineId", flowId)), "", "wf")
        assertTrue(flowOff.ok)
        assertEquals(1, prompts.size)
        assertTrue(prompts.single().second.contains("fallback"))
    }

    @Test fun scriptNodeRequiresAnExistingSavedScriptAndUnsupportedNodesFailClosed() = runBlocking {
        val missing = runner()(node("script", JSONObject().put("scriptId", 4242)), "", "wf")
        assertFalse(missing.ok)
        assertEquals("script_not_found", missing.error)
        assertFalse(missing.retryable)

        val rowId = db.triggers().upsert(TriggerRow(name = "Script", kind = "interval", spec = "60", prompt = "x"))
        Watchers.scriptFile(ctx, rowId).delete()
        val noFile = runner()(node("script", JSONObject().put("scriptId", rowId)), "", "wf")
        assertFalse(noFile.ok)
        assertEquals("script_not_found", noFile.error)

        val bogus = runner()(node("shell", JSONObject().put("cmd", "rm -rf /")), "", "wf")
        assertFalse(bogus.ok)
        assertEquals("unsupported node type", bogus.error)
        assertFalse(bogus.retryable)
    }
}
