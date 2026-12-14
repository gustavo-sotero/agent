package com.past9.phoneaos

import androidx.compose.material3.DrawerValue
import com.past9.phoneaos.ui.BringUpOnlyOpenValues
import com.past9.phoneaos.ui.KnownOpenRoutes
import com.past9.phoneaos.ui.drawerBackEnabled
import com.past9.phoneaos.ui.parseOpen
import com.past9.phoneaos.ui.shouldAutoOpenChat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** External entry points: known screens navigate, unknown ones say no, and the summary never interrupts a flow. */
class OpenRouteTest {
    @Test
    fun knownScreensParse() {
        assertEquals("tasks", parseOpen("tasks"))
        assertEquals("chat", parseOpen(" chat "))
        assertEquals("inbox", parseOpen("inbox"))
    }

    @Test
    fun aLiveCallAndAWakeWordNudgeAreHandled() {
        // The call notification returns to the open call; the wake-word nudge only brings the app up for onStart.
        assertEquals("call", parseOpen("call"))
        assertNull(parseOpen("wakeword"))
        assertTrue("wakeword" in BringUpOnlyOpenValues)
    }

    /**
     * The regression this catches: CallService and the wake-word nudge sent `open=` values the strict parser did not
     * know, so tapping either notification said "unknown open=…" and went nowhere. Every literal sender must be a
     * real route or a bring-up-only value; the debug `screen*` hooks are the only specials.
     */
    @Test
    fun everyOpenValueTheAppSendsIsHandled() {
        val root = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.isDirectory }
        val literal = Regex("""putExtra\("open",\s*"([^"]+)"\)""")
        val sent = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { file ->
            literal.findAll(file.readText()).map { it.groupValues[1] }
        }.toSet()
        assertTrue("no open= sender was found, so this test proves nothing", sent.isNotEmpty())
        val handled = KnownOpenRoutes + BringUpOnlyOpenValues + setOf("probe", "testnotify", "screen", "screen_setup", "screen_runs")
        assertEquals("open= values the app sends but nothing handles", emptySet<String>(), sent - handled)
    }

    @Test
    fun unknownScreensDoNot() {
        assertNull(parseOpen("nonsense"))
        assertNull(parseOpen(""))
        assertNull(parseOpen(null))
    }

    @Test
    fun theMorningSummaryOnlyTakesOverATopLevelScreen() {
        assertFalse(shouldAutoOpenChat("report", true))
        assertFalse(shouldAutoOpenChat("call", true))
        assertTrue(shouldAutoOpenChat("chat", true))
        assertTrue(shouldAutoOpenChat("home", true))
        assertFalse(shouldAutoOpenChat("home", false))
    }

    @Test
    fun backClosesTheDrawerWhileItIsStillOpening() {
        assertTrue(drawerBackEnabled(DrawerValue.Closed, DrawerValue.Open))
        assertTrue(drawerBackEnabled(DrawerValue.Open, DrawerValue.Open))
        assertFalse(drawerBackEnabled(DrawerValue.Closed, DrawerValue.Closed))
        assertTrue(drawerBackEnabled(DrawerValue.Open, DrawerValue.Closed))
    }
}
