package com.past9.phoneaos

import com.past9.phoneaos.agent.MemoryRules
import com.past9.phoneaos.browser.BrowserDialog
import com.past9.phoneaos.browser.BrowserEngine
import com.past9.phoneaos.browser.BrowserScript
import com.past9.phoneaos.browser.BrowserSnapshot
import com.past9.phoneaos.browser.Consent
import com.past9.phoneaos.browser.DialogJournal
import com.past9.phoneaos.browser.DialogShim
import com.past9.phoneaos.browser.PageRef
import com.past9.phoneaos.browser.PageSnapshot
import com.past9.phoneaos.browser.PendingJsDialog
import com.past9.phoneaos.browser.RefStore
import com.past9.phoneaos.browser.RefValidation
import com.past9.phoneaos.browser.SnapshotRef
import com.past9.phoneaos.data.MemoryRow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure browser hardening: stale refs, snapshot budgets/diff fallback, script type/evaluate, consent and dialogs. */
class BrowserHardeningTest {
    private fun snap(url: String = "https://example.test/", els: String = "[1] link \"More\"", text: String = "Example Domain", refs: String = """[{"ref":"1","role":"link","name":"More","tag":"a","text":"More"}]""") =
        BrowserSnapshot.parse(JSONObject().put("url", url).put("title", "Example").put("els", els).put("text", text).put("refs", JSONArray(refs)).toString())!!

    @Test fun refStoreValidatesPerTabAndUrlAndDetectsMissingOrChangedElements() {
        val store = RefStore()
        val ref = SnapshotRef("1", "button", "Save", "button", "Save")
        store.update("tab-a", "https://example.test/", listOf(ref))
        assertEquals(ref, store.get("tab-a", "https://example.test/", "1"))
        assertTrue(store.validate("tab-a", "https://example.test/", "1", ref) is RefValidation.Ok)
        // Missing element.
        val missing = store.validate("tab-a", "https://example.test/", "1", null)
        assertTrue(missing is RefValidation.Stale && (missing as RefValidation.Stale).actual == null)
        // Changed element metadata.
        val changed = store.validate("tab-a", "https://example.test/", "1", ref.copy(name = "Delete"))
        assertTrue(changed is RefValidation.Stale)
        assertEquals("Save", (changed as RefValidation.Stale).expected!!.name)
        assertEquals("Delete", changed.actual!!.name)
        // Different URL or tab has no record.
        assertTrue(store.validate("tab-a", "https://other.test/", "1", ref) is RefValidation.Stale)
        assertTrue(store.validate("tab-b", "https://example.test/", "1", ref) is RefValidation.Stale)
        assertTrue(store.validate("tab-a", "https://example.test/", "9", ref) is RefValidation.Stale)
        store.clear("tab-a")
        assertTrue(store.get("tab-a", "https://example.test/", "1") == null)
    }

    @Test fun pageSnapshotParsesTagAndTextForStableRefs() {
        val s = snap()
        assertEquals("a", s.refs.single().tag)
        assertEquals("More", s.refs.single().text)
    }

    @Test fun snapshotByteAndCharBudgetsStayValidJsonAndNeverCutMidToken() {
        val hugeText = "word ".repeat(60_000)
        val hugeEls = (1..5_000).joinToString("\n") { "[$it] button \"Button $it\"" }
        val refs = (1..250).map { PageRef("$it", "button", "Button $it", "button", "Button $it") }
        val s = PageSnapshot("https://example.test/" + "x".repeat(500), "Title", hugeEls, hugeText, refs)
        val rendered = BrowserSnapshot.render(s, null, "full")
        val text = rendered.toString()
        assertTrue("serialized bytes ${text.toByteArray().size} must respect budget", text.toByteArray().size <= BrowserSnapshot.MAX_BYTES)
        assertNotNull(JSONObject(text))
        assertTrue("refs capped", rendered.getJSONArray("refs").length() <= BrowserSnapshot.MAX_REFS)
        assertTrue("els capped", rendered.optString("els").lineSequence().count() <= BrowserSnapshot.MAX_NODES + 1)

        for (limit in listOf(500, 900, 1_500)) {
            val capped = BrowserSnapshot.renderWithin(s, null, "full", limit)
            assertTrue("valid JSON at $limit", runCatching { JSONObject(capped) }.isSuccess)
            assertTrue("length ${capped.length} <= $limit", capped.length <= limit)
            assertTrue(capped.contains("\"truncated\":true") || capped.contains("\"refsTruncated\":true"))
        }
        // A large diff/full read also remains valid JSON and capped.
        val small = snap()
        val capped = BrowserSnapshot.renderWithin(s, small, "auto", 2_000)
        assertTrue(runCatching { JSONObject(capped) }.isSuccess)
        assertTrue(capped.length <= 2_000)
    }

    @Test fun diffFallsBackToFullWhenTextOverhauledOnSameSkeleton() {
        val refs = """[{"ref":"1","role":"link","name":"More","tag":"a","text":"More"}]"""
        val old = snap(text = "one two three four", refs = refs)
        val overhaul = snap(text = "five six seven eight", refs = refs)
        assertTrue(BrowserSnapshot.diff(old, overhaul).fullFallback)
        val small = snap(text = "one two three four", refs = refs)
        val minor = snap(text = "one two three five", refs = refs)
        assertFalse(BrowserSnapshot.diff(small, minor).fullFallback)
    }

