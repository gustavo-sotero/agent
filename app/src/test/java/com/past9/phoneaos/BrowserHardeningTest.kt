package com.past9.phoneaos

import com.past9.phoneaos.agent.MemoryRules
import com.past9.phoneaos.browser.BrowserDialog
import com.past9.phoneaos.browser.BrowserScript
import com.past9.phoneaos.browser.BrowserSnapshot
import com.past9.phoneaos.browser.Consent
import com.past9.phoneaos.browser.DialogQueue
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
            "document.activeElement.value", "document.body.value",
        )
        for (expr in attacks) {
            val res = BrowserScript.validate(JSONObject().put("steps", JSONArray().put(JSONObject().put("op", "evaluate").put("expr", expr))))
            assertEquals("$expr must be refused", "invalid_input", (res as BrowserScript.Check.Invalid).code)
        }
        val long = "document." + "body" + ".".repeat(1) + "x".repeat(400)
        val res = BrowserScript.validate(JSONObject().put("steps", JSONArray().put(JSONObject().put("op", "evaluate").put("expr", long))))
        assertEquals("invalid_input", (res as BrowserScript.Check.Invalid).code)
    }

    @Test fun scriptStepRejectsUnknownFields() {
        val extra = BrowserScript.validate(JSONObject().put("steps", JSONArray().put(
            JSONObject().put("op", "click").put("ref", "1").put("evil", true)
        )))
        assertEquals("invalid_input", (extra as BrowserScript.Check.Invalid).code)
        val extraType = BrowserScript.validate(JSONObject().put("steps", JSONArray().put(
            JSONObject().put("op", "type").put("ref", "1").put("text", "hi").put("value2", "x")
        )))
        assertEquals("invalid_input", (extraType as BrowserScript.Check.Invalid).code)
        val ok = BrowserScript.validate(JSONObject().put("steps", JSONArray().put(
            JSONObject().put("op", "type").put("ref", "1").put("text", "hi")
        )))
        assertTrue(ok is BrowserScript.Check.Ok)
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
        val prompt = PendingJsDialog("prompt", "Name?", "Sam")
        val dismissed = BrowserDialog.check("dismiss", "ignored", prompt)
        assertFalse(dismissed.optBoolean("ok"))
        assertEquals("invalid_input", dismissed.getString("error"))
        assertTrue(BrowserDialog.check("accept", "Sam", prompt).optBoolean("ok"))
    }

    @Test fun dialogQueueTimesOutAfter30sReplacesOldAndClearsOnNavigation() {
        assertEquals(30_000L, BrowserDialog.AUTO_DISMISS_MS)
        class FakeClock {
            var now = 0L
            val tasks = mutableListOf<Pair<Long, () -> Unit>>()
            fun schedule(delay: Long, run: () -> Unit) { tasks += (now + delay) to run }
            fun advanceTo(t: Long) {
                now = t
                val due = tasks.filter { it.first <= now }.sortedBy { it.first }
                tasks.removeAll(due.toSet())
                due.forEach { it.second() }
            }
        }
        val clock = FakeClock()
        val queue = DialogQueue<String>()
        val answers = mutableListOf<Triple<String, Boolean, String>>()
        fun enqueue(key: String, pending: PendingJsDialog, label: String) {
            val (token, replaced) = queue.put(key, pending) { ok, text -> answers += Triple(label, ok, text) }
            // The engine dismisses a replaced dialog with false, never accepts it.
            replaced?.let { it.answer(false, "") }
            clock.schedule(BrowserDialog.AUTO_DISMISS_MS) {
                queue.timeout(key, token)?.let { it.answer(false, "") }
            }
        }

        enqueue("main", PendingJsDialog("confirm", "Continue?"), "first")
        assertEquals("Continue?", queue.current("main")?.pending?.message)
        enqueue("main", PendingJsDialog("prompt", "Name?", "Sam"), "second")
        assertEquals(Triple("first", false, ""), answers.last())
        assertEquals("Name?", queue.current("main")?.pending?.message)

        // At 29.999 s the old (replaced) timer must NOT dismiss the newer dialog; at 30 s it dismisses with false.
        clock.advanceTo(29_999)
        assertEquals("Name?", queue.current("main")?.pending?.message)
        clock.advanceTo(30_000)
        assertNull(queue.current("main"))
        assertEquals(Triple("second", false, ""), answers.last())

        // Navigation removes the pending dialog immediately (dismissed, never accepted).
        enqueue("main", PendingJsDialog("alert", "Saved"), "nav")
        val removed = queue.remove("main")!!
        removed.answer(false, "")
        assertNull(queue.current("main"))
        assertEquals(Triple("nav", false, ""), answers.last())
        // Another tab's dialog is independent.
        enqueue("popup", PendingJsDialog("alert", "Hi"), "popup")
        assertNotNull(queue.current("popup"))
        queue.clear()
        assertNull(queue.current("popup"))
    }

    @Test fun perCmpFixturesAcceptOnlyKnownRejectControlsNeverAcceptAndMaxWait15s() {
        assertEquals(15_000L, Consent.WAIT_MS)
        assertEquals(Consent.CONTAINERS.keys, Consent.FIXTURES.map { it.id }.toSet())
        for (fixture in Consent.FIXTURES) {
            for (label in fixture.rejectLabels) assertTrue("${fixture.id} reject '$label'", Consent.isRejectLabel(label))
            for (label in fixture.acceptOnlyLabels) {
                assertFalse("${fixture.id} must never reject accept-style '$label'", Consent.isRejectLabel(label))
                assertTrue("${fixture.id} accept-style '$label'", Consent.isAcceptLabel(label))
            }
            assertTrue("${fixture.id} container is in the shim", Consent.SHIM.contains(fixture.container))
        }
        for (label in listOf("Save and continue", "Manage preferences", "Reject marketing and improve ads", "Accept all cookies", "Allow all")) {
            assertFalse(label, Consent.isRejectLabel(label))
        }
        // Shim enforces accept guard, known CMP containers, disabled check, disabled on handoff, and 15 s max wait.
        val shim = Consent.SHIM
        assertTrue(shim.contains("acceptRe.test(t)||!re.test(t)"))
        assertTrue(shim.contains("e.disabled||e.getAttribute('aria-disabled')==='true'"))
        assertTrue(shim.contains("window.__agentConsentDisabled===true"))
        assertTrue(shim.contains("Date.now()-started>15000"))
        assertTrue(shim.contains("clearInterval(timer)"))
    }
}
