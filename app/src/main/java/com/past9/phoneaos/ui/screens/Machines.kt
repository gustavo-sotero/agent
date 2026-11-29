package com.past9.phoneaos.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.machines.GeneratedKey
import com.past9.phoneaos.machines.KeyImportError
import com.past9.phoneaos.machines.KeyImportResult
import com.past9.phoneaos.machines.Machine
import com.past9.phoneaos.machines.MachineAbout
import com.past9.phoneaos.machines.MachineAuth
import com.past9.phoneaos.machines.MachineCommand
import com.past9.phoneaos.machines.MachineCommitResult
import com.past9.phoneaos.machines.MachineDraft
import com.past9.phoneaos.machines.MachineFailure
import com.past9.phoneaos.machines.MachineField
import com.past9.phoneaos.machines.MachineKeyImport
import com.past9.phoneaos.machines.MachineStatus
import com.past9.phoneaos.machines.MachineTestAttempt
import com.past9.phoneaos.machines.MachineTestResult
import com.past9.phoneaos.machines.MachineValidation
import com.past9.phoneaos.machines.MachineValidationError
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.ChoiceCard
import com.past9.phoneaos.ui.ChoiceChips
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SheetField
import com.past9.phoneaos.ui.StatusPill
import com.past9.phoneaos.ui.relativeTimeL
import com.past9.phoneaos.ui.rememberLoaded
import com.past9.phoneaos.ui.theme.Eyebrow
import com.past9.phoneaos.ui.theme.LocalExtra
import kotlinx.coroutines.launch
import java.util.UUID

data class MachineActions(
    /** Makes a key on the phone, in memory only. */
    val onPrepareKey: suspend (String) -> GeneratedKey = { error("not configured") },
    /** Normalizes, validates and probes the exact draft. Never persists anything. */
    val onTest: suspend (MachineDraft) -> MachineTestAttempt = { MachineTestAttempt(it, MachineTestResult.Failure(MachineFailure.UNKNOWN, 0, 0)) },
    /** Saves only a successful attempt, and only when nothing newer was stored meanwhile. */
    val onCommit: suspend (MachineTestAttempt) -> MachineCommitResult = { MachineCommitResult.Failed(MachineFailure.STORAGE) },
    val onRetest: suspend (Machine) -> MachineTestResult = { MachineTestResult.Failure(MachineFailure.UNKNOWN, 0, 0) },
    /** This session's redacted commands for the machine, newest first. */
    val onHistory: suspend (String) -> List<MachineCommand> = { emptyList() },
    val onPublicKey: suspend (String) -> String? = { null },
    val onSavedSecretAvailable: suspend (String, MachineAuth) -> Boolean = { _, _ -> false },
    val onDelete: (String) -> Unit = {},
    val onCopy: (String) -> Unit = {},
    val reload: (String) -> Machine? = { null },
)

/** A machine's icon from what it told us it is. */
fun machineIcon(m: Machine): ImageVector = when {
    m.about.contains("Windows", true) || m.about.startsWith("Microsoft", true) -> Icons.Rounded.Computer
    m.about.contains("Darwin", true) -> Icons.Rounded.LaptopMac
    else -> Icons.Rounded.Dns
}

/** The Machines line inside the "built in" card on Connections. Opens the machines sheet. */
@Composable
fun MachinesLine(machines: List<Machine>, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = MinTarget).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Dns, null, tint = cs.primary)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.machines_title), style = MaterialTheme.typography.titleSmall)
            Text(if (machines.isEmpty()) stringResource(R.string.machines_line_empty) else machines.joinToString(" · ") { it.name },
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (machines.isNotEmpty()) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(cs.primaryContainer), contentAlignment = Alignment.Center) {
                Text("${machines.size}", style = MaterialTheme.typography.labelLarge, color = cs.onPrimaryContainer)
            }
            Spacer(Modifier.width(4.dp))
        }
        Icon(com.past9.phoneaos.ui.ChevronEnd, null, tint = cs.onSurfaceVariant)
    }
}

private fun Modifier.clickableRow(onClick: () -> Unit): Modifier = this

