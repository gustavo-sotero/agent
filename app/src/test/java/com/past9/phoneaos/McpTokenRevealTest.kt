package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.McpTokenReveal
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.McpTokenCreateTool
import com.past9.phoneaos.tools.McpTokenListTool
import com.past9.phoneaos.tools.ServerRoute
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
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

/** MCP tokens are visible once in memory/UI, never in the tool result, chat/turns or list metadata. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class McpTokenRevealTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val canary = "mcp_plain_canary_once_1234567890"

    private class Ctx : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        server = MockWebServer(); server.start()
        settings = SettingsStore(ctx); settings.resetAll()
        McpTokenReveal.clear()
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
    }

    @After fun tearDown() { McpTokenReveal.clear(); server.shutdown() }

    @Test fun createStagesPlaintextForOneTimeRevealAndReturnsNoTokenToModel() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody(JSONObject()
            .put("token", canary)
            .put("clientId", "mc1")
            .put("tokenRecord", JSONObject().put("id", "tk1").put("clientId", "mc1").put("tokenPrefix", "mcp_plain_ca").put("scopes", org.json.JSONArray().put("read:*")))
            .toString()))
        val out = McpTokenCreateTool(ServerRoute(ServerLink(settings))).run(
            JSONObject().put("client_id", "mc1").put("scopes", "read:*"), Ctx(),
        )
        val parsed = JSONObject(out)
        assertTrue(parsed.getBoolean("created"))
        assertEquals("tk1", parsed.getString("id"))
        assertEquals("mc1", parsed.getString("clientId"))
        assertEquals("mcp_plain_ca", parsed.getString("tokenPrefix"))
        assertTrue(parsed.getBoolean("revealAvailable"))
        assertFalse(parsed.getBoolean("plaintextStored"))
        assertTrue(parsed.getString("note").contains("Connections"))
        assertFalse("plaintext token must never be returned to the model", out.contains(canary))
        val req = server.takeRequest()
        assertEquals("/v1/mcp/clients/mc1/tokens", req.path)
        assertEquals(canary, McpTokenReveal.peek()?.token)
        assertEquals(canary, McpTokenReveal.consume()?.token)
        assertNull("reveal is one-time", McpTokenReveal.consume())
        assertNull(McpTokenReveal.peek())
    }

    @Test fun listMasksTokenAndHashEvenIfServerSendsThem() = runBlocking {
        server.enqueue(MockResponse().setBody(JSONObject().put("tokens", org.json.JSONArray().put(JSONObject()
            .put("id", "tk1").put("clientId", "mc1").put("label", "Laptop")
            .put("tokenPrefix", "mcp_plain_ca").put("token", canary).put("tokenHash", "hash-canary")
            .put("scopes", org.json.JSONArray().put("read:*")).put("revokedAt", JSONObject.NULL))).toString()))
        val out = McpTokenListTool(ServerRoute(ServerLink(settings))).run(JSONObject(), Ctx())
        assertFalse(out.contains(canary))
        assertFalse(out.contains("hash-canary"))
        val tok = JSONObject(out).getJSONArray("tokens").getJSONObject(0)
        assertEquals("tk1", tok.getString("id"))
        assertEquals("mcp_plain_ca", tok.getString("tokenPrefix"))
        assertFalse(tok.has("token"))
        assertFalse(tok.has("tokenHash"))
    }

    @Test fun revealExpiresAndSignOutClearsIt() {
        McpTokenReveal.stage("mcp_short", "tk", "mc", nowMs = 1_000, ttlMs = 500)
        assertNotNull(McpTokenReveal.peek(1_499))
        assertNull(McpTokenReveal.peek(1_500))
        McpTokenReveal.stage(canary, "tk", "mc")
        ServerLink(settings).signOut()
        assertNull(McpTokenReveal.consume())
    }
}
