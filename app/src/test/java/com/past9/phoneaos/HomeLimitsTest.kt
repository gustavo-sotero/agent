package com.past9.phoneaos

import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.screens.HomeActions
import com.past9.phoneaos.ui.screens.HomeScreen
import com.past9.phoneaos.ui.screens.HomeState
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Home says exactly how much it is hiding and lets the person widen it, and that widening survives a rotation
 * (D11): two of N needs, and the one-step focus mode as a visible toggle with its explanation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1400dp-xxhdpi")
class HomeLimitsTest {
    @get:Rule val rule = createComposeRule()

    private val now = System.currentTimeMillis()

    private fun s(id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<android.app.Application>().getString(id, *args)

    private fun questions(n: Int) = (1..n).map { i ->
        ChatItem(id = i.toLong(), kind = "question", text = "Question $i?",
            meta = """{"options":["Yes","No"]}""", createdAt = now + i)
    }

    private fun todos() = listOf(
        TaskRow(id = 21, title = "Open the boxes", owner = "user", status = "todo", order = 1, createdAt = 0, updatedAt = 0),
        TaskRow(id = 22, title = "Fill the shelves", owner = "user", status = "todo", order = 2, createdAt = 0, updatedAt = 0),
    )

    private fun home(state: HomeState, tester: StateRestorationTester? = null) {
        val content: @androidx.compose.runtime.Composable () -> Unit = {
            AppTheme(dark = false) { HomeScreen(state, HomeActions()) }
        }
        if (tester != null) tester.setContent(content) else rule.setContent(content)
        rule.waitForIdle()
    }

    @Test
    fun homeShowsExactHiddenCountAndExpands() {
        home(HomeState(items = questions(7), now = now))
        rule.onNodeWithText("Showing 2 of 7").assertExists()
        rule.onNodeWithText("Question 6?").assertDoesNotExist()

        rule.onNodeWithText(s(R.string.home_show_all)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Showing 7 of 7").assertExists()
        rule.onNodeWithText(s(R.string.home_show_fewer)).assertExists()
        assertEquals(7, questions(7).size)
    }

    @Test
    fun everyNeedIsAlreadyShownWithoutACountLine() {
        home(HomeState(items = questions(2), now = now))
        rule.onNodeWithText("Showing 2 of 2").assertDoesNotExist()
        // Nothing is hidden, so there is no Show all to offer.
        rule.onNodeWithText(s(R.string.home_show_all)).assertDoesNotExist()
    }

    @Test
    fun expandedNeedsSurviveRotation() {
        val tester = StateRestorationTester(rule)
        home(HomeState(items = questions(7), now = now), tester)
        rule.onNodeWithText("Showing 2 of 7").assertExists()
        rule.onNodeWithText(s(R.string.home_show_all)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Showing 7 of 7").assertExists()

        // Rotation: the remembered widening is part of the saved UI state.
        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        rule.onNodeWithText("Showing 7 of 7").assertExists()
        rule.onNodeWithText(s(R.string.home_show_fewer)).assertExists()
        rule.onNodeWithText(s(R.string.home_show_all)).assertDoesNotExist()

        // And it can be folded back.
        rule.onNodeWithText(s(R.string.home_show_fewer)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Showing 2 of 7").assertExists()
    }

    @Test
    fun generalFocusIsAToggleWithExplanation() {
        home(HomeState(tasks = todos(), now = now, focusNextOnly = true))
        // The mode says what it is instead of looking like a short list.
        rule.onNodeWithText(s(R.string.home_focus_banner)).assertExists()
        rule.onNodeWithText("Open the boxes").assertExists()
        rule.onNodeWithText("Fill the shelves").assertDoesNotExist()

        rule.onNodeWithText(s(R.string.home_show_all)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Fill the shelves").assertExists()
        rule.onNodeWithText(s(R.string.home_show_one)).assertExists()
    }

    @Test
    fun focusToggleSurvivesRotation() {
        val tester = StateRestorationTester(rule)
        home(HomeState(tasks = todos(), now = now, focusNextOnly = true), tester)
        rule.onNodeWithText(s(R.string.home_show_all)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Fill the shelves").assertExists()

        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        // Still widened after rotation; the banner stays because the setting is still on.
        rule.onNodeWithText("Fill the shelves").assertExists()
        rule.onNodeWithText(s(R.string.home_show_one)).assertExists()
        rule.onNodeWithText(s(R.string.home_focus_banner)).assertExists()
    }
}