/** Slides up from Connections: every machine, whether it's reachable right now, and Add. */
@Composable
fun MachinesSheet(machines: List<Machine>, actions: MachineActions, onDismiss: () -> Unit, onOpen: (String?) -> Unit, checkOnOpen: Boolean = true,
                  initialStatus: Map<String, MachineStatus> = emptyMap()) {
    val status = remember { mutableStateMapOf<String, MachineStatus?>().apply { putAll(initialStatus) } }
    val checked = remember { mutableStateMapOf<String, Boolean>() }
    val retesting = remember { mutableStateMapOf<String, Boolean>() }
    val scope = rememberCoroutineScope()
    val ids = remember(machines) { machines.map { it.id } }
    LaunchedEffect(ids) {
        if (!checkOnOpen) return@LaunchedEffect
        machines.filter { checked[it.id] != true }.forEach { m ->
            checked[m.id] = true
            scope.launch {
                val result = actions.onRetest(m)
                status[m.id] = MachineStatus(result, System.currentTimeMillis())
            }
        }
    }
    fun retest(m: Machine) {
        if (retesting[m.id] == true) return
        retesting[m.id] = true
        scope.launch {
            val result = actions.onRetest(m)
            status[m.id] = MachineStatus(result, System.currentTimeMillis())
            retesting[m.id] = false
        }
    }
    AppSheet(Icons.Rounded.Dns, stringResource(R.string.machines_eyebrow), stringResource(R.string.machines_your), onDismiss, primary = stringResource(R.string.machines_add), primaryEnabled = true, onPrimary = { onOpen(null) },
        shape = androidx.compose.material3.MaterialShapes.Cookie7Sided) {
        if (machines.isEmpty()) {
            Text(stringResource(R.string.machines_empty),
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(20.dp))
            Hint(Icons.Rounded.Cloud, stringResource(R.string.machines_hint_vps), stringResource(R.string.machines_hint_vps_sub))
            Hint(Icons.Rounded.School, stringResource(R.string.machines_hint_uni), stringResource(R.string.machines_hint_uni_sub))
            Hint(Icons.Rounded.Computer, stringResource(R.string.machines_hint_own), stringResource(R.string.machines_hint_own_sub))
        } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            machines.forEach { m ->
                MachineTile(m, status[m.id], retesting[m.id] == true, { retest(m) }) { onOpen(m.id) }
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                Icon(Icons.Rounded.Lock, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.machines_privacy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Hint(icon: ImageVector, title: String, line: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm)).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The typed, localized reason for a failure. Raw exception text never reaches this screen. */
@Composable
internal fun machineFailureLine(reason: MachineFailure): String = stringResource(
    when (reason) {
        MachineFailure.UNREACHABLE -> R.string.machines_reason_unreachable
        MachineFailure.TIMEOUT -> R.string.machines_reason_timeout
        MachineFailure.AUTH -> R.string.machines_reason_auth
        MachineFailure.HOST_KEY_CHANGED -> R.string.machines_reason_host_key
        MachineFailure.KEY_INVALID -> R.string.machines_reason_key_invalid
        MachineFailure.STORAGE -> R.string.machines_reason_storage
        MachineFailure.CONFLICT -> R.string.machines_reason_conflict
        MachineFailure.UNKNOWN -> R.string.machines_reason_unknown
    },
)

@Composable
private fun MachineTile(m: Machine, status: MachineStatus?, retesting: Boolean, onRetest: () -> Unit, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme; val extra = LocalExtra.current
    Surface(onClick = onClick, shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg), color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm)).background(cs.primaryContainer), contentAlignment = Alignment.Center) {
                Icon(machineIcon(m), null, tint = cs.onPrimaryContainer)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(m.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (m.trusted) { Spacer(Modifier.width(6.dp)); Icon(Icons.Rounded.Bolt, stringResource(R.string.machines_runs_without_asking), Modifier.size(16.dp), tint = cs.tertiary) }
                }
                when {
                    status == null -> Text(m.about.ifBlank { stringResource(R.string.machines_not_checked) }, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    status.result is MachineTestResult.Success -> Text(
                        listOfNotNull(machineAboutLine((status.result as MachineTestResult.Success).about.ifBlank { m.about }), stringResource(R.string.machines_checked_at, relativeTimeL(status.checkedAt))).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    else -> Text(
                        stringResource(R.string.machines_checked_at, relativeTimeL(status.checkedAt)),
                        style = MaterialTheme.typography.bodySmall, color = cs.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
            when {
                retesting -> LoadingIndicator(Modifier.size(28.dp))
                status == null -> LoadingIndicator(Modifier.size(28.dp))
                status.result is MachineTestResult.Success -> Column(horizontalAlignment = Alignment.End) {
                    StatusPill(stringResource(R.string.machines_online), extra.successContainer, extra.success)
                    RetestButton(onRetest)
                }
                else -> Column(horizontalAlignment = Alignment.End) {
                    Text(machineFailureLine((status.result as MachineTestResult.Failure).reason), style = MaterialTheme.typography.labelMedium, color = cs.error, maxLines = 2)
                    RetestButton(onRetest)
                }
            }
        }
    }
}

@Composable
private fun RetestButton(onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = MinTarget).testTag("machine-retest")) {
        Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.machines_retest), style = MaterialTheme.typography.labelMedium)
    }
}

