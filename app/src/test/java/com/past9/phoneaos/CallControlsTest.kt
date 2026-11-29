package com.past9.phoneaos

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import com.past9.phoneaos.ui.screens.CallScreen
import com.past9.phoneaos.ui.theme.AppTheme
import com.past9.phoneaos.voice.CallCore
import com.past9.phoneaos.voice.CallState
import com.past9.phoneaos.voice.PlaybackQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import androidx.compose.ui.test.assertIsNotEnabled

/**
 * The call's controls: the duration starts at connecting, Stop speaking silences one reply (and nothing after the turn),
 * Back asks before ending a live call, and all four controls fit a narrow, large-font screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CallControlsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun durationStartsAtConnectingSurvivesEndAndResetsOnTheNextCall() {
        var released = 0
        val core = CallCore { released++ }
        val g = core.begin(1_000)!!
        assertEquals(1_000L, core.state.value.startedAt)
        assertEquals(60_000L, core.state.value.copy(phase = "listening").elapsedMs(61_000))
        core.end()
        assertFalse(core.state.value.active)
        assertEquals("the duration is still there after the call", 1_000L, core.state.value.startedAt)
        assertEquals(61_000L, core.state.value.elapsedMs(62_000))
        assertEquals(1, released)
        val g2 = core.begin(5_000)!!
        assertNotEquals(g, g2)
        assertEquals(5_000L, core.state.value.startedAt)
        assertEquals(0L, core.state.value.elapsedMs(5_000))
    }

    private class Sink : PlaybackQueue.Sink {
        val written = ArrayList<Int>()
        var flushCalls = 0
        override fun write(pcm: ByteArray) { written += pcm.size }
        override fun flush() { flushCalls++ }
    }

    @Test fun stopSpeakingFlushesTheTurnIgnoresLateChunksAndAcceptsTheNextTurn() {
        val sink = Sink()
        val speaking = ArrayList<Boolean>()
        val q = PlaybackQueue(sink, { speaking += it })
        q.enqueue(ByteArray(4) { 1 }); q.pump(0)
        assertEquals(1, sink.written.size)
        q.stopTurn()
        assertFalse("the phone says it stopped", speaking.lastOrNull() ?: true)
        assertEquals(1, sink.flushCalls)
        q.enqueue(ByteArray(6) { 1 }); q.pump(0)
        assertEquals("a late chunk from the stopped turn is ignored", 1, sink.written.size)
        q.turnComplete()
        q.pump(0) // the turn-complete marker
        q.enqueue(ByteArray(8) { 1 }); q.pump(0)
        assertEquals("the next turn plays", 2, sink.written.size)
        assertEquals(8, sink.written.last())
    }

    @Test fun stopSpeakingIsShownOnlyWhileTheAgentSpeaksAndRunsOnce() {
        var stops = 0
        var phase by androidx.compose.runtime.mutableStateOf("listening")
        rule.setContent { AppTheme { CallScreen("Hina", CallState(active = true, phase = phase, startedAt = 1_000), {}, {}, {}, onStopSpeaking = { stops++ }) } }
        assertTrue(rule.onAllNodesWithText("Stop speaking").fetchSemanticsNodes().isEmpty())
        phase = "speaking"
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Stop speaking").performClick()
        assertEquals(1, stops)
    }

    @Test fun backDuringALiveCallAsksBeforeEndingAndEndStaysDirect() {
        var ends = 0
        rule.setContent { AppTheme { CallScreen("Hina", CallState(active = true, phase = "listening", startedAt = 1_000), {}, { ends++ }, {}) } }
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("End the call?").assertIsDisplayed()
        assertEquals("nothing ended before the confirmation", 0, ends)
        rule.onNode(androidx.compose.ui.test.hasText("End") and androidx.compose.ui.test.hasClickAction()).performClick()
        rule.waitForIdle()
        assertEquals(1, ends)
    }

    @Test fun anInactiveCallDoesNotAskOnBack() {
        var ends = 0
        rule.setContent { AppTheme { CallScreen("Hina", CallState(phase = "ended"), {}, { ends++ }, { onStartCount++ }) } }
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("End the call?").fetchSemanticsNodes().isEmpty())
        assertEquals(0, ends)
    }

    private var onStartCount = 0

    @Test fun allFourControlsStayVisibleAt360AndLargeFont() {
        RuntimeEnvironment.setQualifiers("w360dp-h780dp-xxhdpi")
        rule.setContent {
            AppTheme {
                val base = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                    CallScreen("Hina the Extraordinarily Long Named Agent", CallState(active = true, phase = "speaking", startedAt = 1_000, route = "SPEAKER"), {}, {}, {})
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Mute").assertIsDisplayed()
        rule.onNodeWithText("End").assertIsDisplayed()
        rule.onNodeWithText("Stop speaking").assertIsDisplayed()
        rule.onNodeWithText("Speaker").assertIsDisplayed()
    }

    @Test fun aDetailFreeCallRowIsNotClickableAndSaysWhy() {
        val row = com.past9.phoneaos.data.ChatItem(id = 1, kind = "call", text = "", meta = """{"kind":"voice","durationMs":9000}""", createdAt = 1)
        rule.setContent { AppTheme { com.past9.phoneaos.ui.screens.CallLogRow(row, "Nova") } }
        rule.onNodeWithText("No saved transcript").assertIsDisplayed()
        assertTrue(rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().isEmpty())
    }

    @Test fun knownCallErrorsAreLocalizedAndUnknownDetailIsCapped() {
        val ctx = RuntimeEnvironment.getApplication()
        assertEquals(ctx.getString(R.string.voice_err_no_network), CallCore.plainError(CallCore.NO_NETWORK, ctx))
        assertEquals(ctx.getString(R.string.voice_err_no_mic), CallCore.plainError(CallCore.NO_MIC, ctx))
        assertEquals(ctx.getString(R.string.voice_err_timed_out), CallCore.plainError(CallCore.TIMED_OUT, ctx))
        assertEquals(200, CallCore.plainError("x".repeat(500)).length)
    }

    @Test fun microphoneRecoveryIsDifferentForAFirstAndAPermanentDenial() {
        assertEquals(com.past9.phoneaos.voice.MicRecoveryAction.NONE, com.past9.phoneaos.voice.micRecovery(granted = true, asked = true, rationale = true))
        assertEquals(com.past9.phoneaos.voice.MicRecoveryAction.ASK, com.past9.phoneaos.voice.micRecovery(granted = false, asked = false, rationale = false))
        assertEquals(com.past9.phoneaos.voice.MicRecoveryAction.ASK, com.past9.phoneaos.voice.micRecovery(granted = false, asked = true, rationale = true))
        assertEquals(com.past9.phoneaos.voice.MicRecoveryAction.SETTINGS, com.past9.phoneaos.voice.micRecovery(granted = false, asked = true, rationale = false))
    }

    @Test fun aPermanentDenialOffersSettingsAndNeverRelaunchesThePrompt() {
        var starts = 0
        rule.setContent {
            AppTheme { CallScreen("Hina", CallState(phase = "failed", error = CallCore.NO_MIC, needsMic = true), {}, {}, { starts++ }, micAsked = true, micRationale = false) }
        }
        rule.onNodeWithText("Open Settings").assertIsDisplayed()
        val before = starts
        rule.onNodeWithContentDescription("Open Settings").performClick()
        val started = org.robolectric.Shadows.shadowOf(rule.activity).nextStartedActivity
        assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals("no permission prompt is relaunched", before, starts)
    }

    @Test fun aFirstDenialStillOffersTheMicrophoneAgain() {
        rule.setContent {
            AppTheme { CallScreen("Hina", CallState(phase = "failed", error = CallCore.NO_MIC, needsMic = true), {}, {}, {}, micAsked = true, micRationale = true) }
        }
        rule.onNodeWithText("Allow microphone").assertIsDisplayed()
    }

    @Test fun thePhoneVoiceIsChosenInThePhoneSettingsAndAFailureOffersRetry() {
        var opens = 0
        var succeeds = false
        rule.setContent {
            AppTheme {
                com.past9.phoneaos.ui.screens.VoiceSheet(
                    com.past9.phoneaos.data.AgentSettings(ttsProvider = "system"),
                    com.past9.phoneaos.ui.screens.VoiceActions(openSystemVoiceSettings = { opens++; succeeds }),
                    {},
                )
            }
        }
        rule.onNodeWithText("The phone's own voice is chosen in the phone's Settings, not here.").assertExists()
        rule.onNodeWithText("Open phone voice settings").performClick()
        assertEquals(1, opens)
        rule.onNodeWithText("The phone's voice settings could not be opened. Try again.").assertExists()
        rule.onNodeWithText("Retry").performClick()
        assertEquals(2, opens)
    }
}
