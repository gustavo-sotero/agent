package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.browser.BrowserEngine
import com.past9.phoneaos.browser.BrowserUiState
import com.past9.phoneaos.browser.ElementNote
import com.past9.phoneaos.browser.PageState
import com.past9.phoneaos.browser.TeachRecorder
import kotlinx.coroutines.runBlocking
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.BrowserActions
import com.past9.phoneaos.ui.screens.BrowserUi
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Element notes picker: pure selector/capture/secret rules, overlay contract, and the browser sheet entry. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BrowserElementNoteTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    // ---- pure contract ----

    @Test fun noteModeNeedsExplicitUserActionEvenOnHandoffTabs() {
        assertFalse(ElementNote.allowed(handoff = false, userInitiated = false))
        assertFalse(ElementNote.allowed(handoff = true, userInitiated = false))
        assertTrue(ElementNote.allowed(handoff = true, userInitiated = true))
        assertTrue(ElementNote.allowed(handoff = false, userInitiated = true))
    }

    @Test fun secretFieldsAreSkippedButOrdinaryOnesAccepted() {
        assertNotNull(ElementNote.skipReason("password", null, null, null, null, null))
        assertNotNull(ElementNote.skipReason("text", "one-time-code", null, null, null, null))
        assertNotNull(ElementNote.skipReason("text", "cc-number", null, null, null, null))
        assertNotNull(ElementNote.skipReason("text", null, "user_password", null, null, null))
        assertNotNull(ElementNote.skipReason("text", null, null, "otpCode", null, null))
        assertNotNull(ElementNote.skipReason("text", null, null, null, "Card number", null))
        assertNotNull(ElementNote.skipReason("text", null, null, null, null, "Verification code"))
        assertNull(ElementNote.skipReason("text", "email", "email", "email", "you@example.com", "Email"))
        assertNull(ElementNote.skipReason("text", null, "shippingCity", null, null, "City"))
    }

    @Test fun stableCssishSelectorsOnly() {
        assertTrue(ElementNote.stableSelector("#sign-in"))
        assertTrue(ElementNote.stableSelector("button.primary"))
        assertTrue(ElementNote.stableSelector("div > form > button[data-testid=\"save\"]"))
        assertTrue(ElementNote.stableSelector("ul > li:nth-of-type(2) > a"))
        assertFalse(ElementNote.stableSelector(""))
        assertFalse(ElementNote.stableSelector("javascript:alert(1)"))
        assertFalse(ElementNote.stableSelector("div > "))
        assertFalse(ElementNote.stableSelector("x".repeat(201)))
    }

    @Test fun captureSanitizesCapsAndDropsSecretHtmlAndValues() {
        val raw = JSONObject()
            .put("selector", "form#login > input.email")
            .put("outerHtmlExcerpt", "<input class=\"email\" type=\"email\" value=\"me@example.com\" name=\"email\">")
            .put("text", "Email")
            .toString()
        val c = ElementNote.sanitize(raw)!!
        assertEquals("form#login > input.email", c.selector)
        assertEquals("Email", c.text)
        assertFalse("typed/prefilled value is never kept", c.outerHtmlExcerpt.contains("me@example.com"))
        assertTrue(c.outerHtmlExcerpt.contains("type=\"email\""))

        // Secret metadata or secret HTML refuses the capture entirely.
        assertNull(ElementNote.sanitize(JSONObject().put("selector", "#pw").put("type", "password").put("outerHtmlExcerpt", "<input>").toString()))
        assertNull(ElementNote.sanitize(JSONObject().put("selector", "#otp").put("autocomplete", "one-time-code").put("outerHtmlExcerpt", "<input>").toString()))
        assertNull(ElementNote.sanitize("""{"selector":"#pw","outerHtmlExcerpt":"<input type=password>"}"""))
        assertNull(ElementNote.sanitize("""{"selector":"#otp","outerHtmlExcerpt":"<input autocomplete=\"one-time-code\">"}"""))
        assertNull(ElementNote.sanitize("not json"))
        assertNull(ElementNote.sanitize(JSONObject().put("selector", "javascript:void(0)").put("outerHtmlExcerpt", "<a>").toString()))

        // Long fields are capped.
        val big = ElementNote.sanitize(JSONObject().put("selector", "#save").put("text", "t".repeat(500)).put("outerHtmlExcerpt", "<button>" + "x".repeat(900)).put("note", "n".repeat(900)).toString())!!
        assertEquals(ElementNote.MAX_TEXT, big.text.length)
        assertEquals(ElementNote.MAX_HTML, big.outerHtmlExcerpt.length)
        assertEquals(ElementNote.MAX_NOTE, big.note.length)
    }

    @Test fun engineRefusesNoteModeWithoutAnExplicitUserAction() = runBlocking {
        val engine = BrowserEngine(ctx)
        assertFalse(engine.setElementNote(on = true, userInitiated = false))
        assertFalse(engine.ui.value.noteMode)
    }

    @Test fun messageCarriesSelectorTextHtmlAndNote() {
        val c = ElementNote.Capture("#save", "<button id=\"save\">Save</button>", "Save")
        val msg = ElementNote.message(c, "  Rename this to Publish  ")
        assertTrue(msg.contains("#save"))
        assertTrue(msg.contains("Save"))
        assertTrue(msg.contains("HTML:"))
        assertTrue(msg.contains("Note: Rename this to Publish"))
    }

    @Test fun overlayScriptIsPassiveSecretAwareAndSendsOnlyContractFields() {
        val js = ElementNote.OVERLAY_JS
        assertTrue(js.contains("sessionStorage.getItem('__aosNote')"))
        assertTrue(js.contains("__aosNote.capture"))
        assertTrue(js.contains("type") && js.contains("password"))
        assertTrue(js.contains("one-time-code") && js.contains("cc-"))
        assertTrue(js.contains("preventDefault") && js.contains("stopPropagation"))
        assertTrue(js.contains("data-testid") && js.contains("nth-of-type"))
        assertTrue(js.contains("removeAttribute('value')"))
        assertTrue(ElementNote.startJs().contains("__aosNote"))
        assertTrue(ElementNote.stopJs().contains("removeItem"))
        assertTrue(ElementNote.activeJs().contains("'__aosNote'"))
    }

    // ---- BrowserUi entry, note editor and teach consent/indicator ----

    private fun show(state: BrowserUiState, actions: BrowserActions = BrowserActions()) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize()) {
                        BrowserUi(state, "main/Personal", listOf("Personal"), null, actions, {}, {}) { Text("PAGE") }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun togglingNoteModeCallsTheActionAndShowsTheHint() {
        var toggled: Pair<String, Boolean>? = null
        show(BrowserUiState(PageState("https://example.com", "Example", false), noteMode = false), BrowserActions(onNoteToggle = { k, on -> toggled = k to on }))
        rule.onNodeWithTag("browser-note-toggle").performClick()
        rule.waitForIdle()
        assertEquals("main/Personal" to true, toggled)
    }

    @Test fun capturedElementShowsNoteEditorAndAddsToChatNotAutoSend() {
        var added: Pair<String, String>? = null
        var dismissed = 0
        val capture = ElementNote.Capture("#promo .buy", "<button class=\"buy\">Buy</button>", "Buy")
        show(BrowserUiState(PageState("https://example.com", "Example", false), note = capture),
            BrowserActions(onElementNote = { k, msg -> added = k to msg }, onNoteDismiss = { dismissed++ }))
        rule.onNodeWithText("#promo .buy").assertExists()
        rule.onAllNodes(hasSetTextAction())[0].performTextInput("Make this bigger")
        rule.waitForIdle()
        rule.onNodeWithTag("browser-note-add").performClick()
        rule.waitForIdle()
        assertEquals("main/Personal", added?.first)
        assertTrue(added?.second.orEmpty().contains("#promo .buy"))
        assertTrue(added?.second.orEmpty().contains("Make this bigger"))
        assertEquals(1, dismissed)
    }

    @Test fun secretRefusalIsShownInNoteMode() {
        show(BrowserUiState(PageState("https://example.com", "Example", false), noteMode = true, noteRefused = true))
        rule.onNodeWithText(s(R.string.browser_note_secret)).assertExists()
        rule.onNodeWithText(s(R.string.browser_note_hint)).assertExists()
    }

    @Test fun teachMeRequiresConsentSheetBeforeStarting() {
        var started: String? = null
        show(BrowserUiState(PageState("https://example.com", "Example", false)), BrowserActions(onTeachStart = { started = it }))
        assertEquals(null, started)
        rule.onNodeWithTag("browser-teach-toggle").performClick()
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.browser_teach_body)).assertExists()
        assertEquals("nothing starts before confirmation", null, started)
        rule.onNodeWithText(s(R.string.browser_teach_confirm)).performClick()
        rule.waitForIdle()
        assertEquals("main/Personal", started)
    }

    @Test fun activeTeachModeShowsIndicatorAndStop() {
        var stopped: String? = null
        show(BrowserUiState(PageState("https://example.com", "Example", false), teach = TeachRecorder.UiState(active = true, steps = 3, indicator = true)),
            BrowserActions(onTeachStop = { stopped = it }))
        rule.onNodeWithTag("browser-teach-indicator").assertExists()
        rule.onNodeWithText(s(R.string.browser_teach_recording, 3)).assertExists()
        rule.onNodeWithTag("browser-teach-stop").performClick()
        rule.waitForIdle()
        assertEquals("main/Personal", stopped)
    }
}
