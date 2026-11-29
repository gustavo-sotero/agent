package com.past9.phoneaos

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.screens.TaskActions
import com.past9.phoneaos.ui.screens.TasksScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Next-step mode is a global switch: with it on, a goal shows exactly one row — its next eligible step — and
 * the rest stay one tap away behind "Show all steps". With it off, the same goal shows every step.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1400dp-xxhdpi")
class NextStepScreenTest {
    @get:Rule val composeRule = createComposeRule()

    private val now = System.currentTimeMillis()

    private val goal = GoalRow(id = 7, title = "Move house", status = "open", createdAt = now)

    /** The first step is open; the second is blocked on it, so it is never "next". */
    private val steps = listOf(
        TaskRow(id = 71, goalId = 7, title = "Book the van", owner = "user", status = "todo", order = 0, estimateMin = 10, createdAt = now, updatedAt = now),
        TaskRow(id = 72, goalId = 7, title = "Pack the kitchen", owner = "user", status = "todo", order = 1, estimateMin = 45, prereq = "Book the van", createdAt = now, updatedAt = now),
    )

    @Test fun onlyOneStepShownWhenTheSwitchIsOn() {
        RuntimeEnvironment.setQualifiers("w390dp-h1400dp-xxhdpi")
        composeRule.setContent { AppTheme { TasksScreen(goals = listOf(goal), tasks = steps, actions = TaskActions(), nextOnly = true) } }
        composeRule.onNodeWithText("Book the van").assertIsDisplayed()
        composeRule.onNodeWithText("Pack the kitchen").assertDoesNotExist()
    }

    @Test fun everyStepShownWhenTheSwitchIsOff() {
        RuntimeEnvironment.setQualifiers("w390dp-h1400dp-xxhdpi")
        composeRule.setContent { AppTheme { TasksScreen(goals = listOf(goal), tasks = steps, actions = TaskActions(), nextOnly = false) } }
        composeRule.onNodeWithText("Book the van").assertIsDisplayed()
        composeRule.onNodeWithText("Pack the kitchen").assertIsDisplayed()
    }
}
