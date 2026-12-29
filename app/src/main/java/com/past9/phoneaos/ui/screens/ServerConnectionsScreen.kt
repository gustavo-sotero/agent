package com.past9.phoneaos.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetHead
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class OAuthConnectionView(val id: String, val provider: String, val label: String, val scopes: List<String>, val status: String, val expiresAt: String)
data class McpClientRow(val id: String, val name: String, val scopes: List<String>)
data class McpTokenRow(val id: String, val clientId: String, val label: String, val prefix: String, val scopes: List<String>, val lastUsedAt: String?, val revoked: Boolean)

data class ServerConnectionsState(
    val configured: Boolean = false,
    val loading: Boolean = true,
    val connections: List<OAuthConnectionView> = emptyList(),
    val clients: List<McpClientRow> = emptyList(),
    val tokens: List<McpTokenRow> = emptyList(),
    val newToken: String? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

data class ServerConnectionsActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onBegin: (provider: String, scopes: String) -> Unit = { _, _ -> },
    val onRevokeConnection: (String) -> Unit = {},
    val onAddClient: (name: String, scopes: String) -> Unit = { _, _ -> },
    val onRemoveClient: (String) -> Unit = {},
    val onCreateToken: (clientId: String, scopes: String) -> Unit = { _, _ -> },
    val onRevokeToken: (String) -> Unit = {},
    val onDismissToken: () -> Unit = {},
)

