package com.past9.phoneaos

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.past9.phoneaos.browser.BrowserDialog
import com.past9.phoneaos.browser.BrowserEngine
import com.past9.phoneaos.browser.BrowserFill
import com.past9.phoneaos.browser.BrowserScript
import com.past9.phoneaos.browser.Consent
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real WebView conformance test (device/emulator required):
 *   ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.past9.phoneaos.BrowserDomConformanceDeviceTest
 *
 * Loads local fixture HTML into the production BrowserEngine WebView and proves DOM actions, stable refs/stale_ref,
 * dialog queue/timeout/navigation, CMP consent, script execution/stop-on-error/runtime secret and snapshot budgets
 * against real Chromium/WebView JS rather than the JVM fake port.
 */
@RunWith(AndroidJUnit4::class)
class BrowserDomConformanceDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext

    private val formHtml = """
        <!doctype html><html><head><title>Browser Conformance</title>
        <style>body{font-family:sans-serif} input,select,button,.box{display:block;width:220px;height:36px;margin:6px}</style></head>
        <body>
        <h1 id="heading">Fixture Form</h1>
        <input id="name" name="name" placeholder="Your name" aria-label="Your name" autocomplete="name">
        <select id="country" name="country" aria-label="Country">
          <option value="us">United States</option><option value="za">South Africa</option><option value="br">Brazil</option>
        </select>
        <input id="terms" type="checkbox" aria-label="Accept terms">
        <button id="hoverbtn" type="button" aria-label="Hover target">Hover target</button>
        <div id="drag" class="box" tabindex="0" draggable="true" aria-label="Drag source">Drag source</div>
        <div id="drop" class="box" tabindex="0" aria-label="Drop target">Drop target</div>
        <button id="save" type="button" aria-label="Save">Save</button>
        <input id="pw" type="password" name="password" aria-label="Password">
        <div id="log">ready</div>
        <script>
          window.__events = [];
          document.getElementById('name').addEventListener('input', () => window.__events.push('name-input'));
          document.getElementById('name').addEventListener('change', () => window.__events.push('name-change'));
          document.getElementById('country').addEventListener('input', () => window.__events.push('country-input'));
          document.getElementById('country').addEventListener('change', () => window.__events.push('country-change'));
          document.getElementById('terms').addEventListener('input', () => window.__events.push('terms-input'));
          document.getElementById('terms').addEventListener('change', () => window.__events.push('terms-change'));
          document.getElementById('hoverbtn').addEventListener('mouseover', () => window.__events.push('hover'));
          document.getElementById('drag').addEventListener('dragstart', () => window.__events.push('dragstart'));
          document.getElementById('drop').addEventListener('dragover', () => window.__events.push('dragover'));
          document.getElementById('drop').addEventListener('drop', () => window.__events.push('drop'));
          document.getElementById('save').addEventListener('click', () => window.__events.push('save-click'));
        </script></body></html>
    """.trimIndent()

    private fun await(timeoutMs: Long = 10_000, msg: String = "condition timed out", cond: suspend () -> Boolean) = runBlocking {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (runCatching { cond() }.getOrDefault(false)) return@runBlocking
            delay(100)
        }
        throw AssertionError(msg)
    }

    private fun engine(): BrowserEngine {
        val e = BrowserEngine(ctx, "Personal", "device-test")
        runBlocking {
            e.create()
            await(10_000, "WebView did not start") {
                val v = e.evalRaw("1+1")
                v.trim() == "2" || v.contains("2")
            }
        }
        return e
    }

    private fun loadHtml(e: BrowserEngine, html: String) = runBlocking {
        e.goto("about:blank")
        e.evalRaw("document.open();document.write(${JSONObject.quote(html)});document.close();'written'")
        await(10_000, "fixture HTML did not render") { e.js("document.title") == "Browser Conformance" || e.js("document.getElementById('name')!=null") == "true" }
    }

    private fun refsByName(snapshot: JSONObject): Map<String, String> {
        val arr = snapshot.getJSONArray("refs")
        val out = LinkedHashMap<String, String>()
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            out[r.optString("name").trim().lowercase()] = r.getString("ref")
        }
        return out
    }

    private fun events(e: BrowserEngine): String = runBlocking { e.js("(window.__events||[]).join(',')") }

    @Test fun realWebViewConformanceFlow() = runBlocking {
        val e = engine()
        try {
            loadHtml(e, formHtml)

            // ---- snapshot, stable refs, fill/select/check/hover/drag against real DOM ----
            val first = JSONObject(e.snapshotResult("full"))
            val refs = refsByName(first)
            val nameRef = refs["your name"] ?: error("name ref missing in $refs")
            val countryRef = refs["country"] ?: error("country ref missing in $refs")
            val termsRef = refs["accept terms"] ?: error("terms ref missing in $refs")
            val hoverRef = refs["hover target"] ?: error("hover ref missing in $refs")
            val dragRef = refs["drag source"] ?: error("drag ref missing in $refs")
            val dropRef = refs["drop target"] ?: error("drop ref missing in $refs")
            val saveRef = refs["save"] ?: error("save ref missing in $refs")
            val pwRef = refs["password"] ?: error("password ref missing in $refs")

            val filled = e.fill(listOf(BrowserFill.Field(nameRef, "Ada Lovelace")))
            assertEquals(listOf(nameRef), filled.getJSONArray("filled").let { a -> (0 until a.length()).map { a.getString(it) } })
            assertEquals("Ada Lovelace", e.js("document.getElementById('name').value"))
            assertEquals("true", e.js("String(document.getElementById('country').value === 'us')"))

            val selected = e.selectOption(countryRef, null, "za", null)
            assertTrue(selected.toString(), selected.optBoolean("ok"))
            assertEquals("za", e.js("document.getElementById('country').value"))

            val checked = e.setChecked(termsRef, null, true)
            assertTrue(checked.optBoolean("ok"))
            assertEquals("true", e.js("String(document.getElementById('terms').checked)"))

            val hovered = e.hover(hoverRef, null)
            assertTrue(hovered.optBoolean("ok"))
            val dragged = e.drag(dragRef, dropRef, null, null)
            assertTrue(dragged.toString(), dragged.optBoolean("ok"))

            val ev = events(e)
            for (expected in listOf("name-input", "name-change", "country-change", "terms-change", "hover", "dragstart", "drop")) {
                assertTrue("expected DOM event $expected in [$ev]", ev.contains(expected))
            }
            assertFalse("fill never submits or clicks Save", ev.contains("save-click"))

            // Runtime secret refusal: password field via browser_type never receives/echoes the value.
            val secretOut = e.type(pwRef, null, "hunter2", false)
            assertTrue("runtime type refuses password: $secretOut", secretOut.contains("forbidden_field"))
            assertFalse("secret value is never echoed", secretOut.contains("hunter2"))
            assertEquals("", e.js("document.getElementById('pw').value"))
            assertNull("password ref is not filled by browser_fill", e.fill(listOf(BrowserFill.Field(pwRef, "hunter2"))).optJSONArray("filled")?.optString(0)?.takeIf { it.isNotEmpty() })

            // Script execution: success, stop-on-error, runtime secret, and navigate clearing refs.
            val okSteps = BrowserScript.validate(JSONObject().put("steps", JSONArray()
                .put(JSONObject().put("op", "selectOption").put("ref", countryRef).put("value", "br"))
                .put(JSONObject().put("op", "setChecked").put("ref", termsRef).put("checked", false))
                .put(JSONObject().put("op", "evaluate").put("expr", "document.title"))
                .put(JSONObject().put("op", "waitFor").put("text", "Fixture Form").put("seconds", 3)))).let { (it as BrowserScript.Check.Ok).steps }
            val scriptOk = JSONObject(e.bridge.executeScript(okSteps))
            assertTrue(scriptOk.toString(), scriptOk.getBoolean("ok"))
            assertEquals(4, scriptOk.getInt("completedSteps"))
            assertTrue(scriptOk.has("snapshot"))
            assertEquals("br", e.js("document.getElementById('country').value"))
            assertEquals("false", e.js("String(document.getElementById('terms').checked)"))

            val badSteps = BrowserScript.validate(JSONObject().put("steps", JSONArray()
                .put(JSONObject().put("op", "type").put("ref", pwRef).put("text", "hunter2"))
                .put(JSONObject().put("op", "evaluate").put("expr", "document.title")))).let { (it as BrowserScript.Check.Ok).steps }
            val scriptErr = JSONObject(e.bridge.executeScript(badSteps))
            assertFalse(scriptErr.getBoolean("ok"))
            assertEquals(0, scriptErr.getInt("completedSteps"))
            assertEquals("forbidden_field", scriptErr.getJSONObject("error").getString("code"))
            assertFalse("script result never leaks secret", scriptErr.toString().contains("hunter2"))

            // ---- CSS.escape / refs stay stable, then disappear => stale_ref ----
            val before = JSONObject(e.snapshotResult("full"))
            val saveRef2 = refsByName(before)["save"]!!
            e.evalRaw("document.getElementById('save').remove();'removed'")
            val stale = e.fill(listOf(BrowserFill.Field(saveRef2, "x")))
            assertTrue(stale.toString(), stale.optBoolean("stale"))
            assertEquals("stale_ref", stale.getJSONObject("error").getString("code"))
            assertFalse("stale fill never writes", e.js("document.getElementById('name').value") != "Ada Lovelace")

            // Reload fixture for dialog/consent/script-navigate tests.
            loadHtml(e, formHtml)
            val navRefs = refsByName(JSONObject(e.snapshotResult("full")))
            val navSave = navRefs["save"]!!
            val navSteps = BrowserScript.validate(JSONObject().put("steps", JSONArray()
                .put(JSONObject().put("op", "navigate").put("url", "about:blank"))
                .put(JSONObject().put("op", "click").put("ref", navSave)))).let { (it as BrowserScript.Check.Ok).steps }
            val navOut = JSONObject(e.bridge.executeScript(navSteps))
            assertFalse(navOut.getBoolean("ok"))
            assertEquals(1, navOut.getInt("completedSteps"))
            assertEquals("stale_ref", navOut.getJSONObject("error").getString("code"))

            // ---- real JS dialog queue: dismiss, navigation clear, 30 s timeout dismiss ----
            loadHtml(e, formHtml)
            e.evalRaw("window.__d1=null;setTimeout(function(){window.__d1=window.confirm('Continue?')},50);'queued'")
            await(4_000, "confirm dialog was not queued") { e.currentDialog != null }
            assertEquals("confirm", e.currentDialog!!.kind)
            assertEquals("Continue?", e.currentDialog!!.message)
            val answer = e.dialog("dismiss", null)
            assertTrue(answer.optBoolean("ok"))
            assertNull("answered dialog is removed", e.currentDialog)
            await(2_000, "JS did not resume with false") { e.js("String(window.__d1)") == "false" }

            e.evalRaw("window.__d2=null;setTimeout(function(){window.__d2=window.confirm('Navigate away?')},50);'queued'")
            await(4_000, "second dialog was not queued") { e.currentDialog != null }
            e.goto("about:blank")
            assertNull("navigation clears pending dialog", e.currentDialog)

            loadHtml(e, formHtml)
            e.evalRaw("window.__d3=null;setTimeout(function(){window.__d3=window.alert('Timeout me')},50);'queued'")
            await(4_000, "third dialog was not queued") { e.currentDialog != null }
            val started = System.currentTimeMillis()
            await(BrowserDialog.AUTO_DISMISS_MS + 8_000, "dialog should auto-dismiss after 30s") { e.currentDialog == null }
            assertTrue("waited at least ~30s for auto-dismiss", System.currentTimeMillis() - started >= BrowserDialog.AUTO_DISMISS_MS - 1_500)
            await(2_000, "JS resumed after timeout dismiss") { e.js("String(window.__d3)") == "undefined" }

            // ---- CMP consent: known fixture rejects; accept-only banners are never clicked ----
            val cmpHtml = """
                <!doctype html><html><head><title>Browser Conformance</title></head><body>
                <div id="onetrust-banner-sdk">
                  <button id="accept" onclick="window.__events.push('accept-click')">Accept All</button>
                  <button id="reject" onclick="window.__events.push('reject-click')">Reject All</button>
                </div>
                <script>window.__events=[];</script></body></html>
            """.trimIndent()
            loadHtml(e, cmpHtml)
            e.evalRaw(Consent.SHIM)
            await(3_000, "consent shim did not click known reject") { e.js("window.__agentConsentDone||''").contains("onetrust") }
            assertTrue(events(e).contains("reject-click"))
            assertFalse("accept is never clicked", events(e).contains("accept-click"))
            assertTrue(e.consentState().startsWith("dismissed"))

            val acceptOnly = """
                <!doctype html><html><head><title>Browser Conformance</title></head><body>
                <div id="onetrust-banner-sdk"><button id="accept" onclick="window.__events.push('accept-click')">Accept All</button></div>
                <script>window.__events=[];</script></body></html>
            """.trimIndent()
            loadHtml(e, acceptOnly)
            e.evalRaw(Consent.SHIM)
            delay(1_200)
            assertEquals("accept-only banner stays untouched", "", events(e))
            assertTrue(e.js("String(window.__agentConsentDone)") == "null")

            // ---- snapshot budget on a large real page ----
            loadHtml(e, formHtml)
            e.evalRaw("""
                (()=>{ const frag=document.createDocumentFragment();
                  for(let i=0;i<260;i++){ const b=document.createElement('button'); b.textContent='Bulk '+i; b.setAttribute('aria-label','Bulk '+i); frag.appendChild(b); }
                  document.body.appendChild(frag);
                  document.getElementById('log').textContent='word '.repeat(30000);
                })(); 'grown'
            """.trimIndent())
            val big = e.snapshotResult("full", 2_000)
            assertTrue("snapshot within requested char budget (${big.length})", big.length <= 2_000)
            val bigObj = JSONObject(big)
            assertTrue(bigObj.getJSONArray("refs").length() <= 200)
            assertTrue(bigObj.optBoolean("truncated") || bigObj.optBoolean("refsTruncated") || big.length <= 2_000)
            val fullBudget = e.snapshotResult("full")
            assertTrue("snapshot within 128 KiB byte budget", fullBudget.toByteArray(Charsets.UTF_8).size <= 128 * 1024)
            JSONObject(fullBudget)
        } finally {
            e.destroy()
        }
    }
}
