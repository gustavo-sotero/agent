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
import org.json.JSONObject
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
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val invite: String? = null,
    val serverStatus: String = "",
    val serverDashboard: String = "",
)

internal fun serverStatusLine(status: JSONObject?): String =
    status?.optString("status").orEmpty().takeIf { it.isNotBlank() }?.let { "status: $it" }.orEmpty()

internal fun serverDashboardLine(dashboard: JSONObject?): String {
    val status = dashboard?.optJSONObject("status")?.optString("status").orEmpty()
    val activity = dashboard?.optJSONObject("activity")
    val changeCount = activity?.optJSONArray("changes")?.length()
    return listOfNotNull(
        status.takeIf { it.isNotBlank() }?.let { "server: $it" },
        changeCount?.let { "changes: $it" },
    ).joinToString(" · ")
}

data class ServerSettingsActions(
    val onBack: () -> Unit = {},
    val onSignIn: (url: String, email: String, password: String, create: Boolean) -> Unit = { _, _, _, _ -> },
    val onSignOut: () -> Unit = {},
    val onRevokeDevice: (String) -> Unit = {},
    val onFlag: (String, Boolean) -> Unit = { _, _ -> },
    val onRefresh: () -> Unit = {},
    val onCreateInvite: () -> Unit = {},
    val onRegister: ((url: String, email: String, password: String, invite: String) -> Unit)? = null,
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
                SignInForm(state, actions)
                onOpenServer?.let { open ->
                    TextButton(onClick = open, modifier = Modifier.heightIn(min = MinTarget)) { Text(stringResource(R.string.server_open_settings)) }
                }
            } else {
                ConnectedPanel(state, actions)
            }
        }
    }
}

@Composable
private fun SignInForm(state: ServerSettingsState, actions: ServerSettingsActions) {
    val busy = state.busy
    var url by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    val ready = url.trim().isNotBlank() && email.trim().isNotBlank() && password.isNotBlank() && !busy
    Spacer(Modifier.height(4.dp))
    AppTextField(url, { url = it }, Modifier.fillMaxWidth().testTag("server-url"), label = { Text(stringResource(R.string.server_url)) }, placeholder = { Text(stringResource(R.string.server_url_hint)) }, singleLine = true)
    AppTextField(email, { email = it }, Modifier.fillMaxWidth().testTag("server-email"), label = { Text(stringResource(R.string.server_email)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
    AppTextField(password, { password = it }, Modifier.fillMaxWidth().testTag("server-password"), label = { Text(stringResource(R.string.server_password)) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
    AppTextField(invite, { invite = it }, Modifier.fillMaxWidth().testTag("server-invite"), label = { Text(stringResource(R.string.server_invite)) }, singleLine = true)
    if (busy) {
        Text(stringResource(R.string.server_signing_in), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = { actions.onSignIn(url.trim(), email.trim(), password, false) },
            enabled = ready, modifier = Modifier.weight(1f).heightIn(min = MinTarget).testTag("server-sign-in"),
        ) { Text(stringResource(R.string.server_sign_in)) }
        TextButton(
            onClick = {
                val register = actions.onRegister
                if (register != null) register(url.trim(), email.trim(), password, invite.trim())
                else actions.onSignIn(url.trim(), email.trim(), password, true)
            },
            enabled = ready, modifier = Modifier.weight(1f).heightIn(min = MinTarget).testTag("server-create-account"),
        ) { Text(stringResource(R.string.server_create_account)) }
    }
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
                if (state.serverStatus.isNotBlank()) {
                    Text(state.serverStatus, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("server-status"))
                }
                if (state.serverDashboard.isNotBlank()) {
                    Text(state.serverDashboard, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("server-dashboard"))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = actions.onRefresh, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("server-refresh")) { Text(stringResource(R.string.server_refresh)) }
            TextButton(onClick = actions.onCreateInvite, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("server-create-invite")) { Text(stringResource(R.string.server_invite_create)) }
            TextButton(
                onClick = { confirmSignOut = true }, enabled = !state.busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.heightIn(min = MinTarget).testTag("server-sign-out"),
            ) { Text(stringResource(R.string.server_sign_out)) }
        }
        state.invite?.takeIf { it.isNotBlank() }?.let { code ->
            Text(
                stringResource(R.string.server_invite_created, code),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("server-invite-result"),
            )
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
    var invited by remember { mutableStateOf<String?>(null) }
    val loaded = rememberLoaded(bump) {
        val settings = App.graph(ctx).settings
        val link = ServerLink(settings)
        val configured = link.configured
        var devicesError: String? = null
        val devices = if (configured) runCatching { link.devices() }.onFailure { devicesError = it.message }.getOrDefault(emptyList()) else emptyList()
        val refresh = bump > 0
        val status = if (configured) runCatching { link.status(refresh = refresh) }.getOrNull() else null
        val dashboard = if (configured) runCatching { link.dashboard(refresh = refresh) }.getOrNull() else null
        ServerSettingsState(
            loading = false, configured = configured, url = link.url.orEmpty(), email = link.email.orEmpty(),
            devices = devices, flags = ServerFlags.names.associateWith { link.flag(it) }, error = devicesError,
            serverStatus = serverStatusLine(status), serverDashboard = serverDashboardLine(dashboard),
        )
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error, notice = notice ?: loaded.notice, invite = invited)
        ?: ServerSettingsState(loading = true)
    val signedIn = stringResource(R.string.server_signed_in)
    ServerSettingsScreen(state, ServerSettingsActions(
        onBack = onBack,
        onSignIn = { url, email, password, create ->
            scope.launch {
                busy = true; error = null; notice = null; invited = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        ServerLink(App.graph(ctx).settings).signIn(url, email, password, create)
                        runCatching { com.past9.phoneaos.server.PushRegistration.refresh(ctx) }
                        runCatching { com.past9.phoneaos.server.PushWakeHandler.ensureFallback(ctx) }
                        com.past9.phoneaos.library.LibraryUploads.resume(ctx)
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false
                if (failure == null) { notice = signedIn; bump++ } else error = failure
            }
        },
        onRegister = { url, email, password, invite ->
            scope.launch {
                busy = true; error = null; notice = null; invited = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        ServerLink(App.graph(ctx).settings).register(url, email, password, invite.takeIf { it.isNotBlank() })
                        runCatching { com.past9.phoneaos.server.PushRegistration.refresh(ctx) }
                        runCatching { com.past9.phoneaos.server.PushWakeHandler.ensureFallback(ctx) }
                        com.past9.phoneaos.library.LibraryUploads.resume(ctx)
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
                    val link = ServerLink(App.graph(ctx).settings)
                    link.createInvite().getOrThrow()
                }
                busy = false
                runCatching { result }.fold(
                    { code -> invited = code; notice = signedIn },
                    { e -> error = e.message ?: e.javaClass.simpleName },
                )
            }
        },
        onSignOut = {
            scope.launch {
                busy = true; error = null; notice = null; invited = null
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
                    try { ServerLink(App.graph(ctx).settings).revokeDevice(id, ctx); null }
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
        onRefresh = { bump++ },
    ), onOpenServer = onOpenServer)
}
