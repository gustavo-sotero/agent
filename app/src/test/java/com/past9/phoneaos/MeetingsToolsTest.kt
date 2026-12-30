package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.MeetingBriefPrepareTool
import com.past9.phoneaos.tools.MeetingFollowupDraftTool
import com.past9.phoneaos.tools.MeetingGetTool
import com.past9.phoneaos.tools.ServerRev2Tools
import com.past9.phoneaos.tools.ServerRoute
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

/** A7.3 meeting tools: brief prepare, get, follow-up draft and provider error mapping. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeetingsToolsTest {
    private lateinit var ctx: Context
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer

    private class Ctx(private val answer: String? = "Approve") : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = answer
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(ctx); settings.resetAll()
        server = MockWebServer(); server.start()
    }

    @After fun tearDown() { server.shutdown() }

    private fun link(meetings: Boolean = true): ServerLink {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        return ServerLink(settings).also { if (meetings) it.setFlag("meetings", true) }
    }

    @Test fun briefPrepareGetAndFollowupDraftCallExpectedRoutes() = runBlocking {
        val route = ServerRoute(link())
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"meeting":{"id":"m1"},"brief":{"citationsCount":2,"empty":false,"sections":{"people":[]}}}"""))
        val brief = MeetingBriefPrepareTool(route).run(JSONObject().put("meeting_id", "m 1"), Ctx())
        assertTrue(brief.contains("citationsCount"))
        val prep = server.takeRequest()
        assertEquals("POST", prep.method)
        assertEquals("/v1/meetings/m+1/brief/prepare", prep.path)

        server.enqueue(MockResponse().setBody("""{"meeting":{"id":"m1","title":"Planning"},"brief":{"citationsCount":0,"empty":true}}"""))
        val detail = MeetingGetTool(route).run(JSONObject().put("meeting_id", "m1"), Ctx())
        assertTrue(detail.contains("Planning"))
        val get = server.takeRequest()
        assertEquals("GET", get.method)
        assertEquals("/v1/meetings/m1", get.path)

        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"draft":{"id":"d1","subject":"Follow-up","body":"Thanks all"},"sent":false}"""))
        val followup = MeetingFollowupDraftTool(route).run(JSONObject().put("meeting_id", "m1"), Ctx())
        assertTrue(followup.contains("Follow-up"))
        val draft = server.takeRequest()
        assertEquals("POST", draft.method)
        assertEquals("/v1/meetings/m1/followup-draft", draft.path)
    }

    @Test fun meetingToolErrorsAreMappedWithoutDroppingCode() = runBlocking {
        val route = ServerRoute(link())
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"meeting_not_found","message":"Meeting not found"}}"""))
        val out = JSONObject(MeetingGetTool(route).run(JSONObject().put("meeting_id", "missing"), Ctx()))
        assertEquals("meeting_not_found", out.getJSONObject("error").getString("code"))
        assertEquals("Meeting not found", out.getJSONObject("error").getString("message"))
    }

    @Test fun meetingToolsAreRegisteredOnlyWhenFlagIsOnAndStaleRouteRefuses() = runBlocking {
        val off = link(meetings = false)
        val namesOff = ServerRev2Tools.advanced(off, LocalVault(settings), FakeBiometricGate()).map { it.spec.name }
        assertFalse(namesOff.any { it.startsWith("meeting_") })
        val off2 = link(meetings = true)
        val namesOn = ServerRev2Tools.advanced(off2, LocalVault(settings), FakeBiometricGate()).map { it.spec.name }
        listOf("meeting_brief_prepare", "meeting_notes_upload", "meeting_get", "meeting_followup_draft").forEach {
            assertTrue("$it missing", it in namesOn)
        }
        assertEquals(0, server.requestCount)

        // With no personal server configured, a stale route refuses honestly and makes no network call.
        settings.resetAll()
        val stale = MeetingBriefPrepareTool(ServerRoute(ServerLink(settings))).run(JSONObject().put("meeting_id", "m1"), Ctx())
        assertTrue(stale, stale.startsWith("server_not_configured"))
        assertEquals(0, server.requestCount)
    }
}
