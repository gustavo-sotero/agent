package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.ui.screens.InboxActions
import com.past9.phoneaos.ui.screens.InboxScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Light and dark screenshots of the inbox and its empty state. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxShotsTest(private val dark: Boolean) {
    @get:Rule val rule = createComposeRule()

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun data() = listOf(arrayOf(false), arrayOf(true))
    }

    private fun shot(name: String, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
        }
        rule.mainClock.advanceTimeBy(900)
        rule.onRoot().captureRoboImage(File("build/design/$name-${if (dark) "dark" else "light"}.png").path)
    }

    private fun item(
        id: Long,
        title: String,
        app: String,
        body: String,
        priority: String = "normal",
        state: String = "new",
        why: String = "",
    ) = InboxItemRow(
        id = id,
        source = "notification",
        sourceRef = id.toString(),
        app = app,
        title = title,
        body = body,
        receivedAt = System.currentTimeMillis() - id * 60_000,
        priority = priority,
        state = state,
        why = why,
        createdAt = System.currentTimeMillis() - id * 60_000,
    )

    @Test fun inboxWithItems() {
        shot("inbox") {
            InboxScreen(
                items = listOf(
                    item(1, "Pagar boleto", "Banco", "Vence hoje às 18:00", priority = "high", why = "Money due today"),
                    item(2, "Reunião com a equipa", "Mail", "Amanhã às 10:00"),
                    item(3, "Encomenda a caminho", "Correio", "Chega entre 14:00 e 16:00", state = "snoozed"),
                ),
                actions = InboxActions(),
            )
        }
    }

    @Test fun emptyInbox() {
        shot("inbox-empty") {
            InboxScreen(items = emptyList(), actions = InboxActions())
        }
    }
}
