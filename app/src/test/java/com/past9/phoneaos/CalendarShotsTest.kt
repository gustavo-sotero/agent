package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.CalendarActions
import com.past9.phoneaos.ui.screens.CalendarScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

/** The calendar as it looks in both themes: a month of tasks and habits, and the day list under it. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CalendarShotsTest(private val dark: Boolean) {
    @get:Rule val rule = createComposeRule()

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }

    private val zone = ZoneId.systemDefault()

    private fun at(plusDays: Long, hour: Int = 9): Long =
        LocalDate.now(zone).plusDays(plusDays).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private val tasks = listOf(
        TaskRow(id = 1, title = "Dentist", dueAt = at(0, 10), owner = "user"),
        TaskRow(id = 2, title = "Pay the rent", dueAt = at(2, 8), owner = "user", status = "done"),
        TaskRow(id = 3, title = "Call Ana", dueAt = at(4, 17), owner = "agent"),
    )

    private val habits = listOf(
        HabitRow(id = 1, title = "Morning stretch", frequency = "daily", preferredTime = "07:30", createdAt = 1),
        HabitRow(id = 2, title = "Call mum", frequency = "weekly", daysOfWeek = "6", preferredTime = "18:00", createdAt = 1),
    )

    private fun shot(name: String, week: Boolean = false, showHabits: Boolean = false) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        CalendarScreen(
                            tasks = tasks,
                            habits = habits,
                            habitMarks = emptyMap(),
                            weekStart = DayOfWeek.MONDAY,
                            actions = CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}),
                            showHabits = showHabits,
                        )
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(1_200)
        if (week) {
            // The shot must be the week view, not the month again (the two images were byte-identical).
            // The clock is frozen for the capture, so the toggle runs with it moving or the click lands on no frame.
            val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
            rule.mainClock.autoAdvance = true
            rule.onNodeWithText(ctx.getString(R.string.calendar_week)).performClick()
            rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            rule.mainClock.advanceTimeBy(1_200)
        }
        // S19: the week view must be a different structure, not the month image recorded again.
        assertEquals("the grid this shot records", if (week) 7 else 42, rule.onAllNodesWithTag("day-cell").fetchSemanticsNodes().size)
        rule.onRoot().captureRoboImage(File("build/design/$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test
    fun monthView() = shot("calendar-month")

    @Test
    fun weekView() = shot("calendar-week", week = true)

    @Test
    fun habitsView() = shot("calendar-habits", showHabits = true)
}
