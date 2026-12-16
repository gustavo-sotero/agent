package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.triggers.QuietHours
import com.past9.phoneaos.triggers.QuietMode
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SheetHead
import com.past9.phoneaos.ui.TimeSheet
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.util.Locale

/** A quiet-hours edit that is staged until Save. Equal endpoints are invalid; Off is the equal-endpoint form. */
data class QuietHoursDraft(
    val enabled: Boolean,
    val start: LocalTime,
    val end: LocalTime,
    val mode: QuietMode = QuietMode.URGENT,
) {
    val valid: Boolean get() = !enabled || start != end

    fun toQuietHours(): QuietHours =
        if (enabled) QuietHours(start, end) else QuietHours(LocalTime.MIDNIGHT, LocalTime.MIDNIGHT)

    companion object {
        fun of(quiet: QuietHours, mode: QuietMode = QuietMode.URGENT) =
            QuietHoursDraft(quiet.start != quiet.end, quiet.start, quiet.end, mode)
    }
}

sealed interface QuietHoursSaveResult {
    /** [exactAlarmAvailable] false means the existing inexact fallback is in use: never claim exact scheduling. */
    data class Saved(val exactAlarmAvailable: Boolean) : QuietHoursSaveResult
    data object StorageFailed : QuietHoursSaveResult
    data object RearmFailed : QuietHoursSaveResult
}

private fun clock(time: LocalTime): String = String.format(Locale.ROOT, "%02d:%02d", time.hour, time.minute)