@Composable
fun ServerConnectionsScreen(state: ServerConnectionsState, actions: ServerConnectionsActions, onOpenServer: (() -> Unit)? = null) {
    if (!state.loading && !state.configured) {
        ServerDisabledScreen(stringResource(R.string.connections_title), actions.onBack, onOpenServer)
        return
    }
    var begin by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var tokenFor by remember { mutableStateOf<McpClientRow?>(null) }
    var removeClient by remember { mutableStateOf<McpClientRow?>(null) }
    var revokeToken by remember { mutableStateOf<McpTokenRow?>(null) }
    SubScreen(stringResource(R.string.connections_title), stringResource(R.string.connections_sub), actions.onBack) { pad ->
        DetailColumn(pad) {
            if (state.loading) {
                com.past9.phoneaos.ui.LoadingState(Modifier.testTag("connections-loading"))
                return@DetailColumn
            }
            ServerLine(state.error, isError = true)
            state.newToken?.let { token ->
                val ctx = LocalContext.current
                AppCard(modifier = Modifier.testTag("mcp-new-token")) {
                    Text(stringResource(R.string.connections_mcp_token_once), style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    Text(token, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("mcp-new-token-value"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = {
                                runCatching {
                                    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("MCP token", token))
                                }
                            },
                            modifier = Modifier.heightIn(min = MinTarget).testTag("mcp-new-token-copy"),
                        ) { Text(stringResource(R.string.settings_copy)) }
                        TextButton(onClick = actions.onDismissToken, modifier = Modifier.heightIn(min = MinTarget).testTag("mcp-new-token-dismiss")) { Text(stringResource(R.string.ui_cancel)) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SectionHeader(stringResource(R.string.connections_oauth_title), null, Modifier.weight(1f).padding(start = 4.dp, top = 6.dp))
                TextButton(onClick = actions.onRefresh, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("connections-refresh")) { Text(stringResource(R.string.mail_refresh)) }
            }
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("oauth-connections")) {
                if (state.connections.isEmpty()) {
                    Text(stringResource(R.string.connections_oauth_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.connections.forEachIndexed { index, c ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("oauth-row-${c.id}"), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(c.provider + (if (c.label.isNotBlank()) " · ${c.label}" else ""), style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(R.string.connections_oauth_status, c.status), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(stringResource(R.string.connections_scopes, c.scopes.joinToString(", ")), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { actions.onRevokeConnection(c.id) }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("oauth-revoke-${c.id}")) {
                                Text(stringResource(R.string.connections_revoke))
                            }
                        }
                    }
                }
            }
            Text(stringResource(R.string.connections_begin_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
            Button(onClick = { begin = true }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("oauth-begin")) {
                Icon(Icons.Rounded.Link, null, Modifier.width(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.connections_begin_button))
            }
            SectionHeader(stringResource(R.string.connections_mcp_title), null, Modifier.padding(start = 4.dp, top = 6.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("mcp-clients")) {
                if (state.clients.isEmpty()) {
                    Text(stringResource(R.string.connections_mcp_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.clients.forEachIndexed { index, c ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("mcp-client-${c.id}")) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Hub, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(c.name.ifBlank { c.id }, style = MaterialTheme.typography.titleSmall)
                                    Text(stringResource(R.string.connections_scopes, c.scopes.joinToString(", ")), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { tokenFor = c }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("mcp-token-create-${c.id}")) {
                                    Icon(Icons.Rounded.Key, null, Modifier.padding(end = 4.dp)); Text(stringResource(R.string.connections_mcp_token_create))
                                }
                                TextButton(onClick = { removeClient = c }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("mcp-client-remove-${c.id}")) {
                                    Text(stringResource(R.string.connections_mcp_remove))
                                }
                            }
                        }
                    }
                }
            }
            TextButton(onClick = { adding = true }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("mcp-client-add")) {
                Text(stringResource(R.string.connections_mcp_add))
            }
            SectionHeader(stringResource(R.string.connections_mcp_tokens), null, Modifier.padding(start = 4.dp, top = 6.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("mcp-tokens")) {
                if (state.tokens.isEmpty()) {
                    Text(stringResource(R.string.connections_mcp_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.tokens.forEachIndexed { index, t ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("mcp-token-${t.id}"), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(t.label.ifBlank { t.prefix.ifBlank { t.id } }, style = MaterialTheme.typography.titleSmall)
                                Text("${t.prefix.ifBlank { "…" }} · ${t.clientId}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    if (t.revoked) stringResource(R.string.server_device_revoked) else stringResource(R.string.connections_mcp_token_last, shortStamp(t.lastUsedAt).ifBlank { "-" }),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { revokeToken = t }, enabled = !t.revoked && !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("mcp-token-revoke-${t.id}")) {
                                Text(stringResource(R.string.connections_mcp_token_revoke))
                            }
                        }
                    }
                }
            }
        }
    }
    if (begin) BeginOAuthSheet(onDismiss = { begin = false }, onBegin = { provider, scopes -> actions.onBegin(provider, scopes); begin = false })
    if (adding) AddClientSheet(onDismiss = { adding = false }, onAdd = { name, scopes -> actions.onAddClient(name, scopes); adding = false })
    tokenFor?.let { client ->
        CreateTokenSheet(client, onDismiss = { tokenFor = null }, onCreate = { scopes -> actions.onCreateToken(client.id, scopes); tokenFor = null })
    }
    removeClient?.let { client ->
        ConfirmSheet(Icons.Rounded.Hub, stringResource(R.string.connections_title), stringResource(R.string.connections_remove_title),
            stringResource(R.string.connections_remove_body), confirm = stringResource(R.string.connections_remove_confirm),
            onConfirm = { removeClient = null; actions.onRemoveClient(client.id) }, onDismiss = { removeClient = null },
            cancel = stringResource(R.string.ui_cancel), destructive = true)
    }
    revokeToken?.let { token ->
        ConfirmSheet(Icons.Rounded.Key, stringResource(R.string.connections_title), stringResource(R.string.connections_token_revoke_title),
            stringResource(R.string.connections_token_revoke_body), confirm = stringResource(R.string.connections_token_revoke_confirm),
            onConfirm = { revokeToken = null; actions.onRevokeToken(token.id) }, onDismiss = { revokeToken = null },
            cancel = stringResource(R.string.ui_cancel), destructive = true)
    }
}

@Composable
private fun BeginOAuthSheet(onDismiss: () -> Unit, onBegin: (String, String) -> Unit) {
    var provider by remember { mutableStateOf("") }
    var scopes by remember { mutableStateOf("read") }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("oauth-sheet-dismiss")) { Icon(Icons.Rounded.Close, stringResource(R.string.ui_cancel)) }
                Spacer(Modifier.width(6.dp))
                SheetHead(Icons.Rounded.Link, stringResource(R.string.connections_title), stringResource(R.string.connections_begin_title), stringResource(R.string.connections_begin_hint))
            }
            AppTextField(provider, { provider = it }, Modifier.fillMaxWidth().testTag("oauth-provider"), label = { Text(stringResource(R.string.connections_begin_provider)) }, singleLine = true)
            AppTextField(scopes, { scopes = it }, Modifier.fillMaxWidth().testTag("oauth-scopes"), label = { Text(stringResource(R.string.connections_begin_scopes)) }, singleLine = true)
            Button(
                onClick = { onBegin(provider.trim(), scopes.trim()) }, enabled = provider.isNotBlank(),
                modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 8.dp).testTag("oauth-begin-submit"),
            ) { Text(stringResource(R.string.connections_begin_button)) }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AddClientSheet(onDismiss: () -> Unit, onAdd: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var scopes by remember { mutableStateOf("read:*") }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("mcp-add-dismiss")) { Icon(Icons.Rounded.Close, stringResource(R.string.ui_cancel)) }
                Spacer(Modifier.width(6.dp))
                SheetHead(Icons.Rounded.Hub, stringResource(R.string.connections_title), stringResource(R.string.connections_mcp_add))
            }
            AppTextField(name, { name = it }, Modifier.fillMaxWidth().testTag("mcp-add-name"), label = { Text(stringResource(R.string.connections_mcp_name)) }, singleLine = true)
            AppTextField(scopes, { scopes = it }, Modifier.fillMaxWidth().testTag("mcp-add-scopes"), label = { Text(stringResource(R.string.connections_mcp_scopes)) }, singleLine = true)
            Button(
                onClick = { onAdd(name.trim(), scopes.trim()) }, enabled = name.isNotBlank(),
                modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 8.dp).testTag("mcp-add-submit"),
            ) { Text(stringResource(R.string.connections_mcp_add)) }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun CreateTokenSheet(client: McpClientRow, onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var scopes by remember { mutableStateOf(client.scopes.joinToString(",").ifBlank { "read:*" }) }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("mcp-token-sheet-dismiss")) { Icon(Icons.Rounded.Close, stringResource(R.string.ui_cancel)) }
                Spacer(Modifier.width(6.dp))
                SheetHead(Icons.Rounded.Key, stringResource(R.string.connections_title), stringResource(R.string.connections_mcp_token_create), client.name)
            }
            Text(stringResource(R.string.connections_mcp_token_once), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            AppTextField(scopes, { scopes = it }, Modifier.fillMaxWidth().testTag("mcp-token-scopes"), label = { Text(stringResource(R.string.connections_mcp_scopes)) }, singleLine = true)
            Button(
                onClick = { onCreate(scopes.trim()) },
                modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 8.dp).testTag("mcp-token-submit"),
            ) { Text(stringResource(R.string.connections_mcp_token_create)) }
            Spacer(Modifier.height(16.dp))
        }
    }
}

