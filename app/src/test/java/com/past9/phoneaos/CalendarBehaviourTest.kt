package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.system.DateText
import com.past9.phoneaos.ui.theme.AppTheme
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.CalendarActions
import com.past9.phoneaos.ui.screens.CalendarScreen
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CalendarBehaviourTest {
    @get:Rule val rule = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val zone: ZoneId = ZoneId.systemDefault()
    private fun s(id: Int, vararg args: Any) = app.getString(id, *args)
    private fun at(plusDays: Long = 0, hour: Int = 9): Long =
        LocalDate.now(zone).plusDays(plusDays).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
    private fun task(title: String, due: Long?) = TaskRow(title = title, owner = "user", dueAt = due)
    private fun habit(title: String = "Morning stretch") =
        HabitRow(id = 1, title = title, frequency = "daily", preferredTime = "08:00", active = true, createdAt = 1)

    private fun monthTitle(y: Int, m: Int) = DateText.monthTitle(
        app, YearMonth.of(y, m).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli(), zone,
    )
    private fun weekTitle(first: LocalDate, last: LocalDate) =
        DateText.shortDate(app, first.atStartOfDay(zone).toInstant().toEpochMilli(), zone) + " – " +
            DateText.shortDate(app, last.atStartOfDay(zone).toInstant().toEpochMilli(), zone)
    private fun longDate(date: LocalDate) = DateText.longDate(app, date.atStartOfDay(zone).toInstant().toEpochMilli(), zone)

    private fun show(
        tasks: List<TaskRow> = emptyList(),
        habits: List<HabitRow> = emptyList(),
        clock: () -> Long = System::currentTimeMillis,
        initialShowHabits: Boolean = false,
        lifecycleOwner: LifecycleOwner? = null,
        actions: CalendarActions = CalendarActions({}, {}, {}, {}, {}),
    ) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    if (lifecycleOwner != null) {
                        CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                                var showHabits by remember { mutableStateOf(initialShowHabits) }
                                CalendarScreen(
                                    tasks = tasks,
                                    habits = habits,
                                    habitMarks = emptyMap(),
                                    weekStart = DayOfWeek.MONDAY,
                                    actions = actions,
                                    clock = clock,
                                    showHabits = showHabits,
                                    onShowHabitsChange = { showHabits = it },
                                )
                            }
                        }
                    } else {
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                            var showHabits by remember { mutableStateOf(initialShowHabits) }
                            CalendarScreen(
                                tasks = tasks,
                                habits = habits,
                                habitMarks = emptyMap(),
                                weekStart = DayOfWeek.MONDAY,
                                actions = actions,
                                clock = clock,
                                showHabits = showHabits,
                                onShowHabitsChange = { showHabits = it },
                            )
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun scrollToPanel() {
        rule.onNodeWithTag("calendar-page").performScrollToIndex(1)
        rule.waitForIdle()
    }

    @Test fun theSelectedDayPanelListsOnlyThatDay() {
        val today = LocalDate.now(zone)
        show(tasks = listOf(task("Dentist", at()), task("Pay the rent", at(20))))
        scrollToPanel()
        rule.onNodeWithText("Dentist").assertIsDisplayed()
        rule.onAllNodesWithText("Pay the rent").assertCountEquals(0)
        rule.onNodeWithTag("calendar-day-title").assertTextContains(longDate(today), substring = true)
    }

    @Test fun habitsAreHiddenByDefaultUntilTheToggleIsTapped() {
        val today = LocalDate.now(zone)
        show(tasks = listOf(task("Dentist", at())), habits = listOf(habit("Morning stretch")))
        rule.onNodeWithTag("calendar-habits-toggle").assertIsNotSelected()
        rule.onAllNodesWithText("Morning stretch").assertCountEquals(0)
        rule.onAllNodesWithTag("day-row-habit-1").assertCountEquals(0)
        rule.onNodeWithContentDescription(longDate(today), substring = true).assertExists()

        rule.onNodeWithTag("calendar-habits-toggle").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("calendar-habits-toggle").assertIsSelected()
        scrollToPanel()
        rule.onNodeWithTag("day-row-habit-1").assertIsDisplayed()

        rule.onNodeWithTag("calendar-habits-toggle").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("calendar-habits-toggle").assertIsNotSelected()
        rule.onAllNodesWithTag("day-row-habit-1").assertCountEquals(0)
    }

    @Test fun aHabitDueTodayIsListedOnceHabitsAreShown() {
        show(habits = listOf(habit()), initialShowHabits = true)
        scrollToPanel()
        rule.onNodeWithTag("day-row-habit-1").assertIsDisplayed()
        rule.onNodeWithText("Morning stretch").assertIsDisplayed()
    }

    @Test fun anEmptyDaySaysSo() {
        show()
        scrollToPanel()
        rule.onNodeWithText(s(R.string.calendar_empty_day)).assertIsDisplayed()
        rule.onNodeWithText(s(R.string.calendar_empty_day_line)).assertIsDisplayed()
    }

    @Test fun tappingADayMovesThePanelToItWithoutLeavingTheGridBehind() {
        val today = LocalDate.now(zone)
        // Keep the tapped day inside the currently displayed month even near the month's end.
        val later = if (today.dayOfMonth + 3 <= today.lengthOfMonth()) today.plusDays(3) else today.minusDays(3)
        show(tasks = listOf(task("Dentist", at()), task("Buy milk", later.atTime(9, 0).atZone(zone).toInstant().toEpochMilli())))
        rule.onNodeWithContentDescription(longDate(later), substring = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(longDate(later), substring = true).assertIsSelected()
        rule.onNodeWithTag("calendar-grid").assertIsDisplayed()
        scrollToPanel()
        rule.onNodeWithText("Buy milk").assertIsDisplayed()
        rule.onAllNodesWithText("Dentist").assertCountEquals(0)
    }

    @Test fun theArrowsMoveTheCalendarAndThePanelFollows() {
        val today = LocalDate.now(zone)
        val nextMonthDay = today.plusMonths(1)
        show(tasks = listOf(task("Dentist", at()), task("Renew the licence", nextMonthDay.atTime(9, 0).atZone(zone).toInstant().toEpochMilli())))
        rule.onNodeWithContentDescription(s(R.string.calendar_next)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(nextMonthDay.year, nextMonthDay.monthValue)).assertIsDisplayed()
        rule.onNodeWithContentDescription(longDate(nextMonthDay), substring = true).assertIsSelected()
        scrollToPanel()
        rule.onNodeWithText("Renew the licence").assertIsDisplayed()
        rule.onAllNodesWithText("Dentist").assertCountEquals(0)
    }

    @Test fun aScreenLeftOpenAcrossMidnightMovesToTheNewDayByItself() {
        var fake = LocalDateTime.of(2026, 1, 31, 23, 59, 59).atZone(zone).toInstant().toEpochMilli()
        rule.mainClock.autoAdvance = false
        show(clock = { fake })
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(1_200)
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(2026, 1)).assertIsDisplayed()

        fake = LocalDateTime.of(2026, 2, 1, 0, 0, 1).atZone(zone).toInstant().toEpochMilli()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(2026, 2)).assertIsDisplayed()
        rule.onAllNodesWithText(monthTitle(2026, 1)).assertCountEquals(0)
    }

    @Test fun aSwipeAfterMidnightPagesFromTheNewDay() {
        var fake = LocalDateTime.of(2026, 1, 31, 23, 59, 59).atZone(zone).toInstant().toEpochMilli()
        rule.mainClock.autoAdvance = false
        show(clock = { fake })
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(1_200)
        fake = LocalDateTime.of(2026, 2, 1, 0, 0, 1).atZone(zone).toInstant().toEpochMilli()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()

        rule.onNodeWithTag("calendar-grid").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(2026, 3)).assertIsDisplayed()
        rule.onAllNodesWithText(monthTitle(2026, 2)).assertCountEquals(0)
    }

    @Test fun comingBackToTheScreenReReadsTheClock() {
        val composeOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        composeOwner.registry.currentState = Lifecycle.State.RESUMED
        var fake = LocalDateTime.of(2026, 1, 31, 23, 0).atZone(zone).toInstant().toEpochMilli()
        show(clock = { fake }, lifecycleOwner = composeOwner)
        rule.onNodeWithText(monthTitle(2026, 1)).assertIsDisplayed()

        fake = LocalDateTime.of(2026, 2, 1, 0, 30).atZone(zone).toInstant().toEpochMilli()
        rule.runOnIdle {
            composeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            composeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        rule.waitForIdle()
        rule.onNodeWithText(monthTitle(2026, 2)).assertIsDisplayed()
    }

    @Test fun aWeekLeftOpenAcrossMidnightKeepsTheSelectionInTheGrid() {
        var fake = LocalDateTime.of(2026, 2, 1, 23, 59, 59).atZone(zone).toInstant().toEpochMilli()
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        rule.mainClock.autoAdvance = false
        show(clock = { fake }, lifecycleOwner = owner)
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(1_200)
        rule.mainClock.autoAdvance = true
        rule.onNodeWithText(s(R.string.calendar_week)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(weekTitle(LocalDate.of(2026, 1, 26), LocalDate.of(2026, 2, 1))).assertIsDisplayed()

        fake = LocalDateTime.of(2026, 2, 2, 0, 0, 1).atZone(zone).toInstant().toEpochMilli()
        rule.runOnIdle {
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        rule.waitForIdle()
        rule.onNodeWithText(weekTitle(LocalDate.of(2026, 2, 2), LocalDate.of(2026, 2, 8))).assertIsDisplayed()
        rule.onAllNodesWithText(weekTitle(LocalDate.of(2026, 1, 26), LocalDate.of(2026, 2, 1))).assertCountEquals(0)
        rule.onNodeWithContentDescription(longDate(LocalDate.of(2026, 2, 2))).assertIsSelected()
    }

    @Test fun quickActionsUseTheSelectedDay() {
        val today = LocalDate.now(zone)
        val target = today.plusDays(3)
        val added = mutableListOf<LocalDate>()
        val planned = mutableListOf<LocalDate>()
        show(actions = CalendarActions({}, {}, {}, { added += it }, { planned += it }))
        rule.onNodeWithContentDescription(longDate(target)).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("calendar-page").performScrollToNode(androidx.compose.ui.test.hasTestTag("calendar-add-on"))
        rule.onNodeWithTag("calendar-add-on").performClick()
        rule.onNodeWithTag("calendar-plan-day").performClick()
        assertEquals(listOf(target), added)
        assertEquals(listOf(target), planned)
    }

    @Test fun todayGoesBackToTheCurrentDay() {
        val today = LocalDate.now(zone)
        show(tasks = listOf(task("Today's thing", at()), task("Next month", at(40))))
        rule.onNodeWithContentDescription(s(R.string.calendar_next)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.calendar_today)).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(longDate(today), substring = true).assertIsSelected()
        scrollToPanel()
        rule.onNodeWithText("Today's thing").assertIsDisplayed()
    }
}
