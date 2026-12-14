package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.Approvals
import com.past9.phoneaos.ui.screens.ApprovalsActions
import com.past9.phoneaos.ui.screens.ApprovalsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** What is waiting on you, and what can no longer be decided, in both themes. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ApprovalsShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }

    @get:Rule val rule = createComposeRule()

    private fun shot(name: String, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
        rule.mainClock.advanceTimeBy(1200)
        rule.onRoot().captureRoboImage(File("build/design/$name-${if (dark) "dark" else "light"}.png").path)
    }

    private fun ask(id: Long, summary: String, details: String, meta: String = "{}") =
        ChatItem(id = id, kind = "approval", text = "APPROVAL|$summary|$details", meta = meta)

    @Test fun approvalsQueue() = shot("approvals") {
        val items = listOf(
            ask(1, "Send the report to Ana", "Send report.pdf as an email to ana@example.com"),
            ask(2, "Delete the old exports", "Delete the 14 files under exports/2024", """{"risk":"deletes"}"""),
            ask(3, "Run the migration", "$ ./migrate.sh --production"),
        )
        ApprovalsScreen(Approvals.views(items, setOf(1, 2, 3)), ApprovalsActions())
    }

    @Test fun approvalsExpired() = shot("approvals-expired") {
        val items = listOf(ask(4, "Restart the printer service", "Restart cups on the office machine"))
        ApprovalsScreen(Approvals.views(items, emptySet()), ApprovalsActions())
    }

    @Test fun approvalsEmpty() = shot("approvals-empty") {
        ApprovalsScreen(emptyList(), ApprovalsActions())
    }
}
