package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.browser.BrowserUiState
import com.past9.phoneaos.browser.PageState
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.BrowserActions
import com.past9.phoneaos.ui.screens.BrowserScreen
import com.past9.phoneaos.ui.screens.BrowserUi
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Browser screen carries a visible route to the remote browser when a server enables it, and no dead link otherwise. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h800dp-mdpi")
class BrowserRemoteEntryTest {
    @get:Rule val rule = createComposeRule()

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun browserScreenOpensRemoteBrowserFromVisibleAction() {
        var opened = 0
        show {
            BrowserScreen(emptyMap(), listOf("Personal"), BrowserActions(
                onRemoteBrowser = { opened++ },
            ))
        }
        rule.onNodeWithTag("browser-remote-open").performClick()
        assertEquals(1, opened)
    }

    @Test fun browserUiOmitsRemoteActionWhenServerFlagIsOff() {
        show {
            BrowserUi(BrowserUiState(PageState("https://example.com", "Example", false)), "main/Personal",
                listOf("Personal"), null, BrowserActions(), {}, {}) { }
        }
        rule.onNodeWithTag("browser-remote-open").assertDoesNotExist()
    }
}
