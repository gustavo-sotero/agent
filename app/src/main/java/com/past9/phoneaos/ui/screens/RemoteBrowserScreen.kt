package com.past9.phoneaos.ui.screens

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.server.RemoteBrowserBackend
import com.past9.phoneaos.server.RemoteBrowserFrame
import com.past9.phoneaos.server.RemoteBrowserStreamClient
import com.past9.phoneaos.server.RemoteBrowserStreamEvents
import com.past9.phoneaos.server.RemoteBrowserStreams
import com.past9.phoneaos.server.RemoteTakeoverGrants
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class RemoteBrowserSessionView(
    val id: String, val site: String, val origin: String, val profile: String,
    val status: String, val lastUsedAt: String?, val expiresAt: String?, val hasProfile: Boolean,
)
data class RemoteBrowserStreamView(
    val connected: Boolean = false,
    val readOnly: Boolean = true,
    val humanControl: Boolean = false,
    val frame: RemoteBrowserFrame? = null,
    val expiresAtMs: Long? = null,
    val error: String? = null,
)
data class RemoteBrowserState(
    val configured: Boolean = false,
    val loading: Boolean = true,
    val sessions: List<RemoteBrowserSessionView> = emptyList(),
    val minIntervalNote: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null,
    val activeSessionId: String? = null,
    val stream: RemoteBrowserStreamView? = null,
)
data class RemoteBrowserActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onForget: (String) -> Unit = {},
    val onWatch: (String) -> Unit = {},
    val onStopWatch: () -> Unit = {},
    val onTakeover: (String) -> Unit = {},
    val onRelease: (String) -> Unit = {},
    val onInput: (String, JSONObject) -> Unit = { _, _ -> },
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
                            if (s.status == "active") {
                                TextButton(onClick = { actions.onWatch(s.id) }, enabled = !state.busy && state.activeSessionId != s.id, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-session-watch-${s.id}")) {
                                    Text(stringResource(R.string.remote_browser_watch))
                                }
                            }
                            TextButton(onClick = { forgetting = s }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-session-forget-${s.id}")) {
                                Icon(Icons.Rounded.Delete, null, Modifier.padding(end = 4.dp)); Text(stringResource(R.string.remote_browser_forget))
                            }
                        }
                    }
                }
            }
            val activeId = state.activeSessionId
            if (activeId != null) {
                RemoteBrowserStreamCard(activeId, state.stream ?: RemoteBrowserStreamView(), actions)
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
private fun RemoteBrowserStreamCard(sessionId: String, stream: RemoteBrowserStreamView, actions: RemoteBrowserActions) {
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var typed by remember { mutableStateOf("") }
    val frame = stream.frame
    AppCard(modifier = Modifier.fillMaxWidth().testTag("remote-browser-stream")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (stream.humanControl && !stream.readOnly) R.string.remote_browser_human_control_badge else R.string.remote_browser_read_only_badge),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (stream.humanControl && !stream.readOnly) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).testTag("remote-browser-mode"),
                )
                TextButton(onClick = actions.onStopWatch, modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-stop")) {
                    Text(stringResource(R.string.remote_browser_stop))
                }
            }
            Text(
                stringResource(if (stream.connected) R.string.remote_browser_stream_connected else R.string.remote_browser_stream_connecting),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("remote-browser-stream-status"),
            )
            val bitmap = remember(frame?.dataUrl) {
                frame?.let { f ->
                    runCatching {
                        val comma = f.dataUrl.indexOf(',')
                        if (comma < 0) null else {
                            val bytes = Base64.decode(f.dataUrl.substring(comma + 1), Base64.DEFAULT)
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }
                    }.getOrNull()
                }
            }
            if (frame != null && bitmap != null) {
                val canTap = stream.humanControl && !stream.readOnly
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.remote_browser_title),
                    modifier = Modifier.fillMaxWidth()
                        .aspectRatio(frame.width.toFloat() / frame.height.toFloat())
                        .onSizeChanged { boxSize = it }
                        .pointerInput(canTap, frame.seq, boxSize) {
                            if (canTap) detectTapGestures { off ->
                                if (boxSize.width > 0 && boxSize.height > 0) {
                                    val viewportW = frame.viewportWidth ?: frame.width
                                    val viewportH = frame.viewportHeight ?: frame.height
                                    val x = (off.x / boxSize.width * viewportW).toInt().coerceIn(0, viewportW - 1)
                                    val y = (off.y / boxSize.height * viewportH).toInt().coerceIn(0, viewportH - 1)
                                    actions.onInput(sessionId, JSONObject().put("type", "click").put("x", x).put("y", y))
                                }
                            }
                        }
                        .testTag("remote-browser-frame"),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (stream.humanControl && !stream.readOnly) {
                    OutlinedButton(onClick = { actions.onRelease(sessionId) }, modifier = Modifier.weight(1f).heightIn(min = MinTarget).testTag("remote-browser-release")) {
                        Text(stringResource(R.string.remote_browser_release))
                    }
                } else {
                    Button(onClick = { actions.onTakeover(sessionId) }, modifier = Modifier.weight(1f).heightIn(min = MinTarget).testTag("remote-browser-takeover")) {
                        Text(stringResource(R.string.remote_browser_takeover))
                    }
                }
            }
            if (stream.humanControl && !stream.readOnly) {
                AppTextField(
                    value = typed, onValueChange = { typed = it.take(4000) },
                    label = { Text(stringResource(R.string.remote_browser_input_hint)) },
                    modifier = Modifier.fillMaxWidth().testTag("remote-browser-input-text"),
                    singleLine = true,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (typed.isNotEmpty()) {
                                actions.onInput(sessionId, JSONObject().put("type", "type").put("text", typed))
                                typed = ""
                            }
                        },
                        enabled = typed.isNotEmpty(),
                        modifier = Modifier.weight(1f).heightIn(min = MinTarget).testTag("remote-browser-send-type"),
                    ) { Text(stringResource(R.string.remote_browser_send_type)) }
                    OutlinedButton(
                        onClick = { actions.onInput(sessionId, JSONObject().put("type", "key").put("key", "Enter")) },
                        modifier = Modifier.heightIn(min = MinTarget).testTag("remote-browser-key-enter"),
                    ) { Text(stringResource(R.string.remote_browser_key_enter)) }
                }
            }
            if (stream.expiresAtMs != null) {
                Text(stringResource(R.string.remote_browser_expires, shortStamp(java.time.Instant.ofEpochMilli(stream.expiresAtMs).toString())), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            stream.error?.let { msg ->
                Text(stringResource(R.string.remote_browser_stream_error, msg), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("remote-browser-stream-error"))
            }
        }
    }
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

