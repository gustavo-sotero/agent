package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.screens.ProjectChatProblem
import com.past9.phoneaos.ui.screens.ProjectChatProblemKind
import com.past9.phoneaos.ui.screens.ProjectSendFailureRow
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Step 15: a send that failed in a project chat is pinned above the composer, not left to scroll away in the list. The
 * row is rendered on its own because the rest of `ProjectChat` needs a live remote session.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ProjectSendFailureRowTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun theFailureIsPinnedWithItsDetailAndOneRetry() {
        var retries = 0
        val problem = ProjectChatProblem(ProjectChatProblemKind.SEND, "offline", retry = { retries++ })
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    ProjectSendFailureRow(problem, onRetry = { problem.retry?.invoke() })
                }
            }
        }
        rule.onNodeWithTag("project-send-failed").assertIsDisplayed()
        rule.onNodeWithText(app.getString(R.string.proj_send_failed, "offline")).assertIsDisplayed()
        rule.onNodeWithText(app.getString(R.string.ui_retry))
            .assertHeightIsAtLeast(MinTarget.coerceAtLeast(48.dp))
            .performClick()
        assertEquals(1, retries)
    }

    @Test fun aFailureWithoutADetailStillSaysWhatHappened() {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    ProjectSendFailureRow(ProjectChatProblem(ProjectChatProblemKind.SEND), onRetry = {})
                }
            }
        }
        rule.onNodeWithText(app.getString(R.string.chat_send_failed_body)).assertIsDisplayed()
    }
}
