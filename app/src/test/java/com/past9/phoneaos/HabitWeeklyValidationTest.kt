package com.past9.phoneaos

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.HabitEditor
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A weekly habit saved with no day never fires: `HabitPlan.applies` finds no day it belongs to, so the row exists and
 * stays silent forever. The sheet now refuses that save and says why under the chips (audit C.12, plan step 27).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class HabitWeeklyValidationTest {
    @get:Rule val rule = createComposeRule()

    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun text(id: Int) = ctx.getString(id)

    @Test fun aWeeklyHabitWithNoDayCannotBeSavedAndSaysWhy() {
        var saved = 0
        rule.setContent {
            CompositionLocalProvider(LocalSheetPreview provides true) {
                HabitEditor(existing = null, onSave = { saved++ }, onDismiss = {})
            }
        }
        rule.waitForIdle()
        // The title is the first text field in the sheet, above the schedule fields; the sheet needs one to enable Save.
        rule.onAllNodes(hasSetTextAction())[0].performTextInput("Walk")
        rule.onNodeWithText(text(R.string.habits_freq_weekly)).performClick()
        rule.waitForIdle()

        rule.onNodeWithText(text(R.string.habits_pick_day)).assertExists()
        rule.onNodeWithText(text(R.string.settings_save)).assertIsNotEnabled()
        rule.onNodeWithText(text(R.string.settings_save)).performClick()
        rule.waitForIdle()
        assertEquals("nothing is saved while a weekly habit has no day", 0, saved)
    }

    @Test fun aWeeklyHabitWithADaySaves() {
        var saved = 0
        rule.setContent {
            CompositionLocalProvider(LocalSheetPreview provides true) {
                HabitEditor(existing = null, onSave = { saved++ }, onDismiss = {})
            }
        }
        rule.waitForIdle()
        rule.onAllNodes(hasSetTextAction())[0].performTextInput("Walk")
        rule.onNodeWithText(text(R.string.habits_freq_weekly)).performClick()
        rule.waitForIdle()
        val wed = java.time.LocalDate.now().with(java.time.DayOfWeek.WEDNESDAY)
        val label = com.past9.phoneaos.system.DateText.weekdayNarrow(
            ctx,
            wed.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
        )
        // Narrow weekday names repeat (T is Tuesday and Thursday), so the first chip carrying the letter is enough.
        rule.onAllNodesWithText(label)[0].performClick()
        rule.waitForIdle()

        rule.onNodeWithText(text(R.string.settings_save)).assertIsEnabled()
        rule.onNodeWithText(text(R.string.settings_save)).performClick()
        rule.waitForIdle()
        assertEquals("a weekly habit with a day is saved", 1, saved)
    }
}
