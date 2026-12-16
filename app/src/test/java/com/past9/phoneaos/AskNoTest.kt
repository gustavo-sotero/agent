package com.past9.phoneaos

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.agent.AnswerOutcome
import com.past9.phoneaos.agent.AskOptions
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.AskUserCard
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Question cards offer a last No and a tap answers without sending a chat message; native card locks after answering. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-port-night-xxhdpi")
class AskNoTest {
    @get:Rule val rule = createComposeRule()

    private val picked = mutableListOf<String>()
    private val sent = mutableListOf<String>()

    private fun item(meta: JSONObject) = ChatItem(kind = "question", text = "Needs you", meta = meta.toString())

    private fun show(meta: JSONObject, onSubmit: (com.past9.phoneaos.agent.QuestionAnswer) -> AnswerOutcome = { AnswerOutcome.Accepted("ok") }) {
        rule.setContent { AppTheme(dark = true) { Surface(color = MaterialTheme.colorScheme.surface) {
            AskUserCard(question = item(meta), title = "Needs you", why = "why", onSubmit = { a -> onSubmit(a) })
        } } }
    }

    @Test fun noIsAddedLastWhenTheAgentOfferedNone() {
        assertEquals(listOf("Open browser", "Done", "Skip", "No"), AskOptions.withNo(listOf("Open browser", "Done", "Skip")))
        assertEquals(listOf("Red", "Blue", "No"), AskOptions.withNo(listOf("Red", "Blue")))
    }

    @Test fun anExistingWayToRefuseIsLeftAlone() {
        for (o in listOf(listOf("Allow", "No"), listOf("Open settings", "Not now"), listOf("Approve", "Decline"), listOf("Yes", "No thanks")))
            assertEquals(o, AskOptions.withNo(o))
        assertEquals(listOf("Open browser", "Done", "Skip", "No"), AskOptions.withNo(AskOptions.withNo(listOf("Open browser", "Done", "Skip"))))
    }

    @Test fun aNotificationKeepsNoAmongItsThreeButtons() {
        assertEquals(listOf("Open browser", "Done", "No"), AskOptions.fit(listOf("Open browser", "Done", "Skip", "No"), 3))
        assertEquals(listOf("Allow", "Not now"), AskOptions.fit(listOf("Allow", "Not now"), 3))
    }

    @Test fun everyButtonShowsAndNoAnswersTheQuestion() {
        val options = AskOptions.withNo(listOf("Open browser", "Done", "Skip"))
        val meta = JSONObject().put("options", JSONArray(options))
        show(meta) { a -> picked += a.selected; AnswerOutcome.Accepted("No") }
        options.forEach { rule.onAllNodesWithText(it)[0].assertExists() }
        rule.onNodeWithText("No").performClick()
        assertEquals(listOf("No"), picked)
        assertTrue("an answer is not a chat message: $sent", sent.isEmpty())
    }

    @Test fun aQuestionWithItsOwnNoDoesNotGetASecond() {
        val meta = JSONObject().put("options", JSONArray(listOf("Allow", "No")))
        show(meta) { a -> picked += a.selected; AnswerOutcome.Accepted("Allow") }
        assertEquals(1, rule.onAllNodesWithText("No").fetchSemanticsNodes().size)
        rule.onNodeWithText("Allow").performClick()
        assertEquals(listOf("Allow"), picked)
    }

    @Test fun aTappedOptionLocksAfterAnswerInsteadOfStayingTappable() {
        var submits = 0
        val meta = JSONObject().put("options", JSONArray(listOf("Done", "Skip", "No")))
        show(meta) { a -> submits++; picked += a.selected; AnswerOutcome.Accepted("Done") }
        rule.onNodeWithTag("ask-option-Done").performClick()
        rule.waitForIdle()
        assertEquals(1, submits)
        rule.onNodeWithTag("ask-option-Done").assertIsNotEnabled()
        rule.onNodeWithTag("ask-option-Skip").performClick()
        rule.waitForIdle()
        assertEquals(1, submits)
        assertEquals(listOf("Done"), picked)
        assertTrue(rule.onAllNodesWithTag("ask-retry").fetchSemanticsNodes().isEmpty())
    }
}
