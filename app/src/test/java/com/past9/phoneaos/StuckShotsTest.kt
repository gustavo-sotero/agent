package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.FocusSessionRow
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.system.StuckHelper
import com.past9.phoneaos.system.StuckInputs
import com.past9.phoneaos.triggers.RunEntry
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.StuckSheet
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
 * The stuck-state sheet at 390 wide, light and dark: one row of each kind, and the all-clear state.
 * PNGs land in app/build/design/stuck-*.png and stuck-empty-*.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class StuckShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()

    private val now = System.currentTimeMillis()
    private val stuck = StuckInputs(
        now = now,
        focus = FocusSessionRow(
            id = 7, label = "Write the proposal", plannedMin = 45,
            startedAt = now - 3 * 3_600_000L, endedAt = now - 3_600_000L, state = "running",
        ),
        inbox = listOf(
            InboxItemRow(
                id = 8, source = "notification", sourceRef = "mail:1", app = "Mail", title = "Invoice from Ana",
                receivedAt = now - 5 * 3_600_000L, state = "snoozed", snoozedUntil = now - 3_600_000L,
                createdAt = now - 5 * 3_600_000L,
            ),
        ),
        routines = listOf(
            TriggerRow(id = 9, name = "Backup notes", kind = "daily", spec = "07:00", prompt = "Back up the notes", createdAt = now - 7 * 86_400_000L),
        ),
        ledger = { id -> if (id == 9L) RunEntry(now - 4 * 3_600_000L, "running", now - 4 * 3_600_000L, 2) else null },
        lastDue = { _, _ -> null },
        helpers = listOf(
            StuckHelper(id = 10, name = "Cinema times", state = "working", startedAt = now - 3 * 3_600_000L, lastMove = now - 3_600_000L),
        ),
        liveHelperIds = emptySet(),
        lastHelperMove = { 0L },
    )
    private val clear = stuck.copy(focus = null, inbox = emptyList(), routines = emptyList(), helpers = emptyList())

    private fun start(input: StuckInputs) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    // A popup window is invisible to the screenshot rule; the sheet renders in place here.
                    CompositionLocalProvider(LocalSheetPreview provides true) {
                        StuckSheet(onDismiss = {}, load = { input })
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(900)
    }

    private fun cap(name: String) {
        File("build/design").mkdirs()
        rule.onRoot().captureRoboImage(File("build/design/$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun stuckRows() { start(stuck); cap("stuck") }

    @Test fun allClear() { start(clear); cap("stuck-empty") }
}
