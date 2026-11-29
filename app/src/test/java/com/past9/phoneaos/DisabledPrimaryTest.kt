package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.RoutineEditor
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A primary button that cannot be pressed always says why, in the same sheet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class DisabledPrimaryTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    @Test
    fun disabledPrimaryAlwaysShowsWhy() {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        // A new routine with neither a name nor a prompt: the start button is disabled, and the sheet
                        // says which fields are missing instead of leaving a dead button with no explanation.
                        RoutineEditor(TriggerRow(name = "", kind = "daily", spec = "", prompt = ""), {}, {}, null, null)
                    }
                }
            }
        }
        rule.onNodeWithText(str(R.string.routines_need_fields)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.routines_start)).assertIsNotEnabled()
    }

    @Test
    fun aFilledRoutineHasNoReasonLine() {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        RoutineEditor(
                            TriggerRow(name = "Morning brief", kind = "daily", spec = "07:00", prompt = "Brief me on today."),
                            {}, {}, null, null,
                        )
                    }
                }
            }
        }
        rule.onNodeWithText(str(R.string.routines_need_fields)).assertDoesNotExist()
    }
}
