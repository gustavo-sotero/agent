package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.RuntimeInfo
import com.past9.phoneaos.ui.screens.SettingsActions
import com.past9.phoneaos.ui.screens.SettingsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Runtime deletion: never on the tap, the exact effect is disclosed, and a failure keeps the sheet to retry. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SettingsDestructiveTest {
    @get:Rule val compose = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    private fun show(deletes: () -> Boolean) {
        compose.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize()) {
                        SettingsScreen(
                            s = AgentSettings(onboarded = true),
                            runtime = RuntimeInfo(available = true, installedBytes = 412_000_000, signedIn = true, note = "412 MB"),
                            version = "1.0",
                            actions = SettingsActions(onDeleteRuntime = { deletes() }),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun row() = compose.onAllNodesWithText(s(R.string.settings_delete_runtime)).onFirst()

    @Test fun runtimeDeleteWaitsForConfirmationAndDisclosesSignOut() {
        var deletes = 0
        show { deletes++; true }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(s(R.string.settings_delete_runtime)))
        row().performClick()
        compose.waitForIdle()
        assertEquals("the tap alone must not delete anything", 0, deletes)
        compose.onAllNodesWithText(s(R.string.settings_delete_runtime_confirm_line)).onFirst().assertExists()
        compose.onAllNodesWithText(s(R.string.onb_not_now)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals(0, deletes)

        row().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(s(R.string.settings_delete_runtime)).onLast().performClick()
        compose.waitForIdle()
        assertEquals(1, deletes)
    }

    @Test fun runtimeDeleteDismissDoesNotExecute() {
        var deletes = 0
        show { deletes++; true }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(s(R.string.settings_delete_runtime)))
        row().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(s(R.string.onb_not_now)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals(0, deletes)
    }

    @Test fun runtimeDeleteFailureKeepsConfirmationAndOffersRetry() {
        var deletes = 0
        show { deletes++; deletes > 1 }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(s(R.string.settings_delete_runtime)))
        row().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(s(R.string.settings_delete_runtime)).onLast().performClick()
        compose.waitForIdle()
        assertEquals(1, deletes)
        compose.onAllNodesWithText(s(R.string.settings_delete_runtime_failed)).onFirst().assertExists()
        // The sheet is still there: a second confirmation retries and succeeds.
        compose.onAllNodesWithText(s(R.string.settings_delete_runtime)).onLast().performClick()
        compose.waitForIdle()
        assertEquals(2, deletes)
    }
}
