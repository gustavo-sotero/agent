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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.server.DeviceInfo
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.LoadingState
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ServerSettingsState(
    val loading: Boolean = true,
    val configured: Boolean = false,
    val url: String = "",
    val email: String = "",
    val devices: List<DeviceInfo> = emptyList(),
    val flags: Map<String, Boolean> = emptyMap(),
    val localFlags: Map<String, Boolean> = emptyMap(),
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

data class ServerSettingsActions(
    val onBack: () -> Unit = {},
    val onSignIn: (url: String, email: String, password: String, create: Boolean) -> Unit = { _, _, _, _ -> },
    /** Register a second account with a single-use invite token created on an already signed-in device. */
    val onRegisterWithInvite: (url: String, email: String, password: String, inviteToken: String) -> Unit = { _, _, _, _ -> },
    val onCreateInvite: () -> Unit = {},
    val onSignOut: () -> Unit = {},
    val onRevokeDevice: (String) -> Unit = {},
    val onFlag: (String, Boolean) -> Unit = { _, _ -> },
    val onLocalFlag: (String, Boolean) -> Unit = { _, _ -> },
    val onRefresh: () -> Unit = {},
)

object ServerFlags {
    val names = listOf("remote_browser", "connections", "meetings", "rooms")
    fun label(name: String): Int = when (name) {
        "remote_browser" -> R.string.server_flag_remote_browser
        "connections" -> R.string.server_flag_connections
        "meetings" -> R.string.server_flag_meetings
        else -> R.string.server_flag_rooms
    }
}

/** On-demand P2 features (local to this phone, off until the user enables each one). */
object LocalP2Flags {
    val names = listOf("mcp_client", "webhooks", "ask_forms", "routine_flows", "crm", "local_vault", "workflows", "channels")
    fun label(name: String): Int = when (name) {
        "mcp_client" -> R.string.p2_flag_mcp_client
        "webhooks" -> R.string.p2_flag_webhooks
        "ask_forms" -> R.string.p2_flag_ask_forms
        "routine_flows" -> R.string.p2_flag_routine_flows
        "crm" -> R.string.p2_flag_crm
        "local_vault" -> R.string.p2_flag_local_vault
        "workflows" -> R.string.p2_flag_workflows
        else -> R.string.p2_flag_channels
    }
    fun read(settings: SettingsStore): Map<String, Boolean> = mapOf(
        "mcp_client" to settings.mcpClientEnabled(),
        "webhooks" to settings.webhooksEnabled(),
        "ask_forms" to settings.askFormsEnabled(),
        "routine_flows" to settings.routineFlowsEnabled(),
        "crm" to settings.crmEnabled(),
        "local_vault" to settings.localVaultEnabled(),
        "workflows" to settings.workflowsEnabled(),
        "channels" to settings.channelsEnabled(),
    )
    fun set(settings: SettingsStore, name: String, on: Boolean) {
        when (name) {
            "mcp_client" -> settings.setMcpClientEnabled(on)
            "webhooks" -> settings.setWebhooksEnabled(on)
            "ask_forms" -> settings.setAskFormsEnabled(on)
            "routine_flows" -> settings.setRoutineFlowsEnabled(on)
            "crm" -> settings.setCrmEnabled(on)
            "local_vault" -> settings.setLocalVaultEnabled(on)
            "workflows" -> settings.setWorkflowsEnabled(on)
            "channels" -> settings.setChannelsEnabled(on)
        }
    }
}

@Composable
fun ServerSettingsScreen(state: ServerSettingsState, actions: ServerSettingsActions, onOpenServer: (() -> Unit)? = null) {
    SubScreen(stringResource(R.string.server_title), stringResource(R.string.server_sub), actions.onBack) { pad ->
        DetailColumn(pad) {
            if (state.loading) {
                LoadingState(Modifier.testTag("server-loading"))
                return@DetailColumn
            }
            ServerLine(state.error, isError = true)
            ServerLine(state.notice)
            if (!state.configured) {
                AppCard(modifier = Modifier.testTag("server-off")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Icon(Icons.Rounded.CloudOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(R.string.server_off_title), style = MaterialTheme.typography.titleSmall)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.server_off_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SignInForm(state.busy, actions.onSignIn, actions.onRegisterWithInvite)
                onOpenServer?.let { open ->
                    TextButton(onClick = open, modifier = Modifier.heightIn(min = MinTarget)) { Text(stringResource(R.string.server_open_settings)) }
                }
            } else {
                ConnectedPanel(state, actions)
            }
            LocalFlagsPanel(state, actions)
        }
    }
}

@Composable
private fun LocalFlagsPanel(state: ServerSettingsState, actions: ServerSettingsActions) {
    SectionHeader(stringResource(R.string.server_flags), stringResource(R.string.vault_local_title), Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("local-flags")) {
        LocalP2Flags.names.forEach { name ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(LocalP2Flags.label(name)), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = state.localFlags[name] == true, onCheckedChange = { on -> actions.onLocalFlag(name, on) }, enabled = !state.busy,
                    modifier = Modifier.testTag("local-flag-$name"))
            }
        }
    }
}

