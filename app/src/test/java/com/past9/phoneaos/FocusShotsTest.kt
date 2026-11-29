package com.past9.phoneaos

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.FocusSessionRow
import com.past9.phoneaos.ui.screens.FocusActionsUi
import com.past9.phoneaos.ui.screens.FocusScreen
import com.past9.phoneaos.ui.screens.FocusUi
import com.past9.phoneaos.ui.screens.QuestionCard
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The focus screen with a running block and the check-in the end alarm leaves in the chat, light and dark.
 * PNGs land in app/build/design/focus-*.png and focus-checkin-*.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class FocusShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()

    private val now = System.currentTimeMillis()
    private val running = FocusSessionRow(id = 3, label = "Write the proposal", plannedMin = 25, startedAt = now - 8 * 60_000L, state = "running")
    private val done = FocusSessionRow(id = 2, label = "Read the brief", plannedMin = 25, startedAt = now - 3 * 3_600_000L, endedAt = now - 2 * 3_600_000L, state = "done", completedMin = 25)
    private val abandoned = FocusSessionRow(id = 1, label = "Inbox", plannedMin = 25, startedAt = now - 5 * 3_600_000L, endedAt = now - 5 * 3_600_000L + 9 * 60_000L, state = "abandoned", completedMin = 9)

    private fun start(content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent { AppTheme(dark = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() } } }
        rule.mainClock.advanceTimeBy(900)
    }

    private fun cap(name: String) {
        File("build/design").mkdirs()
        rule.onRoot().captureRoboImage(File("build/design/$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun runningBlock() {
        start {
            FocusScreen(FocusUi(running, listOf(abandoned, done)), FocusActionsUi(
                onBack = {}, onStart = { _, _ -> }, onPause = {}, onResume = {}, onExtend = {}, onStop = { _, _ -> },
            ))
        }
        cap("focus")
    }

    @Test fun checkIn() {
        val item = ChatItem(
            id = 4,
            kind = "question",
            text = "How did it go?",
            meta = JSONObject().put("options", JSONArray(listOf("Advanced", "Stuck", "Partial"))).put("focus", 3).toString(),
            createdAt = now,
        )
        start { Column(Modifier.padding(16.dp)) { QuestionCard(item, { _, _ -> }, {}) } }
        cap("focus-checkin")
    }

    /** D4: the start card shows custom sizes and the end time it calculates. */
    @Test fun startCard() {
        start {
            FocusScreen(FocusUi(null, emptyList()), FocusActionsUi(
                onBack = {}, onStart = { _, _ -> }, onPause = {}, onResume = {}, onExtend = {}, onStop = { _, _ -> },
            ))
        }
        cap("focus-start")
    }

    /** D4: Abandon asks before it leaves the block unfinished; End is the other command. */
    @Test fun abandonAsks() {
        start {
            CompositionLocalProvider(com.past9.phoneaos.ui.LocalSheetPreview provides true) {
                FocusScreen(FocusUi(running, listOf(done)), FocusActionsUi(
                    onBack = {}, onStart = { _, _ -> }, onPause = {}, onResume = {}, onExtend = {}, onStop = { _, _ -> },
                ))
            }
        }
        rule.onNodeWithText("Abandon").performClick()
        rule.mainClock.advanceTimeBy(500)
        cap("focus-abandon")
    }
}
