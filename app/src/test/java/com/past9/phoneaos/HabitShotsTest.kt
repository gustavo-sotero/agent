package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.HabitActions
import com.past9.phoneaos.ui.screens.HabitDetailSheet
import com.past9.phoneaos.ui.screens.HabitMarks
import com.past9.phoneaos.ui.screens.HabitsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class HabitShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }

    @get:Rule val rule = createComposeRule()
    private val today = LocalDate.of(2026, 11, 24)

    private val reading = HabitRow(id = 1, title = "Ler 10 páginas", frequency = "daily", preferredTime = "08:00",
        reminderIntensity = "normal", createdAt = 1L)
    private val water = HabitRow(id = 2, title = "Beber água", frequency = "daily", preferredTime = "10:00",
        reminderIntensity = "gentle", createdAt = 2L)
    private val run = HabitRow(id = 3, title = "Correr", frequency = "times_per_week", perWeek = 3,
        preferredTime = "18:00", reminderIntensity = "insistent", createdAt = 3L)
    private val habits = listOf(reading, water, run)
    private val marks: HabitMarks = mapOf(
        1L to mapOf(
            today.minusDays(1) to com.past9.phoneaos.habits.HabitMark("done", 1),
            today to com.past9.phoneaos.habits.HabitMark("done", 1),
            today.minusDays(2) to com.past9.phoneaos.habits.HabitMark("partial", 1),
            today.minusDays(3) to com.past9.phoneaos.habits.HabitMark("done", 1),
            today.minusDays(4) to com.past9.phoneaos.habits.HabitMark("paused", 1),
        ),
        2L to mapOf(today to com.past9.phoneaos.habits.HabitMark("done", 1), today.minusDays(1) to com.past9.phoneaos.habits.HabitMark("done", 1), today.minusDays(2) to com.past9.phoneaos.habits.HabitMark("done", 1)),
        3L to mapOf(today.minusDays(2) to com.past9.phoneaos.habits.HabitMark("done", 1), today.minusDays(4) to com.past9.phoneaos.habits.HabitMark("done", 1)),
    )

    @Test fun todayList() = shot("habits-today") {
        HabitsScreen(habits, marks, DayOfWeek.MONDAY, HabitActions(), today = today)
    }

    @Test fun weekGrid() = shot("habits-week") {
        HabitsScreen(habits, marks, DayOfWeek.MONDAY, HabitActions(), startTab = 1, today = today)
    }

    @Test fun detail() = shot("habits-detail") {
        HabitDetailSheet(
            habit = reading,
            marks = marks.getValue(reading.id),
            weekStart = DayOfWeek.MONDAY,
            today = today,
            onEdit = {},
            onArchive = {},
            onDismiss = {},
        )
    }

    private fun shot(name: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        androidx.compose.foundation.layout.Box(Modifier.padding(0.dp)) { content() }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(900)
        rule.onRoot().captureRoboImage(File("build/design/$name-${if (dark) "dark" else "light"}.png").path)
    }
}
