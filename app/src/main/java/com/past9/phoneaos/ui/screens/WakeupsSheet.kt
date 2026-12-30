package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.past9.phoneaos.R
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.past9.phoneaos.remote.RemoteHub
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.triggers.LocalWakes
import com.past9.phoneaos.triggers.Wake
import com.past9.phoneaos.triggers.Wakes
import com.past9.phoneaos.ui.AppNotice
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SheetField
import com.past9.phoneaos.ui.theme.Eyebrow
import com.past9.phoneaos.wakeup.WakeChannel
import com.past9.phoneaos.wakeup.WakePermissions
import com.past9.phoneaos.wakeup.WakeRules
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Settings > Wake-ups: what this phone needs so a wake-up can show as a full-screen notification (each with the tap that fixes
 * it), whether the wake channel to the computer is open, a test per severity that rings this phone for real, and the
 * wake-ups the person set themselves — listed, created and cancelled here on the existing exact-alarm registry
 * (W3: no new permission, no new scheduler).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WakeupsSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val g = remember { com.past9.phoneaos.App.graph(context) }
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; WakeChannel.ensure(context); WakeChannel.report(context); onPauseOrDispose { } }
    val checks = remember(tick) { WakePermissions.checks(context) }
    val linked = RemoteHub.link.collectAsState().value
    val scope = rememberCoroutineScope()
    var said by remember { mutableStateOf("") }
    val firstBad = checks.firstOrNull { !it.ok }
    // The person's own wakes, read off-main each time something changed.
    var wakes by remember { mutableStateOf<List<Wake>?>(null) }
    var bump by remember { mutableIntStateOf(0) }
    LaunchedEffect(bump) { wakes = withContext(com.past9.phoneaos.ui.Loads.io) { Wakes.Store(context).all() } }
    val exact = remember(tick, bump) { ExactAlarms.canExact(context) }
    var creating by remember { mutableStateOf(false) }
    val mine = LocalWakes.mine(wakes.orEmpty())
    val others = wakes.orEmpty().size - mine.size

    if (creating) {
        WakeEditorSheet(exact = exact, active = mine.size,
            onSave = { draft ->
                val now = System.currentTimeMillis()
                val why = LocalWakes.problem(draft, now, mine.size, exact)
                if (why != null) whyText(context, why, mine.size) else {
                    val (_, err) = Wakes.engine(context).schedule(LocalWakes.wake(draft, now), now)
                    if (err != null) err else { Wakes.rearm(context); bump++; null }
                }
            },
            onDismiss = { creating = false })
        return
    }

    AppSheet(Icons.Rounded.Alarm, stringResource(R.string.wake_up_title), if (firstBad == null) stringResource(R.string.wake_up_ready) else stringResource(R.string.wake_up_one_thing),
        onDismiss = onDismiss, primary = if (firstBad == null) stringResource(R.string.action_done) else stringResource(R.string.rel_fix_it), primaryEnabled = true,
        onPrimary = { if (firstBad == null) onDismiss() else WakePermissions.fix(context, firstBad) },
        secondary = { TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_close)) } }) {
        Text(stringResource(R.string.wake_up_intro),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        val open = WakeChannel.isOpen
        val lacks = open && WakeChannel.lacksWakeups
        val pc = WakeChannel.connectedTo.ifBlank { stringResource(R.string.wake_up_your_computer) }
        CheckRow(Icons.Rounded.Devices, stringResource(R.string.wake_up_reaches), open && !lacks,
            when { linked == null -> stringResource(R.string.wake_up_link_first); lacks -> stringResource(R.string.wake_up_lacks, pc); open -> stringResource(R.string.wake_up_connected, pc); else -> stringResource(R.string.wake_up_not_connected) }) { WakeChannel.ensure(context) }
        checks.forEach { c -> CheckRow(Icons.Rounded.Shield, c.label, c.ok, if (c.ok) stringResource(R.string.rel_on) else c.help) { WakePermissions.fix(context, c); tick++ } }

        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.wake_local_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.wake_local_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        if (!exact) Text(stringResource(R.string.wake_local_no_exact), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp).testTag("wake-no-exact"))
        if (wakes == null) {
            Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(24.dp)) }
        } else {
            if (mine.isEmpty()) Text(stringResource(R.string.wake_local_none), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                mine.forEach { w ->
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.heightIn(min = 56.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Alarm, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(w.reason, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                                Text(clock(w.at) + (if (!w.urgent) " · " + stringResource(R.string.wake_local_quiet_note) else ""),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { scope.launch { withContext(com.past9.phoneaos.ui.Loads.io) { g.db.triggers().delete(w.id) }; Wakes.rearm(context); bump++; AppNotice.say(context.getString(R.string.wake_local_cancelled)) } },
                                modifier = Modifier.heightIn(min = MinTarget).testTag("wake-cancel-${w.id}")) { Text(stringResource(R.string.wake_local_cancel)) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.wake_local_capacity, mine.size, LocalWakes.MAX_ACTIVE),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { creating = true }, enabled = exact && mine.size < LocalWakes.MAX_ACTIVE,
                    modifier = Modifier.heightIn(min = MinTarget).testTag("wake-new")) { Text(stringResource(R.string.wake_local_new)) }
            }
            if (others > 0) Text(stringResource(R.string.wake_local_others, others), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
        }

        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.wake_up_test), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.wake_up_test_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("critical", "urgent", "heads_up").forEach { sev ->
                OutlinedButton(onClick = {
                    val name = context.getString(severityLabel(sev))
                    scope.launch { said = runCatching { WakeChannel.test(sev); context.getString(R.string.wake_up_test_sent, name) }.getOrElse { context.getString(R.string.wake_up_test_failed, it.message ?: context.getString(R.string.wake_up_not_sent)) } }
                }, modifier = Modifier.heightIn(min = MinTarget)) {
                    Box(Modifier.size(10.dp).padding(0.dp)) { Surface(color = Color(WakeRules.colour(sev)), shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxSize()) {} }
                    Spacer(Modifier.width(8.dp)); Text(stringResource(severityLabel(sev)))
                }
            }
        }
        if (said.isNotBlank()) Text(said, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.wake_up_secure_folder), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * One wake-up the person sets: a reason, a moment, and nothing else. It follows their quiet hours (23:00-07:00 by
 * default, so a 02:00 wake rings at 07:00), and it is a single look, never a repeating alarm. Save is off with the
 * reason beside it when the phone will not fire exact alarms or the list is full.
 */
@Composable
fun WakeEditorSheet(exact: Boolean, active: Int, onSave: suspend (LocalWakes.Draft) -> String?, onDismiss: () -> Unit) {
    var reason by remember { mutableStateOf("") }
    var at by remember { mutableStateOf(LocalWakes.nextLoud(ZonedDateTime.now()).plusMinutes(5).toInstant().toEpochMilli()) }
    var picking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (picking) {
        com.past9.phoneaos.ui.DateTimeSheet(stringResource(R.string.wake_local_when), at, onDismiss = { picking = false }, onPick = { at = it; picking = false })
        return
    }
    val now = System.currentTimeMillis()
    val problem = LocalWakes.problem(LocalWakes.Draft(reason, at), now, active, exact)
    AppSheet(Icons.Rounded.AlarmAdd, stringResource(R.string.wake_up_title), stringResource(R.string.wake_local_new), onDismiss = onDismiss,
        primary = stringResource(R.string.machines_save), primaryEnabled = problem == null && !saving,
        onPrimary = {
            saving = true
            scope.launch {
                val why = onSave(LocalWakes.Draft(reason, at))
                saving = false
                if (why == null) onDismiss() else error = why
            }
        }) {        Text(stringResource(R.string.wake_local_editor_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        SheetField(reason, { reason = it }, stringResource(R.string.wake_local_reason), stringResource(R.string.wake_local_reason_hint), singleLine = true)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.wake_local_when).uppercase(java.util.Locale.getDefault()), style = Eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).testTag("wake-time")) {
            Icon(Icons.Rounded.Schedule, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(clock(at))
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.wake_local_quiet_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (problem != null) {
            Spacer(Modifier.height(8.dp))
            Text(wakeWhy(problem, active), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (error.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.wake_local_capacity, active, LocalWakes.MAX_ACTIVE),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun clock(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDateTime().withSecond(0).withNano(0).toString().replace('T', ' ')

/** The pure rule's reason, in the reader's language. */
@Composable
private fun wakeWhy(why: LocalWakes.Why, active: Int): String = whyText(LocalContext.current, why, active)

/** The same words where there is no composition (the save's own answer). */
private fun whyText(context: android.content.Context, why: LocalWakes.Why, active: Int): String = context.getString(
    when (why) {
        LocalWakes.Why.NO_EXACT_ALARM -> R.string.wake_why_no_exact
        LocalWakes.Why.FULL -> R.string.wake_why_full
        LocalWakes.Why.PAST_TIME -> R.string.wake_why_past
        LocalWakes.Why.REASON -> R.string.wake_why_reason
        LocalWakes.Why.RETRY -> R.string.wake_why_retry
    }, if (why == LocalWakes.Why.FULL) active else LocalWakes.MAX_ACTIVE, LocalWakes.MAX_ACTIVE)

@Composable
private fun CheckRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, ok: Boolean, detail: String, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = !ok, color = Color.Transparent) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null, tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        }
    }
}

/** The three wake-up severities in the reader's language. */
@androidx.annotation.StringRes
private fun severityLabel(severity: String): Int = when (severity) {
    "critical" -> R.string.wake_severity_critical
    "heads_up" -> R.string.wake_severity_heads_up
    else -> R.string.wake_severity_urgent
}
