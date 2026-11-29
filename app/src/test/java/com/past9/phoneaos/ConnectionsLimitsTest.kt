package com.past9.phoneaos

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.past9.phoneaos.tools.Toolkit
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ConnectionsActions
import com.past9.phoneaos.ui.screens.ConnectionsScreen
import com.past9.phoneaos.ui.screens.ConnectionsState
import com.past9.phoneaos.ui.screens.LOCAL_CATALOG_CAP
import com.past9.phoneaos.ui.screens.REMOTE_CATALOG_CAP
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Both catalogues stay capped and say exactly how many of how many they show, with "Show all" as the way to see the
 * rest (Task 11). The cap is disclosure only: the list is never widened silently.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1400dp-xxhdpi")
class ConnectionsLimitsTest {
    @get:Rule val rule = createComposeRule()

    private fun kits(n: Int) = (1..n).map { Toolkit("app$it", "App $it", "About app $it", "", 12, false, true) }

    private fun show(state: ConnectionsState) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    ConnectionsScreen(state, ConnectionsActions(), initialAppsOpen = true)
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun remoteCatalogueShowsItsExactCountAndExpands() {
        val total = REMOTE_CATALOG_CAP + 40
        show(ConnectionsState(hasKey = true, remote = true, toolkits = kits(total)))

        rule.onNodeWithTag("catalog-limit").assertIsDisplayed()
        rule.onNodeWithText("Showing $REMOTE_CATALOG_CAP of $total apps. Search to narrow the list.").assertExists()
        // The capped row is genuinely absent from the list, not merely off screen.
        rule.onNodeWithText("App ${REMOTE_CATALOG_CAP + 1}").assertDoesNotExist()

        rule.onNodeWithTag("catalog-show-all").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Showing $total of $total apps. Search to narrow the list.").assertExists()
        rule.onNodeWithTag("connections-list").performScrollToNode(hasText("App $total"))
        rule.onNodeWithText("App $total").assertIsDisplayed()
    }

    @Test
    fun localCatalogueShowsItsExactCountAndExpands() {
        val total = LOCAL_CATALOG_CAP + 50
        show(ConnectionsState(hasKey = true, consumer = true, toolkits = kits(total)))

        rule.onNodeWithText("Showing $LOCAL_CATALOG_CAP of $total apps. Search to narrow the list.").assertExists()
        rule.onNodeWithText("App ${LOCAL_CATALOG_CAP + 1}").assertDoesNotExist()

        rule.onNodeWithTag("catalog-show-all").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Showing $total of $total apps. Search to narrow the list.").assertExists()
        rule.onNodeWithTag("connections-list").performScrollToNode(hasText("App $total"))
        rule.onNodeWithText("App $total").assertIsDisplayed()
    }

    /** The cap is a display bound, not a new one: "Show all" restores every item and can be folded again. */
    @Test
    fun showAllCanBeFoldedBackToTheCap() {
        val total = REMOTE_CATALOG_CAP + 10
        show(ConnectionsState(hasKey = true, remote = true, toolkits = kits(total)))
        rule.onNodeWithTag("catalog-show-all").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("catalog-show-all").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Showing $REMOTE_CATALOG_CAP of $total apps. Search to narrow the list.").assertExists()
        assertEquals(REMOTE_CATALOG_CAP, 80)
    }
}
