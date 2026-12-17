package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.habits.HabitMark
import com.past9.phoneaos.system.DateText
import com.past9.phoneaos.ui.theme.AppTheme
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.CalendarActions
import com.past9.phoneaos.ui.screens.CalendarScreen
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CalendarAgendaTest {
    @get:Rule val rule = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val zone: ZoneId = ZoneId.systemDefault()
    private val today: LocalDate get() = LocalDate.now(zone)
    private var nextId = 100L

    private fun s(id: Int, vararg args: Any) = app.getString(id, *args)
    private fun at(day: LocalDate = today, hour: Int = 9): Long =
        day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
    private fun task(title: String, due: Long? = at(), id: Long = nextId++) =
        TaskRow(id = id, title = title, owner = "user", dueAt = due)
    private fun habit(title: String, active: Boolean = true, id: Long = nextId++) =
        HabitRow(id = id, title = title, frequency = "daily", preferredTime = "08:00", active = active, createdAt = 1)
    private fun longDate(day: LocalDate) =
        DateText.longDate(app, day.atStartOfDay(zone).toInstant().toEpochMilli(), zone)
    private fun shortDate(day: LocalDate) =
        DateText.shortDate(app, day.atStartOfDay(zone).toInstant().toEpochMilli(), zone)

    private fun show(
        tasks: List<TaskRow> = emptyList(),
        habits: List<HabitRow> = emptyList(),
        habitMarks: Map<Long, Map<LocalDate, HabitMark>> = emptyMap(),
        actions: CalendarActions = CalendarActions({}, {}, {}, {}, {}),
    ) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        CalendarScreen(
                            tasks = tasks,
                            habits = habits,
                            habitMarks = habitMarks,
                            weekStart = DayOfWeek.MONDAY,
                            actions = actions,
                            showHabits = true,
                        )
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

    @Test fun thePanelNamesTheDayWithoutATap() {
        show()
        scrollToPanel()
        rule.onNodeWithTag("calendar-day-title")
            .assertIsDisplayed()
        rule.onNodeWithText(longDate(today), substring = true).assertIsDisplayed()
    }

    @Test fun aDayWithFiveThingsSaysFive() {
        show(tasks = (0 until 5).map { task("Thing $it") })
        val count = 5
        val spoken = longDate(today) + ", " + app.resources.getQuantityString(R.plurals.calendar_day_count, count, count)
        val node = rule.onNodeWithContentDescription(spoken).fetchSemanticsNode()
        assertTrue(node.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty())
    }

    @Test fun anArchivedHabitIsNotACommitment() {
        val row = habit("Archived thing", active = false)
        show(habits = listOf(row))
        rule.onAllNodesWithTag("day-row-habit-${row.id}").assertCountEquals(0)
        rule.onAllNodesWithText("Archived thing").assertCountEquals(0)
    }

    @Test fun anEmptyDayOffersBothWaysToFillIt() {
        val added = mutableListOf<LocalDate>()
        val planned = mutableListOf<LocalDate>()
        show(actions = CalendarActions({}, {}, {}, { added += it }, { planned += it }))
        scrollToPanel()
        rule.onNodeWithText(s(R.string.calendar_empty_day)).assertIsDisplayed()
        rule.onNodeWithText(s(R.string.calendar_empty_day_line)).assertIsDisplayed()
        rule.onNodeWithTag("calendar-add-on").assertIsDisplayed()
        rule.onNodeWithText(s(R.string.calendar_add_on, shortDate(today))).assertIsDisplayed()
        rule.onNodeWithTag("calendar-add-on").performClick()
        rule.onNodeWithTag("calendar-plan-day").performClick()
        assertEquals(listOf(today), added)
        assertEquals(listOf(today), planned)
    }

    @Test fun anEmptySelectedDayStaysActionableAndTheActionsUseIt() {
        val target = today.plusDays(3)
        val added = mutableListOf<LocalDate>()
        show(tasks = listOf(task("Tomorrow's thing", at(today.plusDays(1)))), actions = CalendarActions({}, {}, {}, { added += it }, {}))
        rule.onNodeWithContentDescription(longDate(target)).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(longDate(target)).assertIsSelected()
        scrollToPanel()
        rule.onNodeWithText(s(R.string.calendar_empty_day)).assertIsDisplayed()
        rule.onNodeWithTag("calendar-add-on").assertIsDisplayed()
        rule.onNodeWithTag("calendar-add-on").performClick()
        assertEquals(listOf(target), added)
    }

    @Test fun planThisDayUsesTheChosenDate() {
        val chosen = today.plusDays(2)
        val planned = mutableListOf<LocalDate>()
        show(actions = CalendarActions({}, {}, {}, {}, { planned += it }))
        rule.onNodeWithContentDescription(longDate(chosen)).performClick()
        rule.waitForIdle()
        scrollToPanel()
        rule.onNodeWithTag("calendar-plan-day").performClick()
        assertEquals(listOf(chosen), planned)
    }

    @Test fun aTaskRowOpensTheTask() {
        val row = task("Buy milk")
        val opened = mutableListOf<TaskRow>()
        show(tasks = listOf(row), actions = CalendarActions({}, { opened += it }, {}, {}, {}))
        scrollToPanel()
        rule.onNodeWithTag("day-row-task-${row.id}").performClick()
        assertEquals(listOf(row), opened)
    }

    @Test fun aHabitRowOpensTheHabit() {
        val row = habit("Morning stretch")
        val opened = mutableListOf<Long>()
        show(habits = listOf(row), actions = CalendarActions({}, {}, { opened += it }, {}, {}))
        scrollToPanel()
        rule.onNodeWithTag("day-row-habit-${row.id}").performClick()
        assertEquals(listOf(row.id), opened)
    }

    @Test fun aDoneHabitSaysDone() {
        val row = habit("Morning stretch")
        show(habits = listOf(row), habitMarks = mapOf(row.id to mapOf(today to HabitMark("done", 1))))
        scrollToPanel()
        rule.onAllNodesWithText(s(R.string.tasks_state_done), substring = true).assertCountEquals(1)
    }

    @Test fun aPausedHabitIsNotDrawnAsDone() {
        val row = habit("Morning stretch")
        show(habits = listOf(row), habitMarks = mapOf(row.id to mapOf(today to HabitMark("paused", 0))))
        scrollToPanel()
        rule.onAllNodesWithText(s(R.string.tasks_state_done), substring = true).assertCountEquals(0)
    }

    @Test fun anEmptyDaySaysWhatItIsFor() {
        show()
        scrollToPanel()
        rule.onNodeWithText(s(R.string.calendar_empty_day_line)).assertIsDisplayed()
    }

    @Test fun thePanelListsMoreThanThirtyEntriesWithoutACap() {
        val tasks = (0 until 35).map { task("Entry $it", due = at(hour = 6) + it * 60_000L) }
        show(tasks = tasks)
        scrollToPanel()
        rule.onAllNodesWithTag("day-row-task", useUnmergedTree = true).fetchSemanticsNodes()
        // Rows are tagged by id; every one of the 35 tasks must be present in the panel list.
        tasks.forEach { row ->
            rule.onNodeWithTag("day-row-task-${row.id}").assertExists()
        }
    }
}
