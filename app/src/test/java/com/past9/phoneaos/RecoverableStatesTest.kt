package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.ErrorState
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Empty and failed states (part B2 of the UI/UX remediation): an empty state may offer the next valid action, and a
 * failure explains itself, hides its technical detail behind Details, and offers Retry and Dismiss.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class RecoverableStatesTest {
    @get:Rule val rule = createComposeRule()

    @Test fun errorStateOffersRetryDetailsDismiss() {
        var retries = 0
        var dismisses = 0
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    ErrorState(
                        title = "That turn didn't finish.",
                        line = "Your message is still here. Try again or dismiss this error.",
                        detail = "offline: 503 Service Unavailable",
                        onRetry = { retries++ },
                        onDismiss = { dismisses++ },
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("That turn didn't finish.").assertIsDisplayed()
        rule.onNodeWithText("Your message is still here. Try again or dismiss this error.").assertIsDisplayed()
        // The technical reason stays hidden until asked for.
        rule.onNodeWithText("offline: 503 Service Unavailable").assertDoesNotExist()
        rule.onNodeWithText("Details").assertHeightIsAtLeast(48.dp).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("offline: 503 Service Unavailable").assertIsDisplayed()

        rule.onNodeWithText("Retry").assertHeightIsAtLeast(48.dp).performClick()
        rule.onNodeWithText("Dismiss").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, retries)
        assertEquals(1, dismisses)
    }

    @Test fun errorStateWithoutDetailHasNoDetailsButton() {
        rule.setContent {
            AppTheme(dark = false) { Surface(Modifier.fillMaxSize()) { ErrorState("Couldn't read this chat", "Try again.", onRetry = {}) } }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Details").assertDoesNotExist()
        rule.onNodeWithText("Retry").assertIsDisplayed()
    }

    @Test fun emptyStateOffersItsAction() {
        var tapped = 0
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    EmptyState("No recordings yet", "Tap to dictate, then it lands here.", action = {
                        androidx.compose.material3.Button(
                            onClick = { tapped++ },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Open chat") }
                    })
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Open chat").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, tapped)
    }

    @Test fun emptyStateWithoutActionRemainsUnchanged() {
        rule.setContent {
            AppTheme(dark = false) { Surface(Modifier.fillMaxSize()) { EmptyState("Nothing here yet", "Come back after your first sync.") } }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Nothing here yet").assertIsDisplayed()
        rule.onNodeWithText("Come back after your first sync.").assertIsDisplayed()
    }
}
