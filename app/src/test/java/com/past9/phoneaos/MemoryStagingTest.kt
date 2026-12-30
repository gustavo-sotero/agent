package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.Block
import com.past9.phoneaos.agent.Completion
import com.past9.phoneaos.agent.LlmProvider
import com.past9.phoneaos.agent.Msg
import com.past9.phoneaos.agent.Role
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.tools.MemorySaveTool
import com.past9.phoneaos.tools.MemoryUpdateTool
import com.past9.phoneaos.tools.SKILL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A2.5: memory mutations made by agent tools are staged for the turn and only committed on success. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MemoryStagingTest {
    private lateinit var ctx: Context
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = AppDb.inMemory(ctx)
        settings = SettingsStore(ctx); settings.resetAll()
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
        // These tests cover memory staging, not policy prompts: allow tools explicitly so the
        // restrictive empty-policy default does not wait for an approval nobody can answer.
        com.past9.phoneaos.policy.PolicyStore(settings).save("""{"version":1,"rules":[{"id":"test-allow","scope":"global","decision":"allow"}]}""")
    }

    private fun runtime(provider: LlmProvider) =
        AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), { provider })

    private fun memorySave(title: String, body: String) = JSONObject().put("title", title).put("body", body).put("kind", "fact").put("tags", "test")

    @Test fun successfulTurnCommitsMemoryMutationsIncludingRoutinePath() = runBlocking {
        val p = ScriptedProvider(
            call("memory_save", memorySave("Seat preference", "Sam prefers window seats")),
            say("Saved."),
        )
        val out = runtime(p).runBackground("Daily note", "Remember the seat preference")
        assertEquals("Saved.", out)
        val page = db.memory().byTitle("Seat preference")
        assertTrue(page != null && page.body == "Sam prefers window seats")

        // Main turn success commits staged saves/updates too.
        val p2 = ScriptedProvider(
            call("memory_save", memorySave("Coffee", "Flat white")),
            call("memory_save", memorySave("Coffee", "Flat white, no sugar")),
            say("Done."),
        )
        val rt = runtime(p2)
        rt.send("remember coffee"); rt.awaitIdle()
        val coffee = db.memory().byTitle("Coffee")
        assertTrue(coffee != null && coffee.body == "Flat white, no sugar")
    }

    @Test fun failedTurnLeavesNewAndEditedMemoryUnchanged() = runBlocking {
        db.memory().insert(MemoryRow(title = "Keep", body = "original body"))
        val id = db.memory().byTitle("Keep")!!.id
        val failing = object : LlmProvider {
            override val name = "failing"
            var calls = 0
            override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion {
                if (calls++ == 0) {
                    val msg = Msg(Role.ASSISTANT, listOf(
                        Block.ToolCall("c1", "memory_save", memorySave("Should not persist", "transient body")),
                        Block.ToolCall("c2", "memory_update", JSONObject().put("id", id).put("body", "changed body")),
                    ))
                    return Completion(msg, "tool_calls")
                }
                throw IllegalStateException("provider failed after tool calls")
            }
        }
        val rt = runtime(failing)
        rt.send("remember something"); rt.awaitIdle()
        assertNull(db.memory().byTitle("Should not persist"))
        val kept = db.memory().get(id)!!
        assertEquals("original body", kept.body)
        assertEquals(0, kept.revision)
    }

    @Test fun cancelledTurnLeavesMemoryUnchanged() = runBlocking {
        db.memory().insert(MemoryRow(title = "Stable", body = "still here"))
        val id = db.memory().byTitle("Stable")!!.id
        val cancelling = object : LlmProvider {
            override val name = "cancelling"
            var calls = 0
            override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion {
                if (calls++ == 0) return Completion(Msg(Role.ASSISTANT, listOf(
                    Block.ToolCall("c1", "memory_save", memorySave("Cancelled page", "never committed")),
                    Block.ToolCall("c2", "memory_update", JSONObject().put("id", id).put("delete", true)),
                )), "tool_calls")
                throw CancellationException("stopped")
            }
        }
        val rt = runtime(cancelling)
        rt.send("remember then cancel"); rt.awaitIdle()
        assertNull(db.memory().byTitle("Cancelled page"))
        assertTrue(db.memory().get(id) != null)
    }

    @Test fun failedHelperTurnDiscardsItsStagedSkill() = runBlocking {
        val p = ScriptedProvider(
            call("delegate", JSONObject().put("tasks", org.json.JSONArray().put("Save a skill")), "d1"),
            say("Started."),
        )
        p.helperQueue.add(call("skill_save", JSONObject().put("name", "Staged helper skill").put("when", "When testing").put("steps", "Do the thing"), "h1"))
        p.helperReply = { throw IllegalStateException("helper crashed after saving") }
        p.helperDelay = 5
        val rt = runtime(p)
        rt.send("delegate it")
        withTimeout(10_000) {
            while (rt.running.value.isNotEmpty()) delay(20)
            rt.awaitIdle()
        }
        assertTrue("failed helper must not leave its staged skill", db.memory().list().none { it.kind == SKILL && it.title == "Staged helper skill" })
    }

    @Test fun helperSuccessCommitsSkillThroughStaging() = runBlocking {
        val p = ScriptedProvider(
            call("delegate", JSONObject().put("tasks", org.json.JSONArray().put("Save a skill")), "d1"),
            say("Started."),
        )
        p.helperQueue.add(call("skill_save", JSONObject().put("name", "Committed helper skill").put("when", "When testing").put("steps", "Do the thing"), "h1"))
        p.helperDelay = 5
        val rt = runtime(p)
        rt.send("delegate it")
        withTimeout(10_000) {
            rt.awaitIdle()
            while (rt.running.value.isNotEmpty()) delay(20)
        }
        assertTrue(db.memory().list().any { it.kind == SKILL && it.title == "Committed helper skill" })
    }

    @Test fun userControlledPagesStillCannotBeChangedByStagedTools() = runBlocking {
        db.memory().insert(MemoryRow(title = "Pinned by user", body = "do not touch", userControlled = true))
        val p = ScriptedProvider(
            call("memory_save", memorySave("Pinned by user", "overwritten")),
            call("memory_update", JSONObject().put("id", db.memory().byTitle("Pinned by user")!!.id).put("delete", true)),
            say("Tried."),
        )
        val rt = runtime(p)
        rt.send("edit the user page"); rt.awaitIdle()
        val row = db.memory().byTitle("Pinned by user")!!
        assertEquals("do not touch", row.body)
        assertTrue(row.userControlled)
    }

    @Test fun memoryRevisionConflictBudgetAndUserEditAreEnforcedByTools() = runBlocking {
        val toolCtx = TestToolContext()
        val save = MemorySaveTool(db.memory())
        val update = MemoryUpdateTool(db.memory())

        val first = save.run(memorySave("Seat preference", "Window seat"), toolCtx)
        assertTrue(first, first.startsWith("Saved page"))
        val page = db.memory().byTitle("Seat preference")!!
        assertEquals(1, page.revision)

        // Stale revision on update (via save path) is refused with conflict and leaves the body untouched.
        val staleSave = save.run(JSONObject().put("title", "Seat preference").put("body", "Aisle seat")
            .put("kind", "preference").put("tags", "travel").put("revision", 0), toolCtx)
        assertEquals("conflict", JSONObject(staleSave).getJSONObject("error").getString("code"))
        assertEquals("Window seat", db.memory().byTitle("Seat preference")!!.body)

        // Stale revision on memory_update is refused too; correct revision advances monotonically.
        val staleUpdate = update.run(JSONObject().put("id", page.id).put("body", "Aisle").put("revision", 0), toolCtx)
        assertEquals("conflict", JSONObject(staleUpdate).getJSONObject("error").getString("code"))
        val freshUpdate = update.run(JSONObject().put("id", page.id).put("body", "Aisle seat").put("revision", 1), toolCtx)
        assertTrue(freshUpdate, freshUpdate.startsWith("Updated"))
        val now = db.memory().get(page.id)!!
        assertEquals(2, now.revision)
        assertEquals("Aisle seat", now.body)
        assertTrue(now.updatedAt > page.updatedAt)

        // Essential block budget returns error budget and never saves a partial page.
        val huge = save.run(JSONObject().put("title", "Giant essential").put("body", "x".repeat(9_000))
            .put("kind", "fact").put("tags", "test").put("essential", true), toolCtx)
        assertEquals("budget", JSONObject(huge).getJSONObject("error").getString("code"))
        assertNull(db.memory().byTitle("Giant essential"))

        // Essential pages are injected into the system prompt as the compact <agent_memories> JSON block.
        val short = save.run(JSONObject().put("title", "Allergy").put("body", "Peanuts").put("kind", "fact")
            .put("tags", "health").put("essential", true), toolCtx)
        assertTrue(short, short.startsWith("Saved page"))
        save.run(memorySave("Ordinary fact", "Not in the essential block"), toolCtx)
        val prompt = runtime(ScriptedProvider()).systemPrompt("what should I remember")
        val block = Regex("""<agent_memories count="1">.*?</agent_memories>""").find(prompt)?.value
        assertTrue("essential block present in prompt", block != null)
        assertTrue(block!!.contains("Allergy: Peanuts"))
        assertFalse(block.contains("Ordinary fact"))

        // User-controlled pages cannot be changed or deleted by the agent.
        val userRowId = db.memory().insert(MemoryRow(title = "User page", body = "user text", userControlled = true))
        val refusedSave = save.run(memorySave("User page", "agent overwrite"), toolCtx)
        assertEquals("forbidden", JSONObject(refusedSave).getJSONObject("error").getString("code"))
        val refusedUpdate = update.run(JSONObject().put("id", userRowId).put("delete", true), toolCtx)
        assertEquals("forbidden", JSONObject(refusedUpdate).getJSONObject("error").getString("code"))
        val userRow = db.memory().get(userRowId)!!
        assertEquals("user text", userRow.body)
    }
}
