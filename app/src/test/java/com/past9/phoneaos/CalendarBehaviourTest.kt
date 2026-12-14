package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.system.DateText
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.CalendarActions
import com.past9.phoneaos.ui.screens.CalendarScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

/** The calendar reads what already exists: a day lists its tasks and habits, and an empty day says so. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CalendarBehaviourTest {
    @get:Rule val rule = createComposeRule()

    private fun s(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)
    private val zone = ZoneId.systemDefault()

    private fun at(plusDays: Long, hour: Int = 9): Long =
        LocalDate.now(zone).plusDays(plusDays).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun show(tasks: List<TaskRow>, habits: List<HabitRow> = emptyList()) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        CalendarScreen(tasks, habits, emptyMap(), DayOfWeek.MONDAY, CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}))
                    }
                }
            }
        }
    }

    @Test
    fun theSelectedDayListsWhatIsOnIt() {
        show(
            listOf(
                TaskRow(id = 1, title = "Dentist", dueAt = at(0, 10), owner = "user"),
                // Beyond the agenda's fourteen days, so it is not in this list (decision 24).
                TaskRow(id = 2, title = "Pay the rent", dueAt = at(20, 8), owner = "user"),
            )
        )
        rule.onNodeWithTag("calendar-day").performScrollToNode(hasText("Dentist"))
        assertTrue(rule.onAllNodesWithText("Dentist").fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithText("Pay the rent").assertDoesNotExist()
    }

    @Test
    fun aHabitDueTodayIsListed() {
        show(
            emptyList(),
            listOf(HabitRow(id = 9, title = "Morning stretch", frequency = "daily", preferredTime = "09:00", createdAt = 1)),
        )
        rule.onNodeWithTag("calendar-day").performScrollToNode(hasText("Morning stretch"))
        assertTrue(rule.onAllNodesWithText("Morning stretch").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun anEmptyDaySaysSo() {
        show(emptyList())
        rule.onNodeWithText(s(R.string.calendar_empty_day)).assertIsDisplayed()
    }

    /**
     * The grid is a selector (decision 2): after scrolling a 14-day agenda, tapping a day must put that day's rows at
     * the top, not leave the list where it was while the header names another day.
     */
    @Test
    fun tappingADayScrollsTheAgendaBackToIt() {
        show(
            listOf(
                TaskRow(id = 1, title = "Dentist", dueAt = at(0, 10), owner = "user"),
                TaskRow(id = 2, title = "Trip", dueAt = at(6, 9), owner = "user"),
                TaskRow(id = 3, title = "Flight", dueAt = at(11, 9), owner = "user"),
            )
        )
        // Scrolled past the day that will be tapped, so a list that keeps its place cannot pass by accident.
        rule.onNodeWithTag("calendar-day").performScrollToNode(hasText("Flight"))
        val target = LocalDate.now(zone).plusDays(6)
        val spoken = DateText.longDate(RuntimeEnvironment.getApplication(), target.atStartOfDay(zone).toInstant().toEpochMilli(), zone)
        rule.onNodeWithContentDescription(spoken, substring = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(spoken).assertIsDisplayed()
        rule.onNodeWithText("Trip").assertIsDisplayed()
    }

    /**
     * A.5, the worst defect of the audit: the arrows used to move the month while the panel kept describing today, so
     * the screen showed one month and the content of another. The assertion is therefore about the day the panel
     * describes, not about the toolbar.
     */
    @Test
    fun theArrowsMoveTheCalendarAndThePanelFollows() {
        val today = LocalDate.now(zone)
        val next = today.plusMonths(1)
        val sameDayNextMonth = next.withDayOfMonth(today.dayOfMonth.coerceAtMost(next.lengthOfMonth()))
        show(
            listOf(
                TaskRow(id = 1, title = "Dentist", dueAt = at(0, 10), owner = "user"),
                TaskRow(id = 2, title = "Renew the licence", dueAt = sameDayNextMonth.atTime(9, 0).atZone(zone).toInstant().toEpochMilli(), owner = "user"),
            )
        )
        rule.onNodeWithText("Dentist").assertExists()
        rule.onNodeWithContentDescription(s(R.string.calendar_next)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(DateText.monthTitle(RuntimeEnvironment.getApplication(), next.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli(), zone)).assertIsDisplayed()
        // A.5: the panel moved with the arrows, and the grid says which day it is describing.
        rule.onNodeWithContentDescription(
            DateText.longDate(RuntimeEnvironment.getApplication(), sameDayNextMonth.atStartOfDay(zone).toInstant().toEpochMilli(), zone),
            substring = true,
        ).assertIsSelected()
        rule.onNodeWithTag("calendar-day").performScrollToNode(hasText("Renew the licence"))
        rule.onNodeWithText("Renew the licence").assertExists()
        // The day the panel describes moved with the month: today's own task is no longer in the agenda.
        rule.onNodeWithText("Dentist").assertDoesNotExist()
    }

    /**
     * Review Focus 3: the screen keeps one instant only until the day changes under it. A calendar left open across
     * midnight must start calling the new day "today" by itself, without a reopen or a rotation.
     */
    @Test
    fun aScreenLeftOpenAcrossMidnightMovesToTheNewDayByItself() {
        val lastSecond = LocalDate.of(2026, 1, 31).atTime(23, 59, 59).atZone(zone).toInstant().toEpochMilli()
        val justAfter = LocalDate.of(2026, 2, 1).atTime(0, 0, 1).atZone(zone).toInstant().toEpochMilli()
        var fake = lastSecond
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        CalendarScreen(
                            tasks = emptyList(),
                            habits = emptyList(),
                            habitMarks = emptyMap(),
                            weekStart = DayOfWeek.MONDAY,
                            actions = CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}),
                            clock = { fake },
                        )
                    }
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText(monthTitle(2026, 1)).assertIsDisplayed()
        fake = justAfter
        rule.mainClock.advanceTimeBy(1_500)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(2026, 2)).assertIsDisplayed()
        rule.onNodeWithText(monthTitle(2026, 1)).assertDoesNotExist()
    }

    /**
     * The midnight case meets the swipe: with no day ever picked the selection is `today`, so the gesture block must be
     * keyed on that day, not only on the saved strings. Before the key carried `selected`, a swipe right after midnight
     * still paged from yesterday (February 1 -> February 28) and the month on screen did not move.
     */
    @Test
    fun aSwipeAfterMidnightPagesFromTheNewDay() {
        val lastSecond = LocalDate.of(2026, 1, 31).atTime(23, 59, 59).atZone(zone).toInstant().toEpochMilli()
        val justAfter = LocalDate.of(2026, 2, 1).atTime(0, 0, 1).atZone(zone).toInstant().toEpochMilli()
        var fake = lastSecond
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        CalendarScreen(
                            tasks = emptyList(),
                            habits = emptyList(),
                            habitMarks = emptyMap(),
                            weekStart = DayOfWeek.MONDAY,
                            actions = CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}),
                            clock = { fake },
                        )
                    }
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText(monthTitle(2026, 1)).assertIsDisplayed()
        fake = justAfter
        rule.mainClock.advanceTimeBy(1_500)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(2026, 2)).assertIsDisplayed()

        rule.onNodeWithTag("calendar-grid").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(2026, 3)).assertIsDisplayed()
        rule.onNodeWithText(monthTitle(2026, 2)).assertDoesNotExist()
    }

    /**
     * The other half of Review Focus 3: doze can hold the midnight delay, so the screen re-reads the clock when the
     * lifecycle resumes. A test clock that only moves while the screen is stopped is the cheapest way to prove that a
     * long sleep does not leave the calendar on yesterday.
     */
    @Test
    fun comingBackToTheScreenReReadsTheClock() {
        val before = LocalDate.of(2026, 1, 31).atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
        val after = LocalDate.of(2026, 2, 1).atTime(0, 30).atZone(zone).toInstant().toEpochMilli()
        var fake = before
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        CalendarScreen(
                            tasks = emptyList(),
                            habits = emptyList(),
                            habitMarks = emptyMap(),
                            weekStart = DayOfWeek.MONDAY,
                            actions = CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}),
                            clock = { fake },
                        )
                    }
                }
            }
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(2026, 1)).assertIsDisplayed()
        fake = after
        owner.registry.currentState = Lifecycle.State.STARTED
        owner.registry.currentState = Lifecycle.State.RESUMED
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(2026, 2)).assertIsDisplayed()
        rule.onNodeWithText(monthTitle(2026, 1)).assertDoesNotExist()
    }

    /**
     * Rule 9 in week mode: toggling to the week used to anchor it on the day that was selected while leaving the
     * selection unpinned, so across midnight the selection followed the new today out of the rendered week (Sunday
     * 1 Feb 2026 -> Monday 2 Feb, which starts the following Mon-Sun week).
     */
    @Test
    fun aWeekLeftOpenAcrossMidnightKeepsTheSelectionInTheGrid() {
        val lastSecond = LocalDate.of(2026, 2, 1).atTime(23, 59, 59).atZone(zone).toInstant().toEpochMilli()
        val justAfter = LocalDate.of(2026, 2, 2).atTime(0, 0, 1).atZone(zone).toInstant().toEpochMilli()
        var fake = lastSecond
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        CalendarScreen(
                            tasks = emptyList(),
                            habits = emptyList(),
                            habitMarks = emptyMap(),
                            weekStart = DayOfWeek.MONDAY,
                            actions = CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}),
                            clock = { fake },
                        )
                    }
                }
            }
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = true
        rule.onNodeWithText(s(R.string.calendar_week)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(weekTitle(LocalDate.of(2026, 1, 26), LocalDate.of(2026, 2, 1))).assertExists()
        // The midnight wake-ups are covered above; here the day-change clock is moved and ON_RESUME re-reads it,
        // so the week anchor has to follow the selected day (rule 9) instead of staying on last week.
        fake = justAfter
        owner.registry.currentState = Lifecycle.State.STARTED
        owner.registry.currentState = Lifecycle.State.RESUMED
        rule.waitForIdle()
        val newDay = LocalDate.of(2026, 2, 2)
        rule.onNodeWithText(weekTitle(newDay, newDay.plusDays(6))).assertExists()
        rule.onNodeWithText(weekTitle(LocalDate.of(2026, 1, 26), LocalDate.of(2026, 2, 1))).assertDoesNotExist()
        rule.onNodeWithContentDescription(
            DateText.longDate(RuntimeEnvironment.getApplication(), newDay.atStartOfDay(zone).toInstant().toEpochMilli(), zone),
            substring = true,
        ).assertIsSelected()
    }

    private fun weekTitle(first: LocalDate, last: LocalDate): String =
        DateText.shortDate(RuntimeEnvironment.getApplication(), first.atStartOfDay(zone).toInstant().toEpochMilli(), zone) + " – " +
            DateText.shortDate(RuntimeEnvironment.getApplication(), last.atStartOfDay(zone).toInstant().toEpochMilli(), zone)

    private fun monthTitle(year: Int, month: Int): String = DateText.monthTitle(
        RuntimeEnvironment.getApplication(),
        LocalDate.of(year, month, 1).atStartOfDay(zone).toInstant().toEpochMilli(),
        zone,
    )
}