/** "Linux 6.8 · 16 cores" through the localized core plural; unparsed text stays as it is. */
@Composable
private fun machineAboutLine(stored: String): String {
    val about = MachineAbout.parse(stored)
    return if (about.cores == null) about.os else about.os + " · " + stringResource(R.string.machines_cores, about.cores)
}

/** Add or edit one machine, in the same slide-up style as every other sheet in the app. */
@Composable
fun MachineSheet(existing: Machine?, others: List<Machine>, actions: MachineActions, onDismiss: () -> Unit, onDone: () -> Unit,
                 initialResult: MachineTestResult? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val id = remember(existing?.id) { existing?.id ?: UUID.randomUUID().toString().take(8) }
    var name by rememberSaveable(id) { mutableStateOf(existing?.name ?: "") }
    var host by rememberSaveable(id) { mutableStateOf(existing?.host ?: "") }
    var portText by rememberSaveable(id) { mutableStateOf((existing?.port ?: 22).toString()) }
    var user by rememberSaveable(id) { mutableStateOf(existing?.user ?: "") }
    var auth by rememberSaveable(id) { mutableStateOf(existing?.auth ?: MachineAuth.PASSWORD) }
    var via by rememberSaveable(id) { mutableStateOf(existing?.via) }
    var trusted by rememberSaveable(id) { mutableStateOf(existing?.trusted ?: false) }
    // Secrets are never saveable and are cleared on dismiss.
    var password by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf(initialResult) }
    var attempt by remember { mutableStateOf<MachineTestAttempt?>(null) }
    var commitError by remember { mutableStateOf<MachineFailure?>(null) }
    var generated by remember { mutableStateOf<GeneratedKey?>(null) }
    var importError by remember { mutableStateOf<KeyImportError?>(null) }
    var historyBump by remember { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showKey by remember { mutableStateOf(false) }
    val plain = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)

    val current = existing
    val secretReady: Boolean = current == null || (rememberLoaded(current.id, auth) { actions.onSavedSecretAvailable(current.id, auth) } == true)
    val savedPub: String = if (current != null) rememberLoaded(current.id, auth) { actions.onPublicKey(current.id).orEmpty() } ?: "" else ""
    val history: List<MachineCommand> = if (current != null) rememberLoaded(current.id, historyBump) { actions.onHistory(current.id) }.orEmpty() else emptyList()

    LaunchedEffect(auth, id) {
        if (auth == MachineAuth.NEW_KEY && generated == null && existing?.auth != MachineAuth.NEW_KEY) {
            generated = runCatching { actions.onPrepareKey(id) }.getOrNull()
        }
    }

    val port = portText.toIntOrNull() ?: 0
    val draft = MachineDraft(
        id = id, name = name, host = host, port = port, user = user, auth = auth, via = via, trusted = trusted,
        hostKey = existing?.hostKey?.takeIf { existing.host.trim().equals(host.trim(), true) && existing.port == port },
        about = existing?.about ?: "",
        password = password.ifBlank { null },
        privateKey = (generated?.privateKey ?: key).ifBlank { null },
        passphrase = passphrase.ifBlank { null },
        publicKey = generated?.publicKey,
        savedSecretAvailable = secretReady && existing != null,
    )
    val validation = draft.validate(others)
    val valid = validation is MachineValidation.Valid

    fun touched() {
        attempt = null
        testResult = null
        commitError = null
    }

    val pickKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            when (val r = MachineKeyImport.read(ctx, uri, passphrase.ifBlank { null })) {
                is KeyImportResult.Validated -> { key = r.privateKey; importError = null; touched() }
                is KeyImportResult.Invalid -> importError = r.reason
            }
        }
    }

    fun test() {
        if (busy || !valid || !secretReady) return
        busy = true
        commitError = null
        scope.launch {
            val tested = actions.onTest(draft)
            attempt = tested
            testResult = tested.result
            busy = false
        }
    }

    fun commit() {
        val a = attempt ?: return
        if (busy) return
        busy = true
        commitError = null
        scope.launch {
            when (val r = actions.onCommit(a)) {
                is MachineCommitResult.Saved -> { busy = false; onDone() }
                is MachineCommitResult.Failed -> { commitError = r.reason; busy = false }
            }
        }
    }

    val success = testResult as? MachineTestResult.Success
    val proven = existing?.hostKey != null
    AppSheet(if (existing != null) machineIcon(existing) else Icons.Rounded.Dns,
        if (existing != null) stringResource(R.string.machines_machine) else stringResource(R.string.machines_eyebrow),
        if (existing != null) existing.name else stringResource(R.string.machines_new), onDismiss,
        primary = when {
            busy -> stringResource(R.string.machines_testing)
            success != null -> stringResource(R.string.machines_save)
            else -> stringResource(R.string.machines_test)
        },
        primaryEnabled = !busy && if (success != null) true else valid && secretReady,
        onPrimary = { if (success != null) commit() else test() },
        shape = androidx.compose.material3.MaterialShapes.Cookie7Sided,
        secondary = if (existing != null) ({
            TextButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 4.dp)) { Text(stringResource(R.string.machines_remove_this), color = cs.error) }
        }) else null) {
        Column(Modifier.animateContentSize()) {
            SheetField(name, { name = it; touched() }, stringResource(R.string.machines_name), stringResource(R.string.machines_name_hint), big = true, singleLine = true)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SheetField(host, { host = it.trim(); touched() }, stringResource(R.string.machines_address), "server.example.com", singleLine = true, modifier = Modifier.weight(1f),
                    keyboard = plain.copy(keyboardType = KeyboardType.Uri), isError = validation is MachineValidation.Invalid && validation.field == MachineField.HOST)
                SheetField(portText, { portText = it.filter(Char::isDigit).take(5); touched() }, stringResource(R.string.machines_port), "22", singleLine = true, modifier = Modifier.width(92.dp),
                    keyboard = plain.copy(keyboardType = KeyboardType.Number), isError = validation is MachineValidation.Invalid && validation.field == MachineField.PORT)
            }
            validationMessage(validation)?.let { message ->
                Text(message, style = MaterialTheme.typography.bodySmall, color = cs.error, modifier = Modifier.padding(start = 4.dp, top = 6.dp).testTag("machine-error"))
            }
            Spacer(Modifier.height(16.dp))
            SheetField(user, { user = it.trim(); touched() }, stringResource(R.string.machines_username), stringResource(R.string.machines_username_hint), singleLine = true, keyboard = plain,
                isError = validation is MachineValidation.Invalid && validation.field == MachineField.USER)

            Spacer(Modifier.height(24.dp))
            Text(stringResource(R.string.machines_sign_in_with), style = Eyebrow, color = cs.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceCard(Icons.Rounded.Password, stringResource(R.string.machines_field_login), stringResource(R.string.machines_field_login_sub), auth == MachineAuth.PASSWORD, { auth = MachineAuth.PASSWORD; touched() }, Modifier.weight(1f))
                ChoiceCard(Icons.Rounded.Key, stringResource(R.string.machines_your_key), stringResource(R.string.machines_your_key_sub), auth == MachineAuth.KEY, { auth = MachineAuth.KEY; touched() }, Modifier.weight(1f))
                ChoiceCard(Icons.Rounded.AutoAwesome, stringResource(R.string.machines_new_key), stringResource(R.string.machines_new_key_sub), auth == MachineAuth.NEW_KEY, { auth = MachineAuth.NEW_KEY; touched() }, Modifier.weight(1f))
            }
            Spacer(Modifier.height(16.dp))
            when (auth) {
                MachineAuth.PASSWORD -> SheetField(password, { password = it; touched() }, stringResource(R.string.machines_field_login), if (existing != null) stringResource(R.string.machines_saved_keep) else "••••••••", singleLine = true, secret = true, keyboard = plain.copy(keyboardType = KeyboardType.Password))
                MachineAuth.KEY -> {
                    SheetField(key, { key = it; touched() }, stringResource(R.string.machines_private_key), if (existing != null) stringResource(R.string.machines_saved_keep) else "-----BEGIN OPENSSH PRIVATE KEY-----", minLines = 3, maxLines = 6, mono = true, keyboard = plain,
                        isError = importError != null || (validation is MachineValidation.Invalid && validation.field == MachineField.SECRET))
                    OutlinedButton(onClick = { pickKey.launch(arrayOf("*/*")) }, modifier = Modifier.heightIn(min = MinTarget).padding(top = 4.dp)) {
                        Icon(Icons.Rounded.UploadFile, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.machines_import_key))
                    }
                    importError?.let { Text(keyImportLine(it), style = MaterialTheme.typography.bodySmall, color = cs.error, modifier = Modifier.padding(start = 4.dp, top = 6.dp).testTag("machine-key-error")) }
                    Spacer(Modifier.height(12.dp))
                    SheetField(passphrase, { passphrase = it; touched() }, stringResource(R.string.machines_field_key_phrase), "", singleLine = true, secret = true, keyboard = plain.copy(keyboardType = KeyboardType.Password))
                }
                MachineAuth.NEW_KEY -> {
                    val pub = generated?.publicKey ?: savedPub.ifBlank { null }
                    if (pub == null) Text(stringResource(R.string.machines_new_key_explain),
                        style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
                    else if (proven && !showKey) TextButton(onClick = { showKey = true }, modifier = Modifier.heightIn(min = MinTarget)) { Icon(Icons.Rounded.Key, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.machines_show_public_key)) }
                    else PublicKeyCard(pub, actions.onCopy)
                }
            }

            val gateways = others.filter { it.id != existing?.id }
            if (gateways.isNotEmpty()) {
                Spacer(Modifier.height(24.dp))
                ChoiceChips(listOf(Triple("", stringResource(R.string.machines_direct), Icons.Rounded.ArrowOutward)) + gateways.map { Triple(it.id, stringResource(R.string.machines_through, it.name), Icons.Rounded.AltRoute) }, via ?: "", { via = it.ifBlank { null }; touched() }, label = stringResource(R.string.machines_reach_it))
            }

            Spacer(Modifier.height(24.dp))
            Surface(onClick = { trusted = !trusted; touched() }, shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg), color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (trusted) Icons.Rounded.Bolt else Icons.Rounded.VerifiedUser, null, tint = if (trusted) cs.tertiary else cs.primary)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.machines_run_without_asking), style = MaterialTheme.typography.titleSmall)
                        Text(if (trusted) stringResource(R.string.machines_trusted_on) else stringResource(R.string.machines_trusted_off), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(trusted, { trusted = it; touched() })
                }
            }

            // The outcome sits right above the button that caused it.
            val outcome = testResult
            if (outcome != null) {
                Spacer(Modifier.height(16.dp))
                when (outcome) {
                    is MachineTestResult.Success -> ResultCard(true, stringResource(R.string.machines_connected),
                        listOfNotNull(
                            outcome.about.takeIf { it.isNotBlank() },
                            outcome.hostKey.takeIf { it.isNotBlank() }?.let { stringResource(R.string.machines_identity, it.take(22)) },
                            stringResource(R.string.machines_checked_at, relativeTimeL(outcome.testedAt)),
                        ).joinToString(" · "),
                        stringResource(R.string.machines_test_duration, outcome.durationMs))
                    is MachineTestResult.Failure -> ResultCard(false, stringResource(R.string.machines_couldnt_connect),
                        machineFailureLine(outcome.reason), stringResource(R.string.machines_checked_at, relativeTimeL(outcome.testedAt)))
                }
            }
            commitError?.let { reason ->
                Spacer(Modifier.height(12.dp))
                Text(machineFailureLine(reason), style = MaterialTheme.typography.bodySmall, color = cs.error, modifier = Modifier.testTag("machine-commit-error"))
            }

            if (existing != null) {
                Spacer(Modifier.height(24.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.machines_history_title), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.machines_history_limits), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                    TextButton(onClick = { historyBump++ }, modifier = Modifier.heightIn(min = MinTarget)) { Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp)) }
                }
                if (history.isEmpty()) Text(stringResource(R.string.machines_history_empty), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    history.forEach { command -> HistoryRow(command) }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = {
                    val m = actions.reload(existing.id)
                    if (m != null) scope.launch {
                        busy = true
                        val r = actions.onRetest(m)
                        testResult = r
                        busy = false
                    }
                }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget)) { Text(stringResource(R.string.machines_retest)) }
            }
        }
    }
    if (confirmDelete && existing != null) com.past9.phoneaos.ui.ConfirmSheet(androidx.compose.material.icons.Icons.Rounded.Dns, stringResource(R.string.machines_machine), stringResource(R.string.machines_remove_confirm, existing.name),
        stringResource(R.string.machines_remove_confirm_body),
        confirm = stringResource(R.string.machines_remove), onConfirm = { confirmDelete = false; actions.onDelete(existing.id) }, onDismiss = { confirmDelete = false }, cancel = stringResource(R.string.machines_keep_it), destructive = true)
}

