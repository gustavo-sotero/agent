package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.browser.BrowserWhere
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.RemoteBrowserBackend
import com.past9.phoneaos.server.RemoteTakeoverGrants
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.BrowserOpenTool
import com.past9.phoneaos.tools.BrowserReadTool
import com.past9.phoneaos.tools.BrowserClickTool
import com.past9.phoneaos.tools.BrowserTypeTool
import com.past9.phoneaos.tools.BrowserFillTool
import com.past9.phoneaos.tools.BrowserScriptTool
import com.past9.phoneaos.tools.BrowserSelectTool
import com.past9.phoneaos.tools.BrowserCheckTool
import com.past9.phoneaos.tools.BrowserDialogTool
import com.past9.phoneaos.tools.BrowserSessionForgetTool
import com.past9.phoneaos.tools.BrowserSessionListTool
import com.past9.phoneaos.tools.BrowserTakeoverStartTool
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
                        MockResponse().setBody("""{"job":{"id":"j1","state":"done","result":{"texts":["{\"url\":\"https://example.test/\",\"title\":\"Example\",\"text\":\"Example Domain\"}"],"lastText":"{\"url\":\"https://example.test/\",\"title\":\"Example\",\"text\":\"Example Domain\"}","screenshots":[],"steps":1}},"existing":false}""")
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
        val script = jobs.last().getJSONArray("actions").getJSONObject(0).getString("script")
        assertTrue(script.contains("location.href")); assertTrue(script.contains("slice(0,1200)"))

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
        assertTrue("remote dialog accept maps to the server dialog action", b.dialog("accept", null).getBoolean("ok"))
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
        val toolOut = JSONObject(BrowserSessionForgetTool(b).run(JSONObject().put("session_id", "bs1"), Ctx(null)))
        assertTrue(toolOut.getBoolean("forgotten"))
    }

    @Test fun takeoverRequiresUserApprovalAndInputIsRejectedWithoutActiveGrant() = runBlocking {
        val link = signedIn()
        val forwarded = Collections.synchronizedList(mutableListOf<Triple<String, String, JSONObject>>())
        val b = backend(link) { sid, grant, action -> forwarded += Triple(sid, grant, action); JSONObject().put("forwarded", true) }
        val start = BrowserTakeoverStartTool(b)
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

    @Test fun browserOpenWhereServerUsesRemoteBackendWhenConfigured() = runBlocking {
        val link = signedIn()
        val b = backend(link)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val out = JSONObject(BrowserOpenTool(ctx, remoteBackend = { b }).run(JSONObject().put("url", "https://example.test/").put("where", "server"), Ctx(null)))
        assertEquals("server", out.getString("where"))
        assertEquals("bs1", out.getString("sessionId"))
        val local = BrowserWhere.decide("server", false)
        assertFalse(local.useServer); assertEquals("phone", local.where)
        val off = BrowserWhere.decide("server", true, flagEnabled = false)
        assertFalse(off.useServer); assertEquals("phone", off.where); assertTrue(off.note!!.contains("off"))
        assertTrue(BrowserWhere.decide("server", true, flagEnabled = true).useServer)
    }

    @Test fun browserToolsRouteThroughRemoteBackendWithStableRefsDiffAndDialogs() = runBlocking {
        val link = signedIn()
        val srv = MockWebServer()
        val readTexts = ArrayDeque(listOf(
            """{"url":"https://example.test/","title":"Example","els":"[1] button \"Save\"","text":"one two three four five six seven eight nine ten","refs":[{"ref":"1","role":"button","name":"Save","tag":"button","text":"Save"}]}""",
            """{"url":"https://example.test/","title":"Example","els":"[1] button \"Save\"","text":"one two three four five six seven eight nine CHANGED","refs":[{"ref":"1","role":"button","name":"Save","tag":"button","text":"Save"}]}""",
        ))
        val posted = Collections.synchronizedList(mutableListOf<JSONObject>())
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val method = request.method.orEmpty(); val path = request.path.orEmpty()
                val body = request.body.readUtf8()
                return when {
                    method == "GET" && path.endsWith("/v1/browser/sessions") -> MockResponse().setBody("""{"sessions":[{"id":"bs1","site":"https://example.test","origin":"https://example.test","profile":"default","status":"active"}]}""")
                    method == "POST" && path.endsWith("/v1/browser/jobs") -> {
                        val b = JSONObject(body); posted += b
                        val actions = b.getJSONArray("actions")
                        val first = actions.getJSONObject(0)
                        val text = if (first.optString("type") == "script" && first.optString("script").contains("data-agent-ref")) {
                            readTexts.removeFirstOrNull() ?: readTexts.lastOrNull().orEmpty()
                        } else if (first.optString("type") == "dialog") {
                            """{"ok":true,"answered":true,"kind":"prompt","action":"accept","promptText":"hello"}"""
                        } else {
                            """{"url":"https://example.test/","title":"Example","els":"[1] button \"Save\"","text":"one two three four five six seven eight nine ten","refs":[{"ref":"1","role":"button","name":"Save","tag":"button","text":"Save"}]}"""
                        }
                        MockResponse().setBody(JSONObject().put("job", JSONObject().put("id", "j1").put("state", "done")
                            .put("result", JSONObject().put("lastText", text).put("texts", org.json.JSONArray().put(text)).put("screenshots", org.json.JSONArray()))).toString())
                    }
                    else -> MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"$method $path"}}""")
                }
            }
        }
        srv.start()
        try {
            HandoffStore(settings).save(srv.url("/").toString(), "a@b.c", "tok")
            val remote = ServerLink(settings); remote.setFlag("remote_browser", true)
            val b = RemoteBrowserBackend(remote, pollDelayMs = 0, maxPolls = 2)
            val tctx = ApplicationProvider.getApplicationContext<Context>()
            val out = JSONObject(BrowserOpenTool(tctx, remoteBackend = { b }).run(JSONObject().put("url", "https://example.test/").put("where", "server"), Ctx(null)))
            assertEquals("server", out.getString("where"))
            assertEquals("1", out.getJSONObject("snapshot").getJSONArray("refs").getJSONObject(0).getString("ref"))

            val first = JSONObject(BrowserReadTool(tctx, remoteBackend = { b }).run(JSONObject().put("mode", "auto"), Ctx(null)))
            assertEquals("1", first.getJSONArray("refs").getJSONObject(0).getString("ref"))
            assertEquals("server", first.getString("where"))
            val second = JSONObject(BrowserReadTool(tctx, remoteBackend = { b }).run(JSONObject().put("mode", "auto"), Ctx(null)))
            assertTrue(second.getJSONObject("diff").getInt("wordChanges") >= 1)
            assertFalse(second.getBoolean("full"))

            // Click by stable ref becomes a server click on data-agent-ref.
            val click = JSONObject(BrowserClickTool(tctx, remoteBackend = { b }).run(JSONObject().put("ref", "1"), Ctx(null)))
            assertTrue(click.getBoolean("ok"))
            val clickAction = posted.last { it.getJSONArray("actions").getJSONObject(0).optString("type") == "click" }.getJSONArray("actions").getJSONObject(0)
            assertEquals("click", clickAction.getString("type")); assertEquals("[data-agent-ref=\"1\"]", clickAction.getString("selector"))
            // Stale/unknown ref is refused with stale_ref and a fresh snapshot.
            val stale = JSONObject(BrowserClickTool(tctx, remoteBackend = { b }).run(JSONObject().put("ref", "99"), Ctx(null)))
            assertFalse(stale.getBoolean("ok")); assertEquals("stale_ref", stale.getJSONObject("error").getString("code"))
            assertTrue(stale.has("snapshot"))

            val typed = JSONObject(BrowserTypeTool(tctx, remoteBackend = { b }).run(JSONObject().put("selector", "#email").put("text", "a@b.c").put("submit", true), Ctx(null)))
            assertTrue(typed.getBoolean("ok"))
            val typeActions = posted.last { it.getJSONArray("actions").getJSONObject(0).optString("type") == "type" }.getJSONArray("actions")
            assertEquals("type", typeActions.getJSONObject(0).getString("type")); assertEquals("#email", typeActions.getJSONObject(0).getString("selector"))
            assertEquals("script", typeActions.getJSONObject(1).getString("type"))

            val fill = JSONObject(BrowserFillTool(tctx, remoteBackend = { b }).run(JSONObject().put("fields", org.json.JSONArray().put(JSONObject().put("ref", "#name").put("value", "Ana"))), Ctx(null)))
            assertTrue(fill.getBoolean("ok")); assertTrue(fill.has("snapshot"))
            val sel = JSONObject(BrowserSelectTool(tctx, remoteBackend = { b }).run(JSONObject().put("selector", "#country").put("value", "BR"), Ctx(null)))
            assertTrue(sel.getBoolean("ok"))
            val chk = JSONObject(BrowserCheckTool(tctx, remoteBackend = { b }).run(JSONObject().put("selector", "#terms").put("checked", true), Ctx(null)))
            assertTrue(chk.getBoolean("ok"))
            val scr = JSONObject(BrowserScriptTool(tctx, remoteBackend = { b }).run(JSONObject().put("steps", org.json.JSONArray().put(JSONObject().put("op", "click").put("selector", "a.more"))), Ctx(null)))
            assertTrue(scr.getBoolean("ok")); assertEquals(1, scr.getInt("completedSteps"))

            val badDialog = JSONObject(BrowserDialogTool(tctx, remoteBackend = { b }).run(JSONObject().put("action", "dismiss").put("promptText", "x"), Ctx(null)))
            assertFalse(badDialog.getBoolean("ok")); assertEquals("invalid_input", badDialog.getString("error"))
            val dialog = JSONObject(BrowserDialogTool(tctx, remoteBackend = { b }).run(JSONObject().put("action", "accept").put("promptText", "hello"), Ctx(null)))
            assertTrue(dialog.getBoolean("ok"))
            val dialogAction = posted.last().getJSONArray("actions").getJSONObject(0)
            assertEquals("dialog", dialogAction.getString("type")); assertEquals("accept", dialogAction.getString("action")); assertEquals("hello", dialogAction.getString("promptText"))
            val shared = RemoteBrowserBackend.shared(remote)
            assertEquals(shared, RemoteBrowserBackend.shared(remote))
        } finally { srv.shutdown() }
    }
}
