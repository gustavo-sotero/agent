package com.past9.phoneaos

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.ui.screens.ActivityScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Activity merges server external requests/denials into the local feed with explicit source labels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ActivityServerTest {
    @get:Rule val compose = createComposeRule()
    private val now = 1_800_000_000_000L

    private fun report(): JSONObject = JSONObject()
        .put("version", 1)
        .put("actions", JSONArray().put(JSONObject()
            .put("id", "a1").put("event", "approval.decide").put("target", "mail_send").put("createdAt", "2026-12-28T10:00:00Z")))
        .put("denials", JSONArray().put(JSONObject()
            .put("id", "d1").put("event", "vault.fill").put("target", "shop.example").put("reason", "policy_denied").put("createdAt", "2026-12-28T09:00:00Z")))

    @Test fun serverRowsAreShownWithSourceAndOpenTheirScreens() {
        var opened: String? = null
        compose.setContent {
            AppTheme(dark = false) {
                ActivityScreen(
                    events = emptyList(), now = now, onBack = {}, onOpen = { opened = it },
                    policyVersion = 2, policyRules = 3, pendingApprovals = 4, externalRequests = 5,
                    serverActivity = report(),
                )
            }
        }
        compose.onNodeWithText("mail_send").assertIsDisplayed()
        compose.onNodeWithText("Server · approval.decide · mail_send").assertIsDisplayed()
        compose.onNodeWithText("Server · vault.fill · shop.example · policy_denied").assertIsDisplayed()
        compose.onNodeWithText("mail_send").performClick()
        assertEquals("server-connections", opened)
    }

    @Test fun serverFailureIsShownWithoutHidingLocalFeed() {
        compose.setContent {
            AppTheme(dark = false) {
                ActivityScreen(
                    events = emptyList(), now = now, onBack = {}, onOpen = {},
                    serverError = "server_unavailable",
                )
            }
        }
        compose.onNodeWithText("Server unavailable: server_unavailable").assertIsDisplayed()
    }
}
