package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.policy.ApprovalStore
import com.past9.phoneaos.policy.PolicyGate
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.ActivityReportTool
import com.past9.phoneaos.tools.ApprovalListTool
import com.past9.phoneaos.tools.ApprovalRespondTool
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
import java.util.concurrent.TimeUnit

/** App approvals merge local records and the linked personal server, without ever leaking server secrets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PolicyToolsServerApprovalTest {
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer
    private lateinit var link: ServerLink

    @Before fun setUp() {
        settings = SettingsStore(ApplicationProvider.getApplicationContext())
        settings.resetAll()
        server = MockWebServer(); server.start()
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "test-token")
        link = ServerLink(settings)
    }

    @After fun tearDown() { runCatching { server.shutdown() } }

    private class Ctx(private val answer: String? = null) : ToolContext {
        var asks = 0
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? { asks++; return answer }
        override suspend fun notify(title: String, body: String) {}
    }

    private fun approvalJson(id: String, state: String = "pending") = JSONObject()
        .put("id", id).put("tool", "vault_fill").put("action", """{"origin":"https://shop.example"}""")
        .put("state", state).put("created_at", "2026-12-28T10:00:00Z").put("expires_at", "2026-12-28T11:00:00Z")
        .put("nonce", "server-secret-nonce").put("action_hash", "abc123")

    @Test fun listMergesLocalAndServerAndNeverReturnsNonce() = runBlocking {
        val local = ApprovalStore(settings).create("mail_send", JSONObject().put("to", "a@example.com")).getOrThrow()
        server.enqueue(MockResponse().setResponseCode(200).setBody(JSONObject()
            .put("approvals", org.json.JSONArray().put(approvalJson("sv-1"))).toString()))
        val out = JSONObject(ApprovalListTool(ApprovalStore(settings), link, ServerClient()).run(JSONObject(), Ctx()))
        val rows = out.getJSONArray("approvals")
        assertEquals(2, rows.length())
        val localRow = (0 until rows.length()).map { rows.getJSONObject(it) }.first { it.getString("id") == local.id }
        val serverRow = (0 until rows.length()).map { rows.getJSONObject(it) }.first { it.getString("id") == "sv-1" }
        assertEquals("local", localRow.getString("source"))
        assertEquals("server", serverRow.getString("source"))
        assertEquals("vault_fill", serverRow.getString("tool"))
        assertFalse("server nonce must never leave the server", out.toString().contains("server-secret-nonce"))
        assertFalse("server auth token must never be returned", out.toString().contains("test-token"))

        // Server route ignores the query filter, so the client must filter server rows by requested state too.
        server.enqueue(MockResponse().setResponseCode(200).setBody(JSONObject()
            .put("approvals", org.json.JSONArray().put(approvalJson("sv-1"))).toString()))
        val approved = JSONObject(ApprovalListTool(ApprovalStore(settings), link, ServerClient()).run(JSONObject().put("state", "approved"), Ctx()))
        assertEquals(0, approved.getJSONArray("approvals").length())
    }

    @Test fun respondDelegatesUnknownLocalIdToServerAndNeverOnDenialOrDecidedLocal() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(JSONObject()
            .put("verdict", JSONObject().put("decision", "approve"))
            .put("approval", approvalJson("sv-1", "approved")).toString()))
        val ok = JSONObject(ApprovalRespondTool(ApprovalStore(settings), link, ServerClient())
            .run(JSONObject().put("id", "sv-1").put("decision", "approve"), Ctx("Approve")))
        assertEquals("sv-1", ok.getString("id"))
        assertEquals("server", ok.getString("source"))
        assertEquals("approved", ok.getString("state"))
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals("/v1/approvals/sv-1/respond", request.path)
        val body = JSONObject(request.body.readUtf8())
        assertEquals("approve", body.getString("decision"))

        // A non-approved user answer never calls the server.
        val deniedByUser = ApprovalRespondTool(ApprovalStore(settings), link, ServerClient())
            .run(JSONObject().put("id", "sv-2").put("decision", "approve"), Ctx("Decline"))
        assertEquals("The user did not confirm.", deniedByUser)
        assertEquals(1, server.requestCount)

        // Already decided local approvals stay local conflicts and are never delegated.
        val approvals = ApprovalStore(settings)
        val local = approvals.create("mail_send", JSONObject().put("to", "x@example.com")).getOrThrow()
        approvals.respond(local.id, "deny")
        val conflict = ApprovalRespondTool(approvals, link, ServerClient())
            .run(JSONObject().put("id", local.id).put("decision", "approve"), Ctx("Approve"))
        assertTrue(conflict, conflict.startsWith("conflict"))
        assertEquals(1, server.requestCount)
    }

    @Test fun serverFailureInListIsReportedWithoutDroppingLocalApprovals() = runBlocking {
        val local = ApprovalStore(settings).create("mail_send", JSONObject().put("to", "a@example.com")).getOrThrow()
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"unavailable","message":"down"}}"""))
        val out = JSONObject(ApprovalListTool(ApprovalStore(settings), link, ServerClient()).run(JSONObject(), Ctx()))
        assertEquals(1, out.getJSONArray("approvals").length())
        assertEquals(local.id, out.getJSONArray("approvals").getJSONObject(0).getString("id"))
        assertTrue(out.has("serverError"))
    }

    @Test fun activityReportMergesLocalAndServerWithSources() = runBlocking {
        val store = PolicyStore(settings)
        server.enqueue(MockResponse().setResponseCode(200).setBody(JSONObject()
            .put("version", 1).put("summary", JSONObject().put("actionsCount", 3))
            .put("actions", org.json.JSONArray().put(JSONObject().put("id", "a1").put("event", "approval.decide").put("target", "mail_send").put("createdAt", "2026-12-28T10:00:00Z")))
            .put("denials", org.json.JSONArray()).toString()))
        val out = JSONObject(ActivityReportTool(
            store, PolicyGate(store),
            localWeekly = { JSONObject().put("total", 2) },
            serverLink = link,
        ).run(JSONObject(), Ctx()))
        assertEquals(2, out.getJSONObject("local").getInt("total"))
        assertEquals(3, out.getJSONObject("server").getJSONObject("summary").getInt("actionsCount"))
        val sources = out.getJSONArray("sources")
        assertEquals(listOf("local", "server"), (0 until sources.length()).map { sources.getString(it) })
    }
}