    @Test fun siteFactsOnlyMatchTheCurrentOriginAndAreCappedAtFive() {
        val rows = (1..7).map { MemoryRow(id = it.toLong(), title = "Fact $it", body = "body $it", site = "example.com", updatedAt = it.toLong()) } +
            MemoryRow(id = 99, title = "Other", body = "other", site = "other.test", updatedAt = 100)
        val block = MemoryRules.siteFactsBlock(rows, "https://www.example.com/login")!!
        assertTrue(block.contains("example.com"))
        assertFalse(block.contains("Other"))
        assertTrue(block.lines().count { it.startsWith("- ") } <= 5)
        assertNull(MemoryRules.siteFactsBlock(rows, "https://nomatch.test/x"))
        assertNull(MemoryRules.siteFactsBlock(rows, "https://evil-example.com/"))
        val other = MemoryRules.siteFactsBlock(rows, "https://other.test/x")!!
        assertTrue(other.contains("Other") && !other.contains("Fact 1"))
    }

    @Test fun scriptTypeAcceptsRefOrSelectorAndRejectsSecretSelectors() {
        fun typeStep(s: JSONObject) = BrowserScript.validate(JSONObject().put("steps", JSONArray().put(s)))
        val byRef = typeStep(JSONObject().put("op", "type").put("ref", "1").put("text", "hello"))
        assertTrue(byRef is BrowserScript.Check.Ok)
        val bySelector = typeStep(JSONObject().put("op", "type").put("selector", "#email").put("text", "a@b.c"))
        assertTrue(bySelector is BrowserScript.Check.Ok)
        assertEquals("#email", (bySelector as BrowserScript.Check.Ok).steps.single().args.getString("selector"))
        for (sel in listOf("#password", "input[type=password]", "#otp-code", ".card-number")) {
            val bad = typeStep(JSONObject().put("op", "type").put("selector", sel).put("text", "x"))
            assertEquals("selector=$sel", "forbidden_field", (bad as BrowserScript.Check.Invalid).code)
        }
        val missing = typeStep(JSONObject().put("op", "type").put("text", "x"))
        assertEquals("invalid_input", (missing as BrowserScript.Check.Invalid).code)
    }

    @Test fun scriptEvaluateUsesStrictReadOnlyAllowlist() {
        for (expr in listOf("document.title", "document.body.innerText", "document.documentElement.outerHTML")) {
            val res = BrowserScript.validate(JSONObject().put("steps", JSONArray().put(JSONObject().put("op", "evaluate").put("expr", expr))))
            assertTrue("$expr allowed", res is BrowserScript.Check.Ok)
        }
        val attacks = listOf(
            "document['cookie']", "document[\"cookie\"]", "window['fe'+'tch']", "constructor.constructor('return this')()",
            "Function('return 1')", "eval('1')", "document.cookie", "localStorage.x", "sessionStorage.x", "e=>e",
            "window.open('x')", "document.body.constructor", "document.__proto__", "document['body']",
            "`document.title`", "document.title;fetch('/x')", "document.querySelector('#x')",
        )
        for (expr in attacks) {
            val res = BrowserScript.validate(JSONObject().put("steps", JSONArray().put(JSONObject().put("op", "evaluate").put("expr", expr))))
            assertEquals("$expr must be refused", "invalid_input", (res as BrowserScript.Check.Invalid).code)
        }
        val long = "document." + "body" + ".".repeat(1) + "x".repeat(400)
        val res = BrowserScript.validate(JSONObject().put("steps", JSONArray().put(JSONObject().put("op", "evaluate").put("expr", long))))
        assertEquals("invalid_input", (res as BrowserScript.Check.Invalid).code)
    }

    @Test fun consentShimIsOffForHandoffAndDialogsAreSummarized() {
        assertFalse(Consent.shouldAutoReject("Personal", handoffTab = true, enabled = true))
        assertFalse(Consent.shouldAutoReject("handoff", handoffTab = false, enabled = true))
        assertFalse(Consent.shouldAutoReject("Personal", handoffTab = false, enabled = false))
        assertTrue(Consent.shouldAutoReject("Personal", handoffTab = false, enabled = true))
        assertTrue(Consent.SHIM.contains("__agentConsentDisabled"))
        val pending = PendingJsDialog("confirm", "Continue?")
        assertEquals("DIALOG confirm: Continue?", BrowserDialog.summaryBlock(pending))
        assertEquals("confirm", BrowserDialog.json(pending)!!.getString("kind"))
        assertNull(BrowserDialog.summaryBlock(null))
        assertEquals("no_dialog", BrowserDialog.check("dismiss", null, null).getString("error"))
    }

