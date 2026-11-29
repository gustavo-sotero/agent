package com.past9.phoneaos

import android.media.AudioManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.past9.phoneaos.ui.PlaybackSpeed
import com.past9.phoneaos.ui.RecordingAudioFocus
import com.past9.phoneaos.ui.RecordingPlaybackError
import com.past9.phoneaos.ui.RecordingPlaybackStatus
import com.past9.phoneaos.ui.RecordingPlayerBackend
import com.past9.phoneaos.ui.RecordingPlayerController
import com.past9.phoneaos.ui.RecordingPlayerEvents
import com.past9.phoneaos.ui.RecordingPlayerHost
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * A saved recording's player, away from the phone: no autoplay, focus asked only on the person's play, pauses on every
 * interruption, no resume after the person stopped, 250 ms polling, and a release that is final and idempotent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingPlayerTest {
    @get:Rule val rule = createComposeRule()

    private class FakeBackend : RecordingPlayerBackend {
        var startCalls = 0
        var pauseCalls = 0
        var releases = 0
        var prepares = 0
        var speedNow = 0f
        var seekTo: Long? = null
        var duration = 4_000L
        var position = 0L
        var playing = false
        var events: RecordingPlayerEvents? = null
        var corrupt = false
        override fun prepare(file: File, events: RecordingPlayerEvents) {
            prepares++
            this.events = events
            if (corrupt) events.onError(RecordingPlaybackError.CORRUPT) else events.onPrepared(duration)
        }
        override fun start() { startCalls++; playing = true }
        override fun pause() { pauseCalls++; playing = false }
        override fun seekTo(positionMs: Long) { seekTo = positionMs; position = positionMs }
        override fun setSpeed(rate: Float) { speedNow = rate }
        override fun currentPositionMs(): Long { if (playing) position += 250; return position }
        override fun durationMs(): Long = duration
        override fun release() { releases++; playing = false }
        fun complete() = events?.onCompletion()
        fun fail() = events?.onError(RecordingPlaybackError.PLAYBACK_FAILED)
        fun preparedLate() = events?.onPrepared(9_000)
    }

    private class FakeFocus : RecordingAudioFocus {
        var granted = true
        var requests = 0
        var abandoned = 0
        var listener: AudioManager.OnAudioFocusChangeListener? = null
        override fun request(listener: AudioManager.OnAudioFocusChangeListener): Int {
            this.listener = listener
            if (!granted) return AudioManager.AUDIOFOCUS_REQUEST_FAILED
            requests++
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        override fun abandon() { abandoned++ }
    }

    private fun file(): File = Files.createTempFile("recording", ".wav").toFile().apply {
        writeBytes(com.past9.phoneaos.voice.DictationTape.header(0) + ByteArray(3_200))
    }

    private fun controller(scope: kotlinx.coroutines.CoroutineScope, backend: FakeBackend, focus: FakeFocus) =
        RecordingPlayerController(scope, backend, focus)

    @Test fun loadingPreparesAndNeverAutoplays() = runTest {
        val backend = FakeBackend(); val focus = FakeFocus()
        val c = controller(backgroundScope, backend, focus)
        c.load(file())
        runCurrent()
        assertEquals(RecordingPlaybackStatus.READY, c.state.value.status)
        assertEquals(0, backend.startCalls)
        assertEquals(0, focus.requests)
    }

    @Test fun playWithoutFocusStartsNothing() = runTest {
        val backend = FakeBackend(); val focus = FakeFocus().apply { granted = false }
        val c = controller(backgroundScope, backend, focus)
        c.load(file()); c.toggle(); runCurrent()
        assertEquals(0, backend.startCalls)
        assertEquals(RecordingPlaybackStatus.ERROR, c.state.value.status)
        assertEquals(RecordingPlaybackError.FOCUS_DENIED, c.state.value.error)
    }

    @Test fun grantedFocusStartsExactlyOnce() = runTest {
        val backend = FakeBackend(); val focus = FakeFocus()
        val c = controller(backgroundScope, backend, focus)
        c.load(file()); c.toggle(); runCurrent()
        assertEquals(1, backend.startCalls)
        assertEquals(1, focus.requests)
        assertEquals(RecordingPlaybackStatus.PLAYING, c.state.value.status)
    }

    @Test fun everyFocusLossPausesAndAGainResumesOnlyAfterAnInterruption() = runTest {
        for (loss in listOf(AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)) {
            val backend = FakeBackend(); val focus = FakeFocus()
            val c = controller(backgroundScope, backend, focus)
            c.load(file()); c.toggle(); runCurrent()
            focus.listener!!.onAudioFocusChange(loss)
            assertEquals("loss $loss pauses", RecordingPlaybackStatus.PAUSED, c.state.value.status)
            focus.listener!!.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertEquals("gain after $loss resumes", RecordingPlaybackStatus.PLAYING, c.state.value.status)
            assertEquals(2, backend.startCalls)
        }
    }

    @Test fun aPauseByThePersonNeverResumesOnItsOwn() = runTest {
        val backend = FakeBackend(); val focus = FakeFocus()
        val c = controller(backgroundScope, backend, focus)
        c.load(file()); c.toggle(); runCurrent()
        c.toggle() // the person paused
        assertEquals(RecordingPlaybackStatus.PAUSED, c.state.value.status)
        assertEquals(1, focus.abandoned)
        focus.listener!!.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(RecordingPlaybackStatus.PAUSED, c.state.value.status)
        assertEquals(1, backend.startCalls)
    }

    @Test fun unpluggedHeadphonesPauseAndNeverResume() = runTest {
        val backend = FakeBackend(); val focus = FakeFocus()
        val c = controller(backgroundScope, backend, focus)
        c.load(file()); c.toggle(); runCurrent()
        c.onBecomingNoisy()
        assertEquals(RecordingPlaybackStatus.PAUSED, c.state.value.status)
        assertEquals(1, focus.abandoned)
        focus.listener!!.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(RecordingPlaybackStatus.PAUSED, c.state.value.status)
        assertEquals(1, backend.startCalls)
    }

    @Test fun seekingClampsToTheRecording() = runTest {
        val backend = FakeBackend(); val focus = FakeFocus()
        val c = controller(backgroundScope, backend, focus)
        c.load(file())
        c.seekTo(-5); assertEquals(0L, backend.seekTo)
        c.seekTo(9_999); assertEquals(4_000L, backend.seekTo)
        c.seekTo(1_234); assertEquals(1_234L, backend.seekTo)
        assertEquals(1_234L, c.state.value.positionMs)
    }

    @Test fun theFourSpeedsReachThePlayerExactly() = runTest {
        val backend = FakeBackend(); val focus = FakeFocus()
        val c = controller(backgroundScope, backend, focus)
        c.load(file())
        PlaybackSpeed.entries.forEach { s -> c.setSpeed(s); assertEquals(s.rate, backend.speedNow, 0f) }
        assertEquals(listOf(1f, 1.25f, 1.5f, 2f), PlaybackSpeed.entries.map { it.rate })
    }

    @Test fun pollingAdvancesEvery250MillisecondsAndNotAt249() = runTest {
        val backend = FakeBackend(); val focus = FakeFocus()
        val c = controller(backgroundScope, backend, focus)
        c.load(file()); c.toggle(); runCurrent()
        assertEquals(0L, c.state.value.positionMs)
        advanceTimeBy(249); runCurrent()
        assertEquals(0L, c.state.value.positionMs)
        advanceTimeBy(1); runCurrent()
        assertEquals(250L, c.state.value.positionMs)
        advanceTimeBy(250); runCurrent()
        assertEquals(500L, c.state.value.positionMs)
        c.toggle() // pause stops the polling
        advanceTimeBy(1_000); runCurrent()
        assertEquals(500L, c.state.value.positionMs)
    }

    @Test fun aMissingOrCorruptFileBecomesAnErrorAndReleases() = runTest {
        val missing = controller(backgroundScope, FakeBackend(), FakeFocus()).also { it.load(File("does-not-exist.wav")); runCurrent() }
        assertEquals(RecordingPlaybackStatus.ERROR, missing.state.value.status)
        assertEquals(RecordingPlaybackError.MISSING, missing.state.value.error)

        val backend = FakeBackend().apply { corrupt = true }
        val corrupt = controller(this, backend, FakeFocus())
        corrupt.load(file()); runCurrent()
        assertEquals(RecordingPlaybackStatus.ERROR, corrupt.state.value.status)
        assertEquals(RecordingPlaybackError.CORRUPT, corrupt.state.value.error)
        assertTrue("the refused player was released", backend.releases >= 1)
    }

    @Test fun completionAndPlaybackFailureReleaseAndGiveBackFocus() = runTest {
        val backend = FakeBackend(); val focus = FakeFocus()
        val c = controller(backgroundScope, backend, focus)
        c.load(file()); c.toggle(); runCurrent()
        val before = backend.releases
        backend.complete(); runCurrent()
        assertEquals(RecordingPlaybackStatus.COMPLETED, c.state.value.status)
        assertEquals(before + 1, backend.releases)
        assertEquals(1, focus.abandoned)

        val b2 = FakeBackend(); val f2 = FakeFocus()
        val c2 = controller(this, b2, f2)
        c2.load(file()); c2.toggle(); runCurrent()
        val before2 = b2.releases
        b2.fail(); runCurrent()
        assertEquals(RecordingPlaybackStatus.ERROR, c2.state.value.status)
        assertEquals(RecordingPlaybackError.PLAYBACK_FAILED, c2.state.value.error)
        assertEquals(before2 + 1, b2.releases)
        assertEquals(1, f2.abandoned)
    }

    @Test fun replayingAFinishedRecordingPreparesItAgain() = runTest {
        val backend = FakeBackend(); val focus = FakeFocus()
        val c = controller(backgroundScope, backend, focus)
        c.load(file()); c.toggle(); runCurrent()
        backend.complete()
        c.toggle(); runCurrent()
        assertEquals(2, backend.prepares)
        assertEquals(2, backend.startCalls)
        assertEquals(RecordingPlaybackStatus.PLAYING, c.state.value.status)
    }

    @Test fun repeatedReleaseIsHarmlessAndLateCallbacksAreIgnored() = runTest {
        val backend = FakeBackend(); val focus = FakeFocus()
        val c = controller(backgroundScope, backend, focus)
        c.load(file()); c.toggle(); runCurrent()
        val before = backend.releases
        c.release(); c.release(); c.release()
        assertEquals(before + 1, backend.releases)
        assertEquals(1, focus.abandoned)
        backend.preparedLate(); backend.complete(); backend.fail(); runCurrent()
        assertEquals(RecordingPlaybackStatus.IDLE, c.state.value.status)
        assertEquals(null, c.state.value.error)
    }

    private class TestOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun leavingCompositionReleasesThePlayer() = runTest {
        val backend = FakeBackend(); val focus = FakeFocus()
        val c = controller(backgroundScope, backend, focus)
        var shown by androidx.compose.runtime.mutableStateOf(true)
        rule.setContent {
            AppTheme { if (shown) RecordingPlayerHost(c, "A recording", onRetry = {}) }
        }
        rule.waitForIdle()
        c.load(file()); c.toggle(); runCurrent()
        val before = backend.releases
        shown = false
        rule.waitForIdle()
        assertTrue(backend.releases > before)
        assertEquals(1, focus.abandoned)
        backend.preparedLate()
        assertEquals(RecordingPlaybackStatus.IDLE, c.state.value.status)
    }

    @Test fun theHostGoingToStopReleasesThePlayer() {
        val backend = FakeBackend(); val focus = FakeFocus()
        val c = RecordingPlayerController(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), backend, focus)
        kotlinx.coroutines.runBlocking { c.load(file()) }
        c.toggle()
        val owner = TestOwner().apply { registry.currentState = Lifecycle.State.RESUMED }
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                AppTheme { RecordingPlayerHost(c, "A recording", onRetry = {}) }
            }
        }
        rule.waitForIdle()
        val released = backend.releases
        val abandoned = focus.abandoned
        owner.registry.currentState = Lifecycle.State.CREATED
        rule.waitForIdle()
        assertTrue("STOP released the backend", backend.releases > released)
        assertTrue("STOP gave back focus", focus.abandoned > abandoned)
    }
}
