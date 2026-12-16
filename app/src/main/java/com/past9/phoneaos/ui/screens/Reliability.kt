package com.past9.phoneaos.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.system.Background
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.ReminderRingService
import com.past9.phoneaos.triggers.Reminders
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.wakeup.WakePermissions
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * "Reminders on time": what on this phone holds the agent back, each with the one tap that fixes it.
 * Offered once by itself when something is wrong, and always from Settings > Background.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReliabilitySheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    // Coming back from a system settings page: look again.
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val h = com.past9.phoneaos.ui.rememberLoaded(tick) { Background.check(context) }
    if (h == null) {
        AppSheet(Icons.Rounded.NotificationsActive, stringResource(R.string.settings_reminders_on_time), "", onDismiss = onDismiss,
            primary = stringResource(R.string.rel_close), primaryEnabled = true, onPrimary = onDismiss) {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                androidx.compose.material3.LoadingIndicator(Modifier.size(28.dp))
            }
        }
        return
    }
    val scope = rememberCoroutineScope()
    val askCalendar = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> tick++; if (ok) scope.launch { runCatching { com.past9.phoneaos.triggers.Wakes.rearm(context) } } }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }

    val batteryOk = h.batteryUnrestricted && !h.restricted
    val firstFix: (() -> Unit)? = when {
        !h.notifications -> { { if (Background.canAskNotifications(context)) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) else Background.openNotificationSettings(context) } }
        !batteryOk -> { { if (h.restricted) Background.openAppDetails(context) else Background.requestBatteryExemption(context) } }
        !h.exactAlarms -> { { Background.openExactAlarms(context) } }
        else -> null
    }
    AppSheet(Icons.Rounded.NotificationsActive, stringResource(R.string.settings_reminders_on_time), if (firstFix == null) stringResource(R.string.rel_all_set) else stringResource(R.string.rel_one_thing),
        onDismiss = onDismiss, primary = if (firstFix == null) stringResource(R.string.rel_done) else stringResource(R.string.rel_fix_it), primaryEnabled = true,
        onPrimary = { firstFix?.invoke() ?: onDismiss() },
        secondary = { TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text(if (firstFix == null) stringResource(R.string.rel_close) else stringResource(R.string.onb_not_now)) } }) {
        Text(stringResource(R.string.rel_intro),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        Row(Icons.Rounded.Notifications, stringResource(R.string.rel_notifications), h.notifications, if (h.notifications) stringResource(R.string.rel_on) else stringResource(R.string.rel_notifications_off)) {
            if (Background.canAskNotifications(context)) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) else Background.openNotificationSettings(context)
        }
        Row(Icons.Rounded.BatteryChargingFull, stringResource(R.string.settings_battery), batteryOk,
            when { h.restricted -> stringResource(R.string.rel_battery_restricted); !h.batteryUnrestricted -> stringResource(R.string.rel_battery_optimised); else -> stringResource(R.string.rel_on) }) {
            if (h.restricted) Background.openAppDetails(context) else Background.requestBatteryExemption(context)
        }
        Row(Icons.Rounded.Alarm, stringResource(R.string.rel_exact_alarms), h.exactAlarms, if (h.exactAlarms) stringResource(R.string.rel_allowed) else stringResource(R.string.rel_exact_alarms_off)) { Background.openExactAlarms(context) }
        // The permission probes are system calls: loaded off-main like the checks above, so the sheet never blocks.
        val wakeChecks = com.past9.phoneaos.ui.rememberLoaded(tick) { runCatching { WakePermissions.checks(context) }.getOrDefault(emptyList()) }.orEmpty()
        wakeChecks.firstOrNull { it.key == "fullscreen" }?.let { full ->
            Row(Icons.Rounded.Fullscreen, stringResource(R.string.rel_fullscreen), full.ok, full.help) {
                if (!full.ok) WakePermissions.fix(context, full)
            }
        }
        wakeChecks.firstOrNull { it.key == "dnd" }?.let { dnd ->
            Row(Icons.Rounded.NotificationsOff, stringResource(R.string.rel_dnd), dnd.ok, dnd.help) {
                if (!dnd.ok) WakePermissions.fix(context, dnd)
            }
            val liftLoaded = com.past9.phoneaos.ui.rememberLoaded(Unit) { runCatching { App.graph(context).settings.extra("dnd_lift") }.getOrNull() ?: "on" }
            var liftNow by remember { mutableStateOf<String?>(null) }
            val lift = liftNow ?: liftLoaded ?: "on"
            DndLiftChooser(dnd.ok, lift) { v ->
                liftNow = v
                scope.launch { App.graph(context).settings.setExtra("dnd_lift", v) }
            }
        }
        TextButton(onClick = {
            scope.launch {
                val g = App.graph(context)
                runCatching {
                    // A5: the test rings the reminder the person actually configured, never a hardcoded worst case.
                    // One test at a time, answered or not: preview() replaces the last throwaway row.
                    val testTitle = context.getString(R.string.rel_test_task)
                    val own = g.db.tasks().allTasks()
                        .filter { it.owner == "user" && it.reminder != ReminderEscalation.OFF && it.dueAt != null && it.title != testTitle }
                        .maxByOrNull { it.id }
                        ?: TaskRow(title = testTitle, reminder = ReminderEscalation.NORMAL)
                    // This screen is on screen by definition while the test runs, so the ordinary
                    // "already looking at it" skip would swallow the one ring the test exists to make.
                    Reminders.preview(context, own)
                }
                tick++
            }
        }) { Text(stringResource(R.string.rel_test_reminder)) }
        // The last test's record is a file read; null (still loading, or no test yet) draws nothing.
        androidx.compose.runtime.produceState<org.json.JSONObject?>(null, tick) {
            value = kotlinx.coroutines.withContext(com.past9.phoneaos.ui.Loads.io) { runCatching { ReminderRingService.testRecord(context) }.getOrNull() }
        }.value?.let { r ->
            val after = r.optInt("filter_after", r.optInt("filter", -1))
            val bypass = if (r.isNull("bypass")) stringResource(R.string.rel_off) else if (r.optBoolean("bypass")) stringResource(R.string.rel_on) else stringResource(R.string.rel_off)
            Text(stringResource(R.string.svc_reminder_test_result,
                com.past9.phoneaos.system.DateText.timeSeconds(context, r.optLong("scheduled")),
                com.past9.phoneaos.system.DateText.timeSeconds(context, r.optLong("fired")),
                r.optInt("filter", -1), after, bypass),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Icons.Rounded.CalendarMonth, stringResource(R.string.rel_calendar), h.calendar, if (h.calendar) stringResource(R.string.rel_calendar_on) else stringResource(R.string.rel_calendar_off)) {
            askCalendar.launch(Manifest.permission.READ_CALENDAR)
        }
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.rel_quiet_hours), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.rel_quiet_body), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
        val quietLoaded = com.past9.phoneaos.ui.rememberLoaded(Unit) { com.past9.phoneaos.triggers.Wakes.state(context) }
        val quiet = quietLoaded
        if (quiet == null) {
            androidx.compose.material3.LoadingIndicator(Modifier.size(24.dp))
        } else {
            QuietHoursEditor(
                initial = quiet.hours,
                initialMode = quiet.mode,
                onSave = { qh, mode ->
                    kotlinx.coroutines.withContext(com.past9.phoneaos.ui.Loads.io) {
                        val store = App.graph(context).settings
                        val oldHours = store.extra("quiet_hours")
                        val oldMode = store.extra("quiet_mode")
                        fun rollback() {
                            runCatching { store.setExtraNow("quiet_hours", oldHours) }
                            runCatching { store.setExtraNow("quiet_mode", oldMode) }
                            runCatching { store.setExtraNow("quiet_hours_rearm_pending", null) }
                        }
                        var storageOk = false
                        try {
                            store.setExtraNow("quiet_hours_rearm_pending", "1")
                            val hoursOk = store.setExtraNowResult("quiet_hours", qh.toString()) && store.extra("quiet_hours") == qh.toString()
                            val modeOk = hoursOk && store.setExtraNowResult("quiet_mode", mode.wire) && store.extra("quiet_mode") == mode.wire
                            storageOk = hoursOk && modeOk
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            storageOk = false
                        }
                        if (!storageOk) {
                            rollback()
                            QuietHoursSaveResult.StorageFailed
                        } else {
                            val exact = runCatching { com.past9.phoneaos.system.ExactAlarms.canExact(context) }.getOrDefault(false)
                            try {
                                com.past9.phoneaos.triggers.Wakes.rearm(context)
                                QuietHoursSaveResult.Saved(exact)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                QuietHoursSaveResult.RearmFailed
                            }
                        }
                    }
                },
                onRetryRearm = {
                    kotlinx.coroutines.withContext(com.past9.phoneaos.ui.Loads.io) {
                        val exact = runCatching { com.past9.phoneaos.system.ExactAlarms.canExact(context) }.getOrDefault(false)
                        try {
                            com.past9.phoneaos.triggers.Wakes.rearm(context)
                            QuietHoursSaveResult.Saved(exact)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            QuietHoursSaveResult.RearmFailed
                        }
                    }
                },
            )
        }
        if (h.samsung) {
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.rel_samsung_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.rel_samsung_body),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
            Text(stringResource(R.string.rel_samsung_steps),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
            OutlinedButton(onClick = { Background.openSamsungBattery(context) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.rel_samsung_open)) }
        }
    }
}

@Composable
internal fun DndLiftChooser(dndOk: Boolean, lift: String, onPick: (String) -> Unit) {
    Text(
        stringResource(R.string.rel_dnd_lift_question),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 8.dp).testTag("dnd-lift-question"),
    )
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            "on" to stringResource(R.string.rel_dnd_lift_yes),
            "off" to stringResource(R.string.rel_dnd_lift_no),
        ).forEach { (v, label) ->
            com.past9.phoneaos.ui.AppFilterChip(
                selected = lift == v,
                enabled = dndOk,
                onClick = { if (dndOk) onPick(v) },
                label = { Text(label) },
                modifier = Modifier.alpha(if (dndOk) 1f else 0.45f).testTag(if (v == "on") "dnd-lift-yes" else "dnd-lift-no"),
            )
        }
    }
    Text(
        stringResource(R.string.rel_dnd_lift_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp),
    )
    if (!dndOk) Text(
        stringResource(R.string.rel_dnd_access_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
private fun Row(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, ok: Boolean, detail: String, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = !ok, color = androidx.compose.ui.graphics.Color.Transparent) {
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null,
                tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        }
    }
}
