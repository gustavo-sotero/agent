package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.policy.ApprovalStore
import com.past9.phoneaos.policy.PolicyDocument
import com.past9.phoneaos.policy.PolicyRule
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.ActivityReportTool
import com.past9.phoneaos.tools.AgentPauseTool
import com.past9.phoneaos.tools.ApprovalListTool
import com.past9.phoneaos.tools.ApprovalRespondTool
import com.past9.phoneaos.tools.ServerPolicySync
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerPolicyIntegrationTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore
    private lateinit var link: ServerLink
    private val requests = mutableListOf<RecordedRequest>()

    @Before fun setUp() {
        server = MockWebServer(); server.start()
        settings = SettingsStore(ApplicationProvider.getApplicationContext()); settings.resetAll()
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        link = ServerLink(settings)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.path.orEmpty()
                return when {
                    request.method == "GET" && path == "/v1/policies" ->
                        MockResponse().setBody("""{"version":4,"rules":[]}""")
                    request.method == "PUT" && path == "/v1/policies" ->
                        MockResponse().setBody("""{"version":5,"rules":[]}""")
                    request.method == "GET" && path.startsWith("/v1/approvals") ->
                        MockResponse().setBody("""{"approvals":[{"id":"apr-1","tool":"mail_send","action":"{\"to\":\"a@b.c\"}","scope":"tool","state":"pending","expires_at":9999999999999}]}""")
                    request.method == "POST" && path == "/v1/approvals/apr-1/respond" ->
                        MockResponse().setBody("""{"verdict":{"decision":"approve","action_hash":"h"},"approval":{"id":"apr-1","state":"approved"}}""")
                    request.method == "POST" && path.startsWith("/v1/control/") ->
                        MockResponse().setBody("""{"ok":true}""")
                    request.method == "GET" && path.startsWith("/v1/activity") ->
                        MockResponse().setBody("""{"runs":3}""")
                    else -> MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"no"}}""")
                }
            }
        }
    }
    @After fun tearDown() { server.shutdown() }

    private class Ctx(private val answer: String?) : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = answer
        override suspend fun notify(title: String, body: String) {}
    }

    @Test fun policyPushSendsIfMatchWithCurrentRemoteVersion() = runBlocking {
        val doc = PolicyDocument(9, listOf(PolicyRule("r", "global", decision = "allow")))
        val result = ServerPolicySync.push(link, doc)
        assertEquals("synced:5", result)
        val get = requests.first { it.path == "/v1/policies" && it.method == "GET" }
        assertTrue(get.getHeader("Authorization") == "Bearer tok")
        val put = requests.first { it.method == "PUT" }
        assertEquals("4", put.getHeader("If-Match"))
        val body = JSONObject(put.body.readUtf8())
        assertEquals(5, body.getInt("version"))
        assertEquals(1, body.getJSONArray("rules").length())
    }

    @Test fun approvalsPauseResumeAndActivityUseServerWhenConfigured() = runBlocking {
        val approvals = ApprovalStore(settings)
        val local = approvals.create("mail_send", JSONObject().put("to", "local@example.com")).getOrThrow()
        val listed = JSONObject(ApprovalListTool(approvals, link).run(JSONObject(), Ctx("Approve")))
        val arr = listed.getJSONArray("approvals")
        assertTrue((0 until arr.length()).any { arr.getJSONObject(it).optString("id") == local.id })
        assertTrue("listed=$listed requests=${requests.map { it.method + " " + it.path }}", (0 until arr.length()).any { arr.getJSONObject(it).optString("id") == "apr-1" && arr.getJSONObject(it).optString("source") == "server" })
        val responded = JSONObject(ApprovalRespondTool(approvals, link).run(JSONObject().put("id", "apr-1").put("decision", "approve"), Ctx("Approve")))
        assertEquals("approved", responded.getString("state"))
        assertEquals("server", responded.getString("source"))
        assertTrue(requests.any { it.path == "/v1/approvals/apr-1/respond" && it.method == "POST" })
        val store = PolicyStore(settings)
        ServerPolicySync.push(link, PolicyDocument(1, emptyList()))
        val paused = JSONObject(AgentPauseTool(store, link).run(JSONObject().put("scope", "global"), Ctx("Approve")))
        assertEquals("paused", paused.getString("server"))
        assertTrue(requests.any { it.path == "/v1/control/pause" && it.method == "POST" })
        val report = JSONObject(ActivityReportTool(store, com.past9.phoneaos.policy.PolicyGate(store), link).run(JSONObject(), Ctx("Approve")))
        assertEquals(3, report.getJSONObject("server").getInt("runs"))
    }
}
