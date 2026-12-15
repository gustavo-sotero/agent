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
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.ReminderContract
import com.past9.phoneaos.ui.screens.TaskActions
import com.past9.phoneaos.ui.screens.TasksScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The reminder block has to say what will happen, and its controls have to write the task.
 *
 * "insistent" alone never told anyone how long it rings, how often or whether it breaks through Do Not Disturb.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ReminderContractTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)

    private fun show(task: TaskRow, actions: TaskActions) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        TasksScreen(listOf(GoalRow(id = 1, title = "Move house")), listOf(task), actions)
                    }
                }
            }
        }
    }

    @Test
    fun theBlockNamesTheRingLengthAndTheInterval() {
        val task = TaskRow(id = 1, title = "Dentist", owner = "user", reminder = ReminderEscalation.INSISTENT)
        show(task, TaskActions())
        rule.onNodeWithText("Dentist").performClick()
        // 3.5 s and the intensity's own repeat are both true and both said.
        rule.onAllNodesWithText(str(R.string.svc_reminder_rings, "3.5"), substring = true).onFirst().assertIsDisplayed()
        rule.onAllNodesWithText(str(R.string.svc_reminder_intensity_insistent), substring = true).onFirst().assertIsDisplayed()
    }

    @Test
    fun choosingARingSavesItOnTheTask() {
        var saved: TaskRow? = null
        val task = TaskRow(id = 2, title = "Dentist", owner = "user", dueAt = System.currentTimeMillis() + 3_600_000, reminder = ReminderEscalation.INSISTENT)
        show(task, TaskActions(onSave = { saved = it }))
        rule.onNodeWithText("Dentist").performClick()
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithTag("task-reminder-row").performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.svc_reminder_rings, "20")).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.chat_save)).performClick()
        assertEquals(20_000, saved?.reminderRingMs)
    }

    @Test
    fun theBreakThroughSwitchWritesUrgent() {
        var saved: TaskRow? = null
        val task = TaskRow(id = 3, title = "Dentist", owner = "user", dueAt = System.currentTimeMillis() + 3_600_000, reminder = ReminderEscalation.INSISTENT, urgent = false)
        show(task, TaskActions(onSave = { saved = it }))
        rule.onNodeWithText("Dentist").performClick()
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithTag("task-reminder-row").performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.svc_reminder_dnd_label_quiet)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.chat_save)).performClick()
        assertEquals(true, saved?.urgent)
        assertTrue("still the same reminder", saved?.reminder == ReminderEscalation.INSISTENT)
    }

    @Test
    fun aGentleReminderHasNoRingChoiceButSaysItsSound() {
        val task = TaskRow(id = 4, title = "Water plants", owner = "user", dueAt = System.currentTimeMillis() + 3_600_000, reminder = ReminderEscalation.GENTLE)
        show(task, TaskActions())
        rule.onNodeWithText("Water plants").performClick()
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithTag("task-reminder-row").performScrollTo().performClick()
        rule.onAllNodesWithText(str(R.string.svc_reminder_intensity_gentle), substring = true).onFirst().assertIsDisplayed()
        // Only an insistent reminder rings, so the ring chips are absent instead of lying.
        rule.onNodeWithText(str(R.string.svc_reminder_rings, "20")).assertDoesNotExist()
        // And it never claims a Do Not Disturb breakthrough.
        rule.onNodeWithText(str(R.string.svc_reminder_dnd)).assertDoesNotExist()
        rule.onAllNodesWithText(str(R.string.svc_reminder_non_insistent), substring = true).onFirst().performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aLegacyUrgentGentleReminderOnlyClaimsQuietHours() {
        val task = TaskRow(id = 5, title = "Water plants", owner = "user", dueAt = System.currentTimeMillis() + 3_600_000, reminder = ReminderEscalation.GENTLE, urgent = true)
        show(task, TaskActions())
        rule.onNodeWithText("Water plants").performClick()
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithTag("task-reminder-row").performScrollTo().performClick()
        rule.onAllNodesWithText(str(R.string.svc_reminder_quiet_only), substring = true).onFirst().performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.svc_reminder_dnd)).assertDoesNotExist()
    }

    @Test
    fun switchingAwayFromInsistentClearsUrgent() {
        var saved: TaskRow? = null
        val task = TaskRow(id = 6, title = "Dentist", owner = "user", dueAt = System.currentTimeMillis() + 3_600_000,
            reminder = ReminderEscalation.INSISTENT, urgent = true)
        show(task, TaskActions(onSave = { saved = it }))
        rule.onNodeWithText("Dentist").performClick()
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithTag("task-reminder-row").performScrollTo().performClick()
        rule.onAllNodesWithText(str(R.string.svc_reminder_intensity_gentle)).onFirst().performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.chat_save)).performClick()
        assertEquals(false, saved?.urgent)
        assertEquals(ReminderEscalation.GENTLE, saved?.reminder)
    }

    @Test
    fun secondsAreFormattedForTheLocale() {
        assertEquals("3.5", ReminderContract.secondsLabel(3_500))
        assertEquals("20", ReminderContract.secondsLabel(20_000))
        assertEquals("60", ReminderContract.secondsLabel(60_000))
    }
}