@Composable
private fun SignInForm(busy: Boolean, onSignIn: (String, String, String, Boolean) -> Unit, onRegisterWithInvite: (String, String, String, String) -> Unit) {
    var url by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    val ready = url.trim().isNotBlank() && email.trim().isNotBlank() && password.isNotBlank() && !busy
    val inviteReady = ready && invite.trim().isNotBlank()
    Spacer(Modifier.height(4.dp))
    AppTextField(url, { url = it }, Modifier.fillMaxWidth().testTag("server-url"), label = { Text(stringResource(R.string.server_url)) }, placeholder = { Text(stringResource(R.string.server_url_hint)) }, singleLine = true)
    AppTextField(email, { email = it }, Modifier.fillMaxWidth().testTag("server-email"), label = { Text(stringResource(R.string.server_email)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
    AppTextField(password, { password = it }, Modifier.fillMaxWidth().testTag("server-password"), label = { Text(stringResource(R.string.server_password)) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
    if (busy) {
        Text(stringResource(R.string.server_signing_in), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = { onSignIn(url.trim(), email.trim(), password, false) },
            enabled = ready, modifier = Modifier.weight(1f).heightIn(min = MinTarget).testTag("server-sign-in"),
        ) { Text(stringResource(R.string.server_sign_in)) }
        TextButton(
            onClick = { onSignIn(url.trim(), email.trim(), password, true) },
            enabled = ready, modifier = Modifier.weight(1f).heightIn(min = MinTarget).testTag("server-create-account"),
        ) { Text(stringResource(R.string.server_create_account)) }
    }
    AppTextField(invite, { invite = it }, Modifier.fillMaxWidth().testTag("server-invite"), label = { Text(stringResource(R.string.server_invite_token)) }, singleLine = true)
    TextButton(
        onClick = { onRegisterWithInvite(url.trim(), email.trim(), password, invite.trim()) },
        enabled = inviteReady, modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).testTag("server-create-with-invite"),
    ) { Text(stringResource(R.string.server_create_with_invite)) }
}

@Composable
private fun ConnectedPanel(state: ServerSettingsState, actions: ServerSettingsActions) {
    var confirmSignOut by remember { mutableStateOf(false) }
    var revoke by remember { mutableStateOf<DeviceInfo?>(null) }
    AppCard(modifier = Modifier.testTag("server-connected")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Icon(Icons.Rounded.CloudDone, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.server_signed_in), style = MaterialTheme.typography.titleSmall)
                Text(state.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.server_signed_in_as, state.email), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = actions.onRefresh, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("server-refresh")) { Text(stringResource(R.string.server_refresh)) }
            TextButton(onClick = actions.onCreateInvite, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("server-create-invite-button")) { Text(stringResource(R.string.server_create_invite)) }
            TextButton(
                onClick = { confirmSignOut = true }, enabled = !state.busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.heightIn(min = MinTarget).testTag("server-sign-out"),
            ) { Text(stringResource(R.string.server_sign_out)) }
        }
    }
    SectionHeader(stringResource(R.string.server_devices), stringResource(R.string.server_devices_sub), Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("server-devices")) {
        if (state.devices.isEmpty()) {
            Text(stringResource(R.string.server_no_devices), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        } else {
            state.devices.forEachIndexed { index, device ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(device.name.ifBlank { device.id }, style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (device.revoked) stringResource(R.string.server_device_revoked) else stringResource(R.string.server_device_last_seen, shortStamp(java.time.Instant.ofEpochMilli(device.lastSeen).toString())),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = { revoke = device }, enabled = !device.revoked && !state.busy,
                        modifier = Modifier.heightIn(min = MinTarget).testTag("server-device-revoke-${device.id}"),
                    ) { Text(stringResource(R.string.server_device_revoke)) }
                }
            }
        }
    }
    SectionHeader(stringResource(R.string.server_flags), stringResource(R.string.server_flags_sub), Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("server-flags")) {
        ServerFlags.names.forEach { name ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(ServerFlags.label(name)), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = state.flags[name] == true, onCheckedChange = { on -> actions.onFlag(name, on) }, enabled = !state.busy,
                    modifier = Modifier.testTag("server-flag-$name"))
            }
        }
    }
    if (confirmSignOut) {
        ConfirmSheet(
            Icons.Rounded.CloudOff, stringResource(R.string.server_title), stringResource(R.string.server_sign_out_title),
            stringResource(R.string.server_sign_out_body), confirm = stringResource(R.string.server_sign_out_confirm),
            onConfirm = { confirmSignOut = false; actions.onSignOut() }, onDismiss = { confirmSignOut = false },
            cancel = stringResource(R.string.ui_cancel), destructive = true,
        )
    }
    revoke?.let { device ->
        ConfirmSheet(
            Icons.Rounded.CloudOff, stringResource(R.string.server_devices), stringResource(R.string.server_revoke_confirm_title),
            stringResource(R.string.server_revoke_confirm_body), confirm = stringResource(R.string.server_revoke_confirm),
            onConfirm = { revoke = null; actions.onRevokeDevice(device.id) }, onDismiss = { revoke = null },
            cancel = stringResource(R.string.ui_cancel), destructive = true,
        )
    }
}

