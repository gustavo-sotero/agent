package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ReliabilitySheet
import com.past9.phoneaos.ui.screens.TaskActions
import com.past9.phoneaos.ui.screens.TaskSheet
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A5: a preview must ring what the person configured, never a hardcoded worst case.
 *
 * The reliability test and the task sheet's "hear it" both build a throwaway row from the values that will
 * really play, so these tests save a reminder whose every field differs from the defaults and read the row
 * the preview actually scheduled.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ReminderPreviewTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int) = ctx.getString(id)

    private fun configuredRow(): TaskRow = TaskRow(
        title = "Call the bank",
        owner = "user",
        dueAt = System.currentTimeMillis() + 7_200_000,
        reminder = ReminderEscalation.INSISTENT,
        reminderSound = ReminderEscalation.SOUND_SOFT,
        reminderMaxTries = 3,
        reminderRepeatMin = 5,
        reminderRingMs = 20_000,
        urgent = true,
    )

    private fun show(content: @Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize()) { content() }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun insert(row: TaskRow): Long = runBlocking { App.graph(ctx).db.tasks().insertTask(row) }
    private fun rows(): List<TaskRow> = runBlocking { App.graph(ctx).db.tasks().allTasks() }
    private fun previewedRow(): TaskRow? = rows().firstOrNull { it.title == s(R.string.rel_test_task) }

    /** The reliability sheet probes permissions off-main, so its body follows a loading state. */
    private fun awaitText(id: Int) {
        rule.waitUntil(10_000) { rule.onAllNodesWithText(s(id)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun reliabilityTestUsesPersistedReminderSettings() {
        insert(configuredRow())
        show { ReliabilitySheet {} }
        awaitText(R.string.rel_test_reminder)
        rule.onNodeWithText(s(R.string.rel_test_reminder)).performScrollTo().performClick()
        rule.waitUntil(10_000) { previewedRow() != null }
        val made = previewedRow()!!
        assertEquals(ReminderEscalation.INSISTENT, made.reminder)
        assertEquals(ReminderEscalation.SOUND_SOFT, made.reminderSound)
        assertEquals(3, made.reminderMaxTries)
        assertEquals(5, made.reminderRepeatMin)
        assertEquals(20_000, made.reminderRingMs)
        assertTrue("the preview must keep the saved DND exception", made.urgent)
    }

    @Test fun taskSheetPreviewUsesPersistedSettings() {
        val id = insert(configuredRow())
        val saved = rows().first { it.id == id }
        show { TaskSheet(saved, TaskActions()) {} }
        rule.onNodeWithText(s(R.string.voice_hear)).performScrollTo().performClick()
        rule.waitUntil(10_000) { previewedRow() != null }
        val made = previewedRow()!!
        assertEquals(saved.reminder, made.reminder)
        assertEquals(saved.reminderSound, made.reminderSound)
        assertEquals(saved.reminderMaxTries, made.reminderMaxTries)
        assertEquals(saved.reminderRepeatMin, made.reminderRepeatMin)
        assertEquals(saved.reminderRingMs, made.reminderRingMs)
        assertEquals(saved.urgent, made.urgent)
    }
}
