package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.places.PlaceEnvironment
import com.past9.phoneaos.ui.FlowLoad
import com.past9.phoneaos.ui.rememberFlowLoad
import com.past9.phoneaos.ui.screens.FocusActionsUi
import com.past9.phoneaos.ui.screens.FocusScreen
import com.past9.phoneaos.ui.screens.FocusUi
import com.past9.phoneaos.ui.screens.HabitActions
import com.past9.phoneaos.ui.screens.HabitsScreen
import com.past9.phoneaos.ui.screens.InboxActions
import com.past9.phoneaos.ui.screens.InboxScreen
import com.past9.phoneaos.ui.screens.PlaceActions
import com.past9.phoneaos.ui.screens.PlacesScreen
import com.past9.phoneaos.ui.screens.RoutineActions
import com.past9.phoneaos.ui.screens.RoutinesScreen
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek

/**
 * The five day screens have a real failure branch and a Retry that re-runs the real load (TODO 2026-12-15).
 * Covers the flow envelope directly and each screen's ErrorState action.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class LoadFailureRoutesTest {
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun aThrowingFlowBecomesFailedAndRetryRestartsIt() {
        var attempts = 0
        var key by mutableIntStateOf(0)
        var seen: FlowLoad<String> = FlowLoad.Loading
        rule.setContent {
            seen = rememberFlowLoad(flow {
                attempts++
                if (attempts == 1) error("disk unavailable")
                emit("ok")
            }, key)
        }
        rule.waitUntil(5_000) { seen is FlowLoad.Failed }
        assertEquals("disk unavailable", (seen as FlowLoad.Failed).message)
        assertEquals(1, attempts)
        key = 1
        rule.waitForIdle()
        rule.waitUntil(5_000) { seen is FlowLoad.Ready }
        assertEquals("ok", (seen as FlowLoad.Ready).value)
        assertEquals(2, attempts)
    }

    @Test fun anEmptyFirstEmissionIsReadyEmptyNotFailed() {
        var seen: FlowLoad<List<Int>> = FlowLoad.Loading
        rule.setContent { seen = rememberFlowLoad(flow { emit(emptyList()) }) }
        rule.waitUntil(5_000) { seen is FlowLoad.Ready }
        assertTrue((seen as FlowLoad.Ready).value.isEmpty())
    }

    @Test fun aScreenRetryRestartsTheRealOneShotLoader() {
        var attempts = 0
        var key by mutableIntStateOf(0)
        var retried = 0
        rule.setContent {
            val load = com.past9.phoneaos.ui.rememberLoad(key) {
                attempts++
                if (attempts == 1) error("db locked")
                listOf(com.past9.phoneaos.data.FocusSessionRow(label = "kept", plannedMin = 25, startedAt = 1, state = "running"))
            }
            FocusScreen(
                s = FocusUi(null, (load as? com.past9.phoneaos.ui.Loaded.Ready)?.value.orEmpty()),
                actions = FocusActionsUi(onBack = {}, onStart = { _, _ -> }, onPause = {}, onResume = {}, onExtend = {}, onStop = { _, _ -> }),
                loading = load is com.past9.phoneaos.ui.Loaded.Loading,
                error = (load as? com.past9.phoneaos.ui.Loaded.Failed)?.message,
                onRetry = { retried++; key++ },
            )
        }
        rule.waitUntil(5_000) { attempts == 1 }
        assertRetry()
        rule.waitUntil(5_000) { attempts == 2 }
        rule.waitForIdle()
        assertEquals(1, retried)
        assertTrue(rule.onAllNodesWithText(app.getString(R.string.ui_action_failed)).fetchSemanticsNodes().isEmpty())
    }

    @Test fun placesFailureIsVisibleEvenWhileTheEnvironmentIsStillLoading() {
        var retried = 0
        show {
            PlacesScreen(
                places = emptyList(), triggers = emptyList(),
                environment = PlaceEnvironment(loading = true),
                actions = PlaceActions(), error = "no location", onRetry = { retried++ },
            )
        }
        assertRetry()
        assertEquals(1, retried)
        assertEquals(0, rule.onAllNodesWithText(app.getString(R.string.places_empty)).fetchSemanticsNodes().size)
    }

    private fun show(content: @Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
            }
        }
        rule.waitForIdle()
    }

    private fun assertRetry() {
        val failed = app.getString(R.string.ui_action_failed)
        rule.onNodeWithText(failed).assertIsDisplayed()
        rule.onNodeWithText(app.getString(R.string.ui_retry)).performClick()
    }

    @Test fun focusShowsFailureAndRetries() {
        var retried = 0
        show {
            FocusScreen(
                s = FocusUi(null, emptyList()),
                actions = FocusActionsUi(onBack = {}, onStart = { _, _ -> }, onPause = {}, onResume = {}, onExtend = {}, onStop = { _, _ -> }),
                loading = false,
                error = "db locked",
                onRetry = { retried++ },
            )
        }
        assertRetry()
        assertEquals(1, retried)
        assertFalse(rule.onAllNodesWithText(app.getString(R.string.focus_empty)).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun inboxShowsFailureAndRetries() {
        var retried = 0
        show { InboxScreen(items = emptyList(), actions = InboxActions(), error = "db locked", onRetry = { retried++ }) }
        assertRetry()
        assertEquals(1, retried)
    }

    @Test fun placesShowsFailureAndRetries() {
        var retried = 0
        show {
            PlacesScreen(
                places = emptyList(), triggers = emptyList(),
                environment = PlaceEnvironment(playServices = true, fineLocation = true, backgroundLocation = true),
                actions = PlaceActions(), error = "no location", onRetry = { retried++ },
            )
        }
        assertRetry()
        assertEquals(1, retried)
        assertEquals(0, rule.onAllNodesWithText(app.getString(R.string.places_empty)).fetchSemanticsNodes().size)
    }

    @Test fun habitsShowsFailureAndRetries() {
        var retried = 0
        show {
            HabitsScreen(
                habits = emptyList(), marks = emptyMap(), weekStart = DayOfWeek.MONDAY,
                actions = HabitActions(), error = "db locked", onRetry = { retried++ },
            )
        }
        assertRetry()
        assertEquals(1, retried)
    }

    @Test fun routinesShowsFailureAndRetries() {
        var retried = 0
        show { RoutinesScreen(routines = emptyList(), actions = RoutineActions(), error = "db locked", onRetry = { retried++ }) }
        assertRetry()
        assertEquals(1, retried)
    }

}
