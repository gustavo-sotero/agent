package com.past9.phoneaos.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.screens.humanDuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/** How fast a saved recording plays. Exactly these four, 1x first. */
enum class PlaybackSpeed(val rate: Float) {
    NORMAL(1f),
    ONE_AND_QUARTER(1.25f),
    ONE_AND_HALF(1.5f),
    DOUBLE(2f),
}

enum class RecordingPlaybackStatus { IDLE, PREPARING, READY, PLAYING, PAUSED, COMPLETED, ERROR }

enum class RecordingPlaybackError { MISSING, CORRUPT, FOCUS_DENIED, PLAYBACK_FAILED }

data class RecordingPlaybackState(
    val status: RecordingPlaybackStatus = RecordingPlaybackStatus.IDLE,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speed: PlaybackSpeed = PlaybackSpeed.NORMAL,
    val error: RecordingPlaybackError? = null,
)

/** What the platform player reports back to the controller. */
interface RecordingPlayerEvents {
    fun onPrepared(durationMs: Long)
    fun onCompletion()
    fun onError(error: RecordingPlaybackError)
}

/** The platform half (MediaPlayer on the phone, a fake in tests). */
interface RecordingPlayerBackend {
    fun prepare(file: File, events: RecordingPlayerEvents)
    fun start()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setSpeed(rate: Float)
    fun currentPositionMs(): Long
    fun durationMs(): Long
    fun release()
}

/** Audio focus, kept behind an interface so the controller's policy is testable without a phone. */
interface RecordingAudioFocus {
    /** `AudioManager.AUDIOFOCUS_REQUEST_GRANTED` when the sound may start. */
    fun request(listener: AudioManager.OnAudioFocusChangeListener): Int
    fun abandon()
}

/**
 * One saved recording's playback, owned by the sheet that shows it. No autoplay: [load] only prepares. Focus is asked
 * for on the person's play and given back on pause, stop, completion, error, a noisy route or disposal. Polling only
 * runs while sound is actually playing.
 */
