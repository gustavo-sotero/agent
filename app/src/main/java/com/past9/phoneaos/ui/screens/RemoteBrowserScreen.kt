package com.past9.phoneaos.ui.screens

import com.past9.phoneaos.ui.AppTextField
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.server.RemoteBrowserBackend
import com.past9.phoneaos.server.OkHttpRemoteBrowserStream
import com.past9.phoneaos.server.RemoteBrowserStream
import com.past9.phoneaos.server.RemoteStreamFrame
import com.past9.phoneaos.server.RemoteStreamState
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerException
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class RemoteBrowserSessionView(
    val id: String, val site: String, val origin: String, val profile: String,
    val status: String, val lastUsedAt: String?, val expiresAt: String?, val hasProfile: Boolean,
)
data class RemoteBrowserControlState(
    val selectedId: String? = null,
    val stream: RemoteStreamState = RemoteStreamState.Idle,
    val streamError: String? = null,
    val takeoverActive: Boolean = false,
    val paused: Boolean = false,
    val approvalRequired: Boolean = false,
    val approvalId: String? = null,
    val notice: String? = null,
) {
    /**
     * Input is accepted only while the local takeover grant is active and the stream is live. The server's
     * `ready.readOnly` describes the default (no grant) mode; an active local grant unlocks the controls.
     */
    val canInput: Boolean get() = takeoverActive && (stream as? RemoteStreamState.Live) != null
    val readOnly: Boolean get() = !canInput
}
data class RemoteBrowserState(
    val configured: Boolean = false,
    val loading: Boolean = true,
    val sessions: List<RemoteBrowserSessionView> = emptyList(),
    val minIntervalNote: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null,
    val control: RemoteBrowserControlState = RemoteBrowserControlState(),
)
data class RemoteBrowserActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onForget: (String) -> Unit = {},
    val onSelect: (String?) -> Unit = {},
    val onTakeover: (String) -> Unit = {},
    val onRelease: (String) -> Unit = {},
    val onPauseAgent: (String) -> Unit = {},
    val onResumeAgent: (String) -> Unit = {},
    val onRespondApproval: (String, Boolean) -> Unit = { _, _ -> },
    val onInput: (JSONObject) -> Unit = {},
    val onRetry: (String) -> Unit = {},
)

