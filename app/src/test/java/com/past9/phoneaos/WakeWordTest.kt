package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.WakeWordActions
import com.past9.phoneaos.ui.screens.WakeWordSheetContent
import com.past9.phoneaos.ui.screens.WakeWordView
import com.past9.phoneaos.ui.theme.AppTheme
import com.past9.phoneaos.wakeword.Sensitivity
import com.past9.phoneaos.wakeword.WakeLive
import com.past9.phoneaos.wakeword.WakePause
import com.past9.phoneaos.wakeword.WakeState
import com.past9.phoneaos.wakeword.WakeWordSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings > Wake word: the levels explained, forgetting confirmed, and a failed model retried without losing the phrase. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WakeWordTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg a: Any) = ctx.getString(id, *a)

    private var forgotten = 0
    private var retried = 0
    private var sensitivity: Sensitivity? = null

    private fun show(view: WakeWordView) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        WakeWordSheetContent(view, WakeWordActions(onForget = { forgotten++ }, onRetry = { retried++ },
                            onSensitivity = { sensitivity = it }), onDismiss = {})
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun taught(sensitivity: Sensitivity = Sensitivity.MEDIUM) = WakeWordSettings(
        enabled = true, sensitivity = sensitivity, learned = listOf(listOf("hey", "a", "gent")), learnedFor = WakeWordSettings.key("Hey Agent"))

    @Test fun forgetRequiresConfirmation() {
        show(WakeWordView(settings = taught(), live = WakeLive(WakeState.Listening)))
        rule.onNodeWithText(s(R.string.wake_forget)).performScrollTo().performClick()
        rule.onNodeWithText(s(R.string.wake_forget_confirm_title)).assertExists()
        assertEquals("nothing is forgotten until the person confirms", 0, forgotten)
        rule.onNodeWithText(s(R.string.wake_forget)).performClick()
        assertEquals(1, forgotten)
    }

    @Test fun failedModelLoadOffersRetry() {
        val settings = taught()
        show(WakeWordView(settings = settings, live = WakeLive(WakeState.Paused(WakePause.ENGINE))))
        rule.onNodeWithText(s(R.string.wake_model_failed)).assertExists()
        rule.onNodeWithText(s(R.string.wake_retry)).performClick()
        assertEquals(1, retried)
        assertEquals("a retry keeps the phrase and sensitivity as they were", settings, taught())
    }

    @Test fun everySensitivityLevelExplainsWhatItDoes() {
        show(WakeWordView(settings = taught(), live = WakeLive(WakeState.Listening)))
        for (id in listOf(R.string.wake_sensitivity_strict_line, R.string.wake_sensitivity_balanced_line, R.string.wake_sensitivity_easy_line)) {
            rule.onNodeWithText(s(id)).performScrollTo().assertExists()
        }
    }

    @Test fun choosingALevelReportsThatLevel() {
        show(WakeWordView(settings = taught(), live = WakeLive(WakeState.Listening)))
        rule.onNodeWithText(s(R.string.wake_sensitivity_easy)).performScrollTo().performClick()
        assertEquals(Sensitivity.HIGH, sensitivity)
    }
}
