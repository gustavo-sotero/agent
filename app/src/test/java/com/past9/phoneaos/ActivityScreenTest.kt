package com.past9.phoneaos

import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.data.AgentEventRow
import com.past9.phoneaos.ui.LocalDrawer
import com.past9.phoneaos.ui.screens.ActivityScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ActivityScreenTest {

    @get:Rule val compose = createComposeRule()

    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun str(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private val events = listOf(
        AgentEventRow(id = 1, at = now - 60_000, kind = "routine", refId = 3, title = "Morning brief", line = "done", status = "ok"),
        AgentEventRow(id = 2, at = now - day, kind = "triage", refId = 0, title = "Inbox triage", line = "4 triaged, 1 tasks", status = "ok"),
    )

    private fun show(onOpen: (String) -> Unit = {}) {
        compose.setContent {
            AppTheme(dark = false) { ActivityScreen(events, now, onBack = {}, onOpen = onOpen) }
        }
    }

    @Test fun groupsByDayAndFiltersByKind() {
        show()
        compose.onNodeWithText("Morning brief").assertIsDisplayed()
        compose.onNodeWithText("Inbox triage").assertIsDisplayed()
        compose.onNodeWithText(str(R.string.inbox_title)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Inbox triage").assertIsDisplayed()
        compose.onNodeWithText("Morning brief").assertDoesNotExist()
    }

    @Test fun tappingARowOpensItsScreen() {
        var opened: String? = null
        show { opened = it }
        compose.onNodeWithText("Inbox triage").performClick()
        assertEquals("inbox", opened)
    }

    @Test fun anEmptyFeedSaysSo() {
        compose.setContent {
            AppTheme(dark = false) { ActivityScreen(emptyList(), now, onBack = {}, onOpen = {}) }
        }
        compose.onNodeWithText(str(R.string.activity_empty)).assertIsDisplayed()
    }

    /** The feed is a row of the sidebar (step 22), so its header opens the drawer instead of pointing back at a page. */
    @Test fun theActivityFeedOpensTheDrawerNotABackArrow() {
        compose.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalDrawer provides rememberDrawerState(DrawerValue.Closed)) {
                    ActivityScreen(events, now, onBack = {}, onOpen = {})
                }
            }
        }
        compose.onNodeWithContentDescription(str(R.string.ui_open_menu)).assertIsDisplayed()
        compose.onAllNodesWithContentDescription(str(R.string.ui_back)).assertCountEquals(0)
    }

    @Test fun aRunThatFailedSaysSo() {
        val failed = listOf(
            AgentEventRow(id = 7, at = now, kind = "watcher", refId = 0, title = "Site watch", line = "The script threw.", status = "failed"),
            AgentEventRow(id = 8, at = now - 60_000, kind = "routine", refId = 0, title = "Quiet run", line = "Already ran.", status = "skipped"),
        )
        compose.setContent {
            AppTheme(dark = false) { ActivityScreen(failed, now, onBack = {}, onOpen = {}) }
        }
        compose.onNodeWithText("The script threw.").assertIsDisplayed()
        compose.onNodeWithText(str(R.string.activity_failed)).assertIsDisplayed()
        compose.onNodeWithText("Quiet run").assertIsDisplayed()
        compose.onAllNodesWithText(str(R.string.activity_failed)).assertCountEquals(1)
    }
}
