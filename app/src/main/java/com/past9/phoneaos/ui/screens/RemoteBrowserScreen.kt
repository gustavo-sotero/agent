package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.server.RemoteBrowserBackend
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.ui.AppCard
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
data class RemoteBrowserState(
    val configured: Boolean = false,
    val loading: Boolean = true,
    val sessions: List<RemoteBrowserSessionView> = emptyList(),
    val minIntervalNote: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null,
)
data class RemoteBrowserActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onForget: (String) -> Unit = {},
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
    val loaded = rememberLoaded(bump) {
        val link = ServerLink(App.graph(ctx).settings)
        if (!link.configured) return@rememberLoaded RemoteBrowserState(configured = false, loading = false)
        try {
            val root = RemoteBrowserBackend(link).listSessions()
            RemoteBrowserState(configured = true, loading = false, sessions = RemoteBrowserParse.sessions(root))
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            RemoteBrowserState(configured = true, loading = false, error = e.message ?: e.javaClass.simpleName)
        }
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error) ?: RemoteBrowserState(configured = true, loading = true)
    RemoteBrowserScreen(state, RemoteBrowserActions(
        onBack = onBack,
        onRefresh = { bump++ },
        onForget = { id ->
            scope.launch {
                busy = true; error = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        RemoteBrowserBackend(ServerLink(App.graph(ctx).settings)).forget(id); null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false
                if (failure != null) error = failure
                bump++
            }
        },
    ), onOpenServer = onOpenServer)
}