class RecordingPlayerController(
    private val scope: CoroutineScope,
    private val backend: RecordingPlayerBackend,
    private val focus: RecordingAudioFocus,
    private val pollMs: Long = 250,
) {
    private val _state = MutableStateFlow(RecordingPlaybackState())
    val state: StateFlow<RecordingPlaybackState> = _state

    @Volatile private var released = false
    @Volatile private var disposition = 0
    private var file: File? = null
    private var poll: Job? = null
    private var focusHeld = false
    private var resumeOnFocusGain = false
    /** A tap that arrived while the player was still preparing: start as soon as it is ready. */
    private var pendingPlay = false

    private val listener = AudioManager.OnAudioFocusChangeListener { change -> onFocusChange(change) }

    private val events = object : RecordingPlayerEvents {
        override fun onPrepared(durationMs: Long) {
            if (released) return
            val d = if (durationMs > 0) durationMs else backend.durationMs()
            _state.value = _state.value.copy(status = RecordingPlaybackStatus.READY, durationMs = d, error = null)
            if (pendingPlay) { pendingPlay = false; play() }
        }

        override fun onCompletion() {
            if (released) return
            finish(RecordingPlaybackStatus.COMPLETED, null)
        }

        override fun onError(error: RecordingPlaybackError) {
            if (released) return
            finish(RecordingPlaybackStatus.ERROR, error)
        }
    }

    /** Prepares [file] without starting it. A missing file or a player that refuses becomes an explicit error. */
    suspend fun load(file: File?) {
        if (released) return
        releasePlayer()
        pendingPlay = false
        this.file = file
        if (file == null || !file.isFile) {
            _state.value = RecordingPlaybackState(status = RecordingPlaybackStatus.ERROR, error = RecordingPlaybackError.MISSING)
            return
        }
        _state.value = _state.value.copy(status = RecordingPlaybackStatus.PREPARING, positionMs = 0, error = null)
        backend.prepare(file, events)
    }

    /** Play or pause from the person's tap. */
    fun toggle() {
        if (released) return
        when (_state.value.status) {
            RecordingPlaybackStatus.PLAYING -> pauseByUser()
            // A finished take replays from the start: load() is asynchronous, so play() records the intent and
            // starts on prepared instead of returning silently while the player is still PREPARING.
            RecordingPlaybackStatus.COMPLETED, RecordingPlaybackStatus.IDLE -> scope.launch { load(file); play() }
            RecordingPlaybackStatus.ERROR -> Unit
            else -> play()
        }
    }

    /** Retry after an error: same file, fresh player, and the person asked for sound. */
    fun reload() {
        if (released) return
        scope.launch { load(file); play() }
    }

    private fun play() {
        if (released) return
        if (_state.value.status == RecordingPlaybackStatus.PREPARING) { pendingPlay = true; return }
        if (focus.request(listener) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            _state.value = _state.value.copy(status = RecordingPlaybackStatus.ERROR, error = RecordingPlaybackError.FOCUS_DENIED)
            return
        }
        focusHeld = true
        resumeOnFocusGain = false
        backend.setSpeed(_state.value.speed.rate)
        backend.start()
        _state.value = _state.value.copy(status = RecordingPlaybackStatus.PLAYING, error = null)
        startPolling()
    }

    private fun pauseByUser() {
        if (released) return
        resumeOnFocusGain = false
        backend.pause()
        _state.value = _state.value.copy(status = RecordingPlaybackStatus.PAUSED, positionMs = backend.currentPositionMs())
        stopPolling()
        abandonFocus()
    }

    /** A focus or route interruption: pause, and remember to resume if focus comes back. */
    private fun pauseByInterruption() {
        if (released || _state.value.status != RecordingPlaybackStatus.PLAYING) return
        resumeOnFocusGain = true
        backend.pause()
        _state.value = _state.value.copy(status = RecordingPlaybackStatus.PAUSED, positionMs = backend.currentPositionMs())
        stopPolling()
    }

    fun seekTo(positionMs: Long) {
        if (released) return
        val max = _state.value.durationMs.coerceAtLeast(0)
        val at = positionMs.coerceIn(0, max)
        backend.seekTo(at)
        _state.value = _state.value.copy(positionMs = at)
    }

    fun setSpeed(speed: PlaybackSpeed) {
        if (released) return
        backend.setSpeed(speed.rate)
        _state.value = _state.value.copy(speed = speed)
    }

    /** The person stopped: no sound, no focus, and no resume when focus returns. */
    fun stop() {
        if (released) return
        resumeOnFocusGain = false
        pendingPlay = false
        backend.pause()
        // The player is released too: a stopped take must not hold a decoder open while the sheet stays.
        releasePlayer()
        _state.value = _state.value.copy(status = RecordingPlaybackStatus.IDLE, positionMs = 0)
        stopPolling()
        abandonFocus()
    }

    fun onFocusChange(change: Int) {
        if (released) return
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> pauseByInterruption()
            AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnFocusGain && _state.value.status == RecordingPlaybackStatus.PAUSED) {
                resumeOnFocusGain = false
                play()
            }
        }
    }

    /** Headphones unplugged: pause, give up focus, and do not start again by itself. */
    fun onBecomingNoisy() {
        if (released) return
        resumeOnFocusGain = false
        backend.pause()
        if (_state.value.status == RecordingPlaybackStatus.PLAYING) _state.value = _state.value.copy(status = RecordingPlaybackStatus.PAUSED, positionMs = backend.currentPositionMs())
        stopPolling()
        abandonFocus()
    }

    /** Safe to call more than once; a late prepared or completion callback updates nothing afterwards. */
    fun release() {
        if (released) return
        released = true
        disposition++
        stopPolling()
        abandonFocus()
        releasePlayer()
        file = null
        _state.value = RecordingPlaybackState()
    }

    private fun finish(status: RecordingPlaybackStatus, error: RecordingPlaybackError?) {
        stopPolling()
        abandonFocus()
        releasePlayer()
        _state.value = _state.value.copy(status = status, error = error, positionMs = if (status == RecordingPlaybackStatus.COMPLETED) _state.value.durationMs else _state.value.positionMs)
    }

    private fun releasePlayer() {
        disposition++
        runCatching { backend.release() }
    }

    private fun abandonFocus() {
        if (!focusHeld) return
        focusHeld = false
        runCatching { focus.abandon() }
    }

    private fun startPolling() {
        stopPolling()
        val mine = disposition
        poll = scope.launch {
            while (isActive) {
                delay(pollMs)
                if (released || mine != disposition || _state.value.status != RecordingPlaybackStatus.PLAYING) break
                val at = backend.currentPositionMs().coerceAtLeast(0)
                val total = backend.durationMs().takeIf { it > 0 } ?: _state.value.durationMs
                _state.value = _state.value.copy(positionMs = at, durationMs = total)
            }
        }
    }

    private fun stopPolling() {
        poll?.cancel()
        poll = null
    }
}