    @Test fun nonBlockingDialogShimReportsWithoutAcceptingAndJournalRecordsReason() {
        val js = DialogShim.SHIM
        assertTrue(js.contains("__aosDialog.report"))
        assertTrue(js.contains("window.alert") && js.contains("window.confirm") && js.contains("window.prompt"))
        assertTrue("confirm returns false, never accepts", js.contains("return false;"))
        assertTrue("prompt returns null, never accepts", js.contains("return null;"))
        assertTrue("alert returns undefined", js.contains("return undefined;"))
        val journal = DialogJournal(max = 2)
        journal.record("confirm", "Continue?", accept = false, promptText = "", reason = "timeout")
        assertNull("timeout auto-dismisses and records its reason", journal.last()?.takeIf { it.action == "accept" })
        assertEquals("timeout", journal.last()?.reason)
        journal.record("prompt", "Name?", accept = true, promptText = "Sam", reason = "agent")
        assertEquals("agent", journal.last()?.reason)
        assertEquals("Sam", journal.last()?.promptText)
        journal.record("alert", "Hi", accept = false, promptText = "", reason = "navigation")
        assertEquals(2, journal.recent().size)
        assertEquals("navigation", journal.recent().last().reason)
        assertTrue(journal.recent().none { it.reason == "timeout" })
    }

    @Test fun scriptRejectsUnknownStepFieldsAndCopiesBoundedWaitSeconds() {
        fun step(s: JSONObject) = BrowserScript.validate(JSONObject().put("steps", JSONArray().put(s)))
        val unknown = step(JSONObject().put("op", "click").put("ref", "1").put("bogus", true))
        assertEquals("invalid_input", (unknown as BrowserScript.Check.Invalid).code)
        assertTrue(unknown.message.contains("bogus"))
        val wait = step(JSONObject().put("op", "waitFor").put("text", "Done").put("seconds", 90))
        val args = (wait as BrowserScript.Check.Ok).steps.single().args
        assertEquals("bounded seconds kept", 30, args.getInt("seconds"))
        val defaultWait = (step(JSONObject().put("op", "waitFor").put("text", "Done")) as BrowserScript.Check.Ok).steps.single().args
        assertEquals(15, defaultWait.getInt("seconds"))
        val badWait = step(JSONObject().put("op", "waitFor").put("text", "Done").put("seconds", "ten"))
        assertEquals("invalid_input", (badWait as BrowserScript.Check.Invalid).code)
    }

    @Test fun snapshotResultCarriesFullFlagAndStableMetadataIgnoresTypedValue() {
        val rendered = BrowserSnapshot.render(snap(), snap(), "auto")
        assertTrue(rendered.has("full") && !rendered.getBoolean("full"))
        assertTrue(BrowserSnapshot.render(snap(), snap(), "full").getBoolean("full"))
        assertTrue(BrowserSnapshot.render(snap(url = "https://other.test/"), snap(), "auto").getBoolean("full"))
        val old = snap(text = "one two three four", refs = """[{"ref":"1","role":"textbox","name":"Email","tag":"input","text":""}]""")
        val new = snap(text = "one two three five", refs = """[{"ref":"1","role":"textbox","name":"Email","tag":"input","text":""}]""")
        val diff = BrowserSnapshot.render(new, old, "auto")
        assertFalse(diff.getBoolean("full"))
        assertTrue(diff.has("diff"))
        val snapshotJs = BrowserEngine.SNAPSHOT_JS
        assertTrue("snapshot uses stable label helper", snapshotJs.contains("stableLabel"))
        assertTrue("snapshot uses stable text helper", snapshotJs.contains("stableText"))
        assertFalse("typed value must not enter snapshot metadata", snapshotJs.contains("e.value"))
        assertFalse("typed value must not enter live ref metadata", snapshotJs.contains("e.innerText||e.value"))
        assertTrue(BrowserEngine.FIELD_LABEL_JS.contains("aria-label") && BrowserEngine.FIELD_LABEL_JS.contains("placeholder"))
    }

    @Test fun consentHandoffPolicyStaysOffForNavigationAndPopupRules() {
        // Both the doc-start handler and the legacy onPageStarted fallback use this same gate.
        assertFalse(Consent.shouldAutoReject("Personal", handoffTab = true, enabled = true))
        assertFalse(Consent.shouldAutoReject("handoff", handoffTab = false, enabled = true))
        assertTrue(Consent.shouldAutoReject("Personal", handoffTab = false, enabled = true))
        // The document-start script installs/removes through the same predicate; handoff state toggles it off/on.
        val target = com.past9.phoneaos.browser.BrowserHandoffTarget("main/Personal", "main", "Personal",
            "https://example.com/login", "example.com", "Sign in")
        com.past9.phoneaos.browser.BrowserHandoffNav.shared.claim(target)
        try {
            val handoffActive = com.past9.phoneaos.browser.BrowserHandoffNav.shared.pending.value?.let { it.owner == "main" && it.profile == "Personal" } == true
            assertFalse(Consent.shouldAutoReject("Personal", handoffTab = handoffActive, enabled = true))
        } finally {
            com.past9.phoneaos.browser.BrowserHandoffNav.shared.clear(target)
        }
        assertTrue(Consent.shouldAutoReject("Personal", handoffTab = false, enabled = true))
    }
}
