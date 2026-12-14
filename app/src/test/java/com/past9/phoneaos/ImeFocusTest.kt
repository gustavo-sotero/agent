package com.past9.phoneaos

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag


import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.platform.testTag
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberDrawerState


import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import com.past9.phoneaos.ui.AppShell
import com.past9.phoneaos.ui.ChatRoute
import com.past9.phoneaos.ui.NavCounts
import com.past9.phoneaos.ui.shouldClearFocus
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The composer's focus rule, and the shell dismissing the keyboard when its drawer opens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ImeFocusTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun focusIsClearedOnlyWhenTheImeGoesFromVisibleToHidden() {
        assertTrue(shouldClearFocus(wasIme = true, ime = false, focused = true))
        assertFalse(shouldClearFocus(wasIme = false, ime = false, focused = true))
        assertFalse(shouldClearFocus(wasIme = true, ime = true, focused = true))
        assertFalse(shouldClearFocus(wasIme = true, ime = false, focused = false))
    }

    @Test
    fun openingTheDrawerTakesFocusAwayFromTheFieldBehindIt() {
        var drawer: androidx.compose.material3.DrawerState? = null
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    val d = rememberDrawerState(DrawerValue.Closed)
                    drawer = d
                    AppShell(agentName = "Agent", counts = NavCounts(), current = ChatRoute, onGo = {}, drawer = d) {
                        BasicTextField(
                            value = "", onValueChange = {},
                            modifier = Modifier.testTag("field"),
                        )
                    }
                }
            }
        }
        rule.onNodeWithTag("field").requestFocus()
        rule.waitForIdle()
        rule.onNodeWithTag("field").assertIsFocused()
        rule.runOnUiThread { kotlinx.coroutines.runBlocking { drawer!!.snapTo(DrawerValue.Open) } }
        rule.waitUntil(5_000) {
            var open = false
            rule.runOnUiThread { open = drawer!!.targetValue == DrawerValue.Open }
            open
        }
        rule.waitForIdle()
        // The caret does not stay in a field the user can no longer see.
        rule.onNodeWithTag("field").assertIsNotFocused()
    }
}
