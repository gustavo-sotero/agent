package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureRoboImage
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Wake word, light and dark: the three levels with their lines, a model that failed, and the forget confirmation. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WakeWordShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()

    private val settings = WakeWordSettings(enabled = true, sensitivity = Sensitivity.MEDIUM,
        learned = listOf(listOf("hey", "a", "gent")), learnedFor = WakeWordSettings.key("Hey Agent"))

    private fun shot(name: String, live: WakeLive, after: (() -> Unit)? = null) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        WakeWordSheetContent(WakeWordView(settings = settings, live = live), WakeWordActions(), onDismiss = {})
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(1500)
        after?.invoke()
        rule.mainClock.advanceTimeBy(600)
        rule.onRoot().captureRoboImage(File("build/design/wake-word-$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun listening() = shot("listening", WakeLive(WakeState.Listening))

    @Test fun modelFailed() = shot("model-failed", WakeLive(WakeState.Paused(WakePause.ENGINE)))

    @Test fun forgetConfirmation() {
        // The confirmation replaces the sheet: click first (with the clock running), then freeze and photograph it.
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        WakeWordSheetContent(WakeWordView(settings = settings, live = WakeLive(WakeState.Listening)), WakeWordActions(), onDismiss = {})
                    }
                }
            }
        }
        rule.waitForIdle()
        val text = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getString(R.string.wake_forget)
        rule.onNodeWithText(text).performScrollTo().performClick()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(600)
        rule.onRoot().captureRoboImage(File("build/design/wake-word-forget-confirm-${if (dark) "dark" else "light"}.png").path)
    }
}
