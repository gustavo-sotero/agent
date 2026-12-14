package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.past9.phoneaos.ui.AppDrawerContent
import com.past9.phoneaos.ui.NavCounts
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The drawer must reach Settings on a short phone (audit C.16). The rows are taller than a 360x780 viewport, so the
 * column scrolls; before that, Settings existed and could not be tapped.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class DrawerScrollTest {
    @get:Rule val rule = createComposeRule()

    private fun show() {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    AppDrawerContent("Agent", NavCounts(), current = "settings", onGo = {})
                }
            }
        }
    }

    @Test fun settingsIsReachableByScrolling() {
        show()
        rule.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.ui_nav_settings)).performScrollTo().assertIsDisplayed()
    }

    @Test fun theLastRowIsUsableOnceScrolled() {
        var tapped: String? = null
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    AppDrawerContent("Agent", NavCounts(), current = "settings", onGo = { tapped = it })
                }
            }
        }
        val settings = rule.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.ui_nav_settings))
        settings.performScrollTo().assertIsDisplayed().assert(androidx.compose.ui.test.isSelected())
        settings.performScrollTo().performClick()
        assertEquals("settings", tapped)
    }

    /** Review Focus 2: inside the open sheet a vertical drag belongs to the rows, not to the drawer's dismissal. */
    @Test fun aVerticalDragInsideTheOpenDrawerScrollsTheRowsAndLeavesItOpen() {
        val drawer = androidx.compose.material3.DrawerState(androidx.compose.material3.DrawerValue.Closed)
        rule.setContent {
            AppTheme(dark = false) {
                com.past9.phoneaos.ui.AppShell("Agent", NavCounts(), current = "chat", onGo = {}, drawer = drawer) {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize())
                }
            }
        }
        // Opened after the first frame: the shell closes a sheet left open by a route change, and that rule runs once
        // on composition (AppUi.kt, LaunchedEffect(current)).
        runBlocking { drawer.snapTo(androidx.compose.material3.DrawerValue.Open) }
        rule.waitForIdle()
        assertEquals(androidx.compose.material3.DrawerValue.Open, drawer.currentValue)
        // One flick up over the rows: they scroll to the end and the sheet is still there.
        rule.onNode(androidx.compose.ui.test.hasScrollAction()).performTouchInput { swipeUp() }
        rule.waitForIdle()
        assertEquals("a vertical drag inside the sheet is a scroll, not a dismiss",
            androidx.compose.material3.DrawerValue.Open, drawer.currentValue)
        rule.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.ui_nav_settings)).assertIsDisplayed()
    }
}
