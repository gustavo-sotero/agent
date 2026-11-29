package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.NotificationRow
import com.past9.phoneaos.system.NotificationReader
import com.past9.phoneaos.ui.screens.NotificationsActions
import com.past9.phoneaos.ui.screens.NotificationsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Notification history: the exact shown/total count, a working "Show all", and retention copy that matches. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class NotificationsLimitsTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    private fun rows(n: Int): List<NotificationRow> {
        val now = System.currentTimeMillis()
        return (1..n).map { i -> NotificationRow(pkg = "com.example.app$i", app = "App $i", title = "Title $i", text = "Text $i", postedAt = now - i * 60_000L) }
    }

    private fun show(n: Int) {
        rule.setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    NotificationsScreen(access = true, apps = emptyList(), allowed = emptySet(), recent = rows(n), actions = NotificationsActions())
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun notificationHistoryShowsExactCountAndExpands() {
        show(9)
        rule.onNodeWithText(s(R.string.notif_shown_count, 6, 9)).performScrollTo().assertExists()
        rule.onNodeWithText("Title 7").assertDoesNotExist()
        rule.onNodeWithText(s(R.string.notif_show_all)).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText(s(R.string.notif_shown_count, 9, 9)))
        rule.onNodeWithText(s(R.string.notif_shown_count, 9, 9)).assertExists()
        rule.onNodeWithText("Title 9").performScrollTo().assertExists()
    }

    @Test fun retentionCopyMatchesSevenDays() {
        assertEquals(7, NotificationReader.RETENTION_DAYS)
        val intro = s(R.string.notif_intro_days, NotificationReader.RETENTION_DAYS)
        assertTrue("the intro names the real number of days: $intro", intro.contains("7 days"))
        assertFalse("no vague 'a week' copy: $intro", intro.contains("a week", ignoreCase = true))
        val note = s(R.string.settings_inbox_retention_note, NotificationReader.RETENTION_DAYS)
        assertTrue("the Inbox note names the notification retention: $note", note.contains("7 days"))
        assertFalse("notification retention is not the Inbox 30-day setting: $note", note.contains("30 days"))
    }
}
