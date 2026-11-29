package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.browser.IsolatedOrigins
import com.past9.phoneaos.ui.AppNotice
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.BrowserSettingsActions
import com.past9.phoneaos.ui.screens.BrowserSheet
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Browser settings: a removed site comes back for ten seconds, or is confirmed when it cannot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BrowserSheetUndoTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    @Before fun unconfined() { Loads.io = Dispatchers.Unconfined; AppNotice.current.value = null }
    @After fun reset() { Loads.io = Dispatchers.IO; AppNotice.current.value = null }

    private fun actions(canRestore: Boolean, onRemove: () -> Unit = {}, onRestore: (String, Int) -> Boolean = { _, _ -> true }) = BrowserSettingsActions(
        origins = { listOf("https://a.example.com", "https://b.example.com", "https://c.example.com") },
        removeOrigin = { onRemove() },
        canRestore = { canRestore },
        restoreOrigin = { origin, index -> onRestore(origin, index) },
    )

    private fun show(a: BrowserSettingsActions) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { BrowserSheet(a) {} }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun originRemovalShowsTenSecondUndoAndRestoresAtOriginalIndex() {
        var restoredAt = -1
        var restored: String? = null
        show(actions(canRestore = true, onRemove = { }, onRestore = { o, i -> restored = o; restoredAt = i; true }))
        rule.onNodeWithContentDescription(s(R.string.browser_remove_site, "b.example.com")).performClick()
        rule.waitForIdle()
        val notice = AppNotice.current.value
        assertEquals(10_000L, notice?.durationMs)
        assertEquals(s(R.string.ui_undo), notice?.action)
        notice?.onAction?.invoke()
        assertEquals("https://b.example.com", restored)
        assertEquals(1, restoredAt)
    }

    @Test fun originRemovalFallsBackToConfirmWhenRestoreUnavailable() {
        var removed = 0
        show(actions(canRestore = false, onRemove = { removed++ }))
        rule.onNodeWithContentDescription(s(R.string.browser_remove_site, "b.example.com")).performClick()
        rule.waitForIdle()
        assertEquals("the tap alone must not remove", 0, removed)
        rule.onAllNodesWithText(s(R.string.browser_remove_confirm_line)).onFirst().assertExists()
        rule.onAllNodesWithText(s(R.string.chat_remove)).onLast().performClick()
        rule.waitForIdle()
        assertEquals(1, removed)
    }

    @Test fun undoConflictIsAnnouncedWhenANewerEditWon() {
        show(actions(canRestore = true, onRestore = { _, _ -> false }))
        rule.onNodeWithContentDescription(s(R.string.browser_remove_site, "b.example.com")).performClick()
        rule.waitForIdle()
        AppNotice.current.value?.onAction?.invoke()
        rule.waitForIdle()
        assertEquals(s(R.string.ui_undo_conflict), AppNotice.current.value?.text)
        assertTrue(IsolatedOrigins.remove(IsolatedOrigins.DEFAULT, "https://web.whatsapp.com").isEmpty())
    }
}
