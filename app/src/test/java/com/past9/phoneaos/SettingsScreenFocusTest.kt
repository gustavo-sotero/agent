package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.SettingsSectionId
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

/** A section asked for by open_settings or a launch extra is scrolled to by its header, once, then the request clears. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SettingsScreenFocusTest {
    @get:Rule val rule = createComposeRule()

    private fun show(focus: SettingsSectionId?, handled: () -> Unit = {}): () -> Int {
        var calls = 0
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        SettingsScreen(
                            AgentSettings(onboarded = true, agentName = "Nova"), RuntimeInfo(false, 0, false, ""), "1.0",
                            SettingsActions(), focusSection = focus,
                            onFocusHandled = { calls++; handled() },
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        return { calls }
    }

    @Test fun theRequestedSectionHeaderIsShownAndHandledOnce() {
        val calls = show(SettingsSectionId.DATA)
        rule.onNodeWithTag("settings-section-DATA", useUnmergedTree = true).assertIsDisplayed()
        assertEquals("the request must be consumed after scrolling", 1, calls())
    }

    @Test fun aSectionTheCurrentModeHidesIsNotScrolledButIsHandled() {
        val calls = show(SettingsSectionId.ROUTING)
        rule.onNodeWithTag("settings-section-YOU", useUnmergedTree = true).assertIsDisplayed()
        assertEquals("the request is consumed even when the section is hidden", 1, calls())
    }

    @Test fun noRequestMeansNoScrollAndNoCallback() {
        val calls = show(null)
        rule.onNodeWithTag("settings-section-YOU", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, calls())
    }
}