/** MediaPlayer on the main Looper, with media/speech attributes set before preparation. */
class AndroidRecordingPlayerBackend : RecordingPlayerBackend {
    private var player: MediaPlayer? = null

    override fun prepare(file: File, events: RecordingPlayerEvents) {
        release()
        // A phone without a working media stack must become an explicit error, not a crash in the sheet.
        val p = runCatching { MediaPlayer() }.getOrNull() ?: run { events.onError(RecordingPlaybackError.PLAYBACK_FAILED); return }
        player = p
        runCatching {
            p.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            p.setOnPreparedListener { events.onPrepared(it.duration.toLong()) }
            p.setOnCompletionListener { events.onCompletion() }
            p.setOnErrorListener { _, _, _ -> events.onError(RecordingPlaybackError.CORRUPT); true }
            p.setDataSource(file.absolutePath)
            p.prepareAsync()
        }.onFailure { events.onError(if (!file.isFile) RecordingPlaybackError.MISSING else RecordingPlaybackError.CORRUPT) }
    }

    override fun start() { player?.let { runCatching { it.start() }.onFailure { } } }
    override fun pause() { player?.let { runCatching { it.pause() } } }
    override fun seekTo(positionMs: Long) { player?.let { runCatching { it.seekTo(positionMs.toInt()) } } }
    override fun setSpeed(rate: Float) {
        player?.let { p ->
            runCatching {
                val params = p.playbackParams
                params.speed = rate
                p.playbackParams = params
            }
        }
    }
    override fun currentPositionMs(): Long = player?.let { runCatching { it.currentPosition.toLong() }.getOrDefault(0) } ?: 0
    override fun durationMs(): Long = player?.let { runCatching { it.duration.toLong() }.getOrDefault(0) } ?: 0
    override fun release() { player?.let { runCatching { it.reset() }; runCatching { it.release() } }; player = null }
}

/** Audio focus for a saved recording: media/speech, gain, abandoned as soon as the sound stops. */
class AndroidRecordingAudioFocus(context: Context) : RecordingAudioFocus {
    private val am = context.applicationContext.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null

    override fun request(listener: AudioManager.OnAudioFocusChangeListener): Int {
        val manager = am ?: return AudioManager.AUDIOFOCUS_REQUEST_FAILED
        abandon()
        val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            .setOnAudioFocusChangeListener(listener)
            .setWillPauseWhenDucked(true)
            .build()
        request = r
        return runCatching { manager.requestAudioFocus(r) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
    }

    override fun abandon() {
        val r = request ?: return
        request = null
        am?.let { runCatching { it.abandonAudioFocusRequest(r) } }
    }
}

/**
 * The saved recording's player, as the sheet shows it: play/pause, elapsed and total, a seek bar and the four speeds.
 * It never autoplays. Leaving composition or the host going to STOP releases the player and gives back audio focus.
 */
@Composable
fun RecordingPlayer(file: File?, title: String, onRetry: () -> Unit) {
    val context = LocalContext.current
    val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    val controller = remember(file?.absolutePath) {
        RecordingPlayerController(scope, AndroidRecordingPlayerBackend(), AndroidRecordingAudioFocus(context))
    }
    // Headphones unplugged: pause and give up focus, the platform's own announcement. While this player exists,
    // the route change belongs to it — the broadcast is registered and unregistered with the sheet.
    DisposableEffect(controller, context) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: android.content.Intent?) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) controller.onBecomingNoisy()
            }
        }
        context.registerReceiver(receiver, android.content.IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    LaunchedEffect(file?.absolutePath) { controller.load(file) }
    RecordingPlayerHost(controller, title, onRetry) { scope.cancel() }
}