@Composable
fun RemoteBrowserRoute(onBack: () -> Unit, onOpenServer: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bump by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var activeId by remember { mutableStateOf<String?>(null) }
    var stream by remember { mutableStateOf(RemoteBrowserStreamView()) }
    val clientHolder = remember { arrayOfNulls<RemoteBrowserStreamClient>(1) }
    val link = remember { ServerLink(App.graph(ctx).settings) }
    val streamErrorLabel = stringResource(R.string.remote_browser_stream_error)
    val approvalPending = stringResource(R.string.remote_browser_approval_pending)

    fun closeStream() {
        clientHolder[0]?.let { c -> RemoteBrowserStreams.unregister(c); runCatching { c.close() } }
        clientHolder[0] = null
        activeId = null
        stream = RemoteBrowserStreamView()
    }
    DisposableEffect(Unit) {
        onDispose {
            clientHolder[0]?.let { c -> RemoteBrowserStreams.unregister(c); runCatching { c.close() } }
            clientHolder[0] = null
        }
    }

    val loaded = rememberLoaded(bump) {
        if (!link.configured || !link.flag("remote_browser")) return@rememberLoaded RemoteBrowserState(configured = false, loading = false)
        try {
            val root = RemoteBrowserBackend(link).listSessions()
            RemoteBrowserState(configured = true, loading = false, sessions = RemoteBrowserParse.sessions(root))
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            RemoteBrowserState(configured = true, loading = false, error = e.message ?: e.javaClass.simpleName)
        }
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error, activeSessionId = activeId, stream = if (activeId != null) stream else null)
        ?: RemoteBrowserState(configured = true, loading = true)

    fun runAction(block: suspend (RemoteBrowserBackend) -> Unit) {
        scope.launch {
            busy = true; error = null
            val failure = withContext(Dispatchers.IO) {
                try { block(RemoteBrowserBackend(link)); null }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            }
            busy = false
            if (failure != null) error = failure
        }
    }

    RemoteBrowserScreen(state, RemoteBrowserActions(
        onBack = onBack,
        onRefresh = { bump++ },
        onForget = { id ->
            if (activeId == id) closeStream()
            runAction { it.forget(id) }
            bump++
        },
        onWatch = { id ->
            closeStream()
            val events = object : RemoteBrowserStreamEvents {
                override fun onReady(readOnly: Boolean, expiresAtMs: Long?) {
                    val grant = RemoteTakeoverGrants.active(id, System.currentTimeMillis())
                    scope.launch {
                        stream = stream.copy(
                            connected = true, readOnly = readOnly || grant == null,
                            humanControl = grant != null, expiresAtMs = expiresAtMs ?: grant?.expiresAtMs, error = null,
                        )
                    }
                }
                override fun onFrame(frame: RemoteBrowserFrame) {
                    scope.launch { stream = stream.copy(frame = frame, connected = true) }
                }
                override fun onInputAck(ok: Boolean, errorCode: String?, errorMessage: String?) {
                    if (!ok) scope.launch { stream = stream.copy(error = errorMessage ?: errorCode) }
                }
                override fun onClosed(code: Int, reason: String, errorCode: String?) {
                    if (code == 4401) RemoteTakeoverGrants.clear(id)
                    scope.launch {
                        stream = stream.copy(
                            connected = false, readOnly = true, humanControl = false,
                            error = errorCode?.let { String.format(streamErrorLabel, it) },
                        )
                    }
                }
                override fun onError(code: String, message: String) {
                    scope.launch { stream = stream.copy(error = String.format(streamErrorLabel, message)) }
                }
            }
            val client = RemoteBrowserStreamClient(link, id, events)
            clientHolder[0] = client
            activeId = id
            stream = RemoteBrowserStreamView()
            RemoteBrowserStreams.register(client)
            val connectedRes = client.connect()
            if (!connectedRes.optBoolean("ok", false)) {
                val msg = connectedRes.optString("message").ifBlank { connectedRes.optString("error") }
                stream = stream.copy(error = String.format(streamErrorLabel, msg))
            }
        },
        onStopWatch = { closeStream() },
        onTakeover = { id ->
            scope.launch {
                busy = true; error = null
                try {
                    val res = withContext(Dispatchers.IO) { RemoteBrowserBackend(link).startTakeover(id) }
                    if (res.optBoolean("ok", false)) {
                        val grant = RemoteTakeoverGrants.active(id, System.currentTimeMillis())
                        stream = stream.copy(connected = stream.connected, readOnly = false, humanControl = grant != null, expiresAtMs = grant?.expiresAtMs, error = if (grant == null) approvalPending else null)
                    } else if (res.optBoolean("approvalRequired", false)) {
                        stream = stream.copy(error = approvalPending)
                    } else {
                        error = res.optString("message").ifBlank { res.optString("error").ifBlank { "takeover_failed" } }
                    }
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    error = e.message ?: e.javaClass.simpleName
                } finally { busy = false }
            }
        },
        onRelease = { id ->
            scope.launch {
                busy = true; error = null
                try {
                    withContext(Dispatchers.IO) { RemoteBrowserBackend(link).stopTakeover(id) }
                    stream = stream.copy(readOnly = true, humanControl = false, expiresAtMs = null, error = null)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    error = e.message ?: e.javaClass.simpleName
                } finally { busy = false }
            }
        },
        onInput = { id, action ->
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    try { RemoteBrowserBackend(link).sendTakeoverInput(id, null, action) }
                    catch (e: CancellationException) { throw e } catch (e: Exception) {
                        JSONObject().put("ok", false).put("error", "network_error").put("message", e.message ?: e.javaClass.simpleName)
                    }
                }
                if (!res.optBoolean("ok", false)) {
                    stream = stream.copy(error = res.optString("message").ifBlank { res.optString("error") })
                }
            }
        },
    ), onOpenServer = onOpenServer)
}
