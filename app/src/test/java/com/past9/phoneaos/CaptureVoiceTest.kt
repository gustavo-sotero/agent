package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.AddTaskSheet
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The capture sheet dictates its own title, on the phone, with no model in the way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CaptureVoiceTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private fun show(onAdd: (TaskRow) -> Unit = {}) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        AddTaskSheet(
                            onDismiss = {},
                            onAsk = {},
                            onDictate = { receive -> receive("water the plants") },
                            onAdd = onAdd,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun theMicWritesWhatWasSaidIntoTheTitle() {
        var added: TaskRow? = null
        show { added = it }

        rule.onNodeWithText(str(R.string.tasks_add_to_list)).assertIsNotEnabled()
        rule.onNodeWithContentDescription(str(R.string.capture_dictate)).performClick()

        rule.onNodeWithText("water the plants").assertIsDisplayed()
        rule.onNodeWithText(str(R.string.tasks_add_to_list)).assertIsEnabled().performClick()

        assertEquals("water the plants", added?.title)
        assertEquals("user", added?.owner)
        assertEquals("todo", added?.status)
    }

    @Test
    fun withoutADictateActionThereIsNoMic() {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        AddTaskSheet(onDismiss = {}, onAsk = {}, onAdd = {})
                    }
                }
            }
        }

        rule.onAllNodesWithContentDescription(str(R.string.capture_dictate)).assertCountEquals(0)
    }
}
