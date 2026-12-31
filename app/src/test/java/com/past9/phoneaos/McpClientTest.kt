package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.mcp.McpClient
import com.past9.phoneaos.mcp.McpClientException
import com.past9.phoneaos.mcp.McpConfig
import com.past9.phoneaos.mcp.McpConfigValidator
import com.past9.phoneaos.mcp.McpServerStore
import com.past9.phoneaos.mcp.McpStdioRuntime
import com.past9.phoneaos.mcp.McpStdioTransport
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.tools.McpClientCallTool
import com.past9.phoneaos.tools.McpServerAddTool
import com.past9.phoneaos.tools.McpServerListTool
import com.past9.phoneaos.tools.McpServerRemoveTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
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
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class McpClientTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var settings: SettingsStore
    private lateinit var store: McpServerStore
    private lateinit var server: MockWebServer

    @Before fun setUp() {
        val id = UUID.randomUUID().toString()
        settings = SettingsStore(ctx, ctx.getSharedPreferences("mcp_$id", Context.MODE_PRIVATE), ctx.getSharedPreferences("mcp_sec_$id", Context.MODE_PRIVATE))
        store = McpServerStore(settings)
        server = MockWebServer().apply { start() }
    }

    @After fun tearDown() { runCatching { server.shutdown() } }

    private class Ctx(vararg answers: String?) : ToolContext {
        private val queue = ArrayDeque(answers.toList())
        var asked = 0
        val activityText = CopyOnWriteArrayList<String>()
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long { activityText += text; return 1L }
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? { asked++; return queue.removeFirstOrNull() }
        override suspend fun notify(title: String, body: String) {}
    }

    private fun rpc(id: Int, result: Any) = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)
    private fun rpcError(id: Int, message: String) = JSONObject().put("jsonrpc", "2.0").put("id", id).put("error", JSONObject().put("code", -32000).put("message", message))

    private fun toolObject(name: String, schema: JSONObject = JSONObject().put("type", "object")) =
        JSONObject().put("name", name).put("description", "Tool $name").put("inputSchema", schema)

    private fun addServer(name: String = "echo", enabled: Boolean = true, headers: Map<String, String> = mapOf("Authorization" to "Bearer top-secret-canary"), extra: JSONObject = JSONObject()): String {
        val input = JSONObject().put("name", name).put("transport", "http").put("url", server.url("/mcp").toString())
            .put("headers", JSONObject(headers)).put("enabled", enabled)
            .apply { extra.keys().forEach { k -> put(k, extra.get(k)) } }
        val out = runBlocking { McpServerAddTool(store).run(input, Ctx(*(if (enabled) arrayOf("Enable") else emptyArray()))) }
        val parsed = runCatching { JSONObject(out) }.getOrNull() ?: error("add failed: $out")
        return parsed.getString("id")
    }

    private fun probeDispatcher(target: JSONObject = JSONObject().put("name", "echo")): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val body = JSONObject(request.body.readUtf8())
            return when (body.optString("method")) {
                "initialize" -> MockResponse().setHeader("Content-Type", "application/json")
                    .setBody(rpc(body.getInt("id"), JSONObject().put("protocolVersion", "2024-11-05").put("serverInfo", JSONObject().put("name", "fake"))).toString())
                "tools/list" -> MockResponse().setHeader("Content-Type", "application/json")
                    .setBody(rpc(body.getInt("id"), JSONObject().put("tools", JSONArray().put(target))).toString())
                "tools/call" -> MockResponse().setHeader("Content-Type", "application/json")
                    .setBody(rpc(body.getInt("id"), JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "ok output")))).toString())
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    @Test fun configValidationRejectsBadTransportUrlHeadersAndEnvPassthrough() {
        val base = McpConfig(id = "x", name = "x", transport = "http", url = server.url("/mcp").toString())
        assertNull(McpConfigValidator.validate(base))
        assertNotNull("bad scheme", McpConfigValidator.validate(base.copy(url = "ftp://example.com/mcp")))
        assertNotNull("plain http off loopback", McpConfigValidator.validate(base.copy(url = "http://example.com/mcp")))
        assertNull("loopback http is fine", McpConfigValidator.validate(base.copy(url = "http://127.0.0.1:8765/mcp")))
        assertNotNull("userinfo in url", McpConfigValidator.validate(base.copy(url = "https://user:pass@example.com/mcp")))
        assertNotNull("header injection", McpConfigValidator.validate(base.copy(headers = mapOf("X-Test" to "a\r\nb"))))
        assertNotNull("bad env passthrough", McpConfigValidator.validate(base.copy(envPassthrough = listOf("OPENAI_API_KEY"))))
        assertNotNull("bad env name", McpConfigValidator.validate(base.copy(envPassthrough = listOf("1BAD"))))
        assertNull("env passthrough safe names", McpConfigValidator.validate(base.copy(envPassthrough = listOf("HOME", "PATH"))))
        assertNull("stdio accepts a node command", McpConfigValidator.validate(base.copy(transport = "stdio", url = null, command = "node", args = listOf("server.mjs"))))
        assertNotNull("stdio needs a command", McpConfigValidator.validate(base.copy(transport = "stdio", url = null, command = "")))
        val stdio = runBlocking { McpServerAddTool(store).run(JSONObject().put("name", "local").put("transport", "stdio").put("command", "npx").put("args", JSONArray().put("-y")), Ctx()) }
        assertTrue(stdio, stdio.contains("stdio", ignoreCase = true))
        assertTrue(store.list().isEmpty())
    }

    private class FakeStdio(private val toolName: String) : McpStdioTransport {
        val methods = CopyOnWriteArrayList<String>()
        val notifications = CopyOnWriteArrayList<String>()
        var closed = false
        override fun request(payload: JSONObject, id: Int, timeoutMs: Long): JSONObject {
            val method = payload.optString("method")
            methods += method
            val result = when (method) {
                "initialize" -> JSONObject().put("protocolVersion", "2024-11-05").put("serverInfo", JSONObject().put("name", "fake-stdio"))
                "tools/list" -> JSONObject().put("tools", JSONArray().put(JSONObject().put("name", toolName).put("description", "Fake").put("inputSchema", JSONObject().put("type", "object"))))
                "tools/call" -> JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "ok from stdio")))
                else -> JSONObject()
            }
            return JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)
        }
        override fun notify(payload: JSONObject) { notifications += payload.optString("method") }
        override fun close() { closed = true }
    }

    @Test fun stdioProbesCallsAndClosesThroughFakeTransport() = runBlocking {
        val missing = runCatching {
            McpClient(McpConfig(id = "s", name = "s", transport = "stdio", command = "node"),
                stdioRuntime = McpStdioRuntime(java.io.File("missing-node-bin"), java.io.File("missing-mcp-dir"))).probe()
        }
        assertTrue(missing.isFailure)
        assertTrue(missing.exceptionOrNull()!!.message.orEmpty().contains("runtime", ignoreCase = true))
        val fake = FakeStdio("fake_echo")
        val config = McpConfig(id = "s", name = "s", transport = "stdio", command = "node", args = listOf("server.mjs"), env = mapOf("MY_TOKEN" to "secret-canary"))
        val client = McpClient(config, stdioTransport = fake)
        val probe = client.probe()
        assertEquals(listOf("initialize", "tools/list"), fake.methods.toList())
        assertEquals(listOf("notifications/initialized"), fake.notifications.toList())
        assertEquals(listOf("fake_echo"), probe.tools.map { it.name })
        val result = client.callTool("fake_echo", JSONObject().put("q", 1))
        assertEquals("ok from stdio", result.getJSONArray("content").getJSONObject(0).getString("text"))
        client.close()
        assertTrue(fake.closed)
    }

    @Test fun probeInitializesAndPaginatesToolsListAndUsesFixture() = runBlocking {
        val fixture = JSONObject(java.io.File("../contracts/fixtures/mcp_tools_list.json").takeIf { it.exists() }?.readText()
            ?: java.io.File("contracts/fixtures/mcp_tools_list.json").readText())
        val fixtureTool = fixture.getJSONArray("tools").getJSONObject(0)
        val seen = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = JSONObject(request.body.readUtf8())
                seen += body.optString("method")
                return when (body.optString("method")) {
                    "initialize" -> MockResponse().setHeader("Content-Type", "application/json")
                        .setBody(rpc(body.getInt("id"), JSONObject().put("protocolVersion", "2024-11-05")).toString())
                    "tools/list" -> {
                        val cursor = body.optJSONObject("params")?.optString("cursor").orEmpty()
                        val result = if (cursor.isEmpty()) JSONObject().put("tools", JSONArray().put(fixtureTool).put(toolObject("second")))
                            .put("nextCursor", "page-2")
                        else JSONObject().put("tools", JSONArray().put(toolObject("third")))
                        MockResponse().setHeader("Content-Type", "application/json").setBody(rpc(body.getInt("id"), result).toString())
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val config = McpConfig(id = "s1", name = "fixture", transport = "http", url = server.url("/mcp").toString())
        val probe = McpClient(config).probe()
        assertEquals(listOf("initialize", "tools/list", "tools/list"), seen)
        assertEquals(listOf(fixtureTool.getString("name"), "second", "third"), probe.tools.map { it.name })
    }

    @Test fun sseResponseIsParsed() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = JSONObject(request.body.readUtf8())
                val payload = when (body.optString("method")) {
                    "initialize" -> rpc(body.getInt("id"), JSONObject().put("protocolVersion", "2024-11-05"))
                    else -> rpc(body.getInt("id"), JSONObject().put("tools", JSONArray()))
                }
                return MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("event: message\ndata: ${payload}\n\n")
            }
        }
        val config = McpConfig(id = "sse", name = "sse", transport = "sse", url = server.url("/sse").toString())
        assertEquals(emptyList<String>(), McpClient(config).probe().tools.map { it.name })
    }

    @Test fun paginationLoopAndSchemaLoopAreRejected() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = JSONObject(request.body.readUtf8())
                val result = when (body.optString("method")) {
                    "initialize" -> JSONObject().put("protocolVersion", "2024-11-05")
                    else -> JSONObject().put("tools", JSONArray()).put("nextCursor", "same")
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(rpc(body.getInt("id"), result).toString())
            }
        }
        val looped = runCatching { McpClient(McpConfig(id = "loop", name = "loop", transport = "http", url = server.url("/mcp").toString())).probe() }
        assertTrue(looped.isFailure)
        assertTrue(looped.exceptionOrNull()!!.message.orEmpty().contains("loop", ignoreCase = true))

        val cyclicSchema = JSONObject().put("type", "object").put("\$defs", JSONObject().put("Node", JSONObject()
            .put("type", "object").put("properties", JSONObject().put("next", JSONObject().put("\$ref", "#/\$defs/Node")))))
        val bad = JSONObject().put("tools", JSONArray().put(toolObject("cyclic", cyclicSchema)))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = JSONObject(request.body.readUtf8())
                val result = if (body.optString("method") == "initialize") JSONObject().put("protocolVersion", "2024-11-05") else bad
                return MockResponse().setHeader("Content-Type", "application/json").setBody(rpc(body.getInt("id"), result).toString())
            }
        }
        val schema = runCatching { McpClient(McpConfig(id = "schema", name = "schema", transport = "http", url = server.url("/mcp").toString())).probe() }
        assertTrue(schema.isFailure)
        assertTrue(schema.exceptionOrNull()!!.message.orEmpty().contains("schema", ignoreCase = true))
    }

    @Test fun toolsListOverCapIsRejectedBeforeStoring() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = JSONObject(request.body.readUtf8())
                val result = if (body.optString("method") == "initialize") JSONObject().put("protocolVersion", "2024-11-05")
                else {
                    val current = body.optJSONObject("params")?.optString("cursor").orEmpty()
                    val tools = JSONArray(); repeat(250) { tools.put(toolObject("t_" + current + "_" + it)) }
                    val page = current.removePrefix("p").toIntOrNull() ?: 0
                    JSONObject().put("tools", tools).put("nextCursor", "p" + (page + 1))
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(rpc(body.getInt("id"), result).toString())
            }
        }
        val err = runCatching { McpClient(McpConfig(id = "cap", name = "cap", transport = "http", url = server.url("/mcp").toString())).probe() }.exceptionOrNull()
        assertTrue("expected tool cap failure, got $err", err?.message.orEmpty().contains("cap", ignoreCase = true) || err?.message.orEmpty().contains("10000"))
        assertTrue("cap checked during pagination", server.requestCount < 60)
    }

    @Test fun addProbesAndMasksSecretsAndRemoveClearsSecret() = runBlocking {
        server.dispatcher = probeDispatcher(toolObject("echo"))
        val tool = McpServerAddTool(store)
        val out = tool.run(JSONObject().put("name", "echo").put("transport", "http").put("url", server.url("/mcp").toString())
            .put("headers", JSONObject().put("Authorization", "Bearer top-secret-canary"))
            .put("env", JSONObject().put("MY_TOKEN", "env-secret-canary"))
            .put("enabled", true), Ctx())
        assertFalse("add result leaked header secret: $out", out.contains("top-secret-canary"))
        assertFalse("add result leaked env secret: $out", out.contains("env-secret-canary"))
        val parsed = JSONObject(out)
        val id = parsed.getString("id")
        assertTrue(parsed.toString().contains("echo"))
        // Secret is stored encrypted in the secret store, not plain metadata.
        val secret = settings.secret("mcp_$id")
        assertNotNull(secret)
        assertTrue(secret!!.contains("top-secret-canary"))
        assertFalse(settings.extra("mcp_servers").orEmpty().contains("top-secret-canary"))

        val listed = McpServerListTool(store).run(JSONObject(), Ctx())
        assertFalse(listed.contains("top-secret-canary"))
        assertFalse(listed.contains("env-secret-canary"))
        assertTrue(listed.contains(id))

        val request = server.takeRequest()
        assertTrue(request.getHeader("Authorization") == "Bearer top-secret-canary")

        val removed = McpServerRemoveTool(store).run(JSONObject().put("id", id), Ctx())
        assertTrue(removed.contains(id))
        assertNull("remove clears the secret", settings.secret("mcp_$id"))
        assertTrue(store.list().isEmpty())
    }

    @Test fun callRequiresEnablePolicyAndApprovalAndRedactsSecrets() = runBlocking {
        val canary = "top-secret-canary"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = JSONObject(request.body.readUtf8())
                return when (body.optString("method")) {
                    "initialize" -> MockResponse().setHeader("Content-Type", "application/json")
                        .setBody(rpc(body.getInt("id"), JSONObject().put("protocolVersion", "2024-11-05")).toString())
                    "tools/list" -> MockResponse().setHeader("Content-Type", "application/json")
                        .setBody(rpc(body.getInt("id"), JSONObject().put("tools", JSONArray().put(toolObject("echo")))).toString())
                    "tools/call" -> MockResponse().setHeader("Content-Type", "application/json")
                        .setBody(rpc(body.getInt("id"), JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "echo $canary done")))).toString())
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val disabledId = addServer("disabled", enabled = false)
        val expectedDisabledId = disabledId
        val policy = PolicyStore(settings)
        val call = McpClientCallTool(store, policy)
        val deniedByEnable = call.run(JSONObject().put("server", "disabled").put("tool", "echo"), Ctx("Approve"))
        assertTrue(deniedByEnable, deniedByEnable.contains("not enabled", ignoreCase = true))
        assertTrue(store.list().first { it.id == disabledId }.enabled.not())

        val id = addServer("enabled", enabled = true, headers = mapOf("Authorization" to "Bearer $canary"))
        // Explicit ask policy: declined -> not sent.
        policy.save("""{"version":1,"rules":[{"id":"ask-mcp","scope":"global","tool":"mcp_client_call","action":"call","decision":"ask"}]}""")
        val declinedCtx = Ctx("Decline")
        val deniedByUser = call.run(JSONObject().put("server", id).put("tool", "echo").put("arguments", JSONObject()), declinedCtx)
        assertTrue(deniedByUser, deniedByUser.contains("declined", ignoreCase = true) || deniedByUser.contains("denied", ignoreCase = true))
        assertEquals(1, declinedCtx.asked)

        // Explicit allow policy skips the approval prompt.
        policy.save("""{"version":2,"rules":[{"id":"allow-mcp","scope":"global","tool":"mcp_client_call","action":"call","decision":"allow"}]}""")
        val auto = Ctx()
        val out = call.run(JSONObject().put("server", "enabled").put("tool", "echo").put("arguments", JSONObject().put("q", "x")), auto)
        assertEquals(0, auto.asked)
        assertTrue(out, out.contains("ok") || out.contains("done"))
        assertFalse("tool result leaked the stored secret: $out", out.contains(canary))
        assertTrue("result should still carry non-secret text: $out", out.contains("echo") || out.contains("done"))

        // Explicit deny policy blocks without asking.
        policy.save("""{"version":3,"rules":[{"id":"deny-mcp","scope":"global","tool":"mcp_client_call","action":"call","decision":"deny"}]}""")
        val denyCtx = Ctx("Approve")
        val blocked = call.run(JSONObject().put("server", id).put("tool", "echo"), denyCtx)
        assertTrue(blocked, blocked.contains("denied", ignoreCase = true))
        assertEquals(0, denyCtx.asked)
    }

    @Test fun runtimeRegistersMcpToolsOnlyWhenFlagIsOn() = runBlocking {
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
        val db = AppDb.inMemory(ctx)
        val rt = AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { ScriptedProvider() })
        assertFalse(settings.mcpClientEnabled())
        val before = rt.tools().map { it.spec.name }
        assertFalse(before.any { it in setOf("mcp_server_add", "mcp_server_remove", "mcp_server_list", "mcp_client_call") })
        settings.setMcpClientEnabled(true)
        val after = rt.tools().map { it.spec.name }
        listOf("mcp_server_add", "mcp_server_remove", "mcp_server_list", "mcp_client_call").forEach {
            assertTrue("$it missing after enabling flag", it in after)
        }
    }
}
