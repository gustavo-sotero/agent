package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.browser.BrowserDialog
import com.past9.phoneaos.browser.BrowserFill
import com.past9.phoneaos.browser.BrowserScript
import com.past9.phoneaos.browser.BrowserSnapshot
import com.past9.phoneaos.browser.PendingJsDialog
import com.past9.phoneaos.browser.RefStore
import com.past9.phoneaos.browser.RefValidation
import com.past9.phoneaos.browser.SnapshotRef
import com.past9.phoneaos.checkout.CheckoutCaptureParser
import com.past9.phoneaos.contracts.ContractFixtures
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.RemoteBrowserBackend
import com.past9.phoneaos.server.RemoteBrowserProvenance
import com.past9.phoneaos.server.RemoteBrowserSessions
import com.past9.phoneaos.ui.screens.RemoteBrowserParse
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

/**
 * Shared cross-stack browser contract vectors (`contracts/fixtures/browser_snapshot_contract.json` and the
 * browser fixtures) exercised through the app's real models/parsers/validators, plus remote backend provenance
 * (server native URL/timestamps win; local cached URL/clock are fallback only when the server omits them).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteBrowserContractTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore
    private val jobs = Collections.synchronizedList(mutableListOf<JSONObject>())
    @Volatile private var resultExtras: JSONObject = JSONObject()
    @Volatile private var lastText: String = """{"url":"https://example.test/","title":"Example","text":"Example Domain"}"""
    @Volatile private var clockNow: Long = 1_700_000_900_000L

    private fun refsArray(refs: List<com.past9.phoneaos.browser.PageRef>): JSONArray = JSONArray().also { arr ->
        refs.forEach { r ->
            val o = JSONObject().put("ref", r.ref).put("role", r.role).put("name", r.name)
            if (r.tag.isNotEmpty()) o.put("tag", r.tag)
            if (r.text.isNotEmpty()) o.put("text", r.text)
            arr.put(o)
        }
    }

    private fun assertRefsMatch(context: String, expected: JSONArray, actual: JSONArray) {
        assertEquals("$context ref count", expected.length(), actual.length())
        for (i in 0 until expected.length()) {
            val e = expected.getJSONObject(i)
            val a = actual.getJSONObject(i)
            assertEquals("$context ref", e.optString("ref"), a.optString("ref"))
            assertEquals("$context role", e.optString("role"), a.optString("role"))
            assertEquals("$context name", e.optString("name"), a.optString("name"))
            assertEquals("$context tag", e.optString("tag"), a.optString("tag"))
            assertEquals("$context text", e.optString("text"), a.optString("text"))
        }
    }

    private fun stringList(arr: JSONArray?): List<String> = arr?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()

    private fun parseSnapshot(o: JSONObject) = BrowserSnapshot.parse(o.toString())

    private fun parseDialog(o: JSONObject) = PendingJsDialog(
        kind = o.optString("kind"), message = o.optString("message"), defaultValue = o.optString("defaultValue"),
    )

    private fun signedIn(): com.past9.phoneaos.server.ServerLink {
        HandoffStore(settings).save(server.url("/").toString(), "a@b.c", "tok")
        return com.past9.phoneaos.server.ServerLink(settings).also { it.setFlag("remote_browser", true) }
    }

    @Before fun setUp() {
        RemoteBrowserSessions.clear()
        jobs.clear()
        resultExtras = JSONObject()
        lastText = """{"url":"https://example.test/","title":"Example","text":"Example Domain"}"""
        clockNow = 1_700_000_900_000L
        settings = SettingsStore(ApplicationProvider.getApplicationContext<Context>())
        settings.resetAll()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val method = request.method.orEmpty()
                val path = request.path.orEmpty()
                val body = request.body.readUtf8()
                return when {
                    method == "GET" && path.endsWith("/v1/browser/sessions") -> MockResponse().setBody(
                        """{"sessions":[{"id":"bs1","site":"https://example.test","origin":"https://example.test","profile":"default","status":"active"}],"maxSessions":4}"""
                    )
                    method == "POST" && path.endsWith("/v1/browser/jobs") -> {
                        val job = JSONObject(body); jobs += job
                        val result = JSONObject().put("lastText", lastText)
                            .put("texts", JSONArray().put(lastText)).put("screenshots", JSONArray()).put("steps", 1)
                        resultExtras.keys().forEach { key -> result.put(key, resultExtras.opt(key)) }
                        MockResponse().setBody(JSONObject().put("job", JSONObject().put("id", "j1").put("state", "done").put("result", result)).toString())
                    }
                    else -> MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"$method $path"}}""")
                }
            }
        }
        server.start()
    }

    @After fun tearDown() {
        RemoteBrowserSessions.clear()
        settings.resetAll()
        server.shutdown()
    }

    private fun backend(link: com.past9.phoneaos.server.ServerLink): RemoteBrowserBackend =
        RemoteBrowserBackend(link, pollDelayMs = 0, maxPolls = 2, clock = { clockNow })

    private fun pageJson(merchant: String = "Example Shop"): String = JSONObject()
        .put("origin", "https://example.test")
        .put("pageUrl", "https://example.test/cart")
        .put("capturedAt", 1_700_000_000_000L)
        .put("merchant", merchant)
        .put("currency", "BRL")
        .put("dataTotals", JSONArray().put(JSONObject().put("text", "129,90").put("currency", "BRL")))
        .toString()

    @Test fun sharedSnapshotContractVectorsMatchAppParserDiffAndLimits() {
        val contract = ContractFixtures.load("browser_snapshot_contract")
        val limits = contract.getJSONObject("limits")
        assertEquals(BrowserSnapshot.MAX_REFS, limits.getInt("maxRefs"))
        assertEquals(BrowserSnapshot.MAX_TEXT, limits.getInt("maxText"))
        assertEquals(BrowserSnapshot.MAX_DIFF, limits.getInt("maxDiff"))
        assertEquals(BrowserSnapshot.MAX_BYTES, limits.getInt("maxBytes"))
        assertEquals(14_000, limits.getInt("maxChars"))
        assertEquals(BrowserDialog.AUTO_DISMISS_MS, limits.getLong("dialogTimeoutMs"))

        val cases = contract.getJSONArray("snapshotCases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val current = parseSnapshot(c.getJSONObject("current"))
            assertNotNull("$name current must parse", current)
            val previous = c.optJSONObject("previous")?.let { parseSnapshot(it) }
            val expected = c.getJSONObject("expected")
            val rendered = BrowserSnapshot.render(current!!, previous, c.getString("mode"))

            if (expected.has("errorCode")) {
                assertEquals("$name error", expected.getString("errorCode"), rendered.getJSONObject("error").getString("code"))
                continue
            }
            for (key in listOf("url", "title", "text")) {
                if (expected.has(key)) assertEquals("$name.$key", expected.getString(key), rendered.optString(key))
            }
            if (expected.has("refs")) assertRefsMatch("$name.refs", expected.getJSONArray("refs"), rendered.getJSONArray("refs"))
            if (expected.has("els")) assertEquals("$name.els", expected.getString("els"), rendered.optString("els"))
            if (expected.has("hasDiff") && !expected.getBoolean("hasDiff")) assertFalse("$name must not have diff", rendered.has("diff"))
            if (expected.has("hasEls") && !expected.getBoolean("hasEls")) assertFalse("$name must not have els", rendered.has("els"))
            if (expected.has("diff")) {
                val expectedDiff = expected.getJSONObject("diff")
                val actualDiff = rendered.getJSONObject("diff")
                assertRefsMatch("$name.diff.added", expectedDiff.getJSONArray("added"), actualDiff.getJSONArray("added"))
                assertEquals("$name.diff.changed", stringList(expectedDiff.optJSONArray("changed")), stringList(actualDiff.optJSONArray("changed")))
                assertEquals("$name.diff.removed", stringList(expectedDiff.optJSONArray("removed")), stringList(actualDiff.optJSONArray("removed")))
                assertEquals("$name.diff.wordChanges", expectedDiff.getInt("wordChanges"), actualDiff.getInt("wordChanges"))
                // The shared vector also pins unchanged refs; the app diff leaves them out of changed/added/removed.
                val untouched = stringList(expectedDiff.optJSONArray("unchanged"))
                val touched = stringList(actualDiff.optJSONArray("changed")) + actualDiff.getJSONArray("added").let { a ->
                    (0 until a.length()).map { a.getJSONObject(it).getString("ref") }
                } + stringList(actualDiff.optJSONArray("removed")).map { it.substringBefore(' ') }
                assertTrue("$name unchanged refs must not be reported as touched", untouched.none { it in touched })
            }
        }
    }

    @Test fun sharedStaleRefVectorsMatchAppRefStore() {
        val contract = ContractFixtures.load("browser_snapshot_contract")
        val staleCases = contract.getJSONArray("staleCases")
        assertTrue(staleCases.length() > 0)
        for (i in 0 until staleCases.length()) {
            val c = staleCases.getJSONObject(i)
            val name = c.getString("name")
            val snapshotObj = c.getJSONObject("snapshot")
            val snap = parseSnapshot(snapshotObj)
            assertNotNull("$name snapshot must parse", snap)
            val store = RefStore()
            val refs = snap!!.refs.map { SnapshotRef(it.ref, it.role, it.name, it.tag, it.text) }
            store.update("tab", snap.url, refs)
            val attempt = c.getString("attemptRef")
            val expected = c.getJSONObject("expected")
            val actual = refs.firstOrNull { it.ref == attempt }
            val result = store.validate("tab", snap.url, attempt, actual)
            if (expected.isNull("stale")) {
                assertTrue("$name ref $attempt should be valid", result is RefValidation.Ok)
            } else {
                assertEquals(name, true, expected.getBoolean("stale"))
                assertEquals(name, attempt, expected.getString("ref"))
                assertEquals(name, "stale_ref", expected.getString("errorCode"))
                assertTrue("$name missing ref must be stale", result is RefValidation.Stale)
                assertNull("$name attempt ref must not exist in snapshot", actual)
            }
        }
    }

    @Test fun sharedDialogContractVectorsMatchAppBrowserDialog() {
        val contract = ContractFixtures.load("browser_snapshot_contract")
        val dialogCases = contract.getJSONArray("dialogCases")
        assertTrue(dialogCases.length() > 0)
        for (i in 0 until dialogCases.length()) {
            val c = dialogCases.getJSONObject(i)
            val name = c.getString("name")
            val expected = c.getJSONObject("expected")
            // timeout models the 30s auto-dismiss: the pending dialog is gone before the action is answered.
            val pendingObj: JSONObject? = when {
                c.optBoolean("timeout") -> null
                c.optJSONObject("replaceWith") != null -> c.getJSONObject("replaceWith")
                c.optJSONObject("pending") != null -> c.getJSONObject("pending")
                else -> null
            }
            val pending = pendingObj?.let { parseDialog(it) }
            val promptText = if (c.has("promptText") && !c.isNull("promptText")) c.getString("promptText") else null
            val result = BrowserDialog.check(c.getString("action"), promptText, pending)

            if (expected.has("ok")) assertEquals("$name.ok", expected.getBoolean("ok"), result.getBoolean("ok"))
            if (expected.has("error")) assertEquals("$name.error", expected.getString("error"), result.getString("error"))
            if (expected.optBoolean("ok")) {
                for (key in listOf("kind", "action", "promptText")) {
                    if (expected.has(key)) assertEquals("$name.$key", expected.getString(key), result.optString(key))
                }
                assertTrue("$name answered", expected.getBoolean("answered"))
                assertTrue("$name result answered", expected.getJSONObject("result").getBoolean("answered"))
            }
            if (expected.has("pendingAfter")) {
                val after = if (result.optBoolean("ok")) null else pendingObj
                if (expected.isNull("pendingAfter")) {
                    assertNull("$name pending must be cleared", after)
                } else {
                    val expectedAfter = expected.getJSONObject("pendingAfter")
                    assertNotNull("$name pending must remain", after)
                    assertEquals(expectedAfter.optString("kind"), after!!.optString("kind"))
                    assertEquals(expectedAfter.optString("message"), after.optString("message"))
                    assertEquals(expectedAfter.optString("defaultValue"), after.optString("defaultValue"))
                }
            }
        }
        val fixture = ContractFixtures.load("browser_dialog_result")
        val pending = parseDialog(fixture.getJSONObject("pending"))
        val checked = BrowserDialog.check(fixture.getString("action"), null, pending)
        assertTrue(checked.getBoolean("ok"))
        assertEquals(fixture.getJSONObject("result").getBoolean("answered"), checked.getBoolean("ok"))
    }

    @Test fun sharedFillAndScriptFixturesValidateAndMapThroughRemoteBackend() = runBlocking {
        val fillFixture = ContractFixtures.load("tool_browser_fill_request")
        assertFalse(fillFixture.getBoolean("submit"))
        val fillOk = BrowserFill.validate(fillFixture)
        assertTrue(fillOk is BrowserFill.Check.Ok)
        assertEquals(fillFixture.getJSONArray("fields").length(), (fillOk as BrowserFill.Check.Ok).fields.size)
        assertEquals("2", fillOk.fields.single().ref)
        val submit = BrowserFill.validate(JSONObject(fillFixture.toString()).put("submit", true))
        assertEquals("submit_forbidden", (submit as BrowserFill.Check.Invalid).error.code)

        val scriptFixture = ContractFixtures.load("browser_script")
        assertTrue(scriptFixture.getBoolean("stopOnError"))
        val scriptOk = BrowserScript.validate(scriptFixture)
        assertTrue(scriptOk is BrowserScript.Check.Ok)
        val steps = (scriptOk as BrowserScript.Check.Ok).steps
        assertEquals(scriptFixture.getJSONArray("steps").length(), steps.size)
        assertEquals("navigate", steps[0].op)
        assertEquals("click", steps[1].op)
        assertEquals("https://example.test/", steps[0].args.getString("url"))
        assertEquals("1", steps[1].args.getString("ref"))
        assertTrue(scriptFixture.getJSONObject("result").getBoolean("ok"))
        assertEquals(steps.size, scriptFixture.getJSONObject("result").getInt("completedSteps"))

        val link = signedIn()
        val b = backend(link)
        b.open("https://example.test/")
        jobs.clear()
        val filled = JSONObject(b.fill(fillFixture))
        assertTrue(filled.getBoolean("ok"))
        val fillAction = jobs.last().getJSONArray("actions").getJSONObject(0)
        assertEquals("type", fillAction.getString("type"))
        assertEquals("2", fillAction.getString("selector"))
        assertEquals("canary-value", fillAction.getString("text"))

        jobs.clear()
        lastText = ContractFixtures.load("tool_browser_open_result").toString()
        val scriptOut = JSONObject(b.script(scriptFixture))
        assertTrue(scriptOut.getBoolean("ok"))
        assertEquals(2, scriptOut.getInt("completedSteps"))
        val actions = jobs.last().getJSONArray("actions")
        assertEquals("goto", actions.getJSONObject(0).getString("type"))
        assertEquals("https://example.test/", actions.getJSONObject(0).getString("url"))
        assertEquals("click", actions.getJSONObject(1).getString("type"))
        assertEquals("[data-agent-ref=\"1\"]", actions.getJSONObject(1).getString("selector"))
    }

    @Test fun sharedSessionListAndSummaryFixtureParseIntoRemoteSessionViews() {
        val summary = ContractFixtures.load("browser_session_summary")
        val sessions = RemoteBrowserParse.sessions(JSONObject().put("sessions", JSONArray().put(summary)))
        assertEquals(1, sessions.size)
        assertEquals(summary.getString("id"), sessions.single().id)
        assertEquals(summary.getString("site"), sessions.single().site)
        assertEquals(summary.getString("status"), sessions.single().status)
    }

    @Test fun remoteCaptureUsesServerNativeUrlAndTimestampsInsteadOfLocalCacheAndClock() = runBlocking {
        val link = signedIn()
        clockNow = 1_700_000_900_000L
        val b = backend(link)
        b.open("https://example.test/")
        lastText = pageJson()
        resultExtras = JSONObject()
            .put("nativeUrl", "https://example.test/checkout/native")
            .put("capturedAt", "2023-11-14T22:13:20.250Z")
            .put("nativeCapturedAt", 1_700_000_000_250L)
        val captured = b.captureCheckout()
        assertNotNull(captured)
        assertEquals("server native URL wins over cached URL", "https://example.test/checkout/native", captured!!.getString("nativeUrl"))
        assertEquals("server native time wins over local clock", 1_700_000_000_250L, captured.getLong("nativeCapturedAt"))
        assertEquals("page capture time stays truthful", 1_700_000_000_000L, captured.getLong("capturedAt"))
        val parsed = CheckoutCaptureParser.parse(captured, nowMs = 1_700_000_001_000L)
        assertTrue(parsed.error ?: "", parsed.ok)
        assertEquals("Example Shop", parsed.quote!!.merchant)
        assertEquals(12990, parsed.quote!!.totalCents)
    }

    @Test fun remoteCaptureFallsBackToLocalCacheAndClockOnlyWhenServerOmitsProvenance() = runBlocking {
        val link = signedIn()
        clockNow = 1_700_000_777_000L
        val b = backend(link)
        b.open("https://example.test/")
        lastText = pageJson().let { raw -> JSONObject(raw).apply { remove("capturedAt") }.toString() }
        resultExtras = JSONObject()
        val captured = b.captureCheckout()
        assertNotNull(captured)
        assertEquals("https://example.test/", captured!!.getString("nativeUrl"))
        assertEquals(1_700_000_777_000L, captured.getLong("nativeCapturedAt"))
        // The page script omitted capturedAt; the server's capturedAt is used when present, else the native fallback.
        assertEquals(1_700_000_777_000L, captured.getLong("capturedAt"))
    }

    @Test fun remoteSnapshotSurfacesServerProvenanceInSnapshotResult() = runBlocking {
        val link = signedIn()
        clockNow = 1_700_000_900_000L
        val b = backend(link)
        b.open("https://example.test/")
        lastText = """{"ok":true,"url":"https://example.test/page","title":"Page","refs":[],"els":"","text":"Hello"}"""
        resultExtras = JSONObject()
            .put("nativeUrl", "https://example.test/page#live")
            .put("capturedAt", "2023-11-14T22:13:20.250Z")
            .put("nativeCapturedAt", 1_700_000_000_250L)
            .put("screenshots", JSONArray().put(JSONObject().put("name", "shot.jpg").put("bytes", 123).put("path", "output/shot.jpg")))
        val snap = JSONObject(b.snapshot("full", 4_000))
        assertEquals("https://example.test/page", snap.getString("url"))
        assertEquals("https://example.test/page#live", snap.getString("nativeUrl"))
        assertEquals("2023-11-14T22:13:20.250Z", snap.getString("capturedAt"))
        assertEquals(1_700_000_000_250L, snap.getLong("nativeCapturedAt"))
        assertEquals(1, snap.getJSONArray("screenshots").length())

        // Without server provenance the local cache/clock are honest fallbacks only.
        resultExtras = JSONObject()
        snap.remove("nativeUrl"); snap.remove("capturedAt"); snap.remove("nativeCapturedAt")
        val fallback = JSONObject(b.snapshot("full", 4_000))
        assertEquals("https://example.test/", fallback.getString("nativeUrl"))
        assertEquals(1_700_000_900_000L, fallback.getLong("nativeCapturedAt"))
    }

    @Test fun provenanceParserReadsIsoAndNumericTimestampsAndFallbacks() {
        val iso = RemoteBrowserProvenance.from(
            JSONObject().put("nativeUrl", "https://server.test/a").put("capturedAt", "2023-11-14T22:13:20.250Z"),
            fallbackUrl = "https://local.test/", fallbackAtMs = 42L,
        )
        assertEquals("https://server.test/a", iso.nativeUrl)
        assertEquals("2023-11-14T22:13:20.250Z", iso.capturedAt)
        assertEquals(1_700_000_000_250L, iso.nativeCapturedAt)
        val fallback = RemoteBrowserProvenance.from(JSONObject(), "https://local.test/", 42L)
        assertEquals("https://local.test/", fallback.nativeUrl)
        assertEquals(42L, fallback.nativeCapturedAt)
        val zero = RemoteBrowserProvenance.from(JSONObject(), null, 0L)
        assertNull(zero.nativeUrl)
        assertEquals(0L, zero.nativeCapturedAt)
    }
}
