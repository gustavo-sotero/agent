package com.past9.phoneaos.ui.screens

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
import androidx.compose.material.icons.rounded.Lock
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetHead
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import com.past9.phoneaos.vault.LocalVault
import com.past9.phoneaos.vaultgate.AndroidBiometricGate
import com.past9.phoneaos.vaultgate.BiometricGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class VaultMetaView(val id: String, val label: String, val origin: String, val kind: String, val local: Boolean)
data class VaultState(
    val local: List<VaultMetaView> = emptyList(),
    val serverConfigured: Boolean = false,
    val server: List<VaultMetaView> = emptyList(),
    val loading: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null,
)
data class VaultActions(
    val onBack: () -> Unit = {},
    val onAdd: (label: String, origin: String, kind: String, secret: String) -> Unit = { _, _, _, _ -> },
    val onRevokeLocal: (String) -> Unit = {},
    val onRevokeServer: (String) -> Unit = {},
    val onRefresh: () -> Unit = {},
)

@Composable
fun VaultScreen(state: VaultState, actions: VaultActions, gate: BiometricGate? = null) {
    val context = LocalContext.current
    val activeGate = remember(gate) { gate ?: AndroidBiometricGate(context) }
    var adding by remember { mutableStateOf(false) }
    SubScreen(stringResource(R.string.vault_title), stringResource(R.string.vault_sub), actions.onBack) { pad ->
        DetailColumn(pad) {
            if (state.loading) {
                com.past9.phoneaos.ui.LoadingState(Modifier.testTag("vault-loading"))
                return@DetailColumn
            }
            ServerLine(state.error, isError = true)
            Text(stringResource(R.string.vault_no_cards), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 4.dp))
            SectionHeader(stringResource(R.string.vault_local_title), null, Modifier.padding(start = 4.dp, top = 4.dp))
            LocalOnlyTag()
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("vault-local")) {
                if (state.local.isEmpty()) {
                    Text(stringResource(R.string.vault_local_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.local.forEachIndexed { index, item ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("vault-local-${item.id}"), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.label.ifBlank { item.id }, style = MaterialTheme.typography.titleSmall)
                                Text("${item.kind} · ${item.origin}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(stringResource(R.string.vault_consent, item.origin), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { actions.onRevokeLocal(item.id) }, modifier = Modifier.testTag("vault-local-delete-${item.id}")) {
                                Icon(Icons.Rounded.Close, stringResource(R.string.vault_delete))
                            }
                        }
                    }
                }
            }
            Button(onClick = { adding = true }, modifier = Modifier.heightIn(min = MinTarget).testTag("vault-add")) {
                Icon(Icons.Rounded.Lock, null, Modifier.width(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.vault_add))
            }
            SectionHeader(stringResource(R.string.vault_server_title), null, Modifier.padding(start = 4.dp, top = 6.dp))
            if (!state.serverConfigured) {
                AppCard(modifier = Modifier.testTag("vault-server-off")) {
                    Text(stringResource(R.string.vault_server_off), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${state.server.size}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).padding(start = 4.dp))
                    TextButton(onClick = actions.onRefresh, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("vault-refresh")) { Text(stringResource(R.string.mail_refresh)) }
                }
                AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("vault-server")) {
                    if (state.server.isEmpty()) {
                        Text(stringResource(R.string.vault_local_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                    } else {
                        state.server.forEachIndexed { index, item ->
                            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("vault-server-${item.id}"), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(item.label.ifBlank { item.id }, style = MaterialTheme.typography.titleSmall)
                                    Text("${item.kind} · ${item.origin}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { actions.onRevokeServer(item.id) }, modifier = Modifier.testTag("vault-server-delete-${item.id}")) {
                                    Icon(Icons.Rounded.Close, stringResource(R.string.vault_delete))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (adding) {
        SecureInputSheet(onDismiss = { adding = false }, gate = activeGate, onSave = { label, origin, kind, secret ->
            actions.onAdd(label, origin, kind, secret); adding = false
        })
    }
}

@Composable
fun VaultRoute(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bump by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val loaded = rememberLoaded(bump) {
        val settings = App.graph(ctx).settings
        val local = LocalVault(settings).list().map { VaultMetaView(it.id, it.label, it.origin, it.kind, true) }
        val link = ServerLink(settings)
        if (!link.configured) return@rememberLoaded VaultState(local = local, serverConfigured = false, loading = false)
        try {
            val root = ServerClient().request(link.url!!, link.token!!, "GET", "/vault/items")
            val arr = root.optJSONArray("items")
            val server = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
                arr?.optJSONObject(i)?.let { o -> VaultMetaView(o.optString("id"), o.optString("label"), o.optString("origin"), o.optString("kind"), false) }
            }
            VaultState(local = local, serverConfigured = true, server = server, loading = false)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            VaultState(local = local, serverConfigured = true, loading = false, error = e.message ?: e.javaClass.simpleName)
        }
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error) ?: VaultState(loading = true)
    VaultScreen(state, VaultActions(
        onBack = onBack,
        onAdd = { label, origin, kind, secret ->
            scope.launch {
                error = null
                val failure = withContext(Dispatchers.IO) {
                    LocalVault(App.graph(ctx).settings).put(label, origin, kind, secret).exceptionOrNull()?.message
                }
                if (failure != null) error = failure
                bump++
            }
        },
        onRevokeLocal = { id ->
            scope.launch { withContext(Dispatchers.IO) { LocalVault(App.graph(ctx).settings).revoke(id) }; bump++ }
        },
        onRevokeServer = { id ->
            scope.launch {
                busy = true; error = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        deleteVaultServerItem(ServerLink(App.graph(ctx).settings), id)
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false; if (failure != null) error = failure; bump++
            }
        },
        onRefresh = { bump++ },
    ))
}

internal fun deleteVaultServerItem(link: ServerLink, id: String) {
    val encoded = java.net.URLEncoder.encode(id, "UTF-8").replace("+", "%20")
    ServerClient().request(link.url!!, link.token!!, "DELETE", "/vault/items/$encoded")
}

object VaultParse {
    fun items(root: JSONObject): List<VaultMetaView> {
        val arr = root.optJSONArray("items") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { o ->
            VaultMetaView(o.optString("id"), o.optString("label"), o.optString("origin"), o.optString("kind"), false)
        } }
    }
}