/**
 * Binds a controller to the sheet's life: leaving composition, or the host going to STOP, releases the player and the
 * audio focus. A late prepared/completion callback after that changes nothing (see the controller's [disposed] guard).
 */
@Composable
internal fun RecordingPlayerHost(controller: RecordingPlayerController, title: String, onRetry: () -> Unit, onDispose: () -> Unit = {}) {
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) controller.release() }
        lifecycle.lifecycle.addObserver(observer)
        onDispose {
            lifecycle.lifecycle.removeObserver(observer)
            controller.release()
            onDispose()
        }
    }
    RecordingPlayerView(controller, title, onRetry)
}

/** The player's controls against a controller (the composable above, or a fake in a test). */
@Composable
internal fun RecordingPlayerView(controller: RecordingPlayerController, title: String, onRetry: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val state by controller.state.collectAsState()
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(
                onClick = { if (state.status == RecordingPlaybackStatus.ERROR) controller.reload() else controller.toggle() },
                modifier = Modifier.size(56.dp),
                enabled = state.status != RecordingPlaybackStatus.PREPARING && state.status != RecordingPlaybackStatus.IDLE,
            ) {
                val icon = when (state.status) {
                    RecordingPlaybackStatus.PLAYING -> Icons.Rounded.Pause
                    RecordingPlaybackStatus.COMPLETED -> Icons.Rounded.Replay
                    else -> Icons.Rounded.PlayArrow
                }
                val label = when (state.status) {
                    RecordingPlaybackStatus.PLAYING -> stringResource(R.string.rec_pause)
                    RecordingPlaybackStatus.COMPLETED -> stringResource(R.string.rec_play_again)
                    else -> stringResource(R.string.rec_play)
                }
                Icon(icon, label)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                val positionDesc = stringResource(R.string.rec_player_position_desc)
                Text(
                    stringResource(R.string.rec_player_position, humanDuration(state.positionMs), humanDuration(state.durationMs.coerceAtLeast(state.positionMs))),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.semantics { contentDescription = positionDesc },
                )
                Slider(
                    value = state.positionMs.toFloat(),
                    onValueChange = { controller.seekTo(it.toLong()) },
                    valueRange = 0f..state.durationMs.coerceAtLeast(1).toFloat(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                )
            }
        }
        state.error?.let { error ->
            Spacer(Modifier.height(4.dp))
            Text(
                when (error) {
                    RecordingPlaybackError.MISSING -> stringResource(R.string.rec_player_missing)
                    RecordingPlaybackError.CORRUPT -> stringResource(R.string.rec_player_corrupt)
                    RecordingPlaybackError.FOCUS_DENIED -> stringResource(R.string.rec_player_focus_denied)
                    RecordingPlaybackError.PLAYBACK_FAILED -> stringResource(R.string.rec_player_failed)
                },
                style = MaterialTheme.typography.bodySmall,
                color = cs.error,
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlaybackSpeed.entries.forEach { speed ->
                val label = when (speed) {
                    PlaybackSpeed.NORMAL -> stringResource(R.string.rec_speed_normal)
                    PlaybackSpeed.ONE_AND_QUARTER -> stringResource(R.string.rec_speed_quarter)
                    PlaybackSpeed.ONE_AND_HALF -> stringResource(R.string.rec_speed_half)
                    PlaybackSpeed.DOUBLE -> stringResource(R.string.rec_speed_double)
                }
                androidx.compose.material3.FilterChip(
                    selected = state.speed == speed,
                    onClick = { controller.setSpeed(speed) },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}
