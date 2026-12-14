package com.past9.phoneaos

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.ui.screens.HabitActions
import com.past9.phoneaos.ui.screens.HabitsScreen
import com.past9.phoneaos.ui.screens.MemoryActions
import com.past9.phoneaos.ui.screens.MemoryScreen
import com.past9.phoneaos.ui.screens.PlaceActions
import com.past9.phoneaos.ui.screens.PlacesScreen
import com.past9.phoneaos.ui.screens.RoutineActions
import com.past9.phoneaos.ui.screens.RoutinesScreen
import com.past9.phoneaos.ui.screens.TriggerSheet
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.DayOfWeek

/**
 * UI audit 7 Dec 2026, step 26 (C.12): turning the phone used to close whichever sheet was open and take everything
 * typed into it. These cases open each form the way a user does, type, and rebuild the activity's saved state: the
 * sheet must come back on what was written, not on the row it started from.
 *
 * The plan says `activityRule.scenario.recreate()`. The suite has no test Activity and a compose rule's `setContent`
 * does not survive `recreate()`, so this follows the repo's own convention for the same event
 * (`BackAndInsetsTest.kt:64`, `HomeLimitsTest.kt:75`) — `StateRestorationTester.emulateSavedInstanceStateRestore()`,
 * which is exactly the saved-instance-state path a rotation takes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class FormRotationTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun s(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    @Test fun `a routine draft survives being rebuilt`() {
        val tester = StateRestorationTester(rule)
        tester.setContent { AppTheme(dark = false) { RoutinesScreen(emptyList(), RoutineActions()) } }
        rule.onNodeWithText(s(R.string.routines_new), useUnmergedTree = true).performClick()
        // A template fills the schedule too. "Bank watch" is an email routine with a search spec, not the daily 07:00 a
        // blank draft starts on, so the restored kind and spec really prove the schedule was saved (the old case
        // compared 07:00 with 07:00 and could not fail).
        rule.onNodeWithText("Bank watch").performClick()
        rule.onNodeWithContentDescription(s(R.string.routines_name)).performTextReplacement("Feed the cat")
        rule.onNodeWithContentDescription(s(R.string.routines_what)).performTextReplacement("Give the cat its dinner")

        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        rule.onNodeWithContentDescription(s(R.string.routines_name)).assertTextContains("Feed the cat")
        rule.onNodeWithContentDescription(s(R.string.routines_what)).assertTextContains("Give the cat its dinner")
        rule.onNodeWithText(s(R.string.routines_kind_email)).assertExists()
        rule.onNodeWithContentDescription(s(R.string.routines_gmail_search)).assertTextContains("from:alerts@mybank.co.za")
    }

    @Test fun `a habit started from a template survives being rebuilt`() {
        val tester = StateRestorationTester(rule)
        tester.setContent {
            AppTheme(dark = false) {
                HabitsScreen(emptyList(), emptyMap(), DayOfWeek.MONDAY, HabitActions())
            }
        }
        rule.onNodeWithText(s(R.string.habits_template_walk)).performClick()
        rule.onNodeWithContentDescription(s(R.string.tasks_title)).performTextReplacement("Evening walk")

        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        rule.onNodeWithContentDescription(s(R.string.tasks_title)).assertTextContains("Evening walk")
    }

    @Test fun `a memory page being written survives being rebuilt`() {
        val tester = StateRestorationTester(rule)
        tester.setContent { AppTheme(dark = false) { MemoryScreen(emptyList(), MemoryActions()) } }
        rule.onNodeWithText(s(R.string.memory_new_page), useUnmergedTree = true).performClick()
        rule.onNodeWithContentDescription(s(R.string.memory_title_field)).performTextReplacement("Groceries")
        rule.onNodeWithContentDescription(s(R.string.memory_body)).performTextReplacement("Milk and bread")

        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        rule.onNodeWithContentDescription(s(R.string.memory_title_field)).assertTextContains("Groceries")
        rule.onNodeWithContentDescription(s(R.string.memory_body)).assertTextContains("Milk and bread")
    }

    @Test fun `a place being written survives being rebuilt`() {
        val tester = StateRestorationTester(rule)
        tester.setContent {
            AppTheme(dark = false) {
                PlacesScreen(emptyList(), emptyList(), com.past9.phoneaos.places.PlaceEnvironment(playServices = true, fineLocation = true, backgroundLocation = true, locationEnabled = true), PlaceActions())
            }
        }
        rule.onNodeWithContentDescription(s(R.string.places_new)).performClick()
        rule.onNodeWithContentDescription(s(R.string.places_name)).performTextReplacement("Home")
        rule.onNodeWithContentDescription(s(R.string.places_field_address)).performTextReplacement("Rua A, 10")

        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        rule.onNodeWithContentDescription(s(R.string.places_name)).assertTextContains("Home")
        rule.onNodeWithContentDescription(s(R.string.places_field_address)).assertTextContains("Rua A, 10")
    }

    @Test fun `a trigger being written survives being rebuilt`() {
        val tester = StateRestorationTester(rule)
        val place = PlaceRow(id = 1, name = "Home", lat = 0.0, lng = 0.0, createdAt = 0L)
        tester.setContent { AppTheme(dark = false) { TriggerSheet(place, emptyList(), PlaceActions(), onDismiss = {}) } }
        rule.onNodeWithText(s(R.string.places_add_trigger)).performClick()
        rule.onNodeWithContentDescription(s(R.string.places_trigger_text)).performTextReplacement("Take the bin out")
        rule.onNodeWithContentDescription(s(R.string.places_trigger_cooldown)).performTextReplacement("45")

        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        rule.onNodeWithContentDescription(s(R.string.places_trigger_text)).assertTextContains("Take the bin out")
        rule.onNodeWithContentDescription(s(R.string.places_trigger_cooldown)).assertTextContains("45")
    }
}
