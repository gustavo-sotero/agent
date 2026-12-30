package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.browser.BrowserDomPort
import com.past9.phoneaos.browser.BrowserEngine
import com.past9.phoneaos.browser.BrowserFill
import com.past9.phoneaos.browser.BrowserPageBridge
import com.past9.phoneaos.browser.BrowserScript
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Deterministic DOM port for JVM browser orchestration tests (never wired in production). */
class FakeBrowserDomPort(var currentUrl: String = "https://example.test/") : BrowserDomPort {
    val scripts = mutableListOf<String>()
    var handler: (String) -> String = { "null" }
    override suspend fun eval(js: String): String {
        scripts += js
        return handler(js)
    }
    override suspend fun url(): String = currentUrl
    fun scriptsContaining(fragment: String): List<String> = scripts.filter { it.contains(fragment) }
}

/** Test tool context recording activity rows. */
class TestToolContext(override val agentLabel: String = "main") : ToolContext {
    val activityText = mutableListOf<String>()
    val activityMeta = mutableListOf<JSONObject>()
    override suspend fun activity(text: String, meta: JSONObject): Long {
        activityText += text; activityMeta += meta; return activityText.size.toLong()
    }
    override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
    override suspend fun ask(question: String, options: List<String>): String? = null
    override suspend fun notify(title: String, body: String) {}
}

object BrowserTestFixtures {
    data class Ref(val ref: String, val role: String, val name: String, val tag: String, val text: String = name)

    fun snapshotJson(url: String, refs: List<Ref>, text: String = "Example page", title: String = "Example"): String {
        val arr = JSONArray()
        refs.forEach { r ->
            arr.put(JSONObject().put("ref", r.ref).put("role", r.role).put("name", r.name).put("tag", r.tag).put("text", r.text))
        }
        val els = refs.joinToString("\n") { "[${it.ref}] ${it.tag} \"${it.name}\"" }
        return JSONObject().put("url", url).put("title", title).put("els", els).put("text", text).put("refs", arr).toString()
    }

    /** Live-ref payload matching what BrowserPageBridge.liveRef parses from the DOM script. */
    fun liveRefJson(ref: String, role: String, name: String, tag: String, text: String = name): String =
        JSONObject().put("ref", ref).put("role", role).put("name", name).put("tag", tag).put("text", text).toString()

    fun refInLiveScript(js: String): String =
        js.substringAfter("data-agent-ref=\"'+").substringBefore("+'").trim().removeSurrounding("\"")

