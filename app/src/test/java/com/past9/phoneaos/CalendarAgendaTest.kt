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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.system.DateText
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.CalendarActions
import com.past9.phoneaos.ui.screens.CalendarScreen
import com.past9.phoneaos.ui.theme.AppTheme
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The agenda answers "what is in this day" without a tap (audit A.1/A.2): the date header is drawn, the grid says how
 * much a day holds, an archived habit is not a commitment, and an empty day offers both ways to fill it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CalendarAgendaTest {
    @get:Rule val rule = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private fun s(id: Int, vararg args: Any) = app.getString(id, *args)
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.now(zone)

    private fun at(day: LocalDate = today, hour: Int = 9): Long =
        day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun task(title: String, due: Long? = at()) =
        TaskRow(title = title, owner = "user", dueAt = due)

    private fun habit(title: String, active: Boolean = true) =
        HabitRow(title = title, frequency = "daily", preferredTime = "08:00", active = active, createdAt = 1)

    private fun show(
        tasks: List<TaskRow> = emptyList(),
        habits: List<HabitRow> = emptyList(),
        habitMarks: Map<Long, Map<LocalDate, com.past9.phoneaos.habits.HabitMark>> = emptyMap(),
        actions: CalendarActions = CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}),
    ) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        CalendarScreen(tasks, habits, habitMarks, DayOfWeek.MONDAY, actions)
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun theAgendaNamesTheDayWithoutATap() {
        show(tasks = listOf(task("Book the van")))
        val header = DateText.longDate(app, at())
        rule.onAllNodesWithText(header, substring = true)[0].assertIsDisplayed()
        rule.onNodeWithText("Book the van").assertIsDisplayed()
    }

    @Test fun aDayWithFiveThingsSaysFive() {
        show(tasks = (1..5).map { task("Job $it", at(hour = 8 + it)) })
        val spoken = DateText.longDate(app, at()) + ", " + app.resources.getQuantityString(R.plurals.calendar_day_count, 5, 5)
        rule.onNodeWithContentDescription(spoken).assertIsDisplayed()
        // Step 29: the cell announces the day and its count once. Drawn text left in the merge makes TalkBack read
        // "... five things, 12, 5" after the sentence above.
        val cell = rule.onNodeWithContentDescription(spoken).fetchSemanticsNode()
        assertTrue(
            "the day cell merges its children's text as well: ${cell.config.getOrNull(SemanticsProperties.Text)}",
            cell.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty(),
        )
    }

    @Test fun anArchivedHabitIsNotACommitment() {
        show(habits = listOf(habit("Stretch", active = false)))
        rule.onAllNodesWithText("Stretch").assertCountEquals(0)
    }

    @Test fun anEmptyDayOffersBothWaysToFillIt() {
        val added = mutableListOf<LocalDate>()
        val planned = mutableListOf<LocalDate>()
        show(actions = CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = { added += it }, onPlanDay = { planned += it }))
        rule.onNodeWithText(s(R.string.tasks_add_todo)).performScrollTo().performClick()
        rule.onNodeWithText(s(R.string.calendar_plan_day)).performScrollTo().performClick()
        assertEquals(listOf(today), added)
        assertEquals(listOf(today), planned)
    }

    /**
     * Step 19's grid is the selector: the actions must follow the day tapped, not today. This also pins step 21's
     * empty-day actions when the fourteen-day agenda already has something on a later day.
     */
    @Test fun anEmptySelectedDayStaysActionableAndTheActionsUseIt() {
        val target = today.plusDays(3)
        val added = mutableListOf<LocalDate>()
        show(
            tasks = listOf(task("Later", at(today.plusDays(1)))),
            actions = CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = { added += it }, onPlanDay = {}),
        )
        rule.onNodeWithText(s(R.string.calendar_empty_day)).assertIsDisplayed()
        rule.onNodeWithContentDescription(DateText.longDate(app, at(target, hour = 0))).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(DateText.longDate(app, at(target, hour = 0))).assertIsSelected()
        rule.onNodeWithText(s(R.string.tasks_add_todo)).performScrollTo().performClick()
        assertEquals(listOf(target), added)
    }

    /** Step 21: "Plan this day" plans the day the user picked, not today. */
    @Test fun planThisDayUsesTheChosenDate() {
        val target = today.plusDays(3)
        val planned = mutableListOf<LocalDate>()
        show(actions = CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = { planned += it }))
        rule.onNodeWithContentDescription(DateText.longDate(app, at(target, hour = 0))).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.calendar_plan_day)).performScrollTo().performClick()
        assertEquals("Plan this day carries the selected date", listOf(target), planned)
    }

    /** Step 19: the row is a destination, not decoration. Until now every test passed `{}` and never clicked one. */
    @Test fun aTaskRowOpensTheTask() {
        val opened = mutableListOf<TaskRow>()
        val row = task("Book the van")
        show(tasks = listOf(row), actions = CalendarActions(onBack = {}, onOpenTask = { opened += it }, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}))
        rule.onNodeWithText("Book the van").performScrollTo().performClick()
        assertEquals(listOf(row), opened)
    }

    @Test fun aHabitRowOpensTheHabit() {
        val opened = mutableListOf<HabitRow>()
        val row = habit("Stretch")
        show(habits = listOf(row), actions = CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = { opened += it }, onNewTask = {}, onPlanDay = {}))
        rule.onAllNodesWithText("Stretch")[0].performScrollTo().performClick()
        assertEquals(listOf(row), opened)
    }

    /** The mark reaches the row: a done habit is not drawn as a debt. */
    @Test fun aDoneHabitSaysDone() {
        val row = habit("Stretch")
        show(habits = listOf(row), habitMarks = mapOf(row.id to mapOf(today to com.past9.phoneaos.habits.HabitMark("done", 1))))
        rule.onAllNodesWithText(s(R.string.tasks_state_done), substring = true).assertCountEquals(1)
    }

    /** A paused day is an answer, not an achievement: drawing it as done would claim the user did the work. */
    @Test fun aPausedHabitIsNotDrawnAsDone() {
        val row = habit("Stretch")
        show(habits = listOf(row), habitMarks = mapOf(row.id to mapOf(today to com.past9.phoneaos.habits.HabitMark("paused", 0))))
        rule.onAllNodesWithText(s(R.string.tasks_state_done), substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("Stretch")[0].assertIsDisplayed()
    }

    /** A day with nothing in it still says what it is for, so the empty agenda does not read as a failed read. */
    @Test fun anEmptyDaySaysWhatItIsFor() {
        show()
        rule.onNodeWithText(s(R.string.calendar_empty_day_line)).assertIsDisplayed()
    }
}