@Composable
fun RemoteBrowserScreen(state: RemoteBrowserState, actions: RemoteBrowserActions, onOpenServer: (() -> Unit)? = null) {
    if (!state.loading && !state.configured) {
        ServerDisabledScreen(stringResource(R.string.remote_browser_title), actions.onBack, onOpenServer)
        return
    }
    var forgetting by remember { mutableStateOf<RemoteBrowserSessionView?>(null) }
    SubScreen(stringResource(R.string.remote_browser_title), stringResource(R.string.remote_browser_sub), actions.onBack) { pad ->
        DetailColumn(pad) {
            if (state.loading) {
                com.past9.phoneaos.ui.LoadingState(Modifier.testTag("remote-browser-loading"))
                return@DetailColumn
            }
            ServerLine(state.error, isError = true)
            val selectedId = state.control.selectedId
            if (selectedId != null) {
                val selected = state.sessions.firstOrNull { it.id == selectedId }
                RemoteSessionPanel(state, actions, selectedId, selected)
                return@DetailColumn
            }
            Text(stringResource(R.string.remote_browser_read_only_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.remote_browser_count, state.sessions.size), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(start = 4.dp))
                TextButton(onClick = actions.onRefresh, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-refresh")) { Text(stringResource(R.string.mail_refresh)) }
            }
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("remote-browser-list")) {
                if (state.sessions.isEmpty()) {
                    Text(stringResource(R.string.remote_browser_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.sessions.forEachIndexed { index, s ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("remote-session-${s.id}"), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Language, null, tint = MaterialTheme.colorScheme.primary)
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(s.site.ifBlank { s.origin }.ifBlank { s.id }, style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(R.string.remote_browser_status, s.status, s.profile.ifBlank { "default" }), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (s.expiresAt != null) Text(stringResource(R.string.remote_browser_expires, shortStamp(s.expiresAt)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { actions.onSelect(s.id) }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-session-open-${s.id}")) {
                                Text(stringResource(R.string.remote_browser_open))
                            }
                            TextButton(onClick = { forgetting = s }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-session-forget-${s.id}")) {
                                Icon(Icons.Rounded.Delete, null, Modifier.padding(end = 4.dp)); Text(stringResource(R.string.remote_browser_forget))
                            }
                        }
                    }
                }
            }
        }
    }
    forgetting?.let { s ->
        ConfirmSheet(
            Icons.Rounded.Delete, stringResource(R.string.remote_browser_title), stringResource(R.string.remote_browser_forget_title),
            stringResource(R.string.remote_browser_forget_body), confirm = stringResource(R.string.remote_browser_forget),
            onConfirm = { forgetting = null; actions.onForget(s.id) }, onDismiss = { forgetting = null },
            cancel = stringResource(R.string.ui_cancel), destructive = true,
        )
    }
}

@Composable
private fun RemoteSessionPanel(state: RemoteBrowserState, actions: RemoteBrowserActions, sessionId: String, session: RemoteBrowserSessionView?) {
    val ctl = state.control
    val busy = state.busy
    val canInput = ctl.canInput && !busy
    AppCard(padding = PaddingValues(12.dp), modifier = Modifier.testTag("remote-browser-panel")) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val siteLabel = session?.let { s -> s.site.ifBlank { s.origin }.ifBlank { sessionId } } ?: sessionId
                    Text(siteLabel, style = MaterialTheme.typography.titleSmall)
                    if (session != null) Text(stringResource(R.string.remote_browser_status, session.status, session.profile.ifBlank { "default" }), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { actions.onSelect(null) }, enabled = !busy, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-close")) {
                    Text(stringResource(R.string.remote_browser_close))
                }
            }
            Text(
                stringResource(if (ctl.readOnly) R.string.remote_browser_badge_read_only else R.string.remote_browser_badge_human),
                style = MaterialTheme.typography.labelLarge,
                color = if (ctl.readOnly) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("remote-browser-badge"),
            )
            Text(
                stringResource(R.string.remote_browser_connection, connectionLabel(ctl.stream)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("remote-browser-connection"),
            )
            Text(stringResource(R.string.remote_browser_control_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val frame = (ctl.stream as? RemoteStreamState.Live)?.frame
            val bitmap: ImageBitmap? by produceState<ImageBitmap?>(initialValue = null, key1 = frame) {
                value = if (frame == null) null else withContext(Dispatchers.Default) {
                    runCatching { BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size)?.asImageBitmap() }.getOrNull()
                }
            }
            val frameBitmap = bitmap
            if (frameBitmap != null) {
                val frameTap = if (canInput && frame != null) {
                    val shown = frame
                    Modifier.pointerInput(shown, canInput) {
                        detectTapGestures { offset ->
                            val w = size.width.toFloat()
                            val h = size.height.toFloat()
                            if (w > 0f && h > 0f) {
                                val fw = shown.width.toFloat()
                                val fh = shown.height.toFloat()
                                val scale = minOf(w / fw, h / fh)
                                val drawnW = fw * scale
                                val drawnH = fh * scale
                                val left = (w - drawnW) / 2f
                                val top = (h - drawnH) / 2f
                                if (offset.x in left..(left + drawnW) && offset.y in top..(top + drawnH)) {
                                    val x = ((offset.x - left) / scale).coerceIn(0f, (shown.width - 1).toFloat()).toDouble()
                                    val y = ((offset.y - top) / scale).coerceIn(0f, (shown.height - 1).toFloat()).toDouble()
                                    actions.onInput(RemoteBrowserInputActions.pointer(shown, x, y))
                                }
                            }
                        }
                    }
                } else Modifier
                Image(
                    frameBitmap, stringResource(R.string.remote_browser_frame_desc),
                    Modifier.fillMaxWidth().heightIn(max = 320.dp).clip(MaterialTheme.shapes.medium)
                        .testTag("remote-browser-frame").then(frameTap),
                    contentScale = ContentScale.Fit,
                )
            } else {
                Text(
                    stringResource(R.string.remote_browser_no_frame),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("remote-browser-no-frame"),
                )
            }
            ServerLine((ctl.stream as? RemoteStreamState.Closed)?.reason, isError = true)
            ServerLine(ctl.streamError?.let { stringResource(R.string.remote_browser_stream_error, it) }, isError = true)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (ctl.stream is RemoteStreamState.Closed || ctl.stream is RemoteStreamState.Idle) {
                    TextButton(onClick = { actions.onRetry(sessionId) }, enabled = !busy, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-retry")) {
                        Text(stringResource(R.string.ui_retry))
                    }
                }
                if (ctl.takeoverActive) {
                    OutlinedButton(onClick = { actions.onRelease(sessionId) }, enabled = !busy, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-release")) {
                        Text(stringResource(R.string.remote_browser_release))
                    }
                } else {
                    Button(onClick = { actions.onTakeover(sessionId) }, enabled = !busy, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-takeover")) {
                        Text(stringResource(R.string.remote_browser_takeover))
                    }
                }
                if (ctl.paused) {
                    TextButton(onClick = { actions.onResumeAgent(sessionId) }, enabled = !busy, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-resume")) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.padding(end = 4.dp)); Text(stringResource(R.string.remote_browser_resume_agent))
                    }
                } else {
                    TextButton(onClick = { actions.onPauseAgent(sessionId) }, enabled = !busy, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-pause")) {
                        Icon(Icons.Rounded.Pause, null, Modifier.padding(end = 4.dp)); Text(stringResource(R.string.remote_browser_pause_agent))
                    }
                }
            }
            if (ctl.approvalRequired && ctl.approvalId != null) {
                Text(stringResource(R.string.remote_browser_approval_pending), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.testTag("remote-browser-approval-pending"))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { actions.onRespondApproval(ctl.approvalId, true) }, enabled = !busy, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-approve")) {
                        Text(stringResource(R.string.remote_browser_approve))
                    }
                    OutlinedButton(onClick = { actions.onRespondApproval(ctl.approvalId, false) }, enabled = !busy, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-decline")) {
                        Text(stringResource(R.string.remote_browser_decline))
                    }
                }
            }
            ServerLine(ctl.notice)
            if (!ctl.canInput) {
                Text(
                    stringResource(R.string.remote_browser_input_locked),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("remote-browser-input-locked"),
                )
            }
            var text by remember(sessionId) { mutableStateOf("") }
            var key by remember(sessionId) { mutableStateOf("") }
            var xText by remember(sessionId) { mutableStateOf("") }
            var yText by remember(sessionId) { mutableStateOf("") }
            var scrollText by remember(sessionId) { mutableStateOf("") }
            AppTextField(
                value = text, onValueChange = { if (it.length <= 16_000) text = it },
                enabled = canInput, singleLine = true,
                label = { Text(stringResource(R.string.remote_browser_input_text)) },
                modifier = Modifier.fillMaxWidth().testTag("remote-browser-input-text"),
            )
            TextButton(
                onClick = { actions.onInput(RemoteBrowserInputActions.action("type", frame, 0.0, 0.0, 0.0, text)); text = "" },
                enabled = canInput && text.isNotEmpty(),
                modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-input-send"),
            ) { Text(stringResource(R.string.remote_browser_send)) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                AppTextField(
                    value = xText, onValueChange = { if (numeric(it)) xText = it },
                    enabled = canInput, singleLine = true,
                    label = { Text(stringResource(R.string.remote_browser_click_x)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f).testTag("remote-browser-input-x"),
                )
                AppTextField(
                    value = yText, onValueChange = { if (numeric(it)) yText = it },
                    enabled = canInput, singleLine = true,
                    label = { Text(stringResource(R.string.remote_browser_click_y)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f).testTag("remote-browser-input-y"),
                )
                TextButton(
                    onClick = {
                        val x = xText.toDoubleOrNull(); val y = yText.toDoubleOrNull()
                        if (x != null && y != null) actions.onInput(RemoteBrowserInputActions.action("click", frame, x, y, 0.0, null))
                    },
                    enabled = canInput && xText.toDoubleOrNull() != null && yText.toDoubleOrNull() != null,
                    modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-input-click"),
                ) { Text(stringResource(R.string.remote_browser_click)) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                AppTextField(
                    value = key, onValueChange = { if (it.length <= 64) key = it },
                    enabled = canInput, singleLine = true,
                    label = { Text(stringResource(R.string.remote_browser_key)) },
                    modifier = Modifier.weight(1f).testTag("remote-browser-input-key"),
                )
                TextButton(
                    onClick = { actions.onInput(RemoteBrowserInputActions.action("key", frame, 0.0, 0.0, 0.0, key)); key = "" },
                    enabled = canInput && key.isNotBlank(),
                    modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-input-key-send"),
                ) { Text(stringResource(R.string.remote_browser_key_send)) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                AppTextField(
                    value = scrollText, onValueChange = { if (numeric(it)) scrollText = it },
                    enabled = canInput, singleLine = true,
                    label = { Text(stringResource(R.string.remote_browser_scroll_delta)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f).testTag("remote-browser-input-scroll-delta"),
                )
                TextButton(
                    onClick = {
                        val dy = scrollText.toDoubleOrNull()
                        if (dy != null) actions.onInput(RemoteBrowserInputActions.action("scroll", frame, 0.0, 0.0, dy, null))
                    },
                    enabled = canInput && scrollText.toDoubleOrNull() != null,
                    modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-input-scroll"),
                ) { Text(stringResource(R.string.remote_browser_scroll)) }
            }
        }
    }
}

private fun numeric(raw: String): Boolean = raw.length <= 12 && raw.all { it.isDigit() || it == '-' || it == '.' }

@Composable
private fun connectionLabel(connection: RemoteStreamState): String = stringResource(when (connection) {
    RemoteStreamState.Idle -> R.string.remote_browser_conn_idle
    RemoteStreamState.Connecting -> R.string.remote_browser_conn_connecting
    is RemoteStreamState.Live -> R.string.remote_browser_conn_live
    is RemoteStreamState.Closed -> if (connection.code == null) R.string.remote_browser_conn_failed else R.string.remote_browser_conn_closed
})

object RemoteBrowserInputActions {
    private fun clamp(value: Double, max: Int): Double {
        if (max <= 0) return 0.0
        return value.coerceIn(0.0, (max - 1).toDouble())
    }
    fun action(type: String, frame: RemoteStreamFrame?, x: Double, y: Double, deltaY: Double, text: String?): JSONObject {
        val maxX = frame?.width ?: 0
        val maxY = frame?.height ?: 0
        return when (type) {
            "type" -> JSONObject().put("type", "type").put("text", (text ?: "").take(16_000))
            "key" -> JSONObject().put("type", "key").put("key", (text ?: "").take(64))
            "pointer" -> JSONObject().put("type", "pointer").put("x", clamp(x, maxX)).put("y", clamp(y, maxY)).put("button", "left").put("click", true)
            "scroll" -> JSONObject().put("type", "scroll").put("x", clamp(x, maxX)).put("y", clamp(y, maxY)).put("deltaY", deltaY)
            else -> JSONObject().put("type", "click").put("x", clamp(x, maxX)).put("y", clamp(y, maxY))
        }
    }
    fun pointer(frame: RemoteStreamFrame?, x: Double, y: Double): JSONObject = action("pointer", frame, x, y, 0.0, null)
    fun scroll(frame: RemoteStreamFrame?, x: Double, y: Double, deltaY: Double): JSONObject = action("scroll", frame, x, y, deltaY, null)
}

object RemoteBrowserParse {
    fun sessions(root: JSONObject): List<RemoteBrowserSessionView> {
        val arr = root.optJSONArray("sessions") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                RemoteBrowserSessionView(
                    id = o.optString("id"), site = o.optString("site"), origin = o.optString("origin"),
                    profile = o.optString("profile").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
                    status = o.optString("status"),
                    lastUsedAt = o.optString("lastUsedAt").takeIf { it.isNotBlank() && it != "null" },
                    expiresAt = o.optString("expiresAt").takeIf { it.isNotBlank() && it != "null" },
                    hasProfile = o.optBoolean("hasProfile"),
                )
            }
        }
    }
}