    /** Handler supporting snapshots, live-ref validation and the primitive mutations with configurable overrides. */
    fun handler(
        port: FakeBrowserDomPort,
        refs: () -> List<Ref>,
        text: () -> String = { "Example page" },
        fill: (String) -> String = { """{"filled":["1"],"uncertain":[],"refused":[]}""" },
        select: (String) -> String = { """{"ok":true,"selected":{"value":"za","label":"South Africa"}}""" },
        check: (String) -> String = { """{"ok":true,"checked":true}""" },
        hover: (String) -> String = { """{"ok":true,"tag":"button"}""" },
        drag: (String) -> String = { """{"ok":true,"from":"div","to":"li"}""" },
        click: (String) -> String = { """{"ok":true,"tag":"button","label":"Save"}""" },
        type: (String) -> String = { "'typed into input'" },
        pressKey: (String) -> String = { "'pressed Enter'" },
        waitText: (String) -> String = { "true" },
        eval: (String) -> String = { "Example" },
        onNavigate: (String) -> Unit = { port.currentUrl = it },
    ): (String) -> String = { js ->
        when {
            js == BrowserEngine.SNAPSHOT_JS -> snapshotJson(port.currentUrl, refs(), text())
            js.contains("window.location.href") -> {
                val url = js.substringAfter("window.location.href=").substringBefore(";return").trim().removeSurrounding("\"")
                onNavigate(url)
                "'ok'"
            }
            js.contains("return {ref:") || js.contains("return { ref:") -> {
                val ref = refInLiveScript(js)
                val found = refs().firstOrNull { it.ref == ref }
                if (found == null) "null" else liveRefJson(found.ref, found.role, found.name, found.tag, found.text)
            }
            js.contains("const fields=") -> fill(js)
            js.contains("browser_select only works") -> select(js)
            js.contains("browser_check works only") -> check(js)
            js.contains("mouseover") && js.contains("mouseenter") -> hover(js)
            js.contains("dragstart") && js.contains("drop") -> drag(js)
            js.contains("No element matches that ref, selector or text") -> click(js)
            js.contains("browser_type never types") -> type(js)
            js.contains("KeyboardEvent('keydown'") -> pressKey(js)
            js.contains("document.body?document.body.innerText") -> waitText(js)
            else -> eval(js)
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserEngineTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun productionEngineIsTheRealDomPortAdapter() {
        val engine = BrowserEngine(ctx)
        assertTrue(engine is BrowserDomPort)
        assertTrue(engine.bridge.port === engine)
        // BrowserDomPort methods are the engine's own suspend eval/url implementations; the real WebView path is
        // covered by BrowserDomConformanceDeviceTest on a device. No test fake is wired into production.
        assertTrue(BrowserDomPort::class.java.declaredMethods.any { it.name == "eval" })
        assertTrue(BrowserDomPort::class.java.declaredMethods.any { it.name == "url" })
    }

    @Test fun bridgeFillExecutesStableRefScriptAndParsesRefusedAndUncertain() = kotlinx.coroutines.runBlocking {
        val port = FakeBrowserDomPort()
        val refs = listOf(
            BrowserTestFixtures.Ref("1", "textbox", "Name", "input", "Name"),
            BrowserTestFixtures.Ref("2", "textbox", "Email", "input", "Email"),
            BrowserTestFixtures.Ref("3", "textbox", "Password", "input", "Password"),
        )
        var fillCalls = 0
        port.handler = BrowserTestFixtures.handler(port, { refs }, fill = {
            fillCalls++
            """{"filled":["1"],"uncertain":["2"],"refused":[{"ref":"3","reason":"password field"}]}"""
        })
        val bridge = BrowserPageBridge(port, tabKey = { "tab" })
        val snap = JSONObject(bridge.snapshotResult("full"))
        assertEquals("1", snap.getJSONArray("refs").getJSONObject(0).getString("ref"))

        val result = bridge.fill(listOf(
            BrowserFill.Field("1", "Ada"), BrowserFill.Field("2", "a@b.test"), BrowserFill.Field("3", "hunter2"),
        ))
        assertEquals(listOf("1"), result.getJSONArray("filled").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertEquals(listOf("2"), result.getJSONArray("uncertain").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertEquals("3", result.getJSONArray("refused").getJSONObject(0).getString("ref"))
        assertEquals(1, fillCalls)
        val fillScript = port.scriptsContaining("const fields=").single()
        assertTrue("uses stable snapshot refs", fillScript.contains("data-agent-ref"))
        assertTrue("native setter so frameworks see it", fillScript.contains("setter.set.call"))
        assertTrue("input event", fillScript.contains("new Event('input'"))
        assertTrue("change event", fillScript.contains("new Event('change'"))
        assertTrue("forbids password", fillScript.contains("t==='password'"))
        assertTrue("forbids OTP/card", fillScript.contains("one-time-code") && fillScript.contains("cc-number"))
        assertFalse("never submits the form", fillScript.contains("requestSubmit") || fillScript.contains(".submit("))

        // Malformed/empty page answer becomes all-uncertain with an explicit error, never a false success.
        port.handler = BrowserTestFixtures.handler(port, { refs }, fill = { "not json" })
        val bad = bridge.fill(listOf(BrowserFill.Field("1", "Ada")))
        assertEquals(0, bad.getJSONArray("filled").length())
        assertEquals("1", bad.getJSONArray("uncertain").getString(0))
        assertEquals("page did not answer", bad.getString("error"))
    }

    @Test fun bridgeFillRefusesStaleRefBeforeWritingAndReturnsFreshSnapshot() = kotlinx.coroutines.runBlocking {
        val port = FakeBrowserDomPort()
        var refs = listOf(BrowserTestFixtures.Ref("1", "button", "Save", "button", "Save"))
        port.handler = BrowserTestFixtures.handler(port, { refs })
        val bridge = BrowserPageBridge(port, tabKey = { "tab" })
        bridge.snapshotResult("full")

        // The element changed after the snapshot: stale_ref with a fresh snapshot, and no fill script runs.
        refs = listOf(BrowserTestFixtures.Ref("1", "button", "Delete", "button", "Delete"))
        val stale = bridge.fill(listOf(BrowserFill.Field("1", "Ada")))
        assertFalse(stale.getBoolean("ok"))
        assertTrue(stale.getBoolean("stale"))
        assertEquals("stale_ref", stale.getJSONObject("error").getString("code"))
        assertTrue(stale.getString("snapshot").contains("Delete"))
        assertTrue("no fill write ran", port.scriptsContaining("const fields=").isEmpty())

        // An element that disappeared is stale too.
        refs = emptyList()
        val gone = bridge.fill(listOf(BrowserFill.Field("1", "Ada")))
        assertEquals("stale_ref", gone.getJSONObject("error").getString("code"))
        assertTrue(port.scriptsContaining("const fields=").isEmpty())
    }

    @Test fun bridgeSelectCheckHoverDragExecuteWithDomEventsAndErrors() = kotlinx.coroutines.runBlocking {
        val port = FakeBrowserDomPort()
        port.handler = BrowserTestFixtures.handler(port, { emptyList() })
        val bridge = BrowserPageBridge(port)

        val sel = bridge.selectOption(null, "#country", "za", null)
        assertTrue(sel.getBoolean("ok"))
        assertEquals("za", sel.getJSONObject("selected").getString("value"))
        val selJs = port.scriptsContaining("browser_select only works").single()
        assertTrue(selJs.contains("e.selectedIndex=idx"))
        assertTrue(selJs.contains("new Event('input'"))
        assertTrue(selJs.contains("new Event('change'"))
        assertTrue(selJs.contains("data-agent-ref"))

        val check = bridge.setChecked(null, "#terms", true)
        assertTrue(check.getBoolean("ok"))
        assertTrue(check.getBoolean("checked"))
        val checkJs = port.scriptsContaining("browser_check works only").single()
        assertTrue(checkJs.contains("HTMLInputElement.prototype,'checked'"))
        assertTrue(checkJs.contains("new Event('input'"))
        assertTrue(checkJs.contains("new Event('change'"))

        val hover = bridge.hover(null, "#menu")
        assertTrue(hover.getBoolean("ok"))
        val hoverJs = port.scriptsContaining("mouseover").single()
        for (e in listOf("mouseover", "mouseenter", "mousemove")) assertTrue(hoverJs.contains(e))

        val drag = bridge.drag(null, null, "#source", "#target")
        assertTrue(drag.getBoolean("ok"))
        val dragJs = port.scriptsContaining("dragstart").single()
        for (e in listOf("pointerdown", "mousedown", "dragstart", "dragenter", "dragover", "drop", "dragend", "mouseup", "pointerup")) assertTrue(e, dragJs.contains(e))

        // Structured errors pass through with their codes for select/check/hover/drag.
        port.handler = BrowserTestFixtures.handler(port, { emptyList() },
            select = { """{"ok":false,"error":"wrong_type","message":"browser_select only works on a <select> element."}""" },
            check = { """{"ok":false,"error":"disabled","message":"That control is disabled."}""" },
            hover = { """{"ok":false,"error":"no_match","message":"No element matches that ref or selector."}""" },
            drag = { """{"ok":false,"error":"no_match","message":"Both drag endpoints must exist."}""" },
        )
        assertEquals("wrong_type", bridge.selectOption(null, "#q", "x", null).getString("error"))
        assertEquals("disabled", bridge.setChecked(null, "#q", true).getString("error"))
        assertEquals("no_match", bridge.hover(null, "#q").getString("error"))
        assertEquals("no_match", bridge.drag(null, null, "#a", "#b").getString("error"))
    }

    @Test fun bridgeRunScriptStopsOnFirstErrorAndNeverRunsLaterSteps() = kotlinx.coroutines.runBlocking {
        val port = FakeBrowserDomPort()
        port.handler = BrowserTestFixtures.handler(port, { emptyList() },
            click = { """{"ok":false,"error":{"code":"not_found","message":"No element matches that ref, selector or text."}}""" })
        val bridge = BrowserPageBridge(port)
        val steps = BrowserScript.validate(JSONObject().put("steps", JSONArray()
            .put(JSONObject().put("op", "click").put("selector", "#missing"))
            .put(JSONObject().put("op", "evaluate").put("expr", "document.title")))).let {
            (it as BrowserScript.Check.Ok).steps
        }
        val out = JSONObject(bridge.executeScript(steps))
        assertFalse(out.getBoolean("ok"))
        assertEquals(0, out.getInt("completedSteps"))
        assertEquals(0, out.getJSONObject("error").getInt("step"))
        assertEquals("not_found", out.getJSONObject("error").getString("code"))
        assertTrue("later evaluate step never executed", port.scriptsContaining("document.title").none { it == "document.title" })
        assertTrue(out.has("snapshot"))
    }

    @Test fun bridgeRunScriptStopsOnRuntimeSecretField() = kotlinx.coroutines.runBlocking {
        val port = FakeBrowserDomPort()
        val refs = listOf(BrowserTestFixtures.Ref("1", "textbox", "Password", "input", "Password"))
        port.handler = BrowserTestFixtures.handler(port, { refs },
            type = { """{"ok":false,"error":{"code":"forbidden_field","message":"browser_type never types into password, OTP or payment fields (password field)."}}""" })
        var flowActive: Boolean? = null
        val bridge2 = BrowserPageBridge(port, sleep = {}, onScriptedFlow = { flowActive = it })
        bridge2.snapshotResult("full")
        val steps = BrowserScript.validate(JSONObject().put("steps", JSONArray()
            .put(JSONObject().put("op", "type").put("ref", "1").put("text", "hunter2"))
            .put(JSONObject().put("op", "evaluate").put("expr", "document.title")))).let { (it as BrowserScript.Check.Ok).steps }
        val out = JSONObject(bridge2.executeScript(steps))
        assertFalse(out.getBoolean("ok"))
        assertEquals(0, out.getInt("completedSteps"))
        assertEquals(0, out.getJSONObject("error").getInt("step"))
        assertEquals("forbidden_field", out.getJSONObject("error").getString("code"))
        assertTrue(port.scriptsContaining("browser_type never types").isNotEmpty())
        assertTrue("step after secret failure is not evaluated", port.scriptsContaining("document.title").none { it == "document.title" })
        assertTrue("scripted flow flag is reset", flowActive == false)
        assertTrue("secret value never appears in the result", !out.toString().contains("hunter2"))
    }

    @Test fun bridgeRunScriptNavigateClearsRefsSoOldRefIsStale() = kotlinx.coroutines.runBlocking {
        val port = FakeBrowserDomPort()
        val refs = listOf(BrowserTestFixtures.Ref("1", "button", "Save", "button", "Save"))
        port.handler = BrowserTestFixtures.handler(port, { refs })
        val bridge = BrowserPageBridge(port, tabKey = { "tab" })
        val first = JSONObject(bridge.snapshotResult("full"))
        assertEquals("1", first.getJSONArray("refs").getJSONObject(0).getString("ref"))
        val steps = BrowserScript.validate(JSONObject().put("steps", JSONArray()
            .put(JSONObject().put("op", "navigate").put("url", "https://example.test/"))
            .put(JSONObject().put("op", "click").put("ref", "1")))).let { (it as BrowserScript.Check.Ok).steps }
        val out = JSONObject(bridge.executeScript(steps))
        assertFalse(out.getBoolean("ok"))
        assertEquals(1, out.getInt("completedSteps"))
        assertEquals(1, out.getJSONObject("error").getInt("step"))
        assertEquals("stale_ref", out.getJSONObject("error").getString("code"))
        assertTrue(port.scriptsContaining("window.location.href").isNotEmpty())
        // Diff state is cleared by navigation too: the next read is a full outline, not a stale diff.
        val after = JSONObject(bridge.snapshotResult("auto"))
        assertTrue(after.has("els"))
        assertFalse(after.has("diff"))
    }

    @Test fun bridgeRunScriptRunsAllOpsAndReturnsCompletedCountAndFinalSnapshot() = kotlinx.coroutines.runBlocking {
        val port = FakeBrowserDomPort()
        port.handler = BrowserTestFixtures.handler(port, { emptyList() }, eval = { "Example" })
        val bridge = BrowserPageBridge(port, sleep = {})
        val steps = BrowserScript.validate(JSONObject().put("steps", JSONArray()
            .put(JSONObject().put("op", "evaluate").put("expr", "document.title"))
            .put(JSONObject().put("op", "selectOption").put("selector", "#country").put("value", "za"))
            .put(JSONObject().put("op", "setChecked").put("selector", "#terms").put("checked", true))
            .put(JSONObject().put("op", "press").put("key", "Tab"))
            .put(JSONObject().put("op", "waitFor").put("text", "Example")))).let { (it as BrowserScript.Check.Ok).steps }
        val out = JSONObject(bridge.executeScript(steps))
        assertTrue(out.toString(), out.getBoolean("ok"))
        assertEquals(5, out.getInt("completedSteps"))
        assertNotNull(out.getString("snapshot"))
        assertTrue(out.getString("snapshot").contains("URL: https://example.test/"))
    }
}
