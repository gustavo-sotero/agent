package com.past9.phoneaos

import com.past9.phoneaos.browser.BrowserDialog
import com.past9.phoneaos.browser.BrowserPageBridge
import com.past9.phoneaos.browser.BrowserScript
import com.past9.phoneaos.browser.BrowserSnapshot
import com.past9.phoneaos.browser.Consent
import com.past9.phoneaos.browser.PageSnapshot
import com.past9.phoneaos.browser.PendingJsDialog
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSnapshotTest {
    private fun snap(url: String = "https://example.test/", els: String = "[1] link \"More\"", text: String = "Example Domain", refs: String = """[{"ref":"1","role":"link","name":"More"}]""") =
        BrowserSnapshot.parse(JSONObject().put("url", url).put("title", "Example").put("els", els).put("text", text).put("refs", org.json.JSONArray(refs)).toString())!!

    @Test fun parsesSnapshotAndRefs() {
        val s = snap()
        assertEquals("https://example.test/", s.url)
        assertEquals(1, s.refs.size); assertEquals("1", s.refs[0].ref)
    }

    @Test fun samePageDiffReportsChangesAndCaps() {
        val old = snap(text = "Example Domain old", refs = """[{"ref":"1","role":"link","name":"More"},{"ref":"2","role":"button","name":"Go"},{"ref":"4","role":"link","name":"A"},{"ref":"5","role":"link","name":"B"}]""")
        val new = snap(text = "Example Domain new", els = "[1] link \"More\"\n[3] button \"Save\"", refs = """[{"ref":"1","role":"link","name":"More"},{"ref":"3","role":"button","name":"Save"},{"ref":"4","role":"link","name":"A"},{"ref":"5","role":"link","name":"B"}]""")
        val d = BrowserSnapshot.diff(old, new)
        assertFalse(d.fullFallback)
        assertEquals(listOf("3"), d.added.map { it.ref })
        assertEquals(listOf("2 button \"Go\""), d.removed)
        assertTrue(d.wordChanges >= 2)
        val out = BrowserSnapshot.render(new, old, "auto")
        assertTrue(out.has("diff")); assertFalse(out.has("els"))
    }

    @Test fun urlChangeFallsBackToFullAndFullModeAlwaysShowsOutline() {
        val out = BrowserSnapshot.render(snap(url = "https://other.test/"), snap(), "auto")
        assertFalse(out.has("diff")); assertTrue(out.has("els"))
        val full = BrowserSnapshot.render(snap(), snap(), "full")
        assertFalse(full.has("diff")); assertTrue(full.has("els"))
        assertTrue(BrowserSnapshot.render(snap(), snap(), "bogus").getJSONObject("error").getString("code") == "invalid_input")
    }

    @Test fun bigRefChurnFallsBackToFull() {
        val old = snap(refs = """[{"ref":"1","role":"a","name":"x"},{"ref":"2","role":"a","name":"y"}]""")
        val new = snap(refs = """[{"ref":"3","role":"a","name":"z"},{"ref":"4","role":"a","name":"w"}]""")
        assertTrue(BrowserSnapshot.diff(old, new).fullFallback)
    }

    @Test fun dialogContract() {
        val p = PendingJsDialog("confirm", "Continue?")
        assertTrue(BrowserDialog.check("accept", null, p).getBoolean("ok"))
        assertTrue(BrowserDialog.check("dismiss", null, p).getBoolean("ok"))
        assertEquals("invalid_input", BrowserDialog.check("accept", "x", p).getString("error"))
        assertEquals("no_dialog", BrowserDialog.check("accept", null, null).getString("error"))
        val prompt = PendingJsDialog("prompt", "Name?", "Sam")
        val ok = BrowserDialog.check("accept", null, prompt)
        assertTrue(ok.getBoolean("ok")); assertEquals("accept", ok.getString("action"))
        assertEquals("invalid_input", BrowserDialog.check("maybe", null, p).getString("error"))
    }

    @Test fun consentMatchesOnlyKnownRejectLabelsAndTabs() {
        for (t in listOf("Reject all", "Reject", "Only essential cookies", "Recusar todos", "Apenas essenciais", "Rechazar todo", "Tout refuser", "Alle ablehnen", "Rifiuta tutto")) assertTrue(t, Consent.isRejectLabel(t))
        for (t in listOf("Accept all", "Allow all", "Aceitar todos", "Accept", "Got it", "Save and continue", "Reject marketing and improve ads")) assertFalse(t, Consent.isRejectLabel(t))
        assertTrue(Consent.shouldAutoReject("Personal", false, true))
        assertFalse(Consent.shouldAutoReject("Personal", true, true))
        assertFalse(Consent.shouldAutoReject("handoff", false, true))
        assertFalse(Consent.shouldAutoReject("Personal", false, false))
        assertTrue(Consent.CONTAINERS.values.any { it.contains("onetrust") })
        assertTrue(Consent.SHIM.contains("__agentConsentDisabled"))
    }

    @Test fun scriptValidationBoundsOpsAndEvaluate() {
        val steps = org.json.JSONArray().put(JSONObject().put("op", "navigate").put("url", "https://example.test/")).put(JSONObject().put("op", "click").put("ref", "1"))
        val ok = BrowserScript.validate(JSONObject().put("steps", steps))
        assertTrue(ok is BrowserScript.Check.Ok); assertEquals(2, (ok as BrowserScript.Check.Ok).steps.size)
        val tooMany = org.json.JSONArray(); repeat(21) { tooMany.put(JSONObject().put("op", "click").put("ref", "1")) }
        assertEquals("too_many_steps", (BrowserScript.validate(JSONObject().put("steps", tooMany)) as BrowserScript.Check.Invalid).code)
        val badOp = BrowserScript.validate(JSONObject().put("steps", org.json.JSONArray().put(JSONObject().put("op", "explode"))))
        assertEquals("invalid_input", (badOp as BrowserScript.Check.Invalid).code)
        for (expr in listOf("document.cookie", "fetch('/x')", "localStorage.x", "e=>e", "eval('1')", "window.open('x')")) {
            val res = BrowserScript.validate(JSONObject().put("steps", org.json.JSONArray().put(JSONObject().put("op", "evaluate").put("expr", expr))))
            assertEquals("expr=$expr", "invalid_input", (res as BrowserScript.Check.Invalid).code)
        }
        val okEval = BrowserScript.validate(JSONObject().put("steps", org.json.JSONArray().put(JSONObject().put("op", "evaluate").put("expr", "document.title"))))
        assertTrue(okEval is BrowserScript.Check.Ok)
    }

    @Test fun bridgeKeepsStableRefsBetweenReadsAndRendersCompactDiff() = runBlocking {
        val port = FakeBrowserDomPort()
        var refs = listOf(
            BrowserTestFixtures.Ref("1", "link", "More", "a", "More"),
            BrowserTestFixtures.Ref("2", "button", "Go", "button", "Go"),
            BrowserTestFixtures.Ref("4", "link", "A", "a", "A"),
            BrowserTestFixtures.Ref("5", "link", "B", "a", "B"),
            BrowserTestFixtures.Ref("6", "link", "C", "a", "C"),
        )
        var text = "Example Domain old"
        port.handler = BrowserTestFixtures.handler(port, { refs }, text = { text })
        val bridge = BrowserPageBridge(port, tabKey = { "tab" })
        val first = JSONObject(bridge.snapshotResult("auto"))
        assertTrue(first.has("els"))
        assertFalse(first.has("diff"))
        assertEquals(listOf("1", "2", "4", "5", "6"), (0 until first.getJSONArray("refs").length()).map { first.getJSONArray("refs").getJSONObject(it).getString("ref") })

        text = "Example Domain new"
        refs = listOf(
            BrowserTestFixtures.Ref("1", "link", "More", "a", "More"),
            BrowserTestFixtures.Ref("3", "button", "Save", "button", "Save"),
            BrowserTestFixtures.Ref("4", "link", "A", "a", "A"),
            BrowserTestFixtures.Ref("5", "link", "B", "a", "B"),
            BrowserTestFixtures.Ref("6", "link", "C", "a", "C"),
        )
        val second = JSONObject(bridge.snapshotResult("auto"))
        assertFalse("same URL uses diff", second.has("els"))
        val diff = second.getJSONObject("diff")
        assertEquals("3", diff.getJSONArray("added").getJSONObject(0).getString("ref"))
        assertTrue(diff.getJSONArray("removed").toString().contains("2 button"))
        // The ref from the snapshot that disappeared is stale on action.
        val stale = bridge.selectOption("2", null, "x", null)
        assertEquals("stale_ref", stale.getJSONObject("error").getString("code"))
    }
}
