package com.past9.phoneaos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.ui.AppNotice
import com.past9.phoneaos.ui.AppNoticeHost
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The one line in the air (part B2 of the UI/UX remediation). Undo must be safe: it clears before it runs, a click that
 * arrives after the line expired or was replaced does nothing, and an action that throws cannot crash the app.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AppNoticeTest {
    @get:Rule val rule = createComposeRule()

    @Before fun clearLine() { AppNotice.current.value = null }

    private fun show(host: Boolean = true) {
        rule.setContent { AppTheme(dark = false) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { if (host) AppNoticeHost() } } }
        rule.waitForIdle()
    }

    @Test fun actionDismissesBeforeRunning() {
        var wasShowing: Boolean? = null
        AppNotice.say("Routine deleted.", "Undo", 10_000) { wasShowing = AppNotice.current.value != null }
        show()
        rule.onNodeWithText("Routine deleted.").assertIsDisplayed()
        rule.onNodeWithText("Undo").performClick()
        rule.waitForIdle()
        // The line was already gone when the action ran, so no action can look at a notice it no longer owns.
        assertEquals(false, wasShowing)
        assertNull(AppNotice.current.value)
    }

    @Test fun staleActionCannotDismissNewerNotice() {
        AppNotice.say("A deleted.", "Undo", 10_000) {}
        val old = AppNotice.current.value!!
        AppNotice.say("B deleted.", "Undo", 10_000) {}
        // A click from the first line that arrives late cannot clear or dismiss the one showing now.
        assertFalse(AppNotice.dismiss(old.id))
        assertEquals("B deleted.", AppNotice.current.value?.text)
        assertTrue(AppNotice.dismiss(AppNotice.current.value!!.id))
        assertNull(AppNotice.current.value)
    }

    @Test fun expiredNoticeCannotInvokeAction() {
        var fired = false
        AppNotice.say("Place removed.", "Undo", durationMs = 50) { fired = true }
        show()
        val id = AppNotice.current.value!!.id
        rule.mainClock.advanceTimeBy(200)
        rule.waitForIdle()
        assertNull(AppNotice.current.value)
        assertFalse(AppNotice.dismiss(id))
        assertFalse(fired)
    }

    @Test fun actionFailureShowsLocalizedNotice() {
        AppNotice.say("Memory page forgotten.", "Undo", 10_000) { throw IllegalStateException("store busy") }
        show()
        rule.onNodeWithText("Undo").performClick()
        rule.waitForIdle()
        assertEquals("That action didn't work. Try again.", AppNotice.current.value?.text)
    }

    @Test fun noticeIsAPoliteLiveRegion() {
        AppNotice.say("Copied")
        show()
        rule.onNodeWithText("Copied").assert(
            androidx.compose.ui.test.SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.LiveRegion,
                androidx.compose.ui.semantics.LiveRegionMode.Polite,
            ),
        )
    }
}
