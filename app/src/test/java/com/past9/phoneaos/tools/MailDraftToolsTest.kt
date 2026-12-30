package com.past9.phoneaos.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.ServerLink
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MailDraftToolsTest {
    private lateinit var context: Context
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer

    private class Ctx : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(context).apply { resetAll() }
        server = MockWebServer().also { it.start() }
    }

    @After fun tearDown() {
        SettingsStore(context).resetAll()
        server.shutdown()
    }

    @Test fun draftListMapsFieldsTrimsPreviewsAppliesLimitAndMarksUntrusted() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "u@example.test", "tok")
        val route = ServerRoute(ServerLink(settings))
        val longBody = "  " + "x".repeat(900) + "  "
        val drafts = org.json.JSONArray().apply {
            for (i in 1..60) put(JSONObject().put("id", "d$i").put("threadId", "t$i").put("to", org.json.JSONArray().put("a@b.test"))
                .put("cc", org.json.JSONArray().put("c@d.test")).put("bcc", org.json.JSONArray().put("e@f.test")).put("subject", "S$i")
                .put("body", longBody).put("state", "draft").put("createdAt", "2026-12-01T00:00:00.000Z")
                .put("assistantDisclosure", true).put("token", "secret-token").put("tokenHash", "secret-hash").put("sentMessageId", JSONObject.NULL))
        }
        server.enqueue(MockResponse().setResponseCode(200).setBody(JSONObject().put("drafts", drafts).toString()))
        val out = MailDraftListTool(route).run(JSONObject(), Ctx())
        assertTrue(out, out.startsWith("[UNTRUSTED EXTERNAL DATA"))
        val json = JSONObject(out.substringAfter("\n"))
        val arr = json.getJSONArray("drafts")
        assertEquals("default limit 20", 20, arr.length())
        val first = arr.getJSONObject(0)
        assertEquals("d1", first.getString("id"))
        assertEquals("t1", first.getString("thread_id"))
        assertEquals("a@b.test", first.getJSONArray("to").getString(0))
        assertEquals("c@d.test", first.getJSONArray("cc").getString(0))
        assertEquals("e@f.test", first.getJSONArray("bcc").getString(0))
        assertEquals("S1", first.getString("subject"))
        assertEquals("body preview is trimmed before truncating", "x".repeat(500), first.getString("body"))
        assertEquals("draft", first.getString("state"))
        assertEquals("2026-12-01T00:00:00.000Z", first.getString("created_at"))
        assertFalse(first.has("assistantDisclosure"))
        assertFalse(first.has("token"))
        assertFalse(first.has("tokenHash"))
        assertFalse(out.contains("secret-token"))
        assertFalse(out.contains("secret-hash"))
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/v1/mail/drafts", req.path)

        server.enqueue(MockResponse().setResponseCode(200).setBody(JSONObject().put("drafts", drafts).toString()))
        val limited = JSONObject(MailDraftListTool(route).run(JSONObject().put("limit", 999), Ctx()).substringAfter("\n"))
        assertEquals("max limit 50", 50, limited.getJSONArray("drafts").length())
        server.takeRequest()
        Unit
    }

    @Test fun draftCancelPostsCancelAndPassesErrorsThrough() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "u@example.test", "tok")
        val route = ServerRoute(ServerLink(settings))
        val tool = MailDraftCancelTool(route)
        assertTrue(JSONObject(tool.run(JSONObject(), Ctx())).has("error"))

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"draft":{"id":"d1","state":"draft"}}"""))
        assertEquals("Cancelled draft d1.", tool.run(JSONObject().put("id", "d1"), Ctx()))
        var req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/mail/drafts/d1/cancel", req.path)

        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"mail_draft_not_found","message":"Draft not found"}}"""))
        val missing = JSONObject(tool.run(JSONObject().put("id", "nope"), Ctx()))
        assertEquals("mail_draft_not_found", missing.getJSONObject("error").getString("code"))

        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":{"code":"mail_draft_not_draft","message":"Draft is already sent"}}"""))
        val sent = JSONObject(tool.run(JSONObject().put("id", "d2"), Ctx()))
        assertEquals("mail_draft_not_draft", sent.getJSONObject("error").getString("code"))
        server.takeRequest(); server.takeRequest()

        val unlinked = MailDraftCancelTool(ServerRoute(ServerLink(SettingsStore(context).apply { resetAll() })))
        assertTrue(unlinked.run(JSONObject().put("id", "d1"), Ctx()).startsWith("server_not_configured"))
        val unlinkedList = MailDraftListTool(ServerRoute(ServerLink(SettingsStore(context).apply { resetAll() })))
        assertTrue(unlinkedList.run(JSONObject(), Ctx()).startsWith("server_not_configured"))
    }
}