object ConnectionsParse {
    private fun strings(o: JSONObject, key: String): List<String> = o.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } } }.orEmpty()
    fun connections(root: JSONObject): List<OAuthConnectionView> = (root.optJSONArray("connections") ?: JSONArray()).let { arr ->
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { o ->
            OAuthConnectionView(o.optString("id"), o.optString("provider"), o.optString("label"), strings(o, "scopes"), o.optString("status"), shortStamp(o.optString("expiresAt")))
        } }
    }
    fun clients(root: JSONObject): List<McpClientRow> = (root.optJSONArray("clients") ?: JSONArray()).let { arr ->
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { o -> McpClientRow(o.optString("id"), o.optString("name"), strings(o, "scopes")) } }
    }
    fun tokens(root: JSONObject): List<McpTokenRow> = (root.optJSONArray("tokens") ?: JSONArray()).let { arr ->
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { o ->
            McpTokenRow(o.optString("id"), o.optString("clientId"), o.optString("label"), o.optString("tokenPrefix"), strings(o, "scopes"),
                o.optString("lastUsedAt").takeIf { it.isNotBlank() && it != "null" }, o.optString("revokedAt").let { it.isNotBlank() && it != "null" })
        } }
    }
}

@Composable
fun ServerConnectionsRoute(onBack: () -> Unit, onOpenServer: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bump by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // A token created by mcp_token_create is handed off in memory only and consumed here exactly once.
    var newToken by remember { mutableStateOf(com.past9.phoneaos.server.McpTokenReveal.consume()?.token) }
    val loaded = rememberLoaded(bump) {
        val link = ServerLink(App.graph(ctx).settings)
        if (!link.configured) return@rememberLoaded ServerConnectionsState(configured = false, loading = false)
        val client = ServerClient(); val base = link.url!!; val token = link.token!!
        try {
            val connections = ConnectionsParse.connections(client.request(base, token, "GET", "/connections"))
            val clients = ConnectionsParse.clients(client.request(base, token, "GET", "/mcp/clients"))
            val tokens = ConnectionsParse.tokens(client.request(base, token, "GET", "/mcp/tokens"))
            ServerConnectionsState(configured = true, loading = false, connections = connections, clients = clients, tokens = tokens)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            ServerConnectionsState(configured = true, loading = false, error = e.message ?: e.javaClass.simpleName)
        }
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error, newToken = newToken) ?: ServerConnectionsState(configured = true, loading = true)
    fun op(block: suspend (ServerClient, String, String) -> String?) {
        scope.launch {
            busy = true; error = null
            val failure = withContext(Dispatchers.IO) {
                try {
                    val link = ServerLink(App.graph(ctx).settings)
                    block(ServerClient(), link.url!!, link.token!!)
                } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            }
            busy = false
            if (failure != null) error = failure
            bump++
        }
    }
    ServerConnectionsScreen(state, ServerConnectionsActions(
        onBack = onBack,
        onRefresh = { bump++ },
        onBegin = { provider, scopes ->
            scope.launch {
                busy = true; error = null
                val outcome = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        val scopesArr = JSONArray(); scopes.split(',').map { it.trim() }.filter { it.isNotBlank() }.forEach { scopesArr.put(it) }
                        val res = ServerClient().request(link.url!!, link.token!!, "POST", "/oauth/connections/start", JSONObject().put("provider", provider).put("scopes", scopesArr))
                        val url = res.optString("authorizationUrl").takeIf { it.startsWith("https://") || it.startsWith("http://") }
                        url to (if (url == null) "invalid_response" else null)
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { null to (e.message ?: e.javaClass.simpleName) }
                }
                busy = false
                val url = outcome.first
                if (url != null) {
                    runCatching {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure { error = it.message ?: "could not open browser" }
                } else error = outcome.second
            }
        },
        onRevokeConnection = { id -> op { c, base, token -> c.request(base, token, "DELETE", "/connections/${java.net.URLEncoder.encode(id, "UTF-8")}"); null } },
        onAddClient = { name, scopes ->
            op { c, base, token ->
                val arr = JSONArray(); scopes.split(',').map { it.trim() }.filter { it.isNotBlank() }.forEach { arr.put(it) }
                c.request(base, token, "POST", "/mcp/clients", JSONObject().put("name", name).put("scopes", arr)); null
            }
        },
        onRemoveClient = { id -> op { c, base, token -> c.request(base, token, "DELETE", "/mcp/clients/${java.net.URLEncoder.encode(id, "UTF-8")}"); null } },
        onCreateToken = { clientId, scopes ->
            scope.launch {
                busy = true; error = null
                val pair = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        val arr = JSONArray(); scopes.split(',').map { it.trim() }.filter { it.isNotBlank() }.forEach { arr.put(it) }
                        val res = ServerClient().request(link.url!!, link.token!!, "POST", "/mcp/clients/${java.net.URLEncoder.encode(clientId, "UTF-8")}/tokens", JSONObject().put("scopes", arr))
                        res.optString("token").takeIf { it.isNotBlank() }?.let { it to null } ?: (null to "invalid_response")
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { null to (e.message ?: e.javaClass.simpleName) }
                }
                busy = false
                if (pair.first != null) newToken = pair.first else error = pair.second
                bump++
            }
        },
        onRevokeToken = { id -> op { c, base, token -> c.request(base, token, "DELETE", "/mcp/tokens/${java.net.URLEncoder.encode(id, "UTF-8")}"); null } },
        onDismissToken = { newToken = null },
    ), onOpenServer = onOpenServer)
}
