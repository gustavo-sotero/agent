package com.past9.phoneaos

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.plan.PlanPreview
import com.past9.phoneaos.ui.cards.PlanSheet
import com.past9.phoneaos.ui.cards.PlanSheetState
import com.past9.phoneaos.ui.theme.AppTheme
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * D2: "Plan my day" is a state machine. A failure is never a blank sheet, it retries, a calendar that
 * was not read is said out loud, an empty day has no Apply, and a linked computer turns planning off
 * with its reason instead of writing a plan it cannot see.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlanFlowTest {
    @get:Rule val rule = createComposeRule()

    private val empty = PlanPreview(
        date = "2026-11-24",
        blocks = emptyList(),
        notFit = emptyList(),
        workStart = LocalTime.of(9, 0),
        workEnd = LocalTime.of(18, 0),
        bufferMin = 10,
        calendarRead = false,
    )

    private fun show(content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.setContent { AppTheme { content() } }
    }

    @Test
    fun openPlanFailureShowsRetry() {
        var retried = 0
        var withoutCalendar = 0
        show {
            PlanSheet(
                state = PlanSheetState.Failed("The planner did not answer."),
                onRetry = { retried++ },
                onWithoutCalendar = { withoutCalendar++ },
                onApply = {},
                onDismiss = {},
            )
        }
        rule.onNodeWithText("The plan could not be made.").assertIsDisplayed()
        rule.onNodeWithText("The planner did not answer.").assertIsDisplayed()
        rule.onNodeWithText("Try again").performClick()
        assertEquals(1, retried)
        rule.onNodeWithText("Plan without the calendar").performClick()
        assertEquals(1, withoutCalendar)
    }

    @Test
    fun loadingIsNeverABlankSheet() {
        show { PlanSheet(PlanSheetState.Loading, {}, {}, {}, {}) }
        rule.onNodeWithText("Working out the day…").assertIsDisplayed()
    }

    @Test
    fun anEmptyDayHasNoApply() {
        show { PlanSheet(PlanSheetState.Ready(empty), {}, {}, {}, {}) }
        rule.onNodeWithText("Nothing to plan for this day: there is no open step with room, or nothing to place.").assertIsDisplayed()
        rule.onNodeWithText("Apply").assertIsNotEnabled()
        // The calendar was not read, and the sheet says so rather than looking like an empty calendar.
        rule.onNodeWithText("The calendar was not read: this plan uses your work hours alone.").assertIsDisplayed()
    }

    @Test
    fun linkedModeDisablesPlanning() {
        var applied = 0
        show {
            PlanSheet(
                state = PlanSheetState.Unavailable(linked = true),
                onRetry = {}, onWithoutCalendar = {}, onApply = { applied++ }, onDismiss = {},
            )
        }
        rule.onNodeWithText("Planning is not available here").assertIsDisplayed()
        rule.onNodeWithText("This phone is linked to a computer", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Apply").assertDoesNotExist()
        assertEquals(0, applied)
    }
}
