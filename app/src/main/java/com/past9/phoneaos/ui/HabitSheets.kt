package com.past9.phoneaos.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitSchedule
import com.past9.phoneaos.system.TimeText
import com.past9.phoneaos.triggers.QuietHours
import java.time.LocalDate
import java.time.LocalTime

/**
 * The window mode's editor: the only place that writes a start, an end and a cadence together. It states how many
 * reminders the choice means before Save, so a window can never quietly turn into hundreds of notifications.
 */
@Composable
fun HabitWhenSheet(
    start: String,
    end: String,
    everyMin: Int,
    slotCount: Int,
    onDismiss: () -> Unit,
    onSave: (start: String, end: String, everyMin: Int) -> Unit,
    urgent: Boolean = false,
    intensity: String = "normal",
    quiet: QuietHours = QuietHours(),
) {
    val cs = MaterialTheme.colorScheme
    var fromText by rememberSaveable { mutableStateOf(start.ifBlank { "08:00" }) }
    var toText by rememberSaveable { mutableStateOf(end.ifBlank { "22:00" }) }
    var every by rememberSaveable { mutableStateOf(everyMin.takeIf { it >= 15 } ?: 120) }
    var customOpen by rememberSaveable { mutableStateOf(every !in listOf(30, 60, 120, 180, 240)) }
    var customText by rememberSaveable { mutableStateOf(if (every !in listOf(30, 60, 120, 180, 240)) every.toString() else "") }
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    val from = parseClockText(fromText)
    val to = parseClockText(toText)
    val valid = from != null && to != null && to.isAfter(from) && every in 15..720
    // The count follows the picker while it is open, so the person sees the cost before saving it.
    val previewSlots = remember(fromText, toText, every, urgent, intensity, quiet) {
        if (!valid) slotCount else HabitSchedule.slots(
            HabitRow(title = "", frequency = "daily", preferredTime = fromText, windowEnd = toText, everyMin = every,
                reminderIntensity = intensity, urgent = urgent, createdAt = 0),
            LocalDate.now(),
            quiet,
        ).size
    }
    AppSheet(
        icon = Icons.Rounded.Schedule,
        eyebrow = stringResource(R.string.habits_window),
        title = stringResource(R.string.habits_window),
        onDismiss = onDismiss,
        primary = stringResource(R.string.settings_save),
        primaryEnabled = valid,
        onPrimary = { if (from != null && to != null) onSave(clockText(from), clockText(to), every) },
    ) {
        TimeRow(stringResource(R.string.rel_quiet_start), fromText, if (valid) null else stringResource(R.string.habits_time_invalid)) { picking = "start" }
        Spacer(Modifier.height(10.dp))
        TimeRow(stringResource(R.string.rel_quiet_end), toText, if (valid) null else stringResource(R.string.habits_time_invalid)) { picking = "end" }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.habits_every), style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(6.dp))
        ChoiceChips(
            listOf(
                Triple("30", stringResource(R.string.ui_span_min, 30), null),
                Triple("60", stringResource(R.string.ui_span_h, 1), null),
                Triple("120", stringResource(R.string.ui_span_h, 2), null),
                Triple("180", stringResource(R.string.ui_span_h, 3), null),
                Triple("240", stringResource(R.string.ui_span_h, 4), null),
                Triple("custom", "…", null),
            ),
            if (customOpen) "custom" else every.toString(),
            { id ->
                if (id == "custom") customOpen = true else {
                    customOpen = false
                    id.toIntOrNull()?.let { every = it }
                }
            },
        )
        if (customOpen) {
            Spacer(Modifier.height(8.dp))
            SheetField(customText, { text ->
                customText = text.filter { it.isDigit() }.take(3)
                customText.toIntOrNull()?.let { if (it in 15..720) every = it }
            }, stringResource(R.string.ui_span_min, every), "", singleLine = true,
                keyboard = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Number))
        }
        Spacer(Modifier.height(12.dp))
        Text(
            pluralStringResource(R.plurals.habits_cadence_count, previewSlots, previewSlots),
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
        )
    }
    picking?.let { which ->
        val initial = if (which == "start") from ?: LocalTime.of(8, 0) else to ?: LocalTime.of(22, 0)
        TimeSheet(initial, stringResource(R.string.habits_window), stringResource(if (which == "start") R.string.rel_quiet_start else R.string.rel_quiet_end)) { picked ->
            if (picked != null) {
                if (which == "start") fromText = clockText(picked) else toText = clockText(picked)
            }
            picking = null
        }
    }
}

/** A labelled time value; the error line replaces a value that cannot be used. */
@Composable
private fun TimeRow(label: String, value: String, error: String?, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                Text(if (error != null) error else value, style = MaterialTheme.typography.titleMedium, color = if (error != null) cs.error else cs.onSurface)
            }
            TextButton(onClick = onClick, modifier = Modifier.heightIn(min = MinTarget)) {
                Text(stringResource(R.string.routines_pick_time))
            }
        }
    }
}

private fun parseClockText(value: String): LocalTime? = runCatching { LocalTime.parse(value.trim()) }.getOrNull()

private fun clockText(t: LocalTime): String = TimeText.clock(t)
