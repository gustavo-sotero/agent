package com.past9.phoneaos

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.connections.ConnectionCheckResult
import com.past9.phoneaos.tools.Connection
import com.past9.phoneaos.tools.Toolkit
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ConnectionsActions
import com.past9.phoneaos.ui.screens.ConnectionsScreen
import com.past9.phoneaos.ui.screens.ConnectionsState
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every remote row has a real read-only action, statuses are truthful and localized, and the catalogue cap is visible. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h7000dp-xxhdpi")
class ConnectionsAuthUiTest {
    @get:Rule val rule = createComposeRule()

    private val gmail = Connection("ca_1", "gmail", "ACTIVE", "me@gmail.com")
    private fun kits(n: Int = 3) = (1..n).map { Toolkit(if (it == 1) "gmail" else "app$it", if (it == 1) "Gmail" else "App $it", "About app $it", "", 12, false, true) }

    private fun show(state: ConnectionsState, actions: ConnectionsActions) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) { ConnectionsScreen(state, actions, initialAppsOpen = true) }
            }
        }
        rule.waitForIdle()
    }

    @Test fun remoteRowsOpenReadOnlyDetails() {
        var checks = 0
        var connects = 0
        var disconnects = 0
        show(ConnectionsState(hasKey = true, remote = true, connected = listOf(gmail), toolkits = kits()),
            ConnectionsActions(onCheck = { checks++; ConnectionCheckResult.Active(it) }, onConnect = { connects++ }, onDisconnect = { disconnects++ }))
        rule.onNodeWithText("1 account connected").assertIsDisplayed()
        rule.onNodeWithText("This account is on your computer.").assertExists()
        rule.onNodeWithTag("connection-details-ca_1").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Connection details", ignoreCase = true).assertExists()
        rule.onNodeWithTag("connection-check-ca_1").assertIsDisplayed()
        rule.onNodeWithTag("connection-check-ca_1").performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        assertEquals(1, checks)
        // A check is a diagnostic: it never connects, disconnects or changes rules.
        assertEquals(0, connects)
        assertEquals(0, disconnects)
    }

    @Test fun unknownStatusUsesTheLocalizedFallback() {
        val odd = Connection("ca_x", "gmail", "SOMETHING_NEW", "me@gmail.com")
        show(ConnectionsState(hasKey = true, remote = true, connected = listOf(odd), toolkits = kits()),
            ConnectionsActions(onCheck = { ConnectionCheckResult.Pending }))
        rule.onNodeWithText("Unknown").assertExists()
    }

    @Test fun remoteCatalogueCapIsVisible() {
        show(ConnectionsState(hasKey = true, remote = true, connected = listOf(gmail), toolkits = kits(120)),
            ConnectionsActions(onCheck = { ConnectionCheckResult.Pending }))
        rule.onNodeWithText("Showing 80 of 120 apps. Search to narrow the list.").assertExists()
    }

    @Test fun localCatalogueCapIsVisible() {
        show(ConnectionsState(hasKey = true, consumer = true, connected = listOf(gmail), toolkits = kits(200)),
            ConnectionsActions(onCheck = { ConnectionCheckResult.Pending }))
        rule.onNodeWithText("Showing 150 of 200 apps. Search to narrow the list.").assertExists()
    }
}
