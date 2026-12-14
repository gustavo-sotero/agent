package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import com.past9.phoneaos.calendar.CalendarPlan
import com.past9.phoneaos.system.DateText
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.CalendarActions
import com.past9.phoneaos.ui.screens.CalendarScreen
import com.past9.phoneaos.ui.theme.AppTheme
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Swiping the grid moves the month (audit A.10): the gesture is the platform reflex, and the arrows stay for the people
 * who prefer them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CalendarSwipeTest {
    @get:Rule val rule = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.now(zone)
    private fun monthTitle(date: LocalDate) = DateText.monthTitle(app, date.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli(), zone)

    private fun show() {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        CalendarScreen(emptyList(), emptyList(), emptyMap(), DayOfWeek.MONDAY,
                            CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}))
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun swipingTheGridMovesTheMonthAndBack() {
        show()
        rule.onNodeWithText(monthTitle(today)).assertIsDisplayed()
        rule.onNodeWithTag("calendar-grid").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(today.plusMonths(1))).assertIsDisplayed()
        rule.onNodeWithTag("calendar-grid").performTouchInput { swipeRight() }
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(today)).assertIsDisplayed()
    }

    /**
     * The leading and trailing cells are dimmed but they are days: tapping one selects it, and the month named above the
     * grid has to move with it. Before this, the title kept the old month while the agenda showed a day from the next.
     */
    @Test fun tappingATrailingDayMovesTheMonthWithIt() {
        show()
        val next = today.plusMonths(1).withDayOfMonth(1)
        val spoken = DateText.longDate(app, next.atStartOfDay(zone).toInstant().toEpochMilli(), zone)
        rule.onNodeWithContentDescription(spoken).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(next)).assertIsDisplayed()
    }

    /**
     * Step 20: the swipe must read the day the user last picked. Before the pointerInput was keyed on the
     * selection, a swipe after picking another day still stepped from the day the screen opened on.
     */
    @Test fun swipingAfterAnotherDayWasPickedStepsFromThatDay() {
        show()
        val picked = today.withDayOfMonth(if (today.dayOfMonth == 15) 16 else 15)
        rule.onNodeWithContentDescription(DateText.longDate(app, picked.atStartOfDay(zone).toInstant().toEpochMilli(), zone)).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("calendar-grid").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        val stepped = CalendarPlan.monthStep(picked, 1)
        rule.onNodeWithText(monthTitle(stepped)).assertIsDisplayed()
        rule.onNodeWithContentDescription(DateText.longDate(app, stepped.atStartOfDay(zone).toInstant().toEpochMilli(), zone)).assertIsSelected()
    }
}
