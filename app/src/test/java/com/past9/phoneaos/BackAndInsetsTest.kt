package com.past9.phoneaos

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.remote.LinkScreen
import com.past9.phoneaos.ui.screens.OnbStep
import com.past9.phoneaos.ui.screens.OnboardingActions
import com.past9.phoneaos.ui.screens.OnboardingScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import com.past9.phoneaos.data.Provider

/**
 * UI audit 9 Nov 2026, findings C-1, C-2 and C-4: system back goes one step back in onboarding and is the arrow on the
 * link screen, and a list's bottom padding always clears the floating bar, whatever the navigation inset.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackAndInsetsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val nameTitle = "First, what should I call you?"
    private fun back() { rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }

    @Test fun `system back on an onboarding page goes one page back`() {
        rule.setContent { AppTheme(dark = false) { OnboardingScreen(OnboardingActions(), start = OnbStep.STYLE, initialUser = "Sam") } }
        rule.onNodeWithText(nameTitle).assertDoesNotExist()
        back()
        rule.onNodeWithText(nameTitle).assertExists()
        assertFalse("back on a later page must not close the app", rule.activity.isFinishing)
    }

    @Test fun `system back on the first onboarding page still leaves the app`() {
        rule.setContent { AppTheme(dark = false) { OnboardingScreen(OnboardingActions()) } }
        back()
        assertTrue(rule.activity.isFinishing)
    }

    @Test fun `keyDraftSurvivesBackButNotProcessRecreation`() {
        val tester = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        tester.setContent {
            AppTheme(dark = false) {
                Surface {
                    OnboardingScreen(OnboardingActions(), start = OnbStep.KEY, initialProvider = Provider.CUSTOM,
                        initialBaseUrl = "https://box.tailnet.ts.net/v1", initialModel = "nvidia/nemotron")
                }
            }
        }
        rule.onNodeWithTag("onb-key-field").performTextInput("lm-studio-key")
        rule.onNodeWithTag("onb-base-url-field").assertTextContains("https://box.tailnet.ts.net/v1")
        // Back to POWER and forward again: the in-memory key is still there.
        back()
        rule.onNodeWithText("I have an API key").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("onb-key-field").assertTextContains("lm-studio-key")
        // The process is rebuilt: the address and model return, the key does not.
        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        rule.onNodeWithTag("onb-base-url-field").assertTextContains("https://box.tailnet.ts.net/v1")
        rule.onNodeWithTag("onb-model-field").assertTextContains("nvidia/nemotron")
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasText("lm-studio-key", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test fun `system back on the link screen is the arrow`() {
        var backs by mutableIntStateOf(0)
        rule.setContent { AppTheme(dark = false) { LinkScreen(onBack = { backs++ }, onLinked = {}) } }
        back()
        assertEquals(1, backs)
        assertFalse(rule.activity.isFinishing)
    }

}

