package com.past9.phoneaos

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Proof boundary: a source-grep guard over `MainActivity.kt`, not an executed UI/route test. It proves the NavHost
 * and overlay stay composed in source; end-to-end wiring is device-only (reliability batch 3 manual checks).
 *
 * Step 23's regression was structural: the empty-stack branch used to live in an `else` that replaced the whole graph
 * (and later a `key(epoch)` that remounted it), so a recovery threw away every screen's state. `EmptyStackTest` proves
 * the screen and `ShellTest` proves the navigation, but neither can fail if `MainActivity` goes back to swapping the
 * `NavHost` out — the stack is empty there and the graph is disposed before anything can be asserted. This guard pins
 * the one property that made the fix real: the graph is composed unconditionally and the empty state is an overlay on
 * top of it, with the reload inside that overlay.
 */
class ShellWiringGuardTest {
    private val java = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }

    private val main by lazy { File(java, "com/past9/phoneaos/MainActivity.kt").readText() }

    /** The overlay guard near the end of the composable; the same condition also appears in an early debug effect. */
    private fun overlay(): Int = main.lastIndexOf("if (started && backEntry == null)")

    @Test
    fun theGraphIsComposedBeforeTheEmptyStackOverlay() {
        val nav = main.indexOf("NavHost(nav, startDestination")
        val overlay = overlay()
        assertTrue("MainActivity no longer composes the NavHost from a known start destination", nav >= 0)
        assertTrue("the empty-stack overlay is gone from MainActivity", overlay >= 0)
        assertTrue("the overlay must be drawn after (over) the NavHost, not instead of it", overlay > nav)
    }

    @Test
    fun theOverlayOffersTheRecoveryAndDoesNotRebuildTheGraph() {
        val overlay = overlay()
        require(overlay >= 0)
        val body = main.substring(overlay, minOf(main.length, overlay + 700))
        assertTrue("the empty stack no longer draws EmptyStackScreen", body.contains("EmptyStackScreen"))
        assertTrue("the recovery no longer lands on the chat", body.contains("popUpTo(0)"))
        // The destination is the assertion that matters: `popUpTo(0)` alone would accept a recovery to any screen.
        assertTrue(
            "the recovery must navigate to ChatRoute",
            Regex("""navigate\(\s*(com\.past9\.phoneaos\.ui\.)?ChatRoute\s*\)""").containsMatchIn(body),
        )
        assertFalse("the empty stack must not remount the graph to recover (key around NavHost)", body.contains("key("))
    }

    @Test
    fun theOverlayOnlyAppearsAfterAScreenHasBeenDrawn() {
        // `started` keeps a fresh controller (which reports a null entry before the graph settles) from flashing the
        // recovery screen on launch.
        assertTrue("MainActivity no longer remembers whether the shell has drawn a screen", main.contains("started"))
        val guard = overlay()
        val started = main.lastIndexOf("started = true", guard)
        assertTrue("the empty-stack guard must be armed by a drawn screen", started in 0 until guard)
    }

    /**
     * The regression is putting the graph behind `key(epoch) { ... }` again: the overlay test above scans only the text
     * after the overlay, so it cannot see a key wrapping the NavHost. Every `key(` in the file must live after the
     * NavHost has started (today the only one keys a chat destination).
     */
    @Test
    fun nothingKeysTheGraphBeforeItStarts() {
        val nav = main.indexOf("NavHost(nav, startDestination")
        require(nav >= 0)
        val before = main.substring(0, nav)
        assertFalse("a `key(...)` wraps or remounts the NavHost: the empty stack must not rebuild the app", before.contains("key("))
    }
}
