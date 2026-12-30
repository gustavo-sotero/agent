package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.browser.BrowserWhere
import com.past9.phoneaos.checkout.CheckoutCapture
import com.past9.phoneaos.checkout.FakeCheckoutCapture
import com.past9.phoneaos.checkout.RemoteCheckoutCapture
import com.past9.phoneaos.checkout.RoutedCheckoutCapture
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.RemoteBrowserBackend
import com.past9.phoneaos.server.RemoteBrowserSessions
import com.past9.phoneaos.server.RemoteBrowserStream
import com.past9.phoneaos.server.RemoteBrowserStreamRegistry
import com.past9.phoneaos.server.RemoteInputAck
import com.past9.phoneaos.server.RemoteStreamState
import com.past9.phoneaos.server.ServerException
import com.past9.phoneaos.server.RemoteTakeoverGrants
import com.past9.phoneaos.server.ServerLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.past9.phoneaos.tools.BrowserOpenTool
import com.past9.phoneaos.tools.BrowserSessionForgetTool
import com.past9.phoneaos.tools.BrowserSessionListTool
import com.past9.phoneaos.tools.BrowserTakeoverStartTool
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.FakeBiometricGate
import com.past9.phoneaos.tools.BrowserTakeoverStopTool
import com.past9.phoneaos.tools.RemoteBrowserTools
import com.past9.phoneaos.tools.ServerRev2Tools
import com.past9.phoneaos.vault.LocalVault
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
import java.util.Collections
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteBrowserBackendTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore
    private val jobs = Collections.synchronizedList(mutableListOf<JSONObject>())
    private val requests = Collections.synchronizedList(mutableListOf<Pair<String, String>>())

    private class Ctx(private val answer: String?) : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = answer
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        RemoteTakeoverGrants.clearAll()
        RemoteBrowserStreamRegistry.clearForTest()
        RemoteBrowserSessions.clear()
        jobs.clear(); requests.clear()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val method = request.method.orEmpty()
                val path = request.path.orEmpty()
                requests += method to path
                val body = request.body.readUtf8()
                return when {
                    method == "GET" && path.endsWith("/v1/browser/sessions") -> MockResponse().setBody("""
                        {"sessions":[{"id":"bs1","site":"https://example.test","origin":"https://example.test","profile":"default","status":"active",
                          "lastUsedAt":"2026-12-17T10:00:00Z","expiresAt":"2099-01-01T00:00:00Z","hasProfile":true,
                          "createdAt":"2026-12-17T09:00:00Z","updatedAt":"2026-12-17T10:00:00Z"}],"maxSessions":4}
                    """)
                    method == "POST" && path.endsWith("/v1/browser/sessions") -> MockResponse().setResponseCode(201).setBody("""
                        {"session":{"id":"bs2","site":"https://shop.test","origin":"https://shop.test","profile":"default","status":"active"},"evicted":[]}
                    """)
                    method == "POST" && path.endsWith("/v1/browser/jobs") -> {
                        val b = JSONObject(body); jobs += b
                        val type = b.optJSONArray("actions")?.optJSONObject(0)?.optString("type")
                        val lastText = when (type) {
                            "snapshot" -> """{"ok":true,"url":"https://example.test/","title":"Example","refs":[{"ref":"1","role":"link","name":"More","tag":"a","text":"More"}],"els":"[1] link \"More\"","text":"Example Domain","truncated":false,"refsTruncated":false}"""
                            "dialog" -> """{"ok":true,"answered":true,"kind":"confirm","action":"accept","result":{"answered":true}}"""
                            else -> """{"url":"https://example.test/","title":"Example","text":"Example Domain"}"""
                        }
                        val result = JSONObject().put("texts", JSONArray().put(JSONObject(lastText))).put("lastText", lastText)
                            .put("screenshots", JSONArray()).put("steps", 1)
                        MockResponse().setBody(JSONObject().put("job", JSONObject().put("id", "j1").put("state", "done").put("result", result))
                            .put("existing", false).toString())
                    }
                    method == "DELETE" && path.contains("/v1/browser/sessions/bs1") -> MockResponse().setBody("""{"ok":true,"id":"bs1","status":"revoked","profileWiped":true}""")
                    method == "POST" && path.endsWith("/v1/browser/sessions/bs1/takeover") -> MockResponse().setBody("""
                        {"ok":true,"grant":{"id":"big1","sessionId":"bs1","state":"active","expiresAt":"2099-01-01T00:00:00Z"},"paused":true,"readOnly":false}
                    """)
                    method == "POST" && path.endsWith("/v1/browser/sessions/bs1/release") -> MockResponse().setBody("""{"ok":true,"released":true,"resumed":true,"durationMs":5}""")
                    else -> MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"$method $path"}}""")
                }
            }
        }
        server.start()
        settings = SettingsStore(ApplicationProvider.getApplicationContext<Context>()); settings.resetAll()
    }

    @After fun tearDown() {
        RemoteTakeoverGrants.clearAll()
        RemoteBrowserStreamRegistry.clearForTest()
        RemoteBrowserSessions.clear()
        server.shutdown()
    }

    private fun signedIn(): ServerLink {
        HandoffStore(settings).save(server.url("/").toString(), "a@b.c", "tok")
        val link = ServerLink(settings)
        link.setFlag("remote_browser", true)
        return link
    }

    private fun backend(link: ServerLink, sender: (suspend (String, String, JSONObject) -> JSONObject)? = null): RemoteBrowserBackend =
        RemoteBrowserBackend(link, pollDelayMs = 0, maxPolls = 2, inputSender = sender)

    @Test fun noServerMeansNoRemoteToolsAndWhereFallsBackToPhoneWithExplanation() {
        val link = ServerLink(settings)
        assertTrue(ServerRev2Tools.advanced(link, LocalVault(settings)).isEmpty())
        val fallback = BrowserWhere.decide("server", serverConfigured = false)
        assertFalse(fallback.useServer); assertEquals("phone", fallback.where)
        assertTrue(fallback.note!!.contains("not configured")); assertTrue(fallback.note!!.contains("phone"))
        assertTrue(BrowserWhere.decide("server", true).useServer)
        assertFalse(BrowserWhere.decide(null, true).useServer)
        val unknown = BrowserWhere.decide("moon", true)
        assertFalse(unknown.useServer); assertTrue(unknown.note!!.contains("Unknown"))
        assertEquals(0, server.requestCount)
    }

    @Test fun remoteToolsRegisterOnlyWithServerAndNamesAreCovered() = runBlocking {
        val link = signedIn()
        val names = ServerRev2Tools.advanced(link, LocalVault(settings)).map { it.spec.name }
        RemoteBrowserTools.names.forEach { assertTrue("$it missing", it in names) }
        assertTrue("vault_payment_request" in names)
        val ctx = Ctx(null)
        assertTrue(BrowserSessionListTool(backend(link)).run(JSONObject(), ctx).contains("\"bs1\""))
    }

    @Test fun snapshotFillAndScriptSpeakTheSharedContract() = runBlocking {
        val link = signedIn()
        val b = backend(link)
        val opened = JSONObject(b.open("https://example.test/"))
        assertEquals("server", opened.getString("where"))
        assertEquals("bs1", opened.getString("sessionId"))
        assertEquals("Example Domain", opened.getJSONObject("snapshot").getString("text"))
        val openJob = jobs.last()
        assertEquals("bs1", openJob.getString("sessionId"))
        assertEquals("goto", openJob.getJSONArray("actions").getJSONObject(0).getString("type"))
        assertEquals("https://example.test/", openJob.getJSONArray("actions").getJSONObject(0).getString("url"))

        val snap = JSONObject(b.snapshot("full", 1200))
        assertEquals("https://example.test/", snap.getString("url"))
        assertEquals("Example", snap.getString("title"))
        val snapAction = jobs.last().getJSONArray("actions").getJSONObject(0)
        assertEquals("snapshot", snapAction.getString("type"))
        assertEquals("full", snapAction.getString("mode"))
        assertFalse(snapAction.has("script"))
        assertEquals(1, snap.getJSONArray("refs").length())

        val fill = JSONObject(b.fill(JSONObject().put("fields", JSONArray().put(JSONObject().put("ref", "#email").put("value", "a@b.c")))))
        assertTrue(fill.getBoolean("ok"))
        assertEquals("#email", fill.getJSONArray("filled").getString(0))
        val typeAction = jobs.last().getJSONArray("actions").getJSONObject(0)
        assertEquals("type", typeAction.getString("type")); assertEquals("#email", typeAction.getString("selector")); assertEquals("a@b.c", typeAction.getString("text"))

        val scriptOut = JSONObject(b.script(JSONObject().put("steps", JSONArray()
            .put(JSONObject().put("op", "navigate").put("url", "https://example.test/next"))
            .put(JSONObject().put("op", "click").put("selector", "a.more"))
            .put(JSONObject().put("op", "evaluate").put("expr", "document.title")))))
        assertTrue(scriptOut.getBoolean("ok"))
        assertEquals(3, scriptOut.getInt("completedSteps"))
        val acts = jobs.last().getJSONArray("actions")
        assertEquals("goto", acts.getJSONObject(0).getString("type"))
        assertEquals("click", acts.getJSONObject(1).getString("type")); assertEquals("a.more", acts.getJSONObject(1).getString("selector"))
        assertEquals("script", acts.getJSONObject(2).getString("type")); assertEquals("document.title", acts.getJSONObject(2).getString("script"))
    }

    @Test fun remoteFillAndScriptRefuseSecretsAndSubmit() = runBlocking {
        val b = backend(signedIn())
        b.open("https://example.test/")
        val before = jobs.size
        val secretFill = JSONObject(b.fill(JSONObject().put("fields", JSONArray().put(JSONObject().put("ref", "#password").put("value", "canary")))))
        assertFalse(secretFill.getBoolean("ok")); assertEquals("forbidden_field", secretFill.getJSONObject("error").getString("code"))
        assertFalse(secretFill.toString().contains("canary"))
        val submit = JSONObject(b.fill(JSONObject().put("submit", true).put("fields", JSONArray().put(JSONObject().put("ref", "#name").put("value", "x")))))
        assertFalse(submit.getBoolean("ok")); assertEquals("submit_forbidden", submit.getJSONObject("error").getString("code"))
        val scriptSecret = JSONObject(b.script(JSONObject().put("steps", JSONArray().put(JSONObject().put("op", "type").put("selector", "#cvv").put("text", "123")))))
        assertFalse(scriptSecret.getBoolean("ok")); assertEquals("forbidden_field", scriptSecret.getJSONObject("error").getString("code"))
        assertEquals(before, jobs.size)
        val select = b.select("#country", null, "BR", null)
        assertTrue(select.getBoolean("ok"))
        val check = b.check(null, "[data-agent-ref=\"3\"]", true)
        assertTrue(check.getBoolean("ok"))
        val dialog = b.dialog("accept", null)
        assertTrue(dialog.getBoolean("ok"))
        assertTrue(dialog.getBoolean("answered"))
        assertEquals("server", dialog.getString("where"))
        assertEquals("dialog", jobs.last().getJSONArray("actions").getJSONObject(0).getString("type"))
        val schema = BrowserOpenTool(ApplicationProvider.getApplicationContext<Context>()).spec.schema
        val where = schema.getJSONObject("properties").getJSONObject("where")
        assertEquals("string", where.getString("type"))
        val enum = where.getJSONArray("enum")
        assertEquals("phone", enum.getString(0)); assertEquals("server", enum.getString(1))
    }

    @Test fun sessionListForgetRevokesWipesAndClearsCacheAndGrants() = runBlocking {
        val link = signedIn()
        val b = backend(link)
        b.open("https://example.test/")
        assertNotNull(b.cachedSessionId)
        assertTrue(JSONObject(b.listSessions().toString()).getJSONArray("sessions").getJSONObject(0).getString("id") == "bs1")
        val forgotten = b.forget("bs1")
        assertTrue(forgotten.getBoolean("ok")); assertTrue(forgotten.getBoolean("forgotten"))
        assertEquals("bs1", forgotten.getString("id"))
        val del = requests.last(); assertEquals("DELETE", del.first); assertTrue(del.second.contains("/v1/browser/sessions/bs1"))
        assertNull(b.cachedSessionId)
        RemoteTakeoverGrants.put("bs1", "big1", System.currentTimeMillis() + 60_000)
        b.forget("bs1")
        assertNull(RemoteTakeoverGrants.active("bs1", System.currentTimeMillis()))
        val toolOut = JSONObject(BrowserSessionForgetTool(b, FakeBiometricGate(BiometricOutcome.APPROVED)).run(JSONObject().put("session_id", "bs1"), Ctx("Approve")))
        assertTrue(toolOut.getBoolean("forgotten"))
    }

    @Test fun takeoverRequiresUserApprovalAndInputIsRejectedWithoutActiveGrant() = runBlocking {
        val link = signedIn()
        val forwarded = Collections.synchronizedList(mutableListOf<Triple<String, String, JSONObject>>())
        val b = backend(link) { sid, grant, action -> forwarded += Triple(sid, grant, action); JSONObject().put("forwarded", true) }
        val start = BrowserTakeoverStartTool(b, FakeBiometricGate(BiometricOutcome.APPROVED))
        val input = JSONObject().put("session_id", "bs1").put("ttl_seconds", 30)
        val noCard = start.run(input, Ctx(null))
        assertTrue(noCard.startsWith("approval_required"))
        assertTrue(start.run(input, Ctx("Decline")).startsWith("policy_denied"))
        assertTrue("no takeover call without approval", requests.none { it.second.contains("/takeover") })

        assertFalse(b.sendTakeoverInput("bs1", null, JSONObject().put("type", "click")).getBoolean("ok"))
        assertEquals("input_grant_required", b.sendTakeoverInput("bs1", null, JSONObject().put("type", "click")).getString("error"))
        assertTrue(forwarded.isEmpty())

        val approved = JSONObject(start.run(input, Ctx("Approve")))
        assertTrue(approved.getBoolean("ok")); assertTrue(approved.getBoolean("grantActive"))
        assertTrue(approved.getBoolean("humanControl")); assertTrue(approved.getBoolean("paused"))
        assertFalse("grant token must not be returned to the model", approved.toString().contains("big1"))
        val grant = RemoteTakeoverGrants.active("bs1", System.currentTimeMillis())
        assertNotNull(grant)
        assertEquals("big1", grant!!.grantId)
        val wrong = b.sendTakeoverInput("bs1", "other", JSONObject().put("type", "click"))
        assertFalse(wrong.getBoolean("ok")); assertEquals("binding_mismatch", wrong.getString("error"))
        val sent = b.sendTakeoverInput("bs1", grant.grantId, JSONObject().put("type", "click").put("x", 10).put("y", 20))
        assertTrue(sent.getBoolean("ok")); assertTrue(forwarded.single().third.has("x"))
        assertFalse(forwarded.single().third.toString().contains("big1"))

        val stopped = JSONObject(BrowserTakeoverStopTool(b).run(JSONObject().put("session_id", "bs1"), Ctx(null)))
        assertTrue(stopped.getBoolean("released")); assertTrue(stopped.getBoolean("readOnly"))
        assertTrue(requests.any { it.second.contains("/release") })
        assertFalse(b.sendTakeoverInput("bs1", grant.grantId, JSONObject().put("type", "click")).getBoolean("ok"))
    }

    @Test fun expiredGrantRejectsInput() = runBlocking {
        var now = 1000L
        val link = signedIn()
        val b = RemoteBrowserBackend(link, pollDelayMs = 0, clock = { now })
        RemoteTakeoverGrants.put("bs1", "big1", 2000L)
        now = 3000L
        val out = b.sendTakeoverInput("bs1", "big1", JSONObject().put("type", "key"))
        assertFalse(out.getBoolean("ok")); assertEquals("input_grant_required", out.getString("error"))
    }

    @Test fun forbiddenActionsAreRejectedLocallyBeforeAnySenderOrStream() = runBlocking {
        val link = signedIn()
        val forwarded = Collections.synchronizedList(mutableListOf<Triple<String, String, JSONObject>>())
        val b = backend(link) { sid, grant, action -> forwarded += Triple(sid, grant, action); JSONObject().put("forwarded", true) }
        RemoteTakeoverGrants.put("bs1", "big1", System.currentTimeMillis() + 60_000)
        listOf("script", "evaluate", "download", "uploadFile", "fileChooser", "input", "focus").forEach { type ->
            val action = JSONObject().put("type", type)
            if (type == "script") action.put("script", "document.cookie")
            val out = b.sendTakeoverInput("bs1", "big1", action)
            assertFalse("$type must be rejected", out.getBoolean("ok"))
            assertEquals("input_rejected", out.getString("error"))
        }
        assertTrue("forbidden actions must never reach the sender", forwarded.isEmpty())
        RemoteTakeoverGrants.put("bs1", "expired", 2_000L)
        val expired = RemoteBrowserBackend(link, pollDelayMs = 0, clock = { 3_000L })
        val old = expired.sendTakeoverInput("bs1", "expired", JSONObject().put("type", "click"))
        assertFalse(old.getBoolean("ok")); assertEquals("input_grant_required", old.getString("error"))
        assertTrue("expired grant must never reach the sender", forwarded.isEmpty())
    }

    @Test fun closedStreamClearsLocalGrantAndRejectsFurtherInput() = runBlocking {
        val link = signedIn()
        val fake = FakeStreamChannel()
        val b = RemoteBrowserBackend(link, pollDelayMs = 0, maxPolls = 2, streamFactory = { fake })
        b.openStream("bs1")
        RemoteTakeoverGrants.put("bs1", "big1", System.currentTimeMillis() + 60_000)
        assertTrue(b.hasActiveGrant("bs1"))
        fake.flow.value = RemoteStreamState.Closed(4408, "idle_timeout")
        assertFalse("closed stream must clear the local grant", b.hasActiveGrant("bs1"))
        assertNull(RemoteTakeoverGrants.active("bs1", System.currentTimeMillis()))
        val out = b.sendTakeoverInput("bs1", "big1", JSONObject().put("type", "click"))
        assertFalse(out.getBoolean("ok")); assertEquals("input_grant_required", out.getString("error"))
        assertTrue(fake.sent.isEmpty())
    }

    private class FakeStreamChannel(initial: RemoteStreamState = RemoteStreamState.Live(readOnly = false, frame = null)) : RemoteBrowserStream {
        val flow = MutableStateFlow(initial)
        override val state: StateFlow<RemoteStreamState> = flow
        var connects = 0
        var closes = 0
        var throwCode: String? = null
        val sent = Collections.synchronizedList(mutableListOf<Pair<String, JSONObject>>())
        override fun connect(sessionId: String) { connects++ }
        override suspend fun sendInput(grantId: String, action: JSONObject): RemoteInputAck {
            throwCode?.let { throw ServerException(it, "The host rejected the input.") }
            if (flow.value !is RemoteStreamState.Live)
                throw ServerException("input_stream_unavailable", "The browser stream is not connected.")
            sent += grantId to JSONObject(action.toString())
            return RemoteInputAck(grantId, action.optString("type", "click"))
        }
        override fun disconnect() { closes++; flow.value = RemoteStreamState.Closed(1000, "client_closed") }
    }

    @Test fun productionStreamWiringForwardsInputWithGrantAndClosesOnRelease() = runBlocking {
        val link = signedIn()
        val fake = FakeStreamChannel()
        val b = RemoteBrowserBackend(link, pollDelayMs = 0, maxPolls = 2, streamFactory = { fake })
        val channel = b.openStream("bs1")
        assertEquals(1, fake.connects)
        assertEquals(fake, channel)
        val noGrant = b.sendTakeoverInput("bs1", null, JSONObject().put("type", "click"))
        assertFalse(noGrant.getBoolean("ok")); assertEquals("input_grant_required", noGrant.getString("error"))
        assertTrue(fake.sent.isEmpty())

        val takeover = b.startTakeover("bs1", 30)
        assertTrue(takeover.getBoolean("ok"))
        assertTrue(b.hasActiveGrant("bs1"))
        val sent = b.sendTakeoverInput("bs1", null, JSONObject().put("type", "type").put("text", "hello"))
        assertTrue(sent.getBoolean("ok"))
        assertEquals(1, fake.sent.size)
        assertEquals("big1", fake.sent.single().first)
        assertEquals("hello", fake.sent.single().second.getString("text"))
        assertFalse("grant id must not leak in the input result", sent.toString().contains("big1"))

        val released = b.stopTakeover("bs1")
        assertTrue(released.getBoolean("ok"))
        assertFalse(b.hasActiveGrant("bs1"))
        assertEquals(1, fake.closes)
        val after = b.sendTakeoverInput("bs1", "big1", JSONObject().put("type", "click"))
        assertFalse(after.getBoolean("ok")); assertEquals("input_grant_required", after.getString("error"))
    }

    @Test fun inputWithoutConnectedStreamReportsInputStreamUnavailableHonestly() = runBlocking {
        val link = signedIn()
        val fake = FakeStreamChannel(RemoteStreamState.Connecting)
        val b = RemoteBrowserBackend(link, pollDelayMs = 0, maxPolls = 2, streamFactory = { fake })
        b.openStream("bs1")
        RemoteTakeoverGrants.put("bs1", "big1", System.currentTimeMillis() + 60_000)
        val out = b.sendTakeoverInput("bs1", "big1", JSONObject().put("type", "key").put("key", "Enter"))
        assertFalse(out.getBoolean("ok"))
        assertEquals("input_stream_unavailable", out.getString("error"))
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun forgetClosesAttachedStreamAndClearsGrant() = runBlocking {
        val link = signedIn()
        val fake = FakeStreamChannel()
        val b = RemoteBrowserBackend(link, pollDelayMs = 0, maxPolls = 2, streamFactory = { fake })
        b.openStream("bs1")
        RemoteTakeoverGrants.put("bs1", "big1", System.currentTimeMillis() + 60_000)
        val res = b.forget("bs1")
        assertTrue(res.getBoolean("forgotten"))
        assertEquals(1, fake.closes)
        assertNull(RemoteTakeoverGrants.active("bs1", System.currentTimeMillis()))
    }

    @Test fun serverStreamErrorCodesMapToSpecificBackendErrors() = runBlocking {
        val link = signedIn()
        val cases = listOf(
            "input_grant_expired" to "input_grant_required",
            "input_grant_released" to "input_grant_required",
            "input_binding_mismatch" to "binding_mismatch",
            "input_paused" to "paused",
            "input_action_forbidden" to "input_rejected",
            "input_text_too_large" to "input_rejected",
            "input_stream_unavailable" to "input_stream_unavailable",
        )
        val b = RemoteBrowserBackend.wired(link)
        for ((serverCode, expected) in cases) {
            val fake = FakeStreamChannel()
            fake.throwCode = serverCode
            RemoteBrowserStreamRegistry.attach("bs1", fake)
            try {
                RemoteTakeoverGrants.put("bs1", "big1", System.currentTimeMillis() + 60_000)
                val out = b.sendTakeoverInput("bs1", null, JSONObject().put("type", "click").put("x", 1).put("y", 1))
                assertFalse("$serverCode must fail", out.getBoolean("ok"))
                assertEquals("$serverCode mapping", expected, out.getString("error"))
            } finally {
                RemoteBrowserStreamRegistry.detach("bs1")
            }
        }
    }

    @Test fun closeStreamDisconnectsRegistryStreamOwnedByAnotherBackend() = runBlocking {
        val link = signedIn()
        val fake = FakeStreamChannel()
        RemoteBrowserStreamRegistry.attach("bs1", fake)
        RemoteTakeoverGrants.put("bs1", "big1", System.currentTimeMillis() + 60_000)
        RemoteBrowserBackend.wired(link).closeStream("bs1")
        assertEquals(1, fake.closes)
        assertNull(RemoteBrowserStreamRegistry.attached("bs1"))
        assertNull(RemoteTakeoverGrants.active("bs1", System.currentTimeMillis()))
    }

    @Test fun wiredBackendUsesRegistryStreamForGrantedInput() = runBlocking {
        val link = signedIn()
        val fake = FakeStreamChannel()
        RemoteBrowserStreamRegistry.attach("bs1", fake)
        val b = RemoteBrowserBackend.wired(link)
        RemoteTakeoverGrants.put("bs1", "big1", System.currentTimeMillis() + 60_000)
        val sent = b.sendTakeoverInput("bs1", null, JSONObject().put("type", "key").put("key", "Enter"))
        assertTrue(sent.getBoolean("ok"))
        assertEquals(1, fake.sent.size)
        assertEquals("big1", fake.sent.single().first)
        RemoteBrowserStreamRegistry.detach("bs1")
    }

    @Test fun browserOpenWhereServerUsesRemoteBackendWhenConfigured() = runBlocking {
        val link = signedIn()
        val b = backend(link)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val out = JSONObject(BrowserOpenTool(ctx, remoteBackend = { b }).run(JSONObject().put("url", "https://example.test/").put("where", "server"), Ctx(null)))
        assertEquals("server", out.getString("where"))
        assertEquals("bs1", out.getString("sessionId"))
        val local = BrowserWhere.decide("server", false)
        assertFalse(local.useServer); assertEquals("phone", local.where)
    }

    @Test fun browserFollowUpToolsUseActiveRemoteSessionAndClearOnPhoneOpen() = runBlocking {
        val link = signedIn()
        val b = backend(link)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.past9.phoneaos.tools.BrowserTool.remoteAgents.clear()
        try {
            val opened = JSONObject(com.past9.phoneaos.tools.BrowserOpenTool(ctx, remoteBackend = { b })
                .run(JSONObject().put("url", "https://example.test/").put("where", "server"), Ctx(null)))
            assertEquals("server", opened.getString("where"))
            val read = JSONObject(com.past9.phoneaos.tools.BrowserReadTool(ctx).run(JSONObject().put("mode", "full"), Ctx(null)))
            assertEquals("server", read.getString("where"))
            assertEquals("Example Domain", read.getString("text"))
            val requestsBefore = requests.size
            val snapJob = jobs.last()
            assertEquals("snapshot", snapJob.getJSONArray("actions").getJSONObject(0).getString("type"))
            assertEquals("bs1", snapJob.getString("sessionId"))
            assertTrue(requests.size > requestsBefore - 1)
            val selected = JSONObject(com.past9.phoneaos.tools.BrowserSelectTool(ctx)
                .run(JSONObject().put("selector", "#size").put("value", "m"), Ctx(null)))
            assertTrue(selected.toString(), selected.optBoolean("ok"))
            assertEquals("server", selected.getString("where"))
            com.past9.phoneaos.tools.BrowserTool.clearRemote("main")
            assertFalse("main" in com.past9.phoneaos.tools.BrowserTool.remoteAgents)
        } finally {
            com.past9.phoneaos.tools.BrowserTool.remoteAgents.clear()
        }
    }

    @Test fun remoteCheckoutCapturePostsFixedScriptJobAndSelectionSharesSessionAcrossWiredBackends() = runBlocking {
        val link = signedIn()
        val opener = RemoteBrowserBackend.wired(link, pollDelayMs = 0, maxPolls = 2, clock = { 1_700_000_000_500L })
        val capturedPage = JSONObject().put("origin", "https://example.test").put("url", "https://example.test/cart")
            .put("capturedAt", 1_700_000_000_000L).put("merchant", "Example Shop").put("currency", "BRL")
            .put("dataTotals", JSONArray().put(JSONObject().put("text", "129,90").put("currency", "BRL")))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val method = request.method.orEmpty()
                val path = request.path.orEmpty()
                requests += method to path
                val body = request.body.readUtf8()
                return when {
                    method == "GET" && path.endsWith("/v1/browser/sessions") -> MockResponse().setBody("""{"sessions":[{"id":"bs1","site":"https://example.test","origin":"https://example.test","profile":"default","status":"active"}],"maxSessions":4}""")
                    method == "POST" && path.endsWith("/v1/browser/jobs") -> {
                        val b = JSONObject(body); jobs += b
                        val actions = b.getJSONArray("actions")
                        val isCapture = actions.length() == 1 && actions.getJSONObject(0).optString("script") == CheckoutCapture.JS
                        val result = if (isCapture) JSONObject().put("lastText", capturedPage.toString())
                            else JSONObject().put("lastText", """{"url":"https://example.test/","title":"Example","text":"Example Domain"}""")
                        MockResponse().setBody(JSONObject().put("job", JSONObject().put("id", "j${jobs.size}").put("state", "done").put("result", result)).toString())
                    }
                    method == "DELETE" && path.contains("/v1/browser/sessions/bs1") -> MockResponse().setBody("""{"ok":true,"id":"bs1","status":"revoked","profileWiped":true}""")
                    else -> MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"$method $path"}}""")
                }
            }
        }
        opener.open("https://example.test/")
        assertEquals("bs1", opener.cachedSessionId)
        // A separate wired backend (as used by browser_open/server tools/checkout) sees the same active session.
        val checkoutBackend = RemoteBrowserBackend.wired(link, pollDelayMs = 0, maxPolls = 2, clock = { 1_700_000_000_500L })
        assertEquals("bs1", checkoutBackend.cachedSessionId)
        assertEquals("https://example.test", checkoutBackend.cachedOrigin)
        assertEquals("https://example.test/", checkoutBackend.cachedUrl)

        val local = FakeCheckoutCapture(JSONObject().put("origin", "https://local.example").put("url", "https://local.example/cart")
            .put("merchant", "Local Shop").put("currency", "BRL")
            .put("dataTotals", JSONArray().put(JSONObject().put("text", "50,00").put("currency", "BRL"))))
        val routed = RoutedCheckoutCapture(
            local = local,
            remote = RemoteCheckoutCapture(checkoutBackend),
            remoteActive = { link.flag("remote_browser") && checkoutBackend.cachedSessionId != null },
        )
        val captured = routed.capture()
        assertNotNull(captured)
        assertEquals(0, local.captures)
        val captureJob = jobs.last()
        assertEquals("bs1", captureJob.getString("sessionId"))
        val action = captureJob.getJSONArray("actions").getJSONObject(0)
        assertEquals("script", action.getString("type"))
        assertEquals(CheckoutCapture.JS, action.getString("script"))
        // Native URL/time provenance parity with LocalCheckoutCapture (outside the page script).
        assertEquals("https://example.test/", captured!!.getString("nativeUrl"))
        assertEquals(1_700_000_000_500L, captured!!.getLong("nativeCapturedAt"))
        val parsed = CheckoutCapture.captured(captured!!, nowMs = 1_700_000_001_000L)
        assertTrue(parsed.error ?: "", parsed.ok)
        assertEquals("Example Shop", parsed.quote!!.merchant)
        assertEquals(12990, parsed.quote!!.totalCents)

        // Without an active remote session/flag the same routing falls back to the local phone WebView.
        val inactive = RoutedCheckoutCapture(
            local = local,
            remote = RemoteCheckoutCapture(checkoutBackend),
            remoteActive = { link.flag("remote_browser") && false },
        )
        assertNotNull(inactive.capture())
        assertEquals(1, local.captures)

        val jobsBefore = jobs.size
        checkoutBackend.forget("bs1")
        assertNull("forget clears the shared session for every wired backend", opener.cachedSessionId)
        assertNull(checkoutBackend.cachedSessionId)
        assertEquals(jobsBefore, jobs.size)
    }
}
