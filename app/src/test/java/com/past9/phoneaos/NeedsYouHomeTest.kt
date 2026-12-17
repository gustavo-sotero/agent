package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.NeedsYouRow
import com.past9.phoneaos.ui.screens.HomeActions
import com.past9.phoneaos.ui.screens.HomeScreen
import com.past9.phoneaos.ui.screens.HomeState
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Home shows the day's proactive "Precisa de você" items with view, snooze and resolve actions (light and dark). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class NeedsYouHomeTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()
    private val now = System.currentTimeMillis()
    private val rows = listOf(
        NeedsYouRow(1, "2026-12-17", "task:11", "overdue_task", "Overdue: Pay rent", "Due 5h ago", JSONObject().put("target", "task:11").toString(), "new", now),
        NeedsYouRow(2, "2026-12-17", "cal:a:b", "calendar_conflict", "Double-booked: Standup / Interview", "Overlapping or no travel time", JSONObject().put("target", "calendar:a").toString(), "new", now),
        NeedsYouRow(3, "2026-12-17", "mail:m1", "unanswered_email", "Reply needed: Can you confirm Friday?", "Unanswered thread", JSONObject().put("target", "mail:m1").toString(), "new", now),
    )
    private fun state() = HomeState("Your agent", "Sam", AgentStatus(), emptyList(), emptyList(), emptyList(), emptyList(), now = now, needsYou = rows)

    private fun start(content: @androidx.compose.runtime.Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.setContent { AppTheme(dark = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() } } }
    }

    @Test fun rendersNeedsYouItemsAndActions() {
        val opened = mutableListOf<NeedsYouRow>(); val snoozed = mutableListOf<NeedsYouRow>(); val resolved = mutableListOf<NeedsYouRow>()
        start {
            HomeScreen(state(), HomeActions(
                onNeedsYouOpen = { opened += it }, onNeedsYouSnooze = { snoozed += it }, onNeedsYouResolve = { resolved += it },
            ))
        }
        rule.onNodeWithText("Overdue: Pay rent").performScrollTo()
        rule.onNodeWithText("Overdue: Pay rent").assertExists()
        rule.onAllNodesWithText("Snooze")[0].assertExists()
        rule.onAllNodesWithText("Done")[0].assertExists()
        rule.onAllNodesWithText("Open")[0].performClick()
        rule.onAllNodesWithText("Snooze")[0].performClick()
        rule.onAllNodesWithText("Done")[0].performClick()
        assertEquals("task:11", opened.first().key)
        assertEquals("task:11", snoozed.first().key)
        assertEquals("task:11", resolved.first().key)
        File("build/audit/390").mkdirs()
        rule.onRoot().captureRoboImage(File("build/audit/390/needs-you-home-${if (dark) "dark" else "light"}.png").path)
    }
}
