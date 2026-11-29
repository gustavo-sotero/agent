package com.past9.phoneaos

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.past9.phoneaos.agent.AgentStatus
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.MentionNotice
import com.past9.phoneaos.ui.ComposerActions
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.screens.MentionSent
import com.past9.phoneaos.ui.screens.MessageComposer
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every bound the chat applies says so, and what it hid is one tap away: the tail of a command's output, the 240dp
 * "Sent to" chip, the deadline a send gives up at, and the document limit before a document is attached.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatLimitDisclosureTest {
    @get:Rule val compose = createComposeRule()
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    private fun output(): String = (1..12).joinToString("\n") { "line-%02d of the command".format(it) }

    private fun chat(items: List<ChatItem>, actions: ChatActions = ChatActions()) {
        compose.setContent {
            AppTheme(dark = false) {
                var draft by mutableStateOf("")
                ChatScreen(items, AgentStatus(), "Hina", "Ayanda", false, draft, { draft = it }, actions)
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun truncatedMessageAndOutputExpand() {
        // A machine step: the last eight lines are what fits, the whole output is one tap away.
        val step = ChatItem(id = 3, kind = "activity", text = "Listed the folder",
            meta = org.json.JSONObject().put("tool", "machine").put("result", output()).toString())
        chat(listOf(step))

        compose.onNodeWithText(step.text).performClick()
        compose.waitForIdle()

        // The first line of a twelve-line output is not shown until he asks for it.
        assertTrue(compose.onAllNodesWithText("line-01 of the command").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText(s(R.string.ui_show_more)).performClick()
        compose.waitForIdle()
        // Expanded: the control flips to Show less and the whole output is now on screen.
        compose.onNodeWithText(s(R.string.ui_show_less)).assertExists()
        compose.onNodeWithText("line-01 of the command", substring = true).assertExists()
    }

    @Test
    fun sentToChipWrapsInsteadOfClipping() {
        val said = "the quarterly numbers for the whole group, every region, every product line, and the note that goes with them"
        compose.setContent {
            AppTheme(dark = false) {
                Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
                    Column {
                        MentionSent(MentionNotice(project = "p1", name = "Hina", chat = "c1", fresh = false, said = said)) {}
                    }
                }
            }
        }
        compose.waitForIdle()
        // Two lines instead of one clipped one: the chip grows rather than cutting the sentence off.
        compose.onNodeWithText(said, substring = true).assertExists().assertHeightIsAtLeast(28.dp)
    }

    @Test
    fun giveUpDeadlineIsDisclosed() {
        compose.setContent {
            AppTheme(dark = false) {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    MessageComposer("Half a thought", {}, false, ComposerActions(onSend = {}), emptyList(), sending = true)
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_send_deadline)).assertExists()
    }

    @Test
    fun documentCapIsStatedBeforeAttach() {
        var picked = 0
        compose.setContent {
            AppTheme(dark = false) {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    MessageComposer("", {}, false, ComposerActions(onSend = {}, onAttachDoc = { picked++ }), emptyList())
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(s(R.string.chat_attach)).performClick()
        compose.waitForIdle()
        // The limit is in the sheet, at the tap that attaches, not after the document is already in.
        compose.onNodeWithText(s(R.string.chat_doc_cap), substring = true).assertExists()
    }
}
