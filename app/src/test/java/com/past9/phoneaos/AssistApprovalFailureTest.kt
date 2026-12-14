package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.assist.AssistActions
import com.past9.phoneaos.assist.AssistPhase
import com.past9.phoneaos.assist.AssistSheetBody
import com.past9.phoneaos.assist.AssistView
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * An approval that failed says so in the sheet in the phone's language (plan step 29). The sheet used to draw
 * `Approval.FAILED`, an English constant built outside the resources, while the same card in the chat already read
 * `chat_approval_failed` — so the two surfaces disagreed in pt-BR and only the sheet leaked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AssistApprovalFailureTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun approval(failed: Boolean): ChatItem {
        val summary = "Send the email to the venue team"
        val details = "To: thabo@example.com"
        val meta = JSONObject()
            .put("remoteKind", "approval")
            .put("summary", summary)
            .put("details", details)
            .put("scope", "computer")
        if (failed) meta.put("decideFailed", true)
        return ChatItem(id = 7, kind = "question", text = "APPROVAL|$summary|$details", meta = meta.toString(), createdAt = 1_000L)
    }

    private fun show(failed: Boolean) {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    AssistSheetBody(
                        AssistView(AssistPhase.APPROVAL, heard = "Tell Sam I am late", card = approval(failed)),
                        agentName = "Nova",
                        screen = null,
                        actions = AssistActions(),
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun aFailedDecisionIsSaidInTheAppsLanguage() {
        show(failed = true)
        rule.onNodeWithText(app.getString(R.string.chat_approval_failed)).assertIsDisplayed()
    }

    @Test
    fun aPendingApprovalSaysNothingAboutFailing() {
        show(failed = false)
        rule.onNodeWithText(app.getString(R.string.chat_approval_failed)).assertDoesNotExist()
    }
}
