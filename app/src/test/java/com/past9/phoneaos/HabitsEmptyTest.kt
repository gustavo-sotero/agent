package com.past9.phoneaos

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.ui.screens.HabitActions
import com.past9.phoneaos.ui.screens.HabitsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** C: an empty habits screen still offers a first step, and each template opens the editor already filled. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1400dp-xxhdpi")
class HabitsEmptyTest {
    @get:Rule val rule = createComposeRule()

    private fun empty() {
        rule.setContent {
            AppTheme {
                HabitsScreen(
                    habits = emptyList(),
                    marks = emptyMap(),
                    weekStart = DayOfWeek.MONDAY,
                    actions = HabitActions(),
                    today = LocalDate.of(2026, 11, 27),
                )
            }
        }
    }

    @Test fun waterTemplateOpensEightGlassesInAWindow() {
        empty()
        rule.onNodeWithText("Drink water").performClick()
        rule.onNodeWithText("glasses").assertExists()
        rule.onNodeWithText("8").assertExists()
    }

    @Test fun walkTemplateOpensAtSix() {
        empty()
        rule.onNodeWithText("Walk").performClick()
        rule.onNodeWithText("18:00").assertExists()
    }

    @Test fun readTemplateOpensAtNine() {
        empty()
        rule.onNodeWithText("Read").performClick()
        rule.onNodeWithText("21:00").assertExists()
    }

    @Test fun theEmptyActionStillOpensABlankEditor() {
        empty()
        rule.onNodeWithText("Create a habit").performClick()
        rule.onNodeWithText("08:00").assertExists()
    }
}
