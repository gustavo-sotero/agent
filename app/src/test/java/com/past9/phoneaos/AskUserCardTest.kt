package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AnswerOutcome
import com.past9.phoneaos.agent.QuestionAnswer
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.AskUserCard
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1400dp-xxhdpi")
class AskUserCardTest {
    @get:Rule val rule = createComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun item(id: Long = 1, meta: JSONObject = JSONObject().put("options", JSONArray(listOf("A", "B", "No")))) =
        ChatItem(id = id, kind = "question", text = "Which one?", meta = meta.toString(), createdAt = 1L)

    private fun show(
        q: ChatItem = item(),
        onSubmit: (suspend (QuestionAnswer) -> AnswerOutcome)? = null,
        fallback: (String) -> Unit = {},
    ) {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) { AskUserCard(q, onSubmit = onSubmit, onFallbackAnswer = fallback) }
            }
        }
        rule.waitForIdle()
    }

    @Test fun singleTapAnswersImmediatelyAndLocksExpanded() {
        var picked: QuestionAnswer? = null
        show(onSubmit = { a -> picked = a; AnswerOutcome.Accepted("A") })
        rule.onNodeWithTag("ask-option-A").performClick()
        rule.waitUntil(5_000) { picked != null }
        assertEquals(listOf("A"), picked?.selected)
        rule.waitForIdle()
        rule.onNodeWithTag("ask-card").assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.chat_you_answered)).assertIsDisplayed()
        rule.onNodeWithTag("ask-option-A").assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithTag("ask-option-B").assertIsDisplayed().assertIsNotEnabled()
        assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasTestTag("ask-send")).fetchSemanticsNodes().size)
    }

    @Test fun sendingLocksControlsAndFailureRestoresRetryWithSelection() {
        val gate = CompletableDeferred<AnswerOutcome>()
        var calls = 0
        show(onSubmit = { calls++; if (calls == 1) gate.await() else AnswerOutcome.Accepted("B") })
        rule.onNodeWithTag("ask-option-B").performClick()
        rule.waitForIdle()
        // While sending all controls are disabled.
        rule.onNodeWithTag("ask-option-A").assertIsNotEnabled()
        rule.onNodeWithTag("ask-option-B").assertIsNotEnabled()
        gate.complete(AnswerOutcome.WriteFailed("disk full"))
        rule.waitUntil(5_000) { rule.onAllNodes(androidx.compose.ui.test.hasTestTag("ask-retry")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("disk full").assertIsDisplayed()
        rule.onNodeWithTag("ask-option-A").assertIsEnabled()
        rule.onNodeWithTag("ask-retry").performClick()
        rule.waitUntil(5_000) { calls == 2 }
        rule.waitForIdle()
        rule.onNodeWithTag("ask-option-B").assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithText(ctx.getString(R.string.chat_you_answered)).assertIsDisplayed()
    }

    @Test fun multipleShowsSendAndNoClearsOtherPicksAndCustom() {
        var sent: QuestionAnswer? = null
        val meta = JSONObject().put("options", JSONArray(listOf("A", "B", "No"))).put("multiple", true).put("allowCustom", true)
        show(item(meta = meta), onSubmit = { a -> sent = a; AnswerOutcome.Accepted("A, B") })
        rule.onNodeWithTag("ask-send").assertIsNotEnabled()
        rule.onNodeWithTag("ask-option-A").performClick()
        rule.onNodeWithTag("ask-option-B").performClick()
        rule.onNodeWithTag("ask-custom").performTextInput("mine")
        rule.waitForIdle()
        rule.onNodeWithTag("ask-send").assertIsEnabled()
        rule.onNodeWithTag("ask-option-No").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("ask-send").assertIsEnabled()
        rule.onNodeWithTag("ask-send").performClick()
        rule.waitUntil(5_000) { sent != null }
        assertEquals(listOf("No"), sent?.selected)
        assertNull(sent?.customText)
    }

    @Test fun multipleSendsSelectedAndTrimmedCustomInOptionOrder() {
        var sent: QuestionAnswer? = null
        val meta = JSONObject().put("options", JSONArray(listOf("A", "B", "No"))).put("multiple", true).put("allowCustom", true)
        show(item(meta = meta), onSubmit = { a -> sent = a; AnswerOutcome.Accepted("ok") })
        rule.onNodeWithTag("ask-option-B").performClick()
        rule.onNodeWithTag("ask-option-A").performClick()
        rule.onNodeWithTag("ask-custom").performTextInput("  hello  ")
        rule.waitForIdle()
        rule.onNodeWithTag("ask-send").performClick()
        rule.waitUntil(5_000) { sent != null }
        assertEquals(listOf("A", "B"), sent?.selected)
        assertEquals("hello", sent?.customText)
    }

    @Test fun legacyAnsweredCardStaysExpandedAndLocked() {
        val meta = JSONObject().put("options", JSONArray(listOf("A", "B"))).put("answer", "A")
        show(item(meta = meta))
        rule.onNodeWithText(ctx.getString(R.string.chat_you_answered)).assertIsDisplayed()
        rule.onNodeWithTag("ask-option-A").assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithTag("ask-option-B").assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithText(ctx.getString(R.string.chat_you_answered)).assertIsDisplayed()
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasTestTag("ask-send")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun multipleNoClearsWhenAnotherOptionOrCustomIsChosen() {
        val meta = JSONObject().put("options", JSONArray(listOf("A", "B", "No"))).put("multiple", true).put("allowCustom", true)
        var sent: QuestionAnswer? = null
        show(item(meta = meta), onSubmit = { a -> sent = a; AnswerOutcome.Accepted("ok") })
        rule.onNodeWithTag("ask-option-No").performClick()
        rule.onNodeWithTag("ask-option-No").assertIsOn()
        rule.onNodeWithTag("ask-option-A").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("ask-option-No").assertIsOff()
        rule.onNodeWithTag("ask-option-No").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("ask-option-A").assertIsOff()
        rule.onNodeWithTag("ask-custom").performTextInput("mine")
        rule.waitForIdle()
        rule.onNodeWithTag("ask-option-No").assertIsOff()
        rule.onNodeWithTag("ask-send").performClick()
        rule.waitUntil(5_000) { sent != null }
        assertEquals(listOf<String>(), sent?.selected)
        assertEquals("mine", sent?.customText)
    }

    @Test fun singleWithOtherWaitsForSendAndTypingClearsTheOption() {
        val meta = JSONObject().put("options", JSONArray(listOf("A", "B", "No"))).put("allowCustom", true)
        var sent: QuestionAnswer? = null
        show(item(meta = meta), onSubmit = { a -> sent = a; AnswerOutcome.Accepted("A") })
        rule.onNodeWithTag("ask-send").assertIsNotEnabled()
        rule.onNodeWithTag("ask-option-A").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("ask-option-A").assertIsSelected()
        assertNull("single with custom requires Send", sent)
        rule.onNodeWithTag("ask-custom").performTextInput("else")
        rule.waitForIdle()
        rule.onNodeWithTag("ask-option-A").assertIsNotSelected()
        rule.onNodeWithText("A").assertIsDisplayed()
        rule.onNodeWithTag("ask-send").assertIsEnabled().performClick()
        rule.waitUntil(5_000) { sent != null }
        assertEquals(listOf<String>(), sent?.selected)
        assertEquals("else", sent?.customText)
    }

    @Test fun conflictLocksTheCardWithoutARetry() {
        show(onSubmit = { AnswerOutcome.Conflict })
        rule.onNodeWithTag("ask-option-A").performClick()
        val gone = ctx.getString(R.string.question_no_longer_waiting)
        rule.waitForIdle()
        rule.waitUntil(5_000) { rule.onAllNodesWithText(gone).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(gone).assertIsDisplayed()
        rule.onNodeWithTag("ask-option-B").assertIsNotEnabled()
        assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasTestTag("ask-retry")).fetchSemanticsNodes().size)
    }

    @Test fun answeredSingleCustomShowsTheCustomLineOnce() {
        val meta = JSONObject().put("options", JSONArray(listOf("A", "B", "No"))).put("allowCustom", true)
            .put("answer", "Other: mine").put("custom", "mine")
        show(item(meta = meta))
        rule.onNodeWithTag("ask-option-A").assertIsDisplayed().assertIsNotEnabled()
        rule.onAllNodesWithText("Other: mine").assertCountEquals(1)
    }

    @Test fun answeredMultipleWithCustomStaysExpandedMarkedAndLocked() {
        val meta = JSONObject().put("options", JSONArray(listOf("A", "B", "No"))).put("multiple", true)
            .put("allowCustom", true).put("answer", "A, B, Other: mine")
            .put("answers", JSONArray(listOf("A", "B"))).put("custom", "mine")
        show(item(meta = meta))
        rule.onNodeWithTag("ask-option-A").assertIsDisplayed().assertIsNotEnabled().assertIsOn()
        rule.onNodeWithTag("ask-option-B").assertIsDisplayed().assertIsNotEnabled().assertIsOn()
        rule.onNodeWithTag("ask-option-No").assertIsDisplayed().assertIsNotEnabled().assertIsOff()
        rule.onNodeWithText("Other: mine").assertIsDisplayed()
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasTestTag("ask-send")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun draftSelectionAndCustomTextSurviveSavedStateRestore() {
        val meta = JSONObject().put("options", JSONArray(listOf("A", "B", "No"))).put("multiple", true).put("allowCustom", true)
        var sent: QuestionAnswer? = null
        val tester = StateRestorationTester(rule)
        tester.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    AskUserCard(item(id = 9, meta = meta), onSubmit = { a -> sent = a; AnswerOutcome.Accepted("ok") })
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("ask-option-B").performClick()
        rule.onNodeWithTag("ask-custom").performTextInput("mine")
        rule.waitForIdle()
        rule.onNodeWithTag("ask-send").assertIsEnabled()

        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        rule.onNodeWithTag("ask-option-B").assertIsOn()
        rule.onNodeWithTag("ask-custom").assertTextContains("mine")
        rule.onNodeWithTag("ask-send").assertIsEnabled().performClick()
        rule.waitUntil(5_000) { sent != null }
        assertEquals(listOf("B"), sent?.selected)
        assertEquals("mine", sent?.customText)
    }

    @Test fun multipleCardKeepsOpenBrowserAsASelectableOption() {
        var sent: QuestionAnswer? = null
        var browsed = 0
        val meta = JSONObject().put("options", JSONArray(listOf("Open browser", "A", "No"))).put("multiple", true)
        rule.setContent { AppTheme(dark = false) { Surface(Modifier.fillMaxSize()) {
            AskUserCard(question = item(meta = meta), title = "Needs you", why = "why",
                onBrowser = { browsed++ }, onSubmit = { a -> sent = a; AnswerOutcome.Accepted("ok") })
        } } }
        rule.onNodeWithTag("ask-option-Open browser").performClick()
        rule.onNodeWithTag("ask-send").performClick()
        rule.waitUntil(5_000) { sent != null }
        assertEquals(0, browsed)
        assertEquals(listOf("Open browser"), sent?.selected)
    }
}
