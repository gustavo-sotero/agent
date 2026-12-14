package com.past9.phoneaos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.ui.NewBelowPill
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Step 25: the N-new-messages pill names the count and is itself the way to the newest message. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NewBelowPillTest {
    @get:Rule val rule = createComposeRule()

    @Test fun thePillSaysHowManyAndAsksForTheWayDown() {
        var taps = 0
        rule.setContent { AppTheme { Box(Modifier.fillMaxSize()) { NewBelowPill(visible = true, count = 3) { taps++ } } } }
        rule.onNodeWithText("3 new messages", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("3 new messages", useUnmergedTree = true).performClick()
        assertEquals(1, taps)
    }

    @Test fun noCountReadsAsAQuietWayDown() {
        var taps = 0
        rule.setContent { AppTheme { Box(Modifier.fillMaxSize()) { NewBelowPill(visible = true, count = 0) { taps++ } } } }
        rule.onNodeWithText("Jump to latest", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Jump to latest", useUnmergedTree = true).performClick()
        assertEquals(1, taps)
    }
}
