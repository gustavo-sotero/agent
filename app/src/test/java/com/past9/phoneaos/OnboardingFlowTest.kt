package com.past9.phoneaos

import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.agent.KeyCheckResult
import com.past9.phoneaos.agent.ModelInfo
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.ProviderConfig
import com.past9.phoneaos.runtime.PowerSetup
import com.past9.phoneaos.ui.screens.KeyStep
import com.past9.phoneaos.ui.screens.OnbStep
import com.past9.phoneaos.ui.screens.OnboardingActions
import com.past9.phoneaos.ui.screens.OnboardingScreen
import com.past9.phoneaos.ui.screens.ProviderDraft
import com.past9.phoneaos.ui.screens.ProviderFormSaveable
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Setup is skippable without a fake power source, the draft commits only the model it showed, and the model list's
 * empty and failed states each have their own way forward.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class OnboardingFlowTest {
    @get:Rule val rule = createComposeRule()

    private fun draft(provider: Provider = Provider.OPENAI, key: String = "12345678901", baseUrl: String = "", model: String = "") =
        ProviderDraft(mutableStateOf(ProviderFormSaveable(provider, baseUrl, model, false))).also { it.apiKey = key }

    private fun showKey(d: ProviderDraft, actions: OnboardingActions, next: () -> Unit = {}) {
        rule.setContent { AppTheme(dark = false) { Surface { KeyStep(d, actions, next) } } }
        rule.waitForIdle()
    }

    @Test fun configureLaterFinishesWithoutChoosingFakePower() {
        val calls = mutableListOf<String>()
        val actions = OnboardingActions(configureLater = { calls += "configure" })
        rule.setContent { AppTheme(dark = false) { OnboardingScreen(actions, start = OnbStep.POWER) } }
        rule.onNodeWithTag("onb-configure-later").performClick()
        rule.waitForIdle()
        assertEquals(listOf("configure"), calls)
    }

    @Test fun emptyModelsShowAndCommitTheTestedDefault() {
        val committed = mutableListOf<Pair<ProviderConfig, String>>()
        val cfg = ProviderConfig(Provider.OPENAI, "12345678901")
        val actions = OnboardingActions(
            checkKey = { KeyCheckResult.Success("gpt-5") },
            listModels = { emptyList() },
            commitProvider = { c, m -> committed += c to m },
        )
        showKey(draft(), actions)
        rule.onNodeWithTag("onb-key-check").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("onb-models-empty").assertExists()
        rule.onNodeWithText("gpt-5").assertExists()
        rule.onNodeWithTag("onb-key-continue").performClick()
        rule.waitForIdle()
        assertEquals(listOf(cfg to "gpt-5"), committed)
    }

    @Test fun failedModelsCanUseTheTestedDefault() {
        val committed = mutableListOf<Pair<ProviderConfig, String>>()
        val cfg = ProviderConfig(Provider.OPENAI, "12345678901")
        val actions = OnboardingActions(
            checkKey = { KeyCheckResult.Success("gpt-5") },
            listModels = { throw java.io.IOException("offline") },
            commitProvider = { c, m -> committed += c to m },
        )
        showKey(draft(), actions)
        rule.onNodeWithTag("onb-key-check").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("onb-models-error").assertExists()
        // A failed list does not silently commit the tested model: the user chooses it first.
        rule.onNodeWithTag("onb-key-continue").assertIsNotEnabled()
        rule.onNodeWithTag("onb-use-tested-default").performClick()
        rule.onNodeWithTag("onb-key-continue").assertIsEnabled()
        rule.onNodeWithTag("onb-key-continue").performClick()
        rule.waitForIdle()
        assertEquals(listOf(cfg to "gpt-5"), committed)
    }

    @Test fun pickingAModelNeverWritesAnything() {
        val committed = mutableListOf<String>()
        val actions = OnboardingActions(
            checkKey = { KeyCheckResult.Success("gpt-big") },
            listModels = { listOf(ModelInfo("gpt-big", "GPT Big", true, "2026-09-01"), ModelInfo("gpt-small", "GPT Small", true, "2026-08-01")) },
            commitProvider = { _, m -> committed += m },
        )
        showKey(draft(), actions)
        rule.onNodeWithTag("onb-key-check").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("onb-models-loaded").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("GPT Small").performClick()
        rule.waitForIdle()
        assertTrue("the picker only changes the selection", committed.isEmpty())
        rule.onNodeWithTag("onb-key-continue").performClick()
        rule.waitForIdle()
        assertEquals(listOf("gpt-small"), committed)
    }

    @Test fun blankNameLeavesContinueEnabled() {
        rule.setContent { AppTheme(dark = false) { OnboardingScreen(OnboardingActions(), start = OnbStep.NAME) } }
        rule.onNodeWithText("Continue").assertIsEnabled()
    }

    @Test fun notificationDenialIsNonblockingAndOffersSettings() {
        var settingsOpened = 0
        rule.setContent {
            AppTheme(dark = false) {
                OnboardingScreen(OnboardingActions(openNotificationSettings = { settingsOpened++ }), start = OnbStep.READY, notificationResult = false)
            }
        }
        rule.onNodeWithText("Notifications are off. You can continue and turn them on later in Settings.").assertExists()
        rule.onNodeWithText("Continue").assertExists()
        rule.onNodeWithText("Notifications").performClick()
        assertEquals(1, settingsOpened)
    }

    @Test fun powerSetupKeepsOnlyALiveSource() {
        assertEquals(PowerMode.NONE, PowerSetup.keepMode(PowerMode.SUBSCRIPTION, false, false, false))
        assertEquals(PowerMode.NONE, PowerSetup.keepMode(PowerMode.API_KEY, false, false, false))
        assertEquals(PowerMode.API_KEY, PowerSetup.keepMode(PowerMode.API_KEY, true, false, false))
        assertEquals(PowerMode.SUBSCRIPTION, PowerSetup.keepMode(PowerMode.SUBSCRIPTION, false, true, false))
        assertTrue(PowerSetup.ready(PowerMode.NONE, false, false, linked = true))
        assertFalse(PowerSetup.ready(PowerMode.NONE, false, false, linked = false))
        assertNull(PowerSetup.keepMode(PowerMode.NONE, true, true, false).takeIf { it != PowerMode.NONE })
    }
}
