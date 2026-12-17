package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.system.DateText
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.CalendarActions
import com.past9.phoneaos.ui.screens.CalendarScreen
import com.past9.phoneaos.ui.theme.AppTheme
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Step 20/25: the week view is a real destination, not a label. The plan gave it its own header and kept the swipe
 * for the month; until now nothing clicked the toggle, so "week" could have drawn the month and no test would notice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CalendarWeekTest {
    @get:Rule val rule = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private fun s(id: Int) = app.getString(id)
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.now(zone)

    private fun at(day: LocalDate = today, hour: Int = 9): Long =
        day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun show(tasks: List<TaskRow> = emptyList()) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        CalendarScreen(
                            tasks,
                            emptyList(),
                            emptyMap(),
                            DayOfWeek.MONDAY,
                            CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}),
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun weekLabel(first: LocalDate): String =
        DateText.shortDate(app, first.atStartOfDay(zone).toInstant().toEpochMilli(), zone) + " – " +
            DateText.shortDate(app, first.plusDays(6).atStartOfDay(zone).toInstant().toEpochMilli(), zone)

    private val weekStart get() = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    @Test fun theWeekDrawsSevenDaysAndTheMonthDrawsTheWholeGrid() {
        show()
        rule.onAllNodesWithTag("day-cell").assertCountEquals(42)
        rule.onNodeWithTag("calendar-habits-toggle").assertIsDisplayed()
        rule.onNodeWithText(s(R.string.calendar_week)).performClick()
        rule.waitForIdle()
        rule.onAllNodesWithTag("day-cell").assertCountEquals(7)
        // The toggle now offers the way back, which is the proof the screen is in week mode.
        rule.onNodeWithText(s(R.string.calendar_month)).assertIsDisplayed()
    }

    @Test fun theArrowsMoveAWholeWeek() {
        show()
        rule.onNodeWithText(s(R.string.calendar_week)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(weekLabel(weekStart)).assertIsDisplayed()
        rule.onNodeWithContentDescription(s(R.string.calendar_next)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(weekLabel(weekStart.plusWeeks(1))).assertIsDisplayed()
        rule.onNodeWithContentDescription(s(R.string.calendar_previous)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(weekLabel(weekStart)).assertIsDisplayed()
    }

    @Test fun aSwipeDoesNotTurnTheWeek() {
        show()
        rule.onNodeWithText(s(R.string.calendar_week)).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("calendar-grid").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        // Decision 25: the swipe belongs to the month. In the week it would page the days and the selection twice.
        rule.onNodeWithText(weekLabel(weekStart)).assertIsDisplayed()
    }

    @Test fun theJumpButtonOffersADate() {
        show()
        rule.onNodeWithContentDescription(s(R.string.calendar_jump)).performClick()
        rule.waitForIdle()
        rule.onAllNodes(isDialog()).assertCountEquals(1)
    }

    @Test fun confirmingTheJumpClosesTheDialog() {
        show()
        rule.onNodeWithContentDescription(s(R.string.calendar_jump)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.calendar_go)).performClick()
        rule.waitForIdle()
        rule.onAllNodes(isDialog()).assertCountEquals(0)
    }

    /** Closing the dialog is not the job: confirming has to take the reader to the day that was picked. */
    @Test fun theChosenDayBecomesTheSelectionAndTheAgendaFollowsIt() {
        val day = today.withDayOfMonth(if (today.dayOfMonth == 15) 16 else 15)
        show(listOf(TaskRow(id = 9, title = "Picked", dueAt = at(day, 10), owner = "user")))
        rule.onNodeWithContentDescription(s(R.string.calendar_jump)).performClick()
        rule.waitForIdle()
        // The dialog opens on the selected day's month, so the day is on screen without paging the header (clicking
        // the header switches the picker to the year grid). Its cells speak the whole date, and the calendar behind
        // clears its own day numbers on purpose (step 29), so the one node naming this day-of-month is the picker's.
        val cell = rule.onAllNodes(hasText(day.dayOfMonth.toString(), substring = true) and hasAnyAncestor(isDialog()))
        cell.assertCountEquals(1)
        cell[0].performClick()
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.calendar_go)).performClick()
        rule.waitForIdle()
        val spoken = DateText.longDate(app, day.atStartOfDay(zone).toInstant().toEpochMilli(), zone)
        rule.onNode(hasContentDescription(spoken, substring = true)).assertIsSelected()
        rule.onNodeWithTag("calendar-page").performScrollToIndex(1)
        rule.waitForIdle()
        rule.onNodeWithText("Picked").assertIsDisplayed()
    }

    /**
     * Step 20: a day tapped inside the week grid only moves the selection, so going back to the month used to land on
     * the week's anchor — the day the reader had just picked was silently thrown away.
     */
    @Test fun theDayPickedInsideTheWeekSurvivesTheWayBackToTheMonth() {
        val picked = if (today.dayOfWeek == DayOfWeek.MONDAY) today.plusDays(1) else today.minusDays(1)
        show(listOf(TaskRow(id = 11, title = "Kept", dueAt = at(picked, 10), owner = "user")))
        rule.onNodeWithText(s(R.string.calendar_week)).performClick()
        rule.waitForIdle()
        val spoken = DateText.longDate(app, picked.atStartOfDay(zone).toInstant().toEpochMilli(), zone)
        rule.onNode(hasContentDescription(spoken, substring = true)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.calendar_month)).performClick()
        rule.waitForIdle()
        rule.onNode(hasContentDescription(spoken, substring = true)).assertIsSelected()
        rule.onNodeWithTag("calendar-page").performScrollToIndex(1)
        rule.waitForIdle()
        rule.onNodeWithText("Kept").assertIsDisplayed()
    }
}
