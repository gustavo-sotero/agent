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
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.AppNotice
import com.past9.phoneaos.ui.AppNoticeHost
import com.past9.phoneaos.ui.noticeClearance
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
 * The lines in the air (part B2 of the UI/UX remediation). Undo must be safe: it clears before it runs, a click that
 * arrives after the line expired or was dropped does nothing, an action that throws cannot crash the app, and a second
 * destructive action does not take the first one's undo away (audit C.4).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AppNoticeTest {
    @get:Rule val rule = createComposeRule()

    @Before fun clearLine() { AppNotice.clear() }

    private fun show(host: Boolean = true) {
        rule.setContent { AppTheme(dark = false) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { if (host) AppNoticeHost() } } }
        rule.waitForIdle()
    }

    @Test fun actionDismissesBeforeRunning() {
        var wasShowing: Boolean? = null
        AppNotice.say("Routine deleted.", "Undo", 10_000) { wasShowing = AppNotice.current.value.isNotEmpty() }
        show()
        rule.onNodeWithText("Routine deleted.").assertIsDisplayed()
        rule.onNodeWithText("Undo").performClick()
        rule.waitForIdle()
        // The line was already gone when the action ran, so no action can look at a notice it no longer owns.
        assertEquals(false, wasShowing)
        assertTrue(AppNotice.current.value.isEmpty())
    }

    @Test fun aNewerNoticeDoesNotRemoveAnOlderUndo() {
        var firstUndone = false
        var secondUndone = false
        AppNotice.say("A deleted.", "Undo", 10_000) { firstUndone = true }
        val first = AppNotice.current.value.first()
        AppNotice.say("B deleted.", "Undo", 10_000) { secondUndone = true }
        // Both lines are live, newest first, and each keeps its own way back.
        assertEquals(listOf("B deleted.", "A deleted."), AppNotice.current.value.map { it.text })
        assertTrue(AppNotice.dismiss(first.id))
        assertEquals(listOf("B deleted."), AppNotice.current.value.map { it.text })
        // A dismiss that arrives twice is reported as already gone and cannot clear the other line.
        assertFalse(AppNotice.dismiss(first.id))
        assertEquals("B deleted.", AppNotice.top?.text)
        assertFalse(firstUndone || secondUndone)
    }

    @Test fun twoDestructiveActionsInARowBothKeepAWorkingUndo() {
        var a = 0
        var b = 0
        AppNotice.say("A deleted.", "Undo", 10_000) { a++ }
        AppNotice.say("B deleted.", "Undo", 10_000) { b++ }
        show()
        // Two Undo rows are on screen at once; the second click is B's, the first A's.
        val undo = rule.onAllNodesWithTextUndo()
        undo[0].performClick()
        undo[0].performClick()
        rule.waitForIdle()
        assertEquals(1, a)
        assertEquals(1, b)
        assertTrue(AppNotice.current.value.isEmpty())
    }

    @Test fun twoUndosInARowRestoreTheirOwnRows() {
        // Review Focus 4: the two live undos must each put back the row they came from, not merely both fire.
        val db = com.past9.phoneaos.data.AppDb.inMemory(ApplicationProvider.getApplicationContext())
        val a = com.past9.phoneaos.data.TaskRow(id = 921, title = "Buy stamps", createdAt = 1, updatedAt = 1)
        val b = com.past9.phoneaos.data.TaskRow(id = 922, title = "Call mom", createdAt = 1, updatedAt = 1)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tasks().insertTask(a); db.tasks().insertTask(b)
            db.tasks().deleteTask(a.id); db.tasks().deleteTask(b.id)
        }
        AppNotice.say("Task A deleted.", "Undo", 10_000) { kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { db.tasks().insertTask(a) } }
        AppNotice.say("Task B deleted.", "Undo", 10_000) { kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { db.tasks().insertTask(b) } }
        show()
        val undo = rule.onAllNodesWithTextUndo()
        undo[0].performClick()
        rule.waitForIdle()
        assertNull("only B is back after the first undo", kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { db.tasks().task(a.id) })
        assertEquals(b, kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { db.tasks().task(b.id) })
        undo[0].performClick()
        rule.waitForIdle()
        assertEquals(a, kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { db.tasks().task(a.id) })
        assertEquals(b, kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { db.tasks().task(b.id) })
        assertTrue(AppNotice.current.value.isEmpty())
        db.close()
    }

    @Test fun aFourthNoticeDropsTheOldest() {
        AppNotice.say("first")
        AppNotice.say("second")
        AppNotice.say("third")
        AppNotice.say("fourth")
        assertEquals(listOf("fourth", "third", "second"), AppNotice.current.value.map { it.text })
        assertEquals(AppNotice.MAX_LIVE, AppNotice.current.value.size)
    }

    @Test fun expiredNoticeCannotInvokeAction() {
        var fired = false
        AppNotice.say("Place removed.", "Undo", durationMs = 50) { fired = true }
        show()
        val id = AppNotice.current.value.first().id
        rule.mainClock.advanceTimeBy(200)
        rule.waitForIdle()
        assertTrue(AppNotice.current.value.isEmpty())
        assertFalse(AppNotice.dismiss(id))
        assertFalse(fired)
    }

    @Test fun actionFailureShowsLocalizedNotice() {
        AppNotice.say("Memory page forgotten.", "Undo", 10_000) { throw IllegalStateException("store busy") }
        show()
        rule.onNodeWithText("Undo").performClick()
        rule.waitForIdle()
        assertEquals("That action didn't work. Try again.", AppNotice.top?.text)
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

    @Test fun threeNoticesStackAboveTheFabBand() {
        // A FAB route clears one line at 96 dp; a stack of three rises by two steps, so the FAB never covers an Undo.
        assertEquals(96.dp, noticeClearance("tasks", 0.dp))
        assertEquals(96.dp, noticeClearance("tasks", 0.dp, 1))
        assertEquals(256.dp, noticeClearance("tasks", 0.dp, 3))
        // A fourth line is never drawn, so the clearance does not grow past the queue.
        assertEquals(256.dp, noticeClearance("tasks", 0.dp, 4))
        assertNull(AppNotice.top)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextUndo() =
        onAllNodes(androidx.compose.ui.test.hasText("Undo"))
}