@Composable
fun ServerSettingsRoute(onBack: () -> Unit, onOpenServer: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bump by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val loaded = rememberLoaded(bump) {
        val settings = App.graph(ctx).settings
        val link = ServerLink(settings)
        val configured = link.configured
        var devicesError: String? = null
        val devices = if (configured) runCatching {
            link.devices().also { ServerLink.cacheDevices(ctx, it) }
        }.onFailure { devicesError = it.message }.getOrElse { ServerLink.cachedDevices(ctx).orEmpty() } else emptyList()
        ServerSettingsState(
            loading = false, configured = configured, url = link.url.orEmpty(), email = link.email.orEmpty(),
            devices = devices, flags = ServerFlags.names.associateWith { link.flag(it) },
            localFlags = LocalP2Flags.read(settings), error = devicesError,
        )
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error, notice = notice ?: loaded.notice)
        ?: ServerSettingsState(loading = true)
    val signedIn = stringResource(R.string.server_signed_in)
    ServerSettingsScreen(state, ServerSettingsActions(
        onBack = onBack,
        onSignIn = { url, email, password, create ->
            scope.launch {
                busy = true; error = null; notice = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        ServerLink(App.graph(ctx).settings).signIn(url, email, password, create)
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false
                if (failure == null) { notice = signedIn; bump++ } else error = failure
            }
        },
        onRegisterWithInvite = { url, email, password, inviteToken ->
            scope.launch {
                busy = true; error = null; notice = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        ServerLink(App.graph(ctx).settings).signIn(url, email, password, true, inviteToken)
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false
                if (failure == null) { notice = signedIn; bump++ } else error = failure
            }
        },
        onCreateInvite = {
            scope.launch {
                busy = true; error = null; notice = null
                val result = withContext(Dispatchers.IO) {
                    try {
                        val res = ServerLink(App.graph(ctx).settings).createInvite()
                        val token = res.optString("token")
                        val expires = res.optJSONObject("invite")?.optString("expiresAt").orEmpty()
                        if (token.isBlank()) Pair(null, "invite_failed: the server did not return a token") else Pair("Invite token (shown once): $token (expires $expires)", null)
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { Pair(null, e.message ?: e.javaClass.simpleName) }
                }
                busy = false
                if (result.second == null) notice = result.first else error = result.second
                bump++
            }
        },
        onSignOut = {
            scope.launch {
                busy = true; error = null; notice = null
                withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        link.signOut(ctx)
                    } catch (e: CancellationException) { throw e } catch (_: Exception) {}
                }
                busy = false; bump++
            }
        },
        onRevokeDevice = { id ->
            scope.launch {
                busy = true; error = null; notice = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        ServerLink(App.graph(ctx).settings).revokeDevice(id)
                        ServerLink.cachedDevices(ctx)?.let { cached ->
                            ServerLink.cacheDevices(ctx, cached.map { if (it.id == id) it.copy(revoked = true) else it })
                        }
                        null
                    }
                    catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false
                if (failure == null) bump++ else error = failure
            }
        },
        onFlag = { name, on ->
            scope.launch {
                busy = true
                withContext(Dispatchers.IO) { ServerLink(App.graph(ctx).settings).setFlag(name, on) }
                busy = false; bump++
            }
        },
        onLocalFlag = { name, on ->
            scope.launch {
                busy = true
                withContext(Dispatchers.IO) { LocalP2Flags.set(App.graph(ctx).settings, name, on) }
                busy = false; bump++
            }
        },
        onRefresh = { bump++ },
    ), onOpenServer = onOpenServer)
}
