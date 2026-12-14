package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.ui.screens.EmptyStackScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The never-blank shell contract: when the back stack runs out, the screen says so instead of drawing a grey window,
 * and the one action it offers rebuilds the stack on the chat.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EmptyStackTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    @Test
    fun explainsTheEmptyStackAndReloads() {
        var reloads = 0
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) { EmptyStackScreen(onReload = { reloads++ }) }
            }
        }
        rule.onNodeWithText(str(R.string.shell_empty_title)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.shell_empty_line)).assertIsDisplayed()
        rule.onNodeWithTag("shell-reload").performClick()
        assertEquals(1, reloads)
        // The second way out is the same rebuild, named for where it lands.
        rule.onNodeWithText(str(R.string.ui_nav_chat)).performClick()
        assertEquals(2, reloads)
    }
}
