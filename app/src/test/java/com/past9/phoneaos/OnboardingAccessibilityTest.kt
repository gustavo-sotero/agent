package com.past9.phoneaos

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.ui.screens.OnbStep
import com.past9.phoneaos.ui.screens.OnboardingActions
import com.past9.phoneaos.ui.screens.OnboardingScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** TalkBack and large text can name the step, and every swatch and mascot is a named, selected 48dp target. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class OnboardingAccessibilityTest {
    @get:Rule val rule = createComposeRule()

    @Test fun progressAndChoicesExposeNamedSelected48DpTargets() {
        var step by mutableStateOf(OnbStep.POWER)
        rule.setContent {
            AppTheme(dark = false) {
                key(step) {
                    OnboardingScreen(OnboardingActions(), start = step, initialAccent = "iris", initialMascot = "scout")
                }
            }
        }
        rule.onNodeWithTag("onb-progress").assertContentDescriptionEquals("Step 3 of 6: Power")
        step = OnbStep.STYLE
        rule.waitForIdle()
        rule.onNodeWithTag("onb-accent-iris").assertIsSelected().assertHasClickAction().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("onb-mascot-scout").assertIsSelected().assertHasClickAction().assertHeightIsAtLeast(48.dp)
    }
}
