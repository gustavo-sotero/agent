package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.browser.BrowserError
import com.past9.phoneaos.browser.BrowserErrorCode
import com.past9.phoneaos.browser.BrowserNotice
import com.past9.phoneaos.browser.BrowserNoticeCode
import com.past9.phoneaos.browser.BrowserUiState
import com.past9.phoneaos.browser.BrowserUrl
import com.past9.phoneaos.browser.BrowserUrlError
import com.past9.phoneaos.browser.PageState
import com.past9.phoneaos.ui.screens.BrowserActions
import com.past9.phoneaos.ui.screens.BrowserUi
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Browser navigation, recovery, and the two different Back actions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BrowserNavigationTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    private fun show(state: BrowserUiState, key: String? = "main/Personal", profiles: List<String> = listOf("Personal"), actions: BrowserActions = BrowserActions()) {
        rule.setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    BrowserUi(state, key, profiles, null, actions, {}, {}) { Text("PAGE") }
                }
            }
        }
    }

    @Test fun screenBackDoesNotNavigateWeb() {
        var closes = 0
        var webBacks = 0
        show(BrowserUiState(PageState("https://example.com", "Example", false), canGoBack = true), actions = BrowserActions(onClose = { closes++ }, onWebBack = { webBacks++ }))
        rule.onNodeWithContentDescription(s(R.string.ui_back)).performClick()
        assertEquals(1, closes)
        assertEquals(0, webBacks)
    }

    @Test fun webBackForwardReloadEnabledSemantics() {
        var back: String? = null
        var forward: String? = null
        var reload: String? = null
        var state by mutableStateOf(BrowserUiState(PageState("https://example.com", "Example", false), canGoBack = false, canGoForward = false))
        rule.setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    BrowserUi(state, "main/Personal", listOf("Personal"), null,
                        BrowserActions(onWebBack = { back = it }, onWebForward = { forward = it }, onReload = { reload = it }), {}, {}) { Text("PAGE") }
                }
            }
        }
        rule.onNodeWithContentDescription(s(R.string.browser_web_back)).assertIsNotEnabled()
        rule.onNodeWithContentDescription(s(R.string.browser_web_forward)).assertIsNotEnabled()
        rule.onNodeWithContentDescription(s(R.string.browser_reload)).assertIsEnabled()
        rule.onNodeWithContentDescription(s(R.string.browser_reload)).performClick()
        assertEquals("main/Personal", reload)

        state = state.copy(canGoBack = true, canGoForward = true)
        rule.waitForIdle()
        rule.onNodeWithContentDescription(s(R.string.browser_web_back)).performClick()
        rule.onNodeWithContentDescription(s(R.string.browser_web_forward)).performClick()
        assertEquals("main/Personal", back)
        assertEquals("main/Personal", forward)
    }

    @Test fun blankPageOffersReloadAndOpenUrl() {
        show(BrowserUiState(PageState("about:blank", "", false)), actions = BrowserActions())
        rule.onNodeWithText(s(R.string.browser_blank_title)).assertExists()
        rule.onNodeWithText(s(R.string.browser_reload)).assertExists()
        // Two Open URL controls exist in the blank state (the toolbar and the empty-state action).
        assertEquals(2, rule.onAllNodesWithText(s(R.string.browser_open_url)).fetchSemanticsNodes().size)
    }

    @Test fun loadErrorShowsLocalizedDetailRetryDismiss() {
        var retries = 0
        var dismissed = 0
        show(BrowserUiState(PageState("https://example.com", "Example", false), error = BrowserError(BrowserErrorCode.HOST_LOOKUP)),
            actions = BrowserActions(onReload = { retries++ }, onDismissError = { dismissed++ }))
        rule.onNodeWithText(s(R.string.browser_error_host_lookup)).assertExists()
        rule.onAllNodesWithText(s(R.string.ui_retry))[0].performClick()
        assertEquals(1, retries)
        rule.onNodeWithText(s(R.string.camera_dismiss)).performClick()
        assertEquals(1, dismissed)
        rule.onNodeWithText("PAGE").assertDoesNotExist()
    }

    @Test fun noticeShowsLocalizedDetailAndDismiss() {
        var dismissed = 0
        show(BrowserUiState(PageState("https://example.com", "Example", false), notice = BrowserNotice(BrowserNoticeCode.DOWNLOAD_STARTED)),
            actions = BrowserActions(onDismissNotice = { dismissed++ }))
        rule.onNodeWithText(s(R.string.browser_notice_download)).assertExists()
        rule.onNodeWithText("PAGE").assertExists()
        rule.onNodeWithText(s(R.string.browser_dismiss)).performClick()
        assertEquals(1, dismissed)
    }

    @Test fun lockHas48dpBoundsAndLocalizedDescription() {
        show(BrowserUiState(PageState("https://example.com", "Example", false), ), )
        rule.onNodeWithContentDescription(s(R.string.browser_secure)).assertHeightIsAtLeast(48.dp)
    }

    @Test fun lockUsesParsedSchemeNotPrefix() {
        show(BrowserUiState(PageState("httpx://example.com", "Example", false)))
        rule.onNodeWithContentDescription(s(R.string.browser_not_secure)).assertExists()
        rule.onNodeWithContentDescription(s(R.string.browser_secure)).assertDoesNotExist()
    }

    @Test fun helperProfileHasLocalizedLabelNotRawSubstring() {
        show(BrowserUiState(PageState("https://example.com", "Example", false)), key = "helper/Personal", profiles = emptyList())
        rule.onNodeWithText(s(R.string.browser_helper, "helper")).assertExists()
        rule.onNodeWithText("helper/Personal").assertDoesNotExist()
    }

    @Test fun urlParserRejectsFileJavascriptUserinfoAndOver2048() {
        fun bad(input: String) = (BrowserUrl.parse(input) as? BrowserUrl.Bad)?.reason
        assertEquals(BrowserUrlError.EMPTY, bad(""))
        assertEquals(BrowserUrlError.SCHEME, bad("file:///etc/passwd"))
        assertEquals(BrowserUrlError.SCHEME, bad("javascript:alert(1)"))
        assertEquals(BrowserUrlError.USER_INFO, bad("https://user:pass@example.com"))
        assertEquals(BrowserUrlError.TOO_LONG, bad("https://example.com/" + "a".repeat(2_048)))
        assertEquals(BrowserUrlError.WHITESPACE, bad("https://exa mple.com"))
        assertEquals(BrowserUrlError.PORT, bad("https://example.com:0"))
        assertTrue(BrowserUrl.parse("example.com") is BrowserUrl.Ok)
        assertEquals("https://example.com", (BrowserUrl.parse("example.com") as BrowserUrl.Ok).url)
        assertEquals("https://example.com:8443", (BrowserUrl.parse("https://example.com:8443") as BrowserUrl.Ok).url)
        assertFalse(BrowserUrl.parse("http://example.com") is BrowserUrl.Bad)
    }
}
