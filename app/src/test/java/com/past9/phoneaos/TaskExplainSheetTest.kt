package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.TaskActions
import com.past9.phoneaos.ui.screens.TaskSheet
import com.past9.phoneaos.ui.theme.AppTheme
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Explain opens from the sheet and words the row's own fields. It has no callback and no DAO, so the only way it
 * could write is by being handed one — the domain function it renders is the pure `explain` covered by TaskExplainTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class TaskExplainSheetTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)

    private fun open(task: TaskRow) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        TaskSheet(task, TaskActions()) {}
                    }
                }
            }
        }
        rule.onAllNodesWithText(str(R.string.tasks_explain)).onFirst().performClick()
    }

    @Test
    fun aRoutineTaskSaysItCameFromARoutine() {
        val due = LocalDateTime.now().plusDays(1).withHour(9).withMinute(0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        open(TaskRow(id = 3, title = "Water the plants", owner = "user", dueAt = due, repeatRule = "daily", source = "routine"))
        rule.onNodeWithText(str(R.string.tasks_explain_source_routine), substring = true).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.tasks_repeat_daily), substring = true).assertIsDisplayed()
    }

    @Test
    fun aRowWithoutAnOriginSaysSoInsteadOfGuessing() {
        open(TaskRow(id = 4, title = "Buy stamps", owner = "user"))
        rule.onNodeWithText(str(R.string.tasks_explain_origin_unknown)).assertIsDisplayed()
    }

    @Test
    fun theSheetOnlyOffersClose() {
        open(TaskRow(id = 5, title = "Buy stamps", owner = "user"))
        rule.onNodeWithText(str(R.string.ui_close)).assertIsDisplayed()
        // Nothing that writes: no Save, no Add, no Delete anywhere on the sheet.
        assertTrue(rule.onAllNodesWithText(str(R.string.chat_save)).fetchSemanticsNodes().isEmpty())
        // The task sheet underneath still owns its Delete; the explain sheet adds none of its own.
        assertEquals(1, rule.onAllNodesWithText(str(R.string.routines_delete)).fetchSemanticsNodes().size)
    }
}
