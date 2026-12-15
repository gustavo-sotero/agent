package com.past9.phoneaos

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.screens.DndLiftChooser
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The DND rows answer a question, and they cannot pretend to work without notification-policy access. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ReliabilityDndTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int) = ctx.getString(id)

    private fun show(ok: Boolean, lift: String = "on", onPick: (String) -> Unit = {}) {
        rule.setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column { DndLiftChooser(ok, lift, onPick) }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun theQuestionAndBothAnswersAreVisible() {
        show(true)
        rule.onNodeWithText(s(R.string.rel_dnd_lift_question)).assertExists()
        rule.onNodeWithText(s(R.string.rel_dnd_lift_yes)).assertExists()
        rule.onNodeWithText(s(R.string.rel_dnd_lift_no)).assertExists()
        rule.onNodeWithText(s(R.string.rel_dnd_lift_help)).assertExists()
    }

    @Test fun withoutAccessTheAnswersAreDisabledAndTheReasonIsShown() {
        show(false)
        rule.onNodeWithTag("dnd-lift-yes").assertIsNotEnabled()
        rule.onNodeWithTag("dnd-lift-no").assertIsNotEnabled()
        rule.onNodeWithText(s(R.string.rel_dnd_access_help)).assertExists()
    }

    @Test fun withAccessTheAnswerIsPersisted() {
        var picked: String? = null
        show(true, onPick = { picked = it })
        rule.onNodeWithTag("dnd-lift-no").assertIsEnabled().performClick()
        assertEquals("off", picked)
    }
}
