package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.past9.phoneaos.data.DraftStore
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.TaskDraft
import com.past9.phoneaos.ui.screens.AddTaskSheet
import com.past9.phoneaos.ui.screens.TaskActions
import com.past9.phoneaos.ui.screens.TaskSheet
import com.past9.phoneaos.ui.theme.AppTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The completed editor: priority, schedule and repeat sit in "Mais opções", and a closed sheet keeps its words. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class TaskEditorTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)

    @Before fun setUp() {
        DraftStore.openAt(File(RuntimeEnvironment.getApplication().cacheDir, "task-editor-drafts-${System.nanoTime()}"))
    }

    private fun content(block: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { block() }
                }
            }
        }
    }

    private val task = TaskRow(id = 12, title = "Take the pills", owner = "user")

    @Test
    fun everyPreviousFieldIsStillInTheEditor() {
        content { TaskSheet(task, TaskActions()) {} }
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithText(str(R.string.tasks_more_options)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.tasks_estimate)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.tasks_difficulty), ignoreCase = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.tasks_priority), ignoreCase = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.tasks_repeat), ignoreCase = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aRepeatChipWithoutADateKeepsSaveOffAndSaysWhy() {
        content { AddTaskSheet({}, {}) { _ -> } }
        rule.onAllNodes(hasSetTextAction())[0].performTextInput("Water the plants")
        rule.onNodeWithText(str(R.string.tasks_more_options)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.tasks_repeat_daily)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.tasks_repeat_needs_date)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.tasks_add_to_list)).assertIsNotEnabled()
    }

    @Test
    fun aClosedSheetReopensOnWhatWasTyped() {
        DraftStore.cell("task-draft:12").value = TaskDraft(title = "Take the blue pills", priority = "high").toJson()
        content { TaskSheet(task, TaskActions()) {} }
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithText("Take the blue pills").assertIsDisplayed()
    }
}
