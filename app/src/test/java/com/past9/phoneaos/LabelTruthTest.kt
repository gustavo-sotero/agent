package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.AppNotice
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Labels stop asserting what did not happen (audit C.2, C.3): a connect card says what he chose, and a saved file
 * stays saved when the chat is opened again. The link-failure notice is asserted where the tap is,
 * `OpenUiButtonsAndPromptTest.aLinkThatCannotOpenSaysSo`: a dead `@OpenUrl` target posts `open_link_failed`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class LabelTruthTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg args: Any) = app.getString(id, *args)

    @Before fun quiet() { AppNotice.clear() }

    private fun chat(item: ChatItem, actions: ChatActions = ChatActions()) {
        var draft by mutableStateOf("")
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    ChatScreen(listOf(item), AgentStatus(), "Hina", "Ayanda", false, draft, { draft = it }, actions)
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun aConnectTapSaysAnsweredNotOpened() {
        chat(ChatItem(id = 1, kind = "question", text = "CONNECT|slack|Slack|see my messages", meta = "{\"answer\":\"Connect\"}", createdAt = 1_765_100_000_000))
        rule.onNodeWithText(s(R.string.chat_answered)).assertExists()
        rule.onAllNodesWithText("Opened", substring = true, ignoreCase = true).assertCountEquals(0)
    }

    @Test fun anUnansweredConnectCardOffersConnectAndNeverSaysOpened() {
        chat(ChatItem(id = 1, kind = "question", text = "CONNECT|slack|Slack|see my messages", meta = "{}", createdAt = 1_765_100_000_000))
        rule.onNodeWithText(s(R.string.chat_connect)).assertExists()
        rule.onNodeWithText(s(R.string.chat_answered)).assertDoesNotExist()
        rule.onAllNodesWithText("Opened", substring = true, ignoreCase = true).assertCountEquals(0)
    }

    @Test fun aSavedFileCardStillSaysSavedWhenTheChatComesBack() {
        val file = java.io.File(app.cacheDir, "notes.txt").apply { writeText("hello") }
        chat(ChatItem(id = 2, kind = "activity", text = "notes.txt", meta = "{\"file\":\"${file.absolutePath.replace("\\", "\\\\")}\",\"saved\":true}", createdAt = 1_765_100_000_000))
        rule.onNodeWithText(s(R.string.chat_saved)).assertExists()
    }
}
