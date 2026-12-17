package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.AskField
import com.past9.phoneaos.agent.AskFieldType
import com.past9.phoneaos.agent.Block
import com.past9.phoneaos.agent.ModelRouting
import com.past9.phoneaos.agent.QuestionAnswer
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ModelRoute
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.tools.RequestApiKeyTool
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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RequestApiKeyTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val phone = FakePhone()
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore

    @Before fun setUp() {
        val id = UUID.randomUUID().toString()
        db = AppDb.inMemory(app)
        settings = SettingsStore(app, app.getSharedPreferences("rak_$id", Context.MODE_PRIVATE), app.getSharedPreferences("rak_sec_$id", Context.MODE_PRIVATE))
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test"); settings.setUserName("Sam")
    }

    private fun runtime(p: ScriptedProvider) = AgentRuntime(app, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), phone, { p })

    private suspend fun awaitQuestion(): Long {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            db.chat().items().firstOrNull { it.kind == "question" }?.let { return it.id }
            delay(20)
        }
        fail("question card never appeared"); error("unreachable")
    }

    private class Ctx(private val result: Map<String, String>?) : ToolContext {
        var lastFields: List<AskField> = emptyList()
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
        override suspend fun askFields(question: String, fields: List<AskField>): Map<String, String>? {
            lastFields = fields
            return result
        }
    }

    @Test fun requestApiKeyStoresEncryptedKeyAndReturnsOnlyStoredOrNotStored() = runBlocking {
        settings.setAskFormsEnabled(true)
        val canary = "sk-canary-requested-key-987654"
        val tool = RequestApiKeyTool(settings)
        val ctx = Ctx(mapOf("api_key" to "  $canary  "))
        val stored = tool.run(JSONObject().put("provider", "openai").put("reason", "for chat"), ctx)
        assertEquals("stored", stored)
        assertEquals(listOf(AskFieldType.SECRET), ctx.lastFields.map { it.type })
        assertTrue("stored encrypted for provider routing", settings.apiKey(Provider.OPENAI) == canary)
        assertFalse("tool result leaked key", stored.contains(canary))
        assertFalse("plain settings leaked key", settings.extra("requested_api_key_openai").orEmpty().contains(canary))

        val declined = tool.run(JSONObject().put("provider", "gemini"), Ctx(null))
        assertEquals("not stored", declined)
        val blank = tool.run(JSONObject().put("provider", "gemini"), Ctx(mapOf("api_key" to "   ")))
        assertEquals("not stored", blank)
        val unknown = tool.run(JSONObject().put("provider", "not-a-provider"), Ctx(mapOf("api_key" to canary)))
        assertEquals("not stored", unknown)
        assertEquals(canary, settings.apiKey(Provider.OPENAI))
    }

    @Test fun savedKeyFeedsProviderRouting() {
        val canary = "sk-routed-canary-key"
        settings.setMode(PowerMode.API_KEY)
        settings.setApiKey(Provider.OPENAI, canary)
        settings.setRoute(ModelRoute.CHAT, Provider.OPENAI, "gpt-5")
        val pick = ModelRouting.resolve(ModelRoute.CHAT, settings.state.value) { settings.apiKey(it) }
        assertTrue("route should resolve with the saved key: $pick", pick is ModelRouting.Pick.Routed)
        assertEquals(canary, (pick as ModelRouting.Pick.Routed).key)
        assertEquals(Provider.OPENAI, pick.provider)
        assertTrue(settings.accounts().contains(Provider.OPENAI))
    }

    @Test fun runtimeRequestApiKeyCardStoresKeyAndNeverLeaksIntoTranscript() = runBlocking {
        settings.setAskFormsEnabled(true)
        val canary = "sk-runtime-canary-key-424242"
        val p = ScriptedProvider(
            call("request_api_key", JSONObject().put("provider", "openai").put("label", "OpenAI key")),
            say("Done."))
        val rt = runtime(p)
        rt.send("Connect OpenAI")
        val qid = awaitQuestion()
        val qrow = db.chat().get(qid)!!
        assertTrue("card meta should carry fields", qrow.meta.contains("fields"))
        assertTrue("card meta should not carry key", !qrow.meta.contains(canary))
        val out = rt.submitQuestionAnswer(qid, QuestionAnswer(fieldValues = mapOf("api_key" to canary)))
        assertTrue(out is com.past9.phoneaos.agent.AnswerOutcome.Accepted)
        withTimeout(15_000) { rt.awaitIdle() }
        assertEquals(canary, settings.apiKey(Provider.OPENAI))
        // Tool result says only that it was stored.
        val results = p.seen.flatMap { (_, msgs) -> msgs.flatMap { it.blocks } }.filterIsInstance<Block.ToolResult>()
        assertTrue(results.any { it.content.trim() == "stored" })
        // Nothing model-facing, no chat row and no stored turn holds the secret.
        val allSeen = p.seen.joinToString("\n") { (sys, msgs) -> sys + "\n" + msgs.joinToString("\n") { it.blocks.toString() } }
        assertFalse("model saw the key", allSeen.contains(canary))
        val items = db.chat().items().joinToString("\n") { it.text + " " + it.meta }
        assertFalse("chat row leaked the key", items.contains(canary))
        val turns = db.chat().turns().joinToString("\n") { it.toString() }
        assertFalse("turns leaked the key", turns.contains(canary))
        val meta = JSONObject(db.chat().get(qid)!!.meta)
        assertTrue(meta.optString("answer").isNotBlank())
        assertFalse(meta.toString().contains(canary))
    }

    @Test fun askUserFormSecretFieldIsExcludedFromTranscriptAndResult() = runBlocking {
        settings.setAskFormsEnabled(true)
        val canary = "secret-form-canary-555"
        val fields = org.json.JSONArray().put(JSONObject().put("name", "full_name").put("label", "Full name").put("type", "text"))
            .put(JSONObject().put("name", "api_key").put("label", "API key").put("type", "secret"))
        val p = ScriptedProvider(
            call("ask_user", JSONObject().put("question", "Details?").put("options", org.json.JSONArray(listOf("Yes", "No"))).put("fields", fields)),
            say("Got it."))
        val rt = runtime(p)
        rt.send("ask me")
        val qid = awaitQuestion()
        val out = rt.submitQuestionAnswer(qid, QuestionAnswer(fieldValues = mapOf("full_name" to "Sam", "api_key" to canary)))
        assertTrue(out is com.past9.phoneaos.agent.AnswerOutcome.Accepted)
        withTimeout(15_000) { rt.awaitIdle() }
        val results = p.seen.flatMap { (_, msgs) -> msgs.flatMap { it.blocks } }.filterIsInstance<Block.ToolResult>()
        assertTrue(results.isNotEmpty())
        val joined = results.joinToString("\n") { it.content }
        assertFalse("tool result leaked secret: $joined", joined.contains(canary))
        assertTrue(joined, joined.contains("Sam"))
        val items = db.chat().items().joinToString("\n") { it.text + " " + it.meta }
        assertFalse("chat row leaked secret", items.contains(canary))
        val turns = db.chat().turns().joinToString("\n") { it.toString() }
        assertFalse("turns leaked secret", turns.contains(canary))
    }

    @Test fun featureFlagOffByDefaultAndRegistersToolsWhenOn() = runBlocking {
        val rt = runtime(ScriptedProvider())
        assertFalse(settings.askFormsEnabled())
        assertFalse(settings.webhooksEnabled())
        val names = rt.tools().map { it.spec.name }
        assertFalse("request_api_key" in names)
        assertFalse("webhook_create" in names)
        assertFalse("webhook_list" in names)
        assertFalse("webhook_delete" in names)
        settings.setAskFormsEnabled(true); settings.setWebhooksEnabled(true)
        val after = rt.tools().map { it.spec.name }
        listOf("request_api_key", "webhook_create", "webhook_list", "webhook_delete").forEach {
            assertTrue("$it missing after enabling flag", it in after)
        }
    }
}
