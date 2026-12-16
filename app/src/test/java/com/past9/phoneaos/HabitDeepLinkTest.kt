package com.past9.phoneaos

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.ui.Routes
import com.past9.phoneaos.ui.screens.HabitActions
import com.past9.phoneaos.ui.screens.HabitsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Calendar habit line deep-link: route builder and HabitsScreen(initialHabitId) semantics. The NavHost argument
 * parsing itself is device wiring; this pins the route contract and the screen's open-once/fallback behaviour.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1400dp-xxhdpi")
class HabitDeepLinkTest {
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<android.content.Context>()

    private val habit = HabitRow(id = 42, title = "Drink water", frequency = "daily", preferredTime = "08:00", createdAt = 0L)

    @Test fun routeBuilderAndPlainRouteStayCompatible() {
        assertEquals("habits", Routes.Habits)
        assertEquals("habits?habitId={habitId}", Routes.HabitsPattern)
        assertEquals("habits?habitId=42", Routes.habitsWith(42))
        assertTrue(Routes.HabitsPattern.startsWith(Routes.Habits + "?"))
    }

    @Test fun initialHabitIdOpensItsDetailSheet() {
        rule.setContent {
            AppTheme {
                HabitsScreen(
                    habits = listOf(habit),
                    marks = emptyMap(),
                    weekStart = DayOfWeek.MONDAY,
                    actions = HabitActions(),
                    today = LocalDate.of(2026, 12, 15),
                    initialHabitId = 42L,
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText(app.getString(R.string.habits_edit)).assertIsDisplayed()
        // The detail sheet is scrollable; the history section (drawn uppercase by SectionHeader) sits below the fold.
        rule.onNodeWithText(app.getString(R.string.habits_history).uppercase(), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
    }

    @Test fun missingHabitIdFallsBackToList() {
        rule.setContent {
            AppTheme {
                HabitsScreen(
                    habits = listOf(habit),
                    marks = emptyMap(),
                    weekStart = DayOfWeek.MONDAY,
                    actions = HabitActions(),
                    today = LocalDate.of(2026, 12, 15),
                    initialHabitId = 999L,
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Drink water").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText(app.getString(R.string.habits_edit)).fetchSemanticsNodes().size)
    }

    @Test fun plainRouteLeavesListOnly() {
        rule.setContent {
            AppTheme {
                HabitsScreen(
                    habits = listOf(habit),
                    marks = emptyMap(),
                    weekStart = DayOfWeek.MONDAY,
                    actions = HabitActions(),
                    today = LocalDate.of(2026, 12, 15),
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Drink water").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText(app.getString(R.string.habits_edit)).fetchSemanticsNodes().size)
    }
}