data class RemoteBrowserRestore(val sessions: List<RemoteBrowserSessionView>, val selectedId: String?)

/**
 * Persists the last selected remote browser session id in settings and restores it only while the server
 * still lists that session. When it is gone the stale id is cleared and the list opens with no selection.
 */
class RemoteBrowserSessionSelection(private val settings: SettingsStore) {
    fun persistedId(): String? = settings.remoteBrowserSelectedSession()

    fun save(id: String?) = settings.setRemoteBrowserSelectedSession(id)

    fun restore(sessions: List<RemoteBrowserSessionView>, persisted: String? = persistedId()): String? {
        val candidate = persisted?.trim().orEmpty()
        if (candidate.isEmpty()) return null
        if (sessions.none { it.id == candidate }) {
            save(null)
            return null
        }
        return candidate
    }

    /** Restores the server session list and the persisted selection from one listSessions response. */
    fun resolve(root: JSONObject): RemoteBrowserRestore {
        val sessions = RemoteBrowserParse.sessions(root)
        return RemoteBrowserRestore(sessions, restore(sessions))
    }
}

@Composable
fun RemoteBrowserRoute(onBack: () -> Unit, onOpenServer: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { App.graph(ctx).settings }
    val link = remember { ServerLink(settings) }
    val client = remember { ServerClient() }
    val backend = remember { RemoteBrowserBackend.wired(link, client) }
    val selection = remember { RemoteBrowserSessionSelection(settings) }
    var bump by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var restoredSelection by remember { mutableStateOf(false) }
    var channel by remember { mutableStateOf<RemoteBrowserStream?>(null) }
    var streamState by remember { mutableStateOf<RemoteStreamState>(RemoteStreamState.Idle) }
    var streamError by remember { mutableStateOf<String?>(null) }
    var takeoverActive by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var approvalRequired by remember { mutableStateOf(false) }
    var approvalId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(channel) {
        val active = channel ?: return@LaunchedEffect
        launch {
            active.state.collect { st ->
                streamState = st
                if (st is RemoteStreamState.Closed) {
                    // Any stream close (including 4401 revoked / 4408 idle) ends the local takeover grant and UI takeover.
                    selectedId?.let { backend.clearTakeoverGrant(it) }
                    if (takeoverActive) {
                        takeoverActive = false; paused = false; sending = false
                    }
                }
            }
        }
        if (active is OkHttpRemoteBrowserStream) launch { active.lastError.collect { streamError = it } }
    }
    LaunchedEffect(selectedId, takeoverActive) {
        val id = selectedId ?: return@LaunchedEffect
        while (takeoverActive) {
            delay(1_000)
            if (!backend.hasActiveGrant(id)) {
                channel = null
                withContext(Dispatchers.IO) { runCatching { backend.stopTakeover(id) } }
            streamState = RemoteStreamState.Idle
                streamError = null
                takeoverActive = false; paused = false; sending = false; notice = "input_grant_expired"
                break
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            channel?.disconnect()
            selectedId?.let { backend.closeStream(it) }
        }
    }

    fun failureText(e: Exception): String = e.message ?: e.javaClass.simpleName

    fun resetSessionControl() {
        takeoverActive = false; paused = false; approvalRequired = false; approvalId = null; notice = null
    }

    fun selectSession(id: String?) {
        val previous = selectedId
        if (previous != null) backend.closeStream(previous) else channel?.disconnect()
        channel = null
        streamState = RemoteStreamState.Idle
        streamError = null
        selectedId = id
        selection.save(id)
        resetSessionControl()
        error = null
        if (id == null) return
        scope.launch {
            busy = true
            var openError: String? = null
            val opened = withContext(Dispatchers.IO) {
                try { backend.openStream(id) } catch (e: CancellationException) { throw e } catch (e: Exception) { openError = failureText(e); null }
            }
            busy = false
            if (opened != null) {
                if (selectedId == id) channel = opened else { opened.disconnect(); backend.closeStream(id) }
            } else error = openError
        }
    }

    fun startTakeover(id: String, approval: String?) {
        scope.launch {
            busy = true; error = null; notice = null
            var startError: String? = null
            val res = withContext(Dispatchers.IO) {
                try { backend.startTakeover(id, 60, approval) } catch (e: CancellationException) { throw e } catch (e: Exception) { startError = failureText(e); null }
            }
            busy = false
            if (res == null) { error = startError; return@launch }
            if (res.optBoolean("ok", false)) {
                takeoverActive = true; paused = res.optBoolean("paused", true)
                approvalRequired = false; approvalId = null
            } else if (res.optBoolean("approvalRequired", false)) {
                approvalRequired = true
                approvalId = res.optString("approvalId").takeIf { it.isNotBlank() }
                notice = res.optString("reason").takeIf { it.isNotBlank() }
            } else {
                notice = res.optString("reason").ifBlank { res.optString("status") }.ifBlank { "takeover_denied" }
            }
        }
    }

    fun respondApproval(id: String, approve: Boolean) {
        val pending = approvalId ?: return
        scope.launch {
            busy = true; error = null; notice = null
            val failure = withContext(Dispatchers.IO) {
                try {
                    val base = link.url ?: throw ServerException("server_not_configured", "No personal server is configured.")
                    val token = link.token ?: throw ServerException("server_not_configured", "No personal server is configured.")
                    client.respondApproval(base, token, pending, if (approve) "approve" else "deny", if (approve) "approved on the phone" else "declined on the phone")
                    null
                } catch (e: CancellationException) { throw e } catch (e: Exception) { failureText(e) }
            }
            busy = false
            if (failure != null) { error = failure; return@launch }
            approvalRequired = false; approvalId = null
            if (approve) startTakeover(id, pending) else notice = ctx.getString(R.string.remote_browser_approval_denied)
        }
    }

    fun releaseSession(id: String) {
        scope.launch {
            busy = true; error = null; notice = null
            val failure = withContext(Dispatchers.IO) {
                try { backend.stopTakeover(id); null } catch (e: CancellationException) { throw e } catch (e: Exception) { failureText(e) }
            }
            channel = null
            streamState = RemoteStreamState.Idle
            streamError = null
            sending = false
            resetSessionControl()
            busy = false
            if (failure != null) error = failure
        }
    }

    fun setPaused(id: String, pause: Boolean) {
        scope.launch {
            busy = true; error = null
            val failure = withContext(Dispatchers.IO) {
                try {
                    val base = link.url ?: throw ServerException("server_not_configured", "No personal server is configured.")
                    val token = link.token ?: throw ServerException("server_not_configured", "No personal server is configured.")
                    if (pause) client.pause(base, token, "agent", id) else client.resume(base, token, "agent", id)
                    null
                } catch (e: CancellationException) { throw e } catch (e: Exception) { failureText(e) }
            }
            busy = false
            if (failure != null) error = failure else paused = pause
        }
    }

    val loaded = rememberLoaded(bump) {
        if (!link.configured) return@rememberLoaded RemoteBrowserState(configured = false, loading = false)
        try {
            val root = backend.listSessions()
            RemoteBrowserState(configured = true, loading = false, sessions = RemoteBrowserParse.sessions(root))
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            RemoteBrowserState(configured = true, loading = false, error = e.message ?: e.javaClass.simpleName)
        }
    }
    // Restore the last selected session once the server's list arrives (never before, never over a user choice).
    // A session that disappeared from the server clears the stale id and leaves the list with no selection.
    LaunchedEffect(loaded) {
        if (restoredSelection) return@LaunchedEffect
        val snap = loaded ?: return@LaunchedEffect
        if (!snap.configured) { restoredSelection = true; return@LaunchedEffect }
        if (snap.loading || snap.error != null) return@LaunchedEffect
        restoredSelection = true
        if (selectedId == null) selection.restore(snap.sessions)?.let { selectSession(it) }
    }
    val control = RemoteBrowserControlState(
        selectedId = selectedId, stream = streamState, streamError = streamError,
        takeoverActive = takeoverActive && streamState is RemoteStreamState.Live, paused = paused,
        approvalRequired = approvalRequired, approvalId = approvalId, notice = notice?.takeIf { it.isNotBlank() },
    )
    val state = loaded?.copy(busy = busy || sending, error = error ?: loaded.error, control = control)
        ?: RemoteBrowserState(configured = true, loading = true, control = control)
    RemoteBrowserScreen(state, RemoteBrowserActions(
        onBack = onBack,
        onRefresh = { bump++ },
        onForget = { id ->
            scope.launch {
                busy = true; error = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        backend.forget(id); null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { failureText(e) }
                }
                busy = false
                if (failure != null) error = failure
                if (selectedId == id) {
                    channel?.disconnect(); channel = null
                    selectedId = null
                    selection.save(null)
                    streamState = RemoteStreamState.Idle
                    streamError = null
                    resetSessionControl()
                }
                bump++
            }
        },
        onSelect = { id -> selectSession(id) },
        onTakeover = { id -> startTakeover(id, null) },
        onRelease = { id -> releaseSession(id) },
        onPauseAgent = { id -> setPaused(id, true) },
        onResumeAgent = { id -> setPaused(id, false) },
        onRespondApproval = { _, approve -> respondApproval(selectedId.orEmpty(), approve) },
        onRetry = { id -> selectSession(id) },
        onInput = { action ->
            val id = selectedId
            if (id != null && takeoverActive && streamState is RemoteStreamState.Live) {
                scope.launch {
                    sending = true; notice = null
                    val failure = withContext(Dispatchers.IO) {
                        try {
                            val res = backend.sendTakeoverInput(id, null, action)
                            if (res.optBoolean("ok", false)) null
                            else res.optString("error").ifBlank { "input_rejected" } + (res.optString("message").takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
                        } catch (e: CancellationException) { throw e } catch (e: Exception) { failureText(e) }
                    }
                    sending = false
                    if (failure != null) notice = failure
                }
            } else if (id != null) {
                notice = "input_locked"
            }
        },
    ), onOpenServer = onOpenServer)
}
