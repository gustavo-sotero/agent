package com.past9.phoneaos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.people.Person
import com.past9.phoneaos.ui.screens.PersonActions
import com.past9.phoneaos.ui.screens.PersonRoute
import com.past9.phoneaos.ui.screens.PersonUi
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Loading, ready, missing and unreadable are four different screens — and none of them pops itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PersonStatesTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private fun show(state: PersonUi, back: () -> Unit = {}) {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize()) {
                        PersonRoute(state, logs = emptyList(), logCount = 0, actions = PersonActions(onBack = back))
                    }
                }
            }
        }
    }

    @Test
    fun loadingShowsAProgressStateNotAnEmptyOne() {
        show(PersonUi.Loading)
        rule.onNodeWithTag("person-loading").assertIsDisplayed()
        rule.onNodeWithText(str(R.string.person_timeline_empty)).assertDoesNotExist()
    }

    @Test
    fun missingExplainsItselfAndOffersBack() {
        var backs = 0
        show(PersonUi.Missing) { backs++ }
        rule.onNodeWithText(str(R.string.person_missing_title)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.ui_back)).performClick()
        assertEquals(1, backs)
    }

    @Test
    fun corruptSaysTheRowCannotBeRead() {
        show(PersonUi.Corrupt(7))
        rule.onNodeWithText(str(R.string.person_corrupt_title)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.person_corrupt_line)).assertIsDisplayed()
        // Still a page, not a dead end: the header's back control is there.
        rule.onNodeWithContentDescription(str(R.string.ui_back)).assertExists()
    }

    @Test
    fun switchingPersonNeverShowsThePreviousOne() {
        val state = androidx.compose.runtime.mutableStateOf<PersonUi>(PersonUi.Ready(Person(id = 3, name = "Ada")))
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize()) {
                        PersonRoute(state.value, logs = emptyList(), logCount = 0, actions = PersonActions())
                    }
                }
            }
        }
        rule.onNodeWithText("Ada").assertIsDisplayed()
        rule.runOnUiThread { state.value = PersonUi.Ready(Person(id = 4, name = "Grace")) }
        rule.waitForIdle()
        rule.onNodeWithText("Grace").assertIsDisplayed()
        rule.onNodeWithText("Ada").assertDoesNotExist()
    }

    @Test
    fun readyShowsThePerson() {
        show(PersonUi.Ready(Person(id = 3, name = "Ada")))
        rule.onNodeWithText("Ada").assertIsDisplayed()
    }
}
