package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.ComposerActions
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.screens.MentionChip
import com.past9.phoneaos.ui.screens.MentionSent
import com.past9.phoneaos.ui.screens.MessageComposer
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Send control as TalkBack meets it (part B5 of the UI/UX remediation). It used to be a bare 44dp box driven by a
 * pointer gesture, so nothing could be discovered or pressed without sight. Now it is one button with the state it is
 * really in, a full 48dp target, and one normal tap — an accessibility click can never turn into a voice reply.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatAccessibilityTest {
    @get:Rule val rule = createComposeRule()

    private fun s(id: Int): String = ApplicationProvider.getApplicationContext<android.app.Application>().getString(id)

    private val ready = ComposerActions(onSend = {}, onSendVoice = {})

    private fun show(draft: String, actions: ComposerActions = ready, working: Boolean = false, sending: Boolean = false,
                     waiting: Boolean = false, modelLabel: String = "", onModel: (() -> Unit)? = null) {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    MessageComposer(draft, {}, working, actions, emptyList(), sending = sending, waiting = waiting, modelLabel = modelLabel, onModel = onModel)
                }
            }
        }
        rule.waitForIdle()
    }

    private data class St(val draft: String, val working: Boolean = false, val sending: Boolean = false, val waiting: Boolean = false)

    @Test fun sendStateSemanticsAndTargets() {
        var st by androidx.compose.runtime.mutableStateOf(St("hello", waiting = true))
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    MessageComposer(st.draft, {}, st.working, ready, emptyList(), sending = st.sending, waiting = st.waiting)
                }
            }
        }
        rule.waitForIdle()
        // Words plus a dictation still being written down: not yet, and it says what it is waiting for.
        rule.onNodeWithContentDescription(s(R.string.chat_preparing_voice)).assertIsNotEnabled().assertHeightIsAtLeast(48.dp)

        // Words while the agent is busy: Send, still allowed.
        st = St("hello", working = true); rule.waitForIdle()
        rule.onNodeWithContentDescription(s(R.string.chat_send)).assertIsEnabled().assertHeightIsAtLeast(48.dp)

        // Nothing to send while the agent works: Stop.
        st = St("", working = true); rule.waitForIdle()
        rule.onNodeWithContentDescription(s(R.string.chat_stop)).assertIsEnabled().assertHeightIsAtLeast(48.dp)

        // A message on its way, nothing typed: a disabled spinner, named.
        st = St("", sending = true); rule.waitForIdle()
        rule.onNodeWithContentDescription(s(R.string.chat_sending)).assertIsNotEnabled().assertHeightIsAtLeast(48.dp)

        // Idle and empty: Send, disabled, and it explains the gesture it offers.
        st = St(""); rule.waitForIdle()
        rule.onNodeWithContentDescription(s(R.string.chat_send)).assertIsNotEnabled().assertWidthIsAtLeast(48.dp)
    }

    @Test fun accessibilityClickUsesTheNormalTapOnly() {
        var sent: String? = null
        var voiced = 0
        show("hello", ComposerActions(onSend = { sent = it }, onSendVoice = { voiced++ }))
        rule.onNodeWithContentDescription(s(R.string.chat_send)).performClick()
        assertEquals("hello", sent)
        assertEquals(0, voiced)
    }

    @Test fun stopWhenNothingToSendStopsInsteadOfSending() {
        var stops = 0
        var sent: String? = null
        show("", ComposerActions(onSend = { sent = it }, onSendVoice = {}, onStop = { stops++ }), working = true)
        rule.onNodeWithContentDescription(s(R.string.chat_stop)).performClick()
        assertEquals(1, stops)
        assertEquals(null, sent)
    }

    @Test fun modelChipVisualIsCompactAndTargetIs48dp() {
        var opens = 0
        show("hi", modelLabel = "GPT-5", onModel = { opens++ })
        val chip = rule.onNodeWithText("GPT-5")
        chip.assertHeightIsAtLeast(48.dp)
        chip.assertWidthIsAtLeast(48.dp)
        chip.performClick()
        assertEquals(1, opens)
    }

    @Test fun staleQuestionDoesNotHideStop() {
        var stops = 0
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    ChatScreen(
                        listOf(ChatItem(id = 1, kind = "question", text = "Continue?", meta = """{"options":["Yes"]}""", createdAt = System.currentTimeMillis())),
                        com.past9.phoneaos.agent.AgentStatus(working = true, label = "Reading the page"),
                        "Hina", "Ayanda", false, "", {}, ChatActions(onStop = { stops++ }),
                    )
                }
            }
        }
        rule.waitForIdle()
        // An unanswered question left behind by an earlier process used to suppress the whole working line.
        rule.onNodeWithTag("working-stop").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("working-stop").performClick()
        assertEquals(1, stops)
    }

    @Test fun stopStaysReachableWhileTyping() {
        var stops = 0
        var draft by androidx.compose.runtime.mutableStateOf("half a thought")
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    ChatScreen(
                        listOf(ChatItem(id = 1, kind = "agent", text = "On it.", meta = "{}", createdAt = System.currentTimeMillis())),
                        com.past9.phoneaos.agent.AgentStatus(working = true, label = "Reading the page"),
                        "Hina", "Ayanda", false, draft, { draft = it }, ChatActions(onStop = { stops++ }),
                    )
                }
            }
        }
        rule.waitForIdle()
        // The working line owns Stop, so a typed draft can no longer hide the only way out of a running turn.
        rule.onNodeWithTag("working-stop").assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals(s(R.string.chat_stop))
        // And Send still says Send with text in the box: the exit was added, not traded.
        rule.onNodeWithContentDescription(s(R.string.chat_send)).assertIsEnabled()
        rule.onNodeWithTag("working-stop").performClick()
        assertEquals(1, stops)
    }

    /**
     * The folded steps line is one button (named, expanded state, 48dp), and both @-mention actions are named with
     * 48dp targets, so TalkBack can fold the log and take a project off the message.
     */
    @Test fun stepsAndMentionTargetsAre48dp() {
        val now = System.currentTimeMillis()
        var removed = 0
        var opened = 0
        val project = com.past9.phoneaos.remote.MentionProject("p1", "Acme", emptyList(), "tasks", "teal", "", 0)
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Column {
                        MentionChip(project, onRemove = { removed++ })
                        MentionSent(com.past9.phoneaos.remote.MentionNotice("p1", "Acme", "pc1", fresh = false, said = "Plan the launch"), onOpen = { opened++ })
                        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
                            ChatScreen(
                                listOf(
                                    ChatItem(id = 1, kind = "activity", text = "Searched the web", meta = """{"tool":"search"}""", createdAt = now),
                                    ChatItem(id = 2, kind = "activity", text = "Read the page", meta = """{"tool":"browser"}""", createdAt = now + 1),
                                ),
                                com.past9.phoneaos.agent.AgentStatus(), "Hina", "Ayanda", false, "", {}, ChatActions(),
                            )
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("chat-steps").assertHeightIsAtLeast(48.dp).assertHasClickAction()
        rule.onNodeWithContentDescription(s(R.string.chat_show_steps)).assertExists()
        rule.onNodeWithTag("chat-steps").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(s(R.string.chat_hide_steps)).assertExists()
        rule.onNodeWithTag("chat-steps").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(s(R.string.chat_show_steps)).assertExists()

        rule.onNodeWithTag("mention-remove").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        assertEquals(1, removed)
        // The open action is a named 48dp target, not a bare row.
        rule.onNodeWithTag("mention-open").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithText(s(R.string.chat_open_chat)).assertExists()
        rule.onNodeWithTag("mention-open").performClick()
        assertEquals(1, opened)
    }
}
