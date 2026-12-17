package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.browser.BrowserEngine
import com.past9.phoneaos.browser.TeachRecorder
import com.past9.phoneaos.screen.TeachMe
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Cheap browser teach-me recorder: explicit consent, text clicks only, no DOM dump, draft only until approved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserTeachRecorderTest {
    private fun click(
        url: String = "https://example.com/checkout?token=secret#frag",
        tag: String = "button", role: String = "", type: String = "", name: String = "Place order", text: String = "Place order",
    ) = JSONObject().put("url", url).put("tag", tag).put("role", role).put("type", type).put("name", name).put("text", text).toString()

    @Test fun startRequiresExplicitUserActionAndConsent() {
        val r = TeachRecorder.Recorder()
        assertEquals("refused_user_action", r.start(userInitiated = false, consent = true))
        assertEquals("refused_consent", r.start(userInitiated = true, consent = false))
        assertFalse(r.active); assertFalse(r.indicator)
        assertNull(r.stop())
        assertNull(r.start(userInitiated = true, consent = true))
        assertTrue(r.active); assertTrue(r.indicator); assertTrue(r.ui.indicator)
        assertEquals("already_recording", r.start(userInitiated = true, consent = true))
    }

    @Test fun engineRefusesTeachStartWithoutUserActionOrConsent() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val engine = BrowserEngine(ctx)
        assertFalse(engine.startTeach(userInitiated = false, consent = true))
        assertFalse(engine.startTeach(userInitiated = true, consent = false))
        assertFalse(engine.ui.value.teach.active)
    }

    @Test fun pageUrlKeepsOnlySchemeHostPathAndDropsQueriesTokensAndUserinfo() {
        assertEquals("https://example.com/checkout", TeachRecorder.pageUrl("https://user:pass@example.com/checkout?token=secret#frag"))
        assertEquals("http://example.com:8080/a", TeachRecorder.pageUrl("http://example.com:8080/a?x=1"))
        assertEquals("", TeachRecorder.pageUrl("javascript:alert(1)"))
        assertEquals("", TeachRecorder.pageUrl("file:///etc/passwd"))
        assertEquals("", TeachRecorder.pageUrl(""))
    }

    @Test fun clickPayloadRecordsRoleNameAndTextButNeverHtmlOrSecrets() {
        val step = TeachRecorder.parseClick(click())!!
        assertEquals("click", step.kind)
        assertEquals("https://example.com/checkout", step.url)
        assertEquals("button", step.role)
        assertEquals("Place order", step.name)
        assertEquals("Place order", step.text)
        // Extra HTML/DOM fields from a hostile page are ignored entirely.
        val noDom = TeachRecorder.parseClick(JSONObject().put("url", "https://example.com/a").put("tag", "a").put("name", "Next").put("outerHTML", "<div>huge dom</div>").put("dom", "x".repeat(500)).toString())!!
        assertEquals("Next", noDom.name)
        assertFalse(noDom.toString().contains("huge dom"))
        assertFalse(noDom.toString().contains("outerHTML"))
    }

    @Test fun passwordOtpCardAndBlankElementsAreRefused() {
        assertNull(TeachRecorder.parseClick(JSONObject().put("url", "https://example.com/login").put("tag", "input").put("type", "password").put("name", "Password").toString()))
        assertNull(TeachRecorder.parseClick(JSONObject().put("url", "https://example.com/login").put("tag", "input").put("autocomplete", "one-time-code").put("name", "Code").toString()))
        assertNull(TeachRecorder.parseClick(JSONObject().put("url", "https://example.com/pay").put("tag", "input").put("autocomplete", "cc-number").put("name", "Card").toString()))
        assertNull(TeachRecorder.parseClick(JSONObject().put("url", "https://example.com/login").put("tag", "input").put("id", "user_password").put("name", "Password").toString()))
        assertNull(TeachRecorder.parseClick(JSONObject().put("url", "https://example.com").put("tag", "div").put("name", "").put("text", "").toString()))
        assertNull(TeachRecorder.parseClick("not json"))
    }

    @Test fun recordingIsBoundedDedupedAndNeverSavesByItself() {
        val r = TeachRecorder.Recorder()
        assertFalse("inactive recorder ignores clicks", r.record(click()))
        r.start(userInitiated = true, consent = true)
        assertTrue(r.record(click(tag = "a", name = "Cart", text = "Cart")))
        assertFalse("consecutive duplicate is dropped", r.record(click(tag = "a", name = "Cart", text = "Cart")))
        assertFalse("secret click is skipped", r.record(click(tag = "input", type = "password", name = "Password", text = "")))
        assertTrue(r.record(JSONObject().put("url", "https://example.com/pay").put("tag", "button").put("role", "button").put("name", "Pay now").put("text", "").toString()))
        assertEquals(2, r.steps)
        val draft = r.stop()!!
        assertFalse(r.active); assertFalse(r.indicator)
        assertEquals("Browser: example.com", draft.name)
        assertTrue(draft.steps.all { it.kind == "click" })
        assertTrue(draft.body.contains("Cart"))
        assertTrue(draft.body.contains("Pay now"))
        assertTrue(draft.expectations.single().startsWith("url:https://example.com/"))
        // No storage exists in the recorder: stopping only returns the draft.
        assertTrue(draft.toJson().toString().contains("\"steps\""))
        assertTrue(draft.toJson().toString().contains("\"expectations\""))
    }

    @Test fun permissionLossStopsCleanlyWithNoDraft() {
        val r = TeachRecorder.Recorder()
        r.start(userInitiated = true, consent = true)
        r.record(click())
        r.permissionLost()
        assertFalse(r.active); assertFalse(r.indicator)
        assertNull("permission loss discards the partial draft", r.stop())
    }

    @Test fun overlayScriptTextOnlyPassiveAndSecretAware() {
        val js = TeachRecorder.OVERLAY_JS
        assertTrue(js.contains("sessionStorage.getItem('__aosTeach')"))
        assertTrue(js.contains("__aosTeach.click"))
        assertTrue(js.contains("=== 'password'") && js.contains("one-time-code") && js.contains("cc-"))
        assertTrue(js.contains("location.href"))
        // Cheap recorder: no DOM dump, no outerHTML/innerHTML and no picture code.
        assertFalse(js.contains("outerHTML"))
        assertFalse(js.contains("innerHTML"))
        assertFalse(js.contains("toDataURL"))
        assertTrue(TeachRecorder.startJs().contains("__aosTeach"))
        assertTrue(TeachRecorder.stopJs().contains("removeItem"))
    }

    @Test fun draftRevalidatesExpectationsHonestly() {
        val r = TeachRecorder.Recorder()
        r.start(userInitiated = true, consent = true)
        r.record(click(url = "https://example.com/orders", tag = "button", name = "Orders", text = "Orders"))
        val draft = r.stop()!!
        val ok = TeachMe.replayCheck(draft, "https://example.com/orders", listOf("Orders"))
        assertTrue(ok.ok); assertNull(ok.error)
        val wrongPage = TeachMe.replayCheck(draft, "https://example.com/login", listOf("Orders"))
        assertFalse(wrongPage.ok)
        assertTrue(wrongPage.error!!.startsWith("expectation_missing"))
        val missingStep = TeachMe.replayCheck(draft, "https://example.com/orders", listOf("Orders")) { false }
        assertFalse(missingStep.ok)
        assertTrue(missingStep.error!!.startsWith("step_missing"))
    }
}