/**
 * Start/End quiet hours as two embedded Material time pickers, staged until Save, with a visible summary, overnight
 * ranges, an equal-endpoint error, single-flight Save and a rearm-only Retry.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuietHoursEditor(
    initial: QuietHours,
    initialMode: QuietMode = QuietMode.URGENT,
    onSave: suspend (QuietHours, QuietMode) -> QuietHoursSaveResult,
    onRetryRearm: suspend () -> QuietHoursSaveResult,
) {
    val startDraft = remember(initial, initialMode) { QuietHoursDraft.of(initial, initialMode) }
    var enabled by rememberSaveable(initial) { mutableStateOf(startDraft.enabled) }
    var startHour by rememberSaveable(initial) { mutableStateOf(startDraft.start.hour) }
    var startMinute by rememberSaveable(initial) { mutableStateOf(startDraft.start.minute) }
    var endHour by rememberSaveable(initial) { mutableStateOf(startDraft.end.hour) }
    var endMinute by rememberSaveable(initial) { mutableStateOf(startDraft.end.minute) }
    var mode by rememberSaveable(initial, initialMode) { mutableStateOf(startDraft.mode) }
    var pickingStart by remember { mutableStateOf(false) }
    var pickingEnd by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<QuietHoursSaveResult?>(null) }
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme

    val draft = QuietHoursDraft(enabled, LocalTime.of(startHour, startMinute), LocalTime.of(endHour, endMinute), mode)
    val summary = "${clock(draft.start)}\u2013${clock(draft.end)}"
    val equalError = !draft.valid

    Column(Modifier.fillMaxWidth().testTag("quiet-hours")) {
        Surface(onClick = { enabled = !enabled }, color = androidx.compose.ui.graphics.Color.Transparent, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Bedtime, null, tint = cs.primary)
                Spacer(Modifier.width(16.dp))
                Text(stringResource(R.string.rel_quiet_off), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Switch(enabled, { enabled = it; result = null }, modifier = Modifier.testTag("quiet-enabled"))
            }
        }
        if (enabled) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TimeRow(
                    label = stringResource(R.string.rel_quiet_start),
                    value = clock(draft.start),
                    tag = "quiet-start",
                    modifier = Modifier.weight(1f),
                ) { pickingStart = true }
                TimeRow(
                    label = stringResource(R.string.rel_quiet_end),
                    value = clock(draft.end),
                    tag = "quiet-end",
                    modifier = Modifier.weight(1f),
                ) { pickingEnd = true }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (draft.start > draft.end) stringResource(R.string.rel_quiet_overnight, summary) else summary,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("quiet-summary"),
            )
            if (equalError) Text(
                stringResource(R.string.rel_quiet_equal),
                style = MaterialTheme.typography.bodySmall,
                color = cs.error,
                modifier = Modifier.padding(top = 6.dp).testTag("quiet-error"),
            )
        }
        Spacer(Modifier.height(10.dp))
        val modeAlpha = if (enabled) 1f else 0.45f
        Text(
            stringResource(R.string.rel_quiet_mode_title),
            style = MaterialTheme.typography.labelLarge,
            color = cs.onSurfaceVariant.copy(alpha = modeAlpha),
        )
        Column(Modifier.fillMaxWidth().alpha(modeAlpha)) {
            com.past9.phoneaos.ui.AppFilterChip(
                selected = draft.mode == QuietMode.URGENT,
                onClick = { mode = QuietMode.URGENT; result = null },
                enabled = enabled,
                label = { Text(stringResource(R.string.rel_quiet_mode_urgent)) },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                    .semantics { role = Role.RadioButton }
                    .testTag("quiet-mode-urgent"),
            )
            com.past9.phoneaos.ui.AppFilterChip(
                selected = draft.mode == QuietMode.ALL,
                onClick = { mode = QuietMode.ALL; result = null },
                enabled = enabled,
                label = { Text(stringResource(R.string.rel_quiet_mode_all)) },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                    .semantics { role = Role.RadioButton }
                    .testTag("quiet-mode-all"),
            )
        }
        Text(
            stringResource(R.string.rel_quiet_mode_help),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        val failed = result
        if (failed is QuietHoursSaveResult.StorageFailed) Text(
            stringResource(R.string.rel_quiet_storage_failed), style = MaterialTheme.typography.bodySmall, color = cs.error,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (failed is QuietHoursSaveResult.RearmFailed) {
            Text(
                stringResource(R.string.rel_quiet_rearm_failed), style = MaterialTheme.typography.bodySmall, color = cs.error,
                modifier = Modifier.padding(top = 8.dp),
            )
            TextButton(onClick = {
                if (busy) return@TextButton
                busy = true
                scope.launch {
                    result = onRetryRearm()
                    busy = false
                }
            }, modifier = Modifier.heightIn(min = MinTarget)) { Text(stringResource(R.string.rel_quiet_retry)) }
        }
        if (failed is QuietHoursSaveResult.Saved) Text(
            if (failed.exactAlarmAvailable) stringResource(R.string.rel_quiet_saved)
            else stringResource(R.string.rel_quiet_saved_inexact),
            style = MaterialTheme.typography.bodySmall,
            color = if (failed.exactAlarmAvailable) cs.primary else cs.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                if (busy || !draft.valid) return@Button
                busy = true
                result = null
                scope.launch {
                    result = onSave(draft.toQuietHours(), draft.mode)
                    busy = false
                }
            },
            enabled = draft.valid && !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).testTag("quiet-save"),
        ) { Text(if (busy) stringResource(R.string.rel_quiet_saving) else stringResource(R.string.rel_quiet_save)) }
    }

    if (pickingStart) TimeSheet(draft.start, stringResource(R.string.rel_quiet_hours), stringResource(R.string.rel_quiet_start)) { time ->
        pickingStart = false
        if (time != null) { startHour = time.hour; startMinute = time.minute; result = null }
    }
    if (pickingEnd) TimeSheet(draft.end, stringResource(R.string.rel_quiet_hours), stringResource(R.string.rel_quiet_end)) { time ->
        pickingEnd = false
        if (time != null) { endHour = time.hour; endMinute = time.minute; result = null }
    }
}

@Composable
private fun TimeRow(label: String, value: String, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = MaterialTheme.shapes.medium, color = cs.surfaceContainerHigh,
        modifier = modifier.heightIn(min = MinTarget).semantics { contentDescription = "$label $value" }.testTag(tag)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
        }
    }
}

