package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ActSource
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.agent.ChatAct
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.tools.breakdown.ProposedStep
import com.past9.phoneaos.ui.cards.StepProposal
import com.past9.phoneaos.ui.cards.StepProposalCard
import com.past9.phoneaos.ui.openui.LocalOpenUiTarget
import com.past9.phoneaos.ui.openui.OpenUiTarget
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * "Add all" sends its instruction and nothing else, and a second tap sends nothing (audit C.1). The card has no
 * reference to the composer, so what leaves it is the whole text that travels; the wiring that keeps photos and
 * documents in the box is pinned in `PlanWiringGuardTest` (MainActivity routes a step proposal through `sendQuiet`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class StepProposalKeepsAttachmentsTest {
    @get:Rule val rule = createComposeRule()

    private val steps = listOf(
        ProposedStep("Book the van", 10, "easy", ""),
        ProposedStep("Pack the kitchen", 45, "medium", "Book the van"),
    )

    @Test fun addAllSendsTheInstructionAndNothingElse() {
        val sent = mutableListOf<String>()
        var meta by mutableStateOf("{}")
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalOpenUiTarget provides OpenUiTarget(7L, meta) { src ->
                    // What MainActivity does for a step proposal: the instruction travels, nothing else does.
                    sent += src.text
                    meta = ChatAct.mark(meta, src.key, ChatAct.SENT, 1_765_100_000_000L)
                }) {
                    StepProposalCard("Move house", steps, { sent += it })
                }
            }
        }

        rule.onNodeWithText("Add all").performClick()

        assertEquals(1, sent.size)
        assertEquals(StepProposal.prompt(StepProposal.ADD_ALL, "Move house", steps), sent.first())
        assertFalse(sent.first().contains("Attached document"))

        // The label the user read is still there, and the answer cannot fire again.
        rule.onNodeWithText("Add all").assertIsDisplayed()
        rule.onNodeWithText("Add all").assertIsNotEnabled()
        assertEquals(1, sent.size)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h1600dp-xxhdpi")
    fun addAllInTheChatSendsOnlyTheInstructionAndLeavesAttachmentsAndDocsInTheBox() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sent = mutableListOf<ActSource>()
        val meta = JSONObject().put("steps", JSONArray().apply {
            put(JSONObject().put("title", "Book the van").put("estimate_min", 10).put("difficulty", "easy"))
            put(JSONObject().put("title", "Pack the kitchen").put("estimate_min", 45).put("difficulty", "medium").put("prereq", "Book the van"))
        }).toString()
        val item = ChatItem(id = 7L, kind = "proposal", text = "Move house", meta = meta, createdAt = 1_765_100_000_000L)
        rule.setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    ChatScreen(
                        items = listOf(item), status = AgentStatus(), agentName = "Hina", userName = "Ayanda",
                        browserLive = false, draft = "Still typing", onDraft = {},
                        actions = ChatActions(
                            // The composer path is wired too: it must not be what the proposal uses.
                            onSend = { sent += ActSource(0, "composer", it, "composer", it) },
                            onStepProposal = { src -> sent += src },
                        ),
                        attachments = listOf("/tmp/not-a-real-photo.jpg"),
                        docs = listOf("notes.txt"),
                    )
                }
            }
        }
        rule.waitForIdle()
        val photoLabel = ctx.getString(R.string.chat_photo_to_send) + " 1"
        rule.onNodeWithContentDescription(photoLabel).assertExists()
        rule.onNodeWithText("notes.txt").assertExists()
        rule.onNodeWithText("Add all").performClick()
        rule.waitForIdle()

        assertEquals(1, sent.size)
        assertEquals(StepProposal.prompt(StepProposal.ADD_ALL, "Move house", steps), sent.single().text)
        assertFalse("the instruction never carries the document", sent.single().text.contains("notes.txt"))
        assertFalse("the instruction never carries the picture", sent.single().text.contains("not-a-real-photo"))
        // The card never touches the composer: both stay in the box for the next message.
        rule.onNodeWithContentDescription(photoLabel).assertExists()
        rule.onNodeWithText("notes.txt").assertExists()
    }

    @Test fun aFailedAnswerCanBeTriedAgain() {
        val sent = mutableListOf<String>()
        var meta by mutableStateOf("{}")
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalOpenUiTarget provides OpenUiTarget(7L, meta) { src ->
                    sent += src.text
                    meta = ChatAct.mark(meta, src.key, ChatAct.FAILED, 1_765_100_000_000L)
                }) {
                    StepProposalCard("Move house", steps, { sent += it })
                }
            }
        }

        rule.onNodeWithText("Add all").performClick()
        rule.onNodeWithText("Tap to retry").assertIsDisplayed()
        rule.onNodeWithText("Add all").performClick()
        assertEquals(2, sent.size)
    }
}
