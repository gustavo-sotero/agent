package com.past9.phoneaos

import com.past9.phoneaos.agent.AgentLoop
import com.past9.phoneaos.agent.Block
import com.past9.phoneaos.agent.Completion
import com.past9.phoneaos.agent.LlmProvider
import com.past9.phoneaos.agent.Msg
import com.past9.phoneaos.agent.Role
import com.past9.phoneaos.agent.Stall
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.TurnStalled
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Robolectric: the loop logs a watchdog trip through android.util.Log. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentLoopWatchdogTest {
    private class Silent : LlmProvider {
        override val name = "silent"
        override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion = awaitCancellation()
    }

    private class Delayed(private val ms: Long) : LlmProvider {
        override val name = "delayed"
        override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion {
            delay(ms); return Completion(Msg(Role.ASSISTANT, listOf(com.past9.phoneaos.agent.Block.Text("done"))), "end_turn")
        }
    }

    /** A slow but healthy turn: each step takes a minute, under the 4 min stall, for 25 steps. */
    private class Busy(private val steps: Int, private val perStepMs: Long) : LlmProvider {
        override val name = "busy"
        var calls = 0
        override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion {
            calls++
            delay(perStepMs)
            return if (calls <= steps) Completion(call("echo", org.json.JSONObject().put("n", calls), id = "c$calls"), "tool_use")
            else Completion(Msg(Role.ASSISTANT, listOf(Block.Text("done"))), "end_turn")
        }
    }

    private class Echo(private val hits: MutableList<Int>) : Tool {
        override val spec = ToolSpec("echo", "Echo the step back", org.json.JSONObject().put("type", "object"))
        override suspend fun run(input: org.json.JSONObject, ctx: ToolContext): String {
            hits += input.optInt("n"); return "ok"
        }
    }

    @Test fun `a silent provider ends the turn`() = runTest {
        val loop = AgentLoop(Silent(), "m", emptyList(), stallMs = 4 * 60_000, ceilingMs = 45 * 60_000) { testScheduler.currentTime }
        var caught: Throwable? = null
        try { loop.run("sys", mutableListOf(Msg.user("hi")), quiet) } catch (e: Throwable) { caught = e }
        assertTrue(caught is TurnStalled)
        assertEquals(Stall.NO_PROGRESS, (caught as TurnStalled).stall)
    }

    @Test fun `six identical tool calls stop before the sixth`() = runTest {
        val replies = (1..6).map { call("missing_tool", org.json.JSONObject()) }
        val p = ScriptedProvider(*replies.toTypedArray())
        val loop = AgentLoop(p, "m", emptyList(), stallMs = 60 * 60_000, ceilingMs = 90 * 60_000, repeatLimit = 6) { testScheduler.currentTime }
        var caught: Throwable? = null
        try { loop.run("sys", mutableListOf(Msg.user("hi")), quiet) } catch (e: Throwable) { caught = e }
        assertTrue(caught is TurnStalled)
        assertEquals(Stall.REPEATED, (caught as TurnStalled).stall)
    }

    @Test fun `a question on screen pauses the clock`() = runTest {
        val waiting = object : ToolContext by quiet { override val waitingForUser = true }
        val loop = AgentLoop(Delayed(10 * 60_000), "m", emptyList(), stallMs = 4 * 60_000, ceilingMs = 45 * 60_000) { testScheduler.currentTime }
        val out = loop.run("sys", mutableListOf(Msg.user("hi")), waiting)
        assertEquals("done", out)
    }

    @Test fun `a long turn that keeps making progress is not cancelled`() = runTest {
        val hits = mutableListOf<Int>()
        val loop = AgentLoop(Busy(25, 60_000), "m", listOf(Echo(hits)), stallMs = 4 * 60_000, ceilingMs = 45 * 60_000) { testScheduler.currentTime }
        val out = loop.run("sys", mutableListOf(Msg.user("hi")), quiet)
        assertEquals("done", out)
        assertEquals(25, hits.size)
    }
}