@Composable
private fun validationMessage(v: MachineValidation): String? = when (v) {
    is MachineValidation.Valid -> null
    is MachineValidation.Invalid -> stringResource(
        when (v.reason) {
            MachineValidationError.HOST_REQUIRED -> R.string.machines_error_host_required
            MachineValidationError.HOST_INVALID -> R.string.machines_error_host_invalid
            MachineValidationError.PORT_INVALID -> R.string.machines_error_port
            MachineValidationError.USER_REQUIRED -> R.string.machines_error_user
            MachineValidationError.SECRET_REQUIRED -> R.string.machines_error_secret
            MachineValidationError.ENDPOINT_DUPLICATE -> R.string.machines_error_endpoint_duplicate
        },
    )
}

@Composable
internal fun keyImportLine(reason: KeyImportError): String = stringResource(
    when (reason) {
        KeyImportError.TOO_LARGE -> R.string.machines_key_too_large
        KeyImportError.EMPTY -> R.string.machines_key_empty
        KeyImportError.NUL -> R.string.machines_key_nul
        KeyImportError.UNSUPPORTED_ENVELOPE -> R.string.machines_key_envelope
        KeyImportError.MALFORMED -> R.string.machines_key_malformed
        KeyImportError.PASSPHRASE -> R.string.machines_key_passphrase
        KeyImportError.READ_FAILED -> R.string.machines_key_read_failed
    },
)

