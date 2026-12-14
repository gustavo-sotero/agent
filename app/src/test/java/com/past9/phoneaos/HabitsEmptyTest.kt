package com.past9.phoneaos

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithTag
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

    @Test fun theOneAddPlaceStillOpensABlankEditor() {
        empty()
        // One place to add, not two: the empty state offers the templates, not a second "New habit" (plan step 28).
        rule.onAllNodesWithTag("habits-add").assertCountEquals(1)
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        rule.onAllNodesWithText(app.getString(R.string.habits_new), useUnmergedTree = true).assertCountEquals(1)
        rule.onNodeWithTag("habits-add").performClick()
        rule.onNodeWithText("08:00").assertExists()
    }
}
