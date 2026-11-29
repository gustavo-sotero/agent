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
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.RoutineEditor
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * B1: creating a routine offers the same reminder the task sheet does. This pins the row, the insistent contract
 * (rings, Adjust, preview) and that what the sheet shows is what it saves.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1600dp-xxhdpi")
class RoutineReminderTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)

    private fun editor(r: TriggerRow, onSave: (TriggerRow) -> Unit = {}) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        RoutineEditor(r, {}, onSave, null, null)
                    }
                }
            }
        }
    }

    @Test
    fun aNewRoutineStartsWithAPlainNotification() {
        editor(TriggerRow(name = "Morning brief", kind = "daily", spec = "07:00", prompt = "Brief me on today."))
        rule.onNodeWithTag("routine-reminder-row").assertIsDisplayed()
        rule.onNodeWithText(str(R.string.tasks_reminder_none)).assertIsDisplayed()
    }

    @Test
    fun anExistingReminderIsShownWhenTheRoutineReopens() {
        editor(
            TriggerRow(id = 5, name = "Bank watch", kind = "email", spec = "from:bank@x.com", prompt = "Tell me what changed.",
                reminder = ReminderEscalation.INSISTENT),
        )
        rule.onAllNodesWithText(str(R.string.svc_reminder_intensity_insistent), substring = true).onFirst().assertIsDisplayed()
    }

    @Test
    fun insistingShowsTheRingAdjustAndPreview() {
        editor(TriggerRow(id = 3, name = "Morning brief", kind = "daily", spec = "07:00", prompt = "Brief me on today."))
        rule.onNodeWithTag("routine-reminder-row").performClick()
        rule.onAllNodesWithText(str(R.string.svc_reminder_intensity_insistent)).onFirst().performClick()
        // The line is built from the values the run will use, not from the chip's label.
        rule.onAllNodesWithText(str(R.string.svc_reminder_rings, "3.5"), substring = true).onFirst().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.tasks_reminder_adjust)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.voice_hear)).assertIsDisplayed()
    }

    @Test
    fun theChosenReminderIsWhatTheSheetSaves() {
        var saved: TriggerRow? = null
        editor(
            TriggerRow(id = 4, name = "Morning brief", kind = "daily", spec = "07:00", prompt = "Brief me on today."),
        ) { saved = it }
        rule.onNodeWithTag("routine-reminder-row").performClick()
        rule.onAllNodesWithText(str(R.string.svc_reminder_intensity_insistent)).onFirst().performClick()
        rule.onNodeWithText(str(R.string.routines_save)).performClick()
        assertEquals(ReminderEscalation.INSISTENT, saved?.reminder)
        assertEquals(3_500, saved?.reminderRingMs)
    }
}
