package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The working line while a turn runs and the user is typing (audit C.2): Stop lives in that line, so it stays reachable
 * without the composer giving up its Send. 390 wide, light and dark. PNGs land in app/build/chat/chatWorkingStop-*.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ChatWorkingShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()

    private fun shot(name: String, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent { AppTheme(dark = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() } } }
        rule.mainClock.advanceTimeBy(900)
        File("build/chat").mkdirs()
        rule.onRoot().captureRoboImage(File("build/chat/$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun chatWorkingStop() {
        shot("chatWorkingStop") {
            var draft by androidx.compose.runtime.remember { mutableStateOf("and also check the price") }
            ChatScreen(
                items = listOf(ChatItem(id = 1, kind = "user", text = "Compare the two quotes", meta = "{}", createdAt = 1_765_100_000_000)),
                status = AgentStatus(working = true, label = "Reading the second page"),
                agentName = "Hina",
                userName = "Ayanda",
                browserLive = false,
                draft = draft,
                onDraft = { draft = it },
                actions = ChatActions(),
            )
        }
    }
}
