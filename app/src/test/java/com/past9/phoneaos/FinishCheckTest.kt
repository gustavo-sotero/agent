package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentLoop
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.Block
import com.past9.phoneaos.agent.Completion
import com.past9.phoneaos.agent.FinishCheck
import com.past9.phoneaos.agent.FinishCheckHook
import com.past9.phoneaos.agent.LlmProvider
import com.past9.phoneaos.agent.Msg
import com.past9.phoneaos.agent.ProviderException
import com.past9.phoneaos.agent.Role
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.policy.PolicyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentLinkedQueue

/** Optional finish check: pure verdict/timeout rules, AgentLoop bound, settings gate, routing, pause and max steps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FinishCheckTest {
    private class Echo(private val hits: MutableList<JSONObject>) : Tool {
        override val spec = ToolSpec("echo", "Echo the step back", JSONObject().put("type", "object"))
        override suspend fun run(input: JSONObject, ctx: ToolContext): String { hits += input; return "ok" }
    }

    /** Fake provider for runtime wiring: main replies from its queue, finish checks only when system matches the checker. */
    private class FinishFake(vararg replies: Msg) : LlmProvider {
        override val name = "finish-fake"
        val mainQueue = ConcurrentLinkedQueue(replies.toList())
        val checkCalls = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val mainSeen = java.util.Collections.synchronizedList(mutableListOf<List<Msg>>())
        val toolLists = java.util.Collections.synchronizedList(mutableListOf<List<String>>())
        @Volatile var checkReply = "done"
        @Volatile var checkDelayMs = 0L
        @Volatile var checkThrows = false
        @Volatile var checkNeverEnds = false
        override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion {
            if (system == FinishCheck.CHECK_SYSTEM) {
                checkCalls += system to model
                if (checkNeverEnds) kotlinx.coroutines.awaitCancellation()
                if (checkDelayMs > 0) delay(checkDelayMs)
                if (checkThrows) throw ProviderException("boom")
                return Completion(Msg(Role.ASSISTANT, listOf(Block.Text(checkReply))), "end_turn")
            }
            mainSeen += messages.toList()
            toolLists += tools.map { it.name }
            return Completion(mainQueue.poll() ?: Msg(Role.ASSISTANT, listOf(Block.Text("(done)"))), "end_turn")
        }
    }

    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private val phone = FakePhone()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before fun setUp() {
        db = AppDb.inMemory(ctx); settings = SettingsStore(ctx); settings.resetAll()
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
    }

    private fun runtime(p: FinishFake) = AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), phone, { p })

    // ---- pure rules ----

    @Test fun verdictsAreValidatedConservatively() {
        FinishCheck.VERDICTS.forEach { assertEquals(it, FinishCheck.verdict("  $it\nbecause")) }
        assertEquals("done", FinishCheck.verdict("maybe"))
        assertEquals("done", FinishCheck.verdict(""))
        assertEquals("done", FinishCheck.verdict(null))
        assertTrue(FinishCheck.enabled(true, routine = false, toolCalls = 7))
        assertFalse(FinishCheck.enabled(true, routine = false, toolCalls = 6))
        assertTrue(FinishCheck.enabled(true, routine = true, toolCalls = 0))
        assertFalse(FinishCheck.enabled(false, routine = true, toolCalls = 50))
        assertNotNull(FinishCheck.continuePrompt("continue", 1))
        assertNull(FinishCheck.continuePrompt("continue", 0))
        listOf("done", "user", "blocked", "waiting").forEach { assertNull(FinishCheck.continuePrompt(it, 5)) }
    }

    @Test fun instructionWindowIsBoundedToSixRecentSteps() {
        val recent = (1..12).map { "step $it" }
        val text = FinishCheck.instruction(recent)
        assertTrue(text.contains("step 12"))
        assertTrue(text.contains("step 7"))
        assertFalse(text.contains("- step 6"))
        assertTrue(FinishCheck.recentSteps(listOf(Msg.user("u"), Msg(Role.ASSISTANT, listOf(Block.Text("said"))))).any { it.contains("said") })
    }

    @Test fun askIsOneCallAndTimeoutOrParseFailureIsNoOp() = runBlocking {
        val p = FinishFake()
        p.checkNeverEnds = true
        assertEquals("done", FinishCheck.ask(p, "cheap", listOf("step"), timeoutMs = 40))
        assertEquals("timeout makes exactly one call, no retry", 1, p.checkCalls.size)

        val slow = FinishFake(); slow.checkReply = "done"; slow.checkDelayMs = 200
        assertEquals("done", FinishCheck.ask(slow, "cheap", listOf("step"), timeoutMs = 30))
        assertEquals(1, slow.checkCalls.size)

        val bad = FinishFake(); bad.checkReply = "not a verdict"
        assertEquals("done", FinishCheck.ask(bad, "cheap", listOf("step")))
        assertEquals(1, bad.checkCalls.size)

        val throws = FinishFake(); throws.checkThrows = true
        assertEquals("done", FinishCheck.ask(throws, "cheap", listOf("step")))
        assertEquals(1, throws.checkCalls.size)

        val cont = FinishFake(); cont.checkReply = "Continue.\nmore work"
        assertEquals("continue", FinishCheck.ask(cont, "cheap-model", listOf("step")))
        assertEquals("cheap-model", cont.checkCalls.single().second)
    }

    // ---- AgentLoop bound ----

    @Test fun loopContinuesOnlyOnceWhenTheCheckSaysContinueAndStepsRemain() = runBlocking {
        val hits = mutableListOf<JSONObject>()
        val replies = (1..7).map { call("echo", JSONObject().put("n", it), id = "c$it") } + say("almost done") + say("finished after check")
        val p = ScriptedProvider(*replies.toTypedArray())
        var checks = 0
        var seenToolCalls = -1
        val hook = FinishCheckHook { _, toolCalls, stepsLeft ->
            checks++; seenToolCalls = toolCalls
            assertTrue(stepsLeft > 0)
            "continue"
        }
        val history = mutableListOf(Msg.user("do the job"))
        val out = AgentLoop(p, "m", listOf(Echo(hits)), maxSteps = 10, finishCheck = hook).run("sys", history, quiet)
        assertEquals("finished after check", out)
        assertEquals("check runs once even after continuation", 1, checks)
        assertEquals(7, seenToolCalls)
        assertEquals(7, hits.size)
        assertTrue(history.any { it.role == Role.USER && it.text.contains("Finish check: the task is not finished yet") })
        // The continuation keeps the same tool list: nothing is approved or bypassed by the check.
        assertTrue(hits.all { it.optInt("n") in 1..7 })
    }

    @Test fun disabledOrShortTurnsAndGarbageVerdictsDoNotContinue() = runBlocking {
        val replies = (1..6).map { call("echo", JSONObject().put("n", it), id = "c$it") } + say("six calls done")
        val p = ScriptedProvider(*replies.toTypedArray())
        var checkCalls = 0
        val hook = FinishCheckHook { _, toolCalls, _ -> checkCalls++; FinishCheck.verdict("garbage") }
        val out = AgentLoop(p, "m", listOf(Echo(mutableListOf())), maxSteps = 20, finishCheck = hook).run("sys", mutableListOf(Msg.user("x")), quiet)
        assertEquals("six calls done", out)
        assertEquals(1, checkCalls)
        // The loop did not make an extra model call for a non-continue verdict.
        assertEquals(7, p.seen.size)

        val p2 = ScriptedProvider(say("done"), say("should not be reached"))
        val out2 = AgentLoop(p2, "m", emptyList(), maxSteps = 20, finishCheck = { _, _, _ -> "garbage" }).run("sys", mutableListOf(Msg.user("x")), quiet)
        assertEquals("done", out2)
        assertEquals(1, p2.seen.size)
    }

    @Test fun maxStepsAndWaitingForUserSkipTheCheck() = runBlocking {
        var checks = 0
        val hook = FinishCheckHook { _, _, _ -> checks++; "continue" }
        val p = ScriptedProvider(say("partial"))
        val out = AgentLoop(p, "m", emptyList(), maxSteps = 1, finishCheck = hook).run("sys", mutableListOf(Msg.user("x")), quiet)
        assertEquals("partial", out)
        assertEquals("no check when no steps remain", 0, checks)

        val waiting = object : ToolContext by quiet { override val waitingForUser = true }
        val p2 = ScriptedProvider(say("waiting"))
        val out2 = AgentLoop(p2, "m", emptyList(), maxSteps = 5, finishCheck = hook).run("sys", mutableListOf(Msg.user("x")), waiting)
        assertEquals("waiting", out2)
        assertEquals("no check while waiting for the user", 0, checks)
    }

    // ---- AgentRuntime wiring ----

    @Test fun finishCheckIsOffByDefault() = runBlocking {
        val p = FinishFake(say("routine done"))
        val rt = runtime(p)
        val out = rt.runBackground("Nightly", "Do the job")
        assertEquals("routine done", out)
        assertTrue("default off makes no check call", p.checkCalls.isEmpty())
    }

    @Test fun routineEnabledUsesCheapModelAndInjectsBoundedContinuation() = runBlocking {
        settings.setExtra("finish_check", "true")
        settings.setHelperModel("cheap-model")
        val p = FinishFake(say("routine first"), say("routine finished"))
        p.checkReply = "continue"
        val rt = runtime(p)
        val out = rt.runBackground("Nightly", "Do the job")
        assertEquals("routine finished", out)
        assertEquals(1, p.checkCalls.size)
        assertEquals("cheap-model", p.checkCalls.single().second)
        assertTrue(p.mainSeen.last().any { it.role == Role.USER && it.text.contains("Finish check: the task is not finished yet") })
    }

    @Test fun mainLongTurnChecksOnlyAboveSixToolCalls() = runBlocking {
        settings.setExtra("finish_check", "true")
        val p = FinishFake(
            *(1..7).map { call("now", JSONObject().put("n", it), id = "n$it") }.toTypedArray(),
            say("working"), say("finished after check"),
        )
        p.checkReply = "continue"
        val rt = runtime(p)
        rt.send("long job")
        withTimeout(15_000) { rt.awaitIdle() }
        assertEquals(1, p.checkCalls.size)
        assertTrue(p.mainSeen.last().any { it.role == Role.USER && it.text.contains("Finish check:") })
        val agents = db.chat().all().first().filter { it.kind == "agent" }.map { it.text }
        assertTrue(agents.any { it.contains("finished after check") })
    }

    @Test fun pausedScopeMakesNoCheckCallAndNeverBypassesPause() = runBlocking {
        settings.setExtra("finish_check", "true")
        val store = PolicyStore(settings)
        store.pause("global")
        val p = FinishFake(say("routine while paused"))
        p.checkReply = "continue"
        val rt = runtime(p)
        val out = rt.runBackground("Nightly", "Do the job")
        assertTrue("global kill switch refuses before the model: $out", out.contains("kill_switch") && out.contains("paused"))
        assertTrue("paused global skips the model", p.mainSeen.isEmpty())
        assertTrue("paused global skips the finish check", p.checkCalls.isEmpty())

        store.resume("global")
        val p2 = FinishFake(say("routine first"), say("routine second"))
        p2.checkReply = "continue"
        val out2 = runtime(p2).runBackground("Nightly", "Do the job")
        assertEquals("routine second", out2)
        assertEquals(1, p2.checkCalls.size)
    }

    @Test fun subscriptionRoutineRunsFinishCheckAndContinuesAtMostOnce() = runBlocking {
        settings.setMode(PowerMode.SUBSCRIPTION)
        settings.setExtra("finish_check", "true")
        val p = FinishFake()
        val rt = runtime(p)
        var turns = 0
        var checks = 0
        rt.subscription = object : com.past9.phoneaos.agent.SubscriptionEngine {
            override val ready = true
            override fun turn(prompt: String, system: String, resume: String?, mcpUrl: String, mcpToken: String,
                              images: List<String>, model: String?, role: String) = flow {
                turns++
                emit(org.json.JSONObject().put("type", "session").put("id", "sub-1"))
                emit(org.json.JSONObject().put("type", "text").put("text", if (turns == 1) "routine first" else "routine finished"))
                emit(org.json.JSONObject().put("type", "done").put("ok", true))
            }
            override suspend fun oneShot(system: String, prompt: String, model: String?): String {
                checks++
                assertTrue(system.contains("finish checker"))
                return "continue"
            }
        }
        val out = rt.runBackground("Nightly", "Do the job")
        assertEquals("routine finished", out)
        assertEquals(1, checks)
        assertEquals(2, turns)
        assertTrue("API-key finish checker is not called in subscription mode", p.checkCalls.isEmpty())
        rt.mcp.stop()
    }

    @Test fun subscriptionChatRunsFinishCheckOnlyForLongTurnsAndContinuesAtMostOnce() = runBlocking {
        settings.setMode(PowerMode.SUBSCRIPTION)
        settings.setExtra("finish_check", "true")
        val p = FinishFake()
        val rt = runtime(p)
        var turns = 0
        var checks = 0
        rt.subscription = object : com.past9.phoneaos.agent.SubscriptionEngine {
            override val ready = true
            override fun turn(prompt: String, system: String, resume: String?, mcpUrl: String, mcpToken: String,
                              images: List<String>, model: String?, role: String) = flow {
                turns++
                repeat(7) { i -> emit(org.json.JSONObject().put("type", "tool").put("name", "now").put("detail", "step $i")) }
                emit(org.json.JSONObject().put("type", "text").put("text", if (turns == 1) "working" else "finished after check"))
                emit(org.json.JSONObject().put("type", "done").put("ok", true))
            }
            override suspend fun oneShot(system: String, prompt: String, model: String?): String { checks++; return "continue" }
        }
        rt.send("long job")
        withTimeout(15_000) { rt.awaitIdle() }
        assertEquals(1, checks)
        assertEquals(2, turns)
        assertTrue(p.checkCalls.isEmpty())
        val agents = db.chat().all().first().filter { it.kind == "agent" }.map { it.text }
        assertTrue(agents.any { it.contains("finished after check") })
        rt.mcp.stop()
    }

    @Test fun routinePauseAlsoSkipsTheCheck() = runBlocking {
        settings.setExtra("finish_check", "true")
        val trigger = com.past9.phoneaos.data.TriggerRow(id = 42, name = "Nightly", kind = "routine", spec = "", prompt = "do it")
        PolicyStore(settings).pause("routine", "42")
        val p = FinishFake(say("routine while its pause is on"))
        p.checkReply = "continue"
        val out = runtime(p).runBackground("Nightly", "Do the job", routine = trigger)
        assertTrue("routine kill switch refuses before the model: $out", out.contains("kill_switch") && out.contains("paused"))
        assertTrue("paused routine skips the model", p.mainSeen.isEmpty())
        assertTrue(p.checkCalls.isEmpty())
    }
}
