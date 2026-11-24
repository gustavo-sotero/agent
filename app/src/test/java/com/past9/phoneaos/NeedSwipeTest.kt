package com.past9.phoneaos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.ui.screens.NeedSwipe
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The gesture itself: one direction, one meaning, and a drag that is only a scroll must leave the card alone.
 * The meaning per kind (to-do completes, block acknowledges, card dismisses) lives in Home.kt and is pinned by
 * HomeNeedsTest and TaskPresentationTest; this file pins that only a real end-to-start swipe fires at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class NeedSwipeTest {
    @get:Rule val rule = createComposeRule()

    private val label = "Renew the car licence"
    private val action = "Done"

    private fun contentDescription(): String =
        RuntimeEnvironment.getApplication().getString(R.string.home_need_swipe_cd, label) + ". " + action

    private fun show(fired: () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Box(Modifier.width(360.dp)) {
                        NeedSwipe(label, action, Icons.Rounded.TaskAlt, fired) {
                            Surface(Modifier.fillMaxWidth().height(72.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                Text(label, Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun swipeEndToStartFiresTheAction() {
        var fired = 0
        show { fired++ }
        rule.onNodeWithContentDescription(contentDescription()).performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals(1, fired)
    }

    @Test
    fun swipeStartToEndDoesNothing() {
        var fired = 0
        show { fired++ }
        // The gesture that used to fire too: a right-to-left scroll of the same card must not dismiss it.
        rule.onNodeWithContentDescription(contentDescription()).performTouchInput { swipeRight() }
        rule.waitForIdle()
        assertEquals(0, fired)
    }

    @Test
    fun aShortDragSnapsBack() {
        var fired = 0
        show { fired++ }
        // Under the 40% threshold, and slow enough that a fling cannot carry it: the card stays.
        rule.onNodeWithContentDescription(contentDescription()).performTouchInput {
            swipeLeft(endX = right - width * 0.3f, durationMillis = 2000)
        }
        rule.waitForIdle()
        assertEquals(0, fired)
    }
}
