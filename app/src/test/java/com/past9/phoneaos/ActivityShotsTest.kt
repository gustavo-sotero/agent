package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.AgentEventRow
import com.past9.phoneaos.ui.screens.ActivityScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The activity feed at 390 wide, light and dark: several kinds across two days, plus the empty state.
 * PNGs land in app/build/design/activity-*.png and activity-empty-*.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ActivityShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()

    private val now = System.currentTimeMillis()
    private val events = listOf(
        AgentEventRow(1, now - 60_000, "routine", 3, "Morning brief", "Read 4 emails and put 2 on the plan", "ok"),
        AgentEventRow(2, now - 600_000, "watcher", 4, "New Gmail from Ana", "Matched \"invoice\" and posted a notification", "ok"),
        AgentEventRow(3, now - 7_200_000, "triage", 0, "Inbox triage", "12 triaged, 3 tasks", "ok"),
        AgentEventRow(4, now - 3_600_000, "routine", 5, "Backup notes", "The model returned no answer", "failed"),
        AgentEventRow(5, now - 90_000_000, "night", 0, "Overnight", "Sorted the week's receipts and drafted Monday", "ok"),
    )

    private fun start(content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent { AppTheme(dark = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() } } }
        rule.mainClock.advanceTimeBy(900)
    }

    private fun cap(name: String) {
        File("build/design").mkdirs()
        rule.onRoot().captureRoboImage(File("build/design/$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun feed() { start { ActivityScreen(events, now, {}, {}) }; cap("activity") }

    @Test fun emptyFeed() { start { ActivityScreen(emptyList(), now, {}, {}) }; cap("activity-empty") }
}
