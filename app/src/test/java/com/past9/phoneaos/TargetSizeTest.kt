package com.past9.phoneaos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.MentionReply
import com.past9.phoneaos.ui.ComposerActions
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.screens.CalendarActions
import com.past9.phoneaos.ui.screens.CalendarScreen
import com.past9.phoneaos.ui.screens.MentionReplyCard
import com.past9.phoneaos.ui.screens.MessageComposer
import com.past9.phoneaos.ui.theme.AppTheme
import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Audit C.14: several controls were 32 to 44 dp, under the 48 dp floor the rest of the app already keeps. This pins
 * the floor itself and the composer controls that were the smallest targets on the busiest screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class TargetSizeTest {
    @get:Rule val rule = createComposeRule()

    @Test fun theFloorIsFortyEight() {
        assertEquals("the app's minimum touch target", 48f, MinTarget.value)
    }

    @Test fun theComposerControlsMeetTheFloor() {
        rule.setContent {
            Surface(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    MessageComposer("", {}, false, ComposerActions(onSend = {}, onCamera = { }), emptyList())
                }
            }
        }
        rule.waitForIdle()
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        rule.onNodeWithContentDescription(app.getString(com.past9.phoneaos.R.string.chat_attach)).assertHeightIsAtLeast(MinTarget)
    }

    /**
     * C.14 named the calendar's arrows and day cells. The whole screen is swept here, not just those tags: a compact
     * visual can sit inside a large target, but the node TalkBack activates may never be smaller than the floor.
     */
    @Test fun everyCalendarTargetMeetsTheFloor() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    CalendarScreen(
                        tasks = emptyList(),
                        habits = emptyList(),
                        habitMarks = emptyMap(),
                        weekStart = DayOfWeek.MONDAY,
                        actions = CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}),
                    )
                }
            }
        }
        rule.waitForIdle()
        listOf(
            app.getString(com.past9.phoneaos.R.string.calendar_jump),
            app.getString(com.past9.phoneaos.R.string.calendar_previous),
            app.getString(com.past9.phoneaos.R.string.calendar_next),
        ).forEach { rule.onNodeWithContentDescription(it).assertHeightIsAtLeast(MinTarget) }
        rule.onNodeWithText(app.getString(com.past9.phoneaos.R.string.calendar_week)).assertHeightIsAtLeast(MinTarget)
        rule.onNodeWithText(app.getString(com.past9.phoneaos.R.string.calendar_today)).assertHeightIsAtLeast(MinTarget)
        rule.onNodeWithTag("calendar-habits-toggle").assertHeightIsAtLeast(MinTarget)
        val days = rule.onAllNodesWithTag("day-cell").fetchSemanticsNodes().size
        assertTrue("the month draws its days", days >= 28)
        repeat(days) { rule.onAllNodesWithTag("day-cell")[it].assertHeightIsAtLeast(MinTarget) }
        rule.onNodeWithTag("calendar-page").performScrollToIndex(1)
        rule.onNodeWithTag("calendar-add-on").assertHeightIsAtLeast(MinTarget)
        rule.onNodeWithTag("calendar-plan-day").assertHeightIsAtLeast(MinTarget)
    }

    /** The routine editor's weekday picker: seven circles across a 360 dp sheet were ~39 dp each (plan step 29). */
    @Test
    fun theRoutineWeekdayCirclesMeetTheFloor() {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    com.past9.phoneaos.ui.screens.RoutineEditor(
                        com.past9.phoneaos.data.TriggerRow(
                            name = "Water plants",
                            kind = "weekly",
                            spec = "MON,WED 18:00",
                            prompt = "Water the plants",
                        ),
                        onDismiss = {}, onSave = {}, onRunNow = null, onDelete = null,
                    )
                }
            }
        }
        rule.waitForIdle()
        val days = rule.onAllNodesWithTag("routine-day").fetchSemanticsNodes().size
        assertEquals("the picker offers all seven days", 7, days)
        repeat(days) {
            rule.onAllNodesWithTag("routine-day")[it].assertHeightIsAtLeast(MinTarget)
            rule.onAllNodesWithTag("routine-day")[it].assertWidthIsAtLeast(MinTarget)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-xhdpi")
    fun aDayCellIsStillTouchableOnASmallPhone() {
        // Seven columns at 360 dp leave ~42 dp of face: the platform helper widens the touch area to the floor
        // without making the grid unreadable, and this measures the touch bounds, not the layout.
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    CalendarScreen(
                        tasks = emptyList(),
                        habits = emptyList(),
                        habitMarks = emptyMap(),
                        weekStart = DayOfWeek.MONDAY,
                        actions = CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}),
                    )
                }
            }
        }
        rule.waitForIdle()
        val days = rule.onAllNodesWithTag("day-cell").fetchSemanticsNodes().size
        assertTrue("the month draws its days", days >= 28)
        val floor = with(rule.density) { MinTarget.toPx() }
        repeat(days) {
            val node = rule.onAllNodesWithTag("day-cell")[it].fetchSemanticsNode()
            assertTrue("cell $it touch width ${node.touchBoundsInRoot.width} < $floor", node.touchBoundsInRoot.width >= floor)
            assertTrue("cell $it touch height ${node.touchBoundsInRoot.height} < $floor", node.touchBoundsInRoot.height >= floor)
        }
    }

    /** C.14's sweep could not reach these two: they only exist inside a project's reply card. */
    @Test fun theProjectReplyButtonsMeetTheFloor() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    MentionReplyCard(
                        ChatItem(kind = "agent", text = "the project's answer"),
                        MentionReply(project = "p1", name = "Acme", chat = "c1", glyph = "briefcase", color = "blue"),
                        onOpen = {},
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText(app.getString(com.past9.phoneaos.R.string.chat_open_named_chat, "Acme")).assertHeightIsAtLeast(MinTarget)
        rule.onNodeWithText(app.getString(com.past9.phoneaos.R.string.chat_reply)).assertHeightIsAtLeast(MinTarget)
    }
}
