package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.ConnectionBeginTool
import com.past9.phoneaos.tools.ConnectionListTool
import com.past9.phoneaos.tools.ConnectionRevokeTool
import com.past9.phoneaos.tools.McpClientAddTool
import com.past9.phoneaos.tools.McpClientListTool
import com.past9.phoneaos.tools.McpClientRemoveTool
import com.past9.phoneaos.tools.McpTokenCreateTool
import com.past9.phoneaos.tools.McpTokenListTool
import com.past9.phoneaos.tools.McpTokenRevokeTool
import com.past9.phoneaos.tools.ServerRev2Tools
import com.past9.phoneaos.tools.ServerRoute
import com.past9.phoneaos.tools.UrlOpener
import com.past9.phoneaos.vault.LocalVault
import com.past9.phoneaos.vaultgate.FakeBiometricGate
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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

/** A7.2 OAuth/MCP tools: connection_begin opens via UrlOpener and hides the URL; revoke/list and MCP tools. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OAuthMcpToolsTest {
    private lateinit var ctx: Context
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer

    private class Ctx : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    private class Recorder(val fail: Boolean = false) : UrlOpener {
        val opened = mutableListOf<String>()
        override fun open(url: String) {
            opened += url
            if (fail) throw IllegalStateException("could not open $url")
        }
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(ctx); settings.resetAll()
        server = MockWebServer(); server.start()
    }

    @After fun tearDown() { server.shutdown() }

    private fun link(): ServerLink {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        return ServerLink(settings)
    }

    @Test fun connectionBeginOpensUrlThroughOpenerAndReturnsOnlyIdAndStatus() = runBlocking {
        val authUrl = "https://accounts.example/oauth/authorize?state=signed-state-canary&code_challenge=abc"
        server.enqueue(MockResponse().setBody(JSONObject()
            .put("provider", "google").put("state", "signed-state-canary").put("authorizationUrl", authUrl)
            .put("url", authUrl).put("expiresAt", "2026-12-29T10:00:00Z").put("scopes", org.json.JSONArray().put("read")).toString()))
        val opener = Recorder()
        val out = ConnectionBeginTool(ServerRoute(link()), opener).run(
            JSONObject().put("provider", "google").put("scopes", "read,write"), Ctx())
        assertEquals(listOf(authUrl), opener.opened)
        val parsed = JSONObject(out)
        assertEquals("opened", parsed.getString("status"))
        assertTrue(parsed.getString("connectionId").isNotBlank())
        assertFalse("URL must never reach the model", out.contains("https://"))
        assertFalse(out.contains("signed-state-canary"))
        assertFalse(out.contains("authorizationUrl"))
        assertEquals(setOf("connectionId", "status"), parsed.keys().asSequence().toSet())
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/oauth/connections/start", req.path)
        val body = JSONObject(req.body.readUtf8())
        assertEquals("google", body.getString("provider"))
        assertEquals(2, body.getJSONArray("scopes").length())
    }

    @Test fun connectionBeginPrefersServerConnectionIdAndHidesUrlFromAdvancedWiring() = runBlocking {
        val authUrl = "https://accounts.example/authorize?state=canary-state&code_challenge=xyz"
        server.enqueue(MockResponse().setBody(JSONObject().put("connectionId", "conn-9")
            .put("authorizationUrl", authUrl).put("scopes", org.json.JSONArray()).toString()))
        val link = link().also { it.setFlag("connections", true) }
        val opener = Recorder()
        val tools = ServerRev2Tools.advanced(link, LocalVault(settings), FakeBiometricGate(), opener)
        val begin = tools.first { it.spec.name == "connection_begin" }
        val out = JSONObject(begin.run(JSONObject().put("provider", "github"), Ctx()))
        assertEquals("conn-9", out.getString("connectionId"))
        assertEquals("opened", out.getString("status"))
        assertEquals(listOf(authUrl), opener.opened)
        assertFalse(out.toString().contains("https://"))
        assertFalse(out.toString().contains("canary-state"))
    }

    @Test fun connectionBeginOpenerFailureIsRetryableAndNeverLeaksUrlOrMessage() = runBlocking {
        val authUrl = "https://accounts.example/authorize?secret-url-canary=1"
        server.enqueue(MockResponse().setBody(JSONObject().put("authorizationUrl", authUrl).put("state", "s1").toString()))
        val opener = Recorder(fail = true)
        val out = ConnectionBeginTool(ServerRoute(link()), opener).run(JSONObject().put("provider", "google"), Ctx())
        val parsed = JSONObject(out)
        assertEquals("failed", parsed.getString("status"))
        assertTrue(parsed.getBoolean("retryable"))
        assertEquals(listOf(authUrl), opener.opened)
        assertFalse(out.contains("https://")); assertFalse(out.contains("secret-url-canary")); assertFalse(out.contains("could not open"))
    }

    @Test fun connectionBeginServerErrorAndMissingUrlNeverReturnUrl() = runBlocking {
        val tool = ConnectionBeginTool(ServerRoute(link()), Recorder())
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":{"code":"validation_error","message":"bad https://auth.example/canary"}}"""))
        val err = tool.run(JSONObject().put("provider", "google"), Ctx())
        val parsed = JSONObject(err)
        assertEquals("failed", parsed.getString("status"))
        assertEquals("validation_error", parsed.getString("error"))
        assertFalse(err.contains("https://")); assertFalse(err.contains("canary"))

        server.enqueue(MockResponse().setBody("""{"provider":"google","state":"s"}"""))
        val missing = JSONObject(tool.run(JSONObject().put("provider", "google"), Ctx()))
        assertEquals("failed", missing.getString("status"))
        assertEquals("invalid_response", missing.getString("error"))
        assertTrue(missing.getBoolean("retryable"))
        assertFalse(missing.toString().contains("https://"))
    }

    @Test fun connectionListAndRevokeUseExpectedRoutesAndEncodeIds() = runBlocking {
        val route = ServerRoute(link())
        server.enqueue(MockResponse().setBody("""{"connections":[{"id":"c1","provider":"google","status":"active","scopes":["read"]}]}"""))
        val list = ConnectionListTool(route).run(JSONObject(), Ctx())
        assertTrue(list.contains("c1"))
        val listReq = server.takeRequest()
        assertEquals("GET", listReq.method)
        assertEquals("/v1/connections", listReq.path)

        server.enqueue(MockResponse().setBody("""{"ok":true,"revoked":true}"""))
        val revoked = ConnectionRevokeTool(route).run(JSONObject().put("id", "c 1/x"), Ctx())
        assertTrue(revoked.contains("revoked"))
        val del = server.takeRequest()
        assertEquals("DELETE", del.method)
        assertEquals("/v1/connections/c+1%2Fx", del.path)
    }

    @Test fun mcpClientToolsListAddAndRemove() = runBlocking {
        val route = ServerRoute(link())
        server.enqueue(MockResponse().setBody("""{"clients":[{"id":"cl1","name":"Laptop","scopes":["read:*"]}]}"""))
        assertTrue(McpClientListTool(route).run(JSONObject(), Ctx()).contains("Laptop"))
        val listReq = server.takeRequest()
        assertEquals("GET", listReq.method); assertEquals("/v1/mcp/clients", listReq.path)

        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"client":{"id":"cl2","name":"Tablet","scopes":["read:*","run:*"]}}"""))
        val added = McpClientAddTool(route).run(JSONObject().put("name", "Tablet").put("scopes", "read:*, run:*"), Ctx())
        assertTrue(added.contains("cl2"))
        val addReq = server.takeRequest()
        assertEquals("POST", addReq.method); assertEquals("/v1/mcp/clients", addReq.path)
        val addBody = JSONObject(addReq.body.readUtf8())
        assertEquals("Tablet", addBody.getString("name"))
        assertEquals(2, addBody.getJSONArray("scopes").length())

        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        McpClientRemoveTool(route).run(JSONObject().put("id", "cl2"), Ctx())
        val rm = server.takeRequest()
        assertEquals("DELETE", rm.method); assertEquals("/v1/mcp/clients/cl2", rm.path)
    }

    @Test fun mcpTokenToolsNeverReturnPlaintextOrPrefix() = runBlocking {
        val route = ServerRoute(link())
        server.enqueue(MockResponse().setBody("""{"clients":[{"id":"cl1","name":"Laptop","scopes":["read:*"]}]}"""))
        assertTrue(McpClientListTool(route).run(JSONObject(), Ctx()).contains("cl1"))
        server.takeRequest()

        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"token":"mcp_plaintext_canary","tokenRecord":{"id":"t1","clientId":"cl1","label":null,"tokenPrefix":"mcp_plainte","scopes":["read:*"],"lastUsedAt":null,"revokedAt":null},"clientId":"cl1"}"""))
        val created = McpTokenCreateTool(route).run(JSONObject().put("client_id", "cl1").put("scopes", "read:*"), Ctx())
        val parsed = JSONObject(created)
        assertTrue(parsed.getBoolean("created"))
        assertEquals("t1", parsed.getString("id"))
        assertEquals("cl1", parsed.getString("clientId"))
        assertFalse("plaintext token never returned to the model", created.contains("mcp_plaintext_canary"))
        assertFalse("token prefix is not persisted or returned", parsed.has("tokenPrefix"))
        assertFalse(created.contains("mcp_plainte"))
        val createReq = server.takeRequest()
        assertEquals("POST", createReq.method); assertEquals("/v1/mcp/clients/cl1/tokens", createReq.path)
        assertEquals(1, JSONObject(createReq.body.readUtf8()).getJSONArray("scopes").length())

        server.enqueue(MockResponse().setBody("""{"tokens":[{"id":"t1","clientId":"cl1","scopes":["read:*"],"revokedAt":null}]}"""))
        assertTrue(McpTokenListTool(route).run(JSONObject(), Ctx()).contains("t1"))
        val list = server.takeRequest()
        assertEquals("GET", list.method); assertEquals("/v1/mcp/tokens", list.path)

        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        McpTokenRevokeTool(route).run(JSONObject().put("id", "t1"), Ctx())
        val revoke = server.takeRequest()
        assertEquals("DELETE", revoke.method); assertEquals("/v1/mcp/tokens/t1", revoke.path)
    }
}