@Composable
private fun HistoryRow(command: MachineCommand) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm), color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(command.command, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = cs.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    relativeTimeL(command.at),
                    if (command.timedOut) stringResource(R.string.machines_history_timed_out) else command.exit?.let { stringResource(R.string.machines_history_exit, it) },
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PublicKeyCard(pub: String, onCopy: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var copied by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg), color = cs.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            Text(stringResource(R.string.machines_one_step), style = Eyebrow, color = cs.onPrimaryContainer)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.machines_one_step_body), style = MaterialTheme.typography.bodyMedium, color = cs.onPrimaryContainer)
            Spacer(Modifier.height(12.dp))
            Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm), color = cs.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
                Text(pub, Modifier.padding(14.dp), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = cs.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(onClick = { onCopy(pub); copied = true }, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = MinTarget)) {
                Icon(if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(if (copied) stringResource(R.string.machines_copied) else stringResource(R.string.machines_copy_public_key))
            }
        }
    }
}

@Composable
private fun ResultCard(ok: Boolean, title: String, body: String, extra: String? = null) {
    val cs = MaterialTheme.colorScheme; val extraColors = LocalExtra.current
    Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg), color = if (ok) extraColors.successContainer else cs.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Icon(if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null, tint = if (ok) extraColors.success else cs.onErrorContainer)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall, color = if (ok) extraColors.success else cs.onErrorContainer)
                if (body.isNotBlank()) Text(body, style = MaterialTheme.typography.bodySmall, color = if (ok) cs.onSurface else cs.onErrorContainer)
                if (extra != null) Text(extra, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            }
        }
    }
}
