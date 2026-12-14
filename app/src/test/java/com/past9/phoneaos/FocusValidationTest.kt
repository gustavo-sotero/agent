package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.past9.phoneaos.ui.screens.FocusActionsUi
import com.past9.phoneaos.ui.screens.FocusScreen
import com.past9.phoneaos.ui.screens.FocusUi
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Step 27 (audit C.12): a custom block size says why it cannot start, right where the number is typed, instead of
 * leaving Start disabled in silence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class FocusValidationTest {
    @get:Rule val rule = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()

    private fun show() {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    FocusScreen(
                        FocusUi(null, emptyList()),
                        FocusActionsUi(
                            onBack = {}, onStart = { _, _ -> }, onPause = {}, onResume = {}, onExtend = {}, onStop = { _, _ -> },
                        ),
                    )
                }
            }
        }
    }

    /** The start card has the label field first and the custom minutes field second, and the second exists only on custom. */
    private fun customField() = rule.onAllNodes(hasSetTextAction())[1]

    @Test fun aSizeBelowTheRangeSaysTheRangeAndCannotStart() {
        show()
        rule.onNodeWithText(app.getString(R.string.focus_custom)).performClick()
        customField().performTextInput("3")
        rule.onNodeWithText(app.getString(R.string.focus_minutes_range)).assertExists()
        rule.onNodeWithText(app.getString(R.string.focus_minutes_hint)).assertDoesNotExist()
        rule.onNodeWithText(app.getString(R.string.focus_start)).assertIsNotEnabled()
    }

    /** The plan's range is 5 to 120 inclusive: the ends must start, and one minute past either must not. */
    @Test fun theRangeEndsAreInclusive() {
        show()
        rule.onNodeWithText(app.getString(R.string.focus_custom)).performClick()
        listOf("5", "120").forEach { size ->
            customField().performTextClearance()
            customField().performTextInput(size)
            rule.onNodeWithText(app.getString(R.string.focus_start)).assertIsEnabled()
        }
        listOf("4", "121").forEach { size ->
            customField().performTextClearance()
            customField().performTextInput(size)
            rule.onNodeWithText(app.getString(R.string.focus_start)).assertIsNotEnabled()
        }
    }

    @Test fun aSizeInsideTheRangeStarts() {
        show()
        rule.onNodeWithText(app.getString(R.string.focus_custom)).performClick()
        customField().performTextInput("25")
        rule.onNodeWithText(app.getString(R.string.focus_minutes_hint)).assertExists()
        rule.onNodeWithText(app.getString(R.string.focus_minutes_range)).assertDoesNotExist()
        rule.onNodeWithText(app.getString(R.string.focus_start)).assertIsEnabled()
    }
}
