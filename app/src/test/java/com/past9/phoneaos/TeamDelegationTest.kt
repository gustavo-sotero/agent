package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.AgentTeam
import com.past9.phoneaos.agent.PromptRole
import com.past9.phoneaos.data.AccountRef
import com.past9.phoneaos.data.AgentProfile
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.PinnedAgent
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.ProfileStore
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.tools.ProfileCreateTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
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
class TeamDelegationTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private lateinit var store: ProfileStore

    @Before fun setUp() {
        db = AppDb.inMemory(ctx); settings = SettingsStore(ctx); settings.resetAll()
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
        ctx.getSharedPreferences("profiles", Context.MODE_PRIVATE).edit().clear().commit()
        store = ProfileStore(ctx)
    }

    private fun runtime(p: ScriptedProvider = ScriptedProvider()) =
        AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { p })

    private suspend fun idle(rt: AgentRuntime) = withTimeout(15_000) { rt.awaitIdle() }

    @Test fun profileFieldsRoundTripAndOldProfilesLoadWithDefaults() {
        val prefs = ctx.getSharedPreferences("profiles", Context.MODE_PRIVATE)
        prefs.edit().putString("profiles", JSONArray().put(JSONObject().put("id", "old1").put("name", "Old work")
            .put("browser", "Work").put("color", "ocean").put("accounts", JSONArray())).toString()).commit()
        val old = ProfileStore(ctx).find("Old work")!!
        assertEquals("", old.role)
        assertTrue(old.enabled)
        assertEquals("all", old.memoryScope)

        val created = store.create("Researcher", listOf(AccountRef("a1", "gmail", "r@x.com")), "mint",
            role = "Scout", instructions = "Always cite sources.", memoryScope = "work", model = "claude-haiku-4-5", avatar = "R", enabled = false)
        val again = ProfileStore(ctx).find("Researcher")!!
        assertEquals("Scout", again.role)
        assertEquals("Always cite sources.", again.instructions)
        assertEquals("work", again.memoryScope)
        assertEquals("claude-haiku-4-5", again.model)
        assertEquals("R", again.avatar)
        assertFalse(again.enabled)
        store.setEnabled(created.id, true)
        assertTrue(ProfileStore(ctx).find("Researcher")!!.enabled)
    }

    @Test fun disabledAgentCannotBeDelegatedAndHelperCannotCreatePeers() = runBlocking {
        val off = store.create("Paused agent", role = "Scout", enabled = false)
        val p = ScriptedProvider(
            call("delegate", JSONObject().put("tasks", JSONArray(listOf("find jobs"))).put("profiles", JSONArray(listOf("Paused agent")))),
            say("It is off."))
        val rt = runtime(p)
        rt.send("Do it"); idle(rt)
        val toolResult = p.seen.last().second.flatMap { it.blocks }.filterIsInstance<com.past9.phoneaos.agent.Block.ToolResult>().lastOrNull()?.content ?: ""
        assertTrue(toolResult, toolResult.contains("turned off"))
        assertTrue(db.chat().all().first().none { it.kind == "helper" })

        val helperTools = rt.tools(forHelper = true).map { it.spec.name }
        assertFalse(helperTools.contains("profile_create"))
        assertTrue(helperTools.none { it == "profile_delete" || it == "profile_update" })
        val tool = ProfileCreateTool(store) { emptyList() }
        val refused = tool.run(JSONObject().put("name", "Peer"), object : com.past9.phoneaos.agent.ToolContext {
            override val agentLabel = "helper-7"
            override suspend fun activity(text: String, meta: JSONObject) = 0L
            override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
            override suspend fun ask(question: String, options: List<String>) = null
            override suspend fun notify(title: String, body: String) {}
        })
        assertTrue(refused.contains("Refused"))
        assertEquals(null, store.find("Peer"))
        assertEquals(off.id, store.find("Paused agent")!!.id)
    }

    @Test fun delegationUsesNamedAgentInstructionsModelScopeAndReportsNameRoleCost() = runBlocking {
        store.create("Researcher", emptyList(), "mint", role = "Scout", instructions = "Always cite sources.",
            memoryScope = "work", model = "claude-haiku-4-5", avatar = "R", enabled = true)
        val p = ScriptedProvider(
            call("delegate", JSONObject().put("tasks", JSONArray(listOf("find the work policy"))).put("labels", JSONArray(listOf("Policy search"))).put("profiles", JSONArray(listOf("Researcher")))),
            say("Started on it."),
        )
        p.helperDelay = 10
        val rt = runtime(p)
        rt.send("Find the policy"); idle(rt)
        val started = p.seen.last().second.flatMap { it.blocks }.filterIsInstance<com.past9.phoneaos.agent.Block.ToolResult>().lastOrNull()?.content.orEmpty()
        assertTrue(started, started.contains("agent: Researcher"))
        assertTrue(started, started.contains("role: Scout"))
        assertTrue(started, started.contains("model: claude-haiku-4-5"))
        assertTrue(started, started.contains("cost: low"))
        val helperRow = db.chat().all().first().single { it.kind == "helper" }
        val meta = JSONObject(helperRow.meta)
        assertEquals("Researcher", meta.optString("agentName"))
        assertEquals("Scout", meta.optString("role"))
        assertEquals("claude-haiku-4-5", meta.optString("model"))
        assertEquals("low", meta.optString("cost"))
        assertEquals("claude-haiku-4-5", p.helperModels.last())
        val sys = p.seen.first { it.first.contains("You are a HELPER") }.first
        assertTrue(sys, sys.contains("YOUR ROLE ON THE TEAM: Scout"))
        assertTrue(sys, sys.contains("Always cite sources."))
        assertTrue(sys, sys.contains("YOUR MEMORY SCOPE: work"))
    }

    @Test fun memoryScopeLimitsWhatTheHelperSees() = runBlocking {
        val profile = store.create("Researcher", role = "Scout", memoryScope = "work")
        db.memory().insert(MemoryRow(title = "Work policy", body = "Work travel is booked by ops.", topics = "work"))
        db.memory().insert(MemoryRow(title = "Private diary", body = "Secret hobby plans.", topics = "private"))
        val rt = runtime()
        val sys = rt.systemPrompt("Work policy Private diary", role = PromptRole.HELPER, profile = profile)
        assertTrue(sys, sys.contains("Work policy"))
        assertFalse(sys, sys.contains("Private diary"))
        assertTrue(AgentTeam.inScope(MemoryRow(title = "Work policy", body = "", topics = "work"), "work"))
        assertFalse(AgentTeam.inScope(MemoryRow(title = "Private diary", body = "", topics = "private"), "work"))
        val scoped = object : com.past9.phoneaos.agent.ToolContext {
            override val agentLabel = "helper"
            override val memoryScope = "work"
            override suspend fun activity(text: String, meta: JSONObject): Long = 0L
            override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
            override suspend fun ask(question: String, options: List<String>): String? = null
            override suspend fun notify(title: String, body: String) {}
        }
        val search = com.past9.phoneaos.tools.MemorySearchTool(db.memory()).run(JSONObject().put("query", "Secret hobby"), scoped)
        assertFalse("helper search stays in scope: $search", search.contains("Private diary") || search.contains("Secret hobby"))
        val get = com.past9.phoneaos.tools.MemoryGetTool(db.memory()).run(JSONObject().put("title", "Private diary"), scoped)
        assertTrue(get, get.startsWith("No page"))
        val save = com.past9.phoneaos.tools.MemorySaveTool(db.memory()).run(JSONObject().put("title", "Private diary").put("body", "leak").put("tags", "private"), scoped)
        assertTrue(save, save.contains("forbidden"))
    }

    @Test fun pinnedAgentDisabledCannotBeDelegatedAndPinnedFieldsLoadDefaults() = runBlocking {
        val rt = runtime()
        val pin = PinnedAgent("p1", "Old scout", "Knows the route", emptyList(), "Cracked it")
        rt.pins.put(pin)
        val loaded = rt.pins.find("Old scout")!!
        assertTrue(loaded.enabled)
        assertEquals("all", loaded.memoryScope)
        rt.pins.setEnabled("p1", false)
        assertFalse(rt.pins.find("Old scout")!!.enabled)
        val p = ScriptedProvider(
            call("delegate", JSONObject().put("tasks", JSONArray(listOf("check"))).put("agents", JSONArray(listOf("Old scout")))),
            say("Paused."),
        )
        val rt2 = runtime(p)
        // rt2 uses the same files dir; ensure the disabled pin is the one read.
        rt2.pins.remove(rt2.pins.find("Old scout")!!.id)
        rt2.pins.put(loaded.copy(enabled = false))
        rt2.send("Go"); idle(rt2)
        val started = p.seen.last().second.flatMap { it.blocks }.filterIsInstance<com.past9.phoneaos.agent.Block.ToolResult>().lastOrNull()?.content.orEmpty()
        assertTrue(started, started.contains("turned off"))
    }
}
