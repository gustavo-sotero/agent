package com.past9.phoneaos.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.triggers.QuietMode
import com.past9.phoneaos.triggers.QuietState
import com.past9.phoneaos.triggers.ReminderConfig
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders
import com.past9.phoneaos.triggers.Wakes
import com.past9.phoneaos.ui.theme.Eyebrow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * E3: the reminder is one row that states its contract, not a column of cards inside the creation sheet. The row
 * opens the sheet where the choice is made; without a date it sends the person to the one control that fixes that.
 *
 * A task and a routine use the same row: [needsTime] lets the task say "set a time first", while a routine always
 * has the moment its run produces the alert.
 */
@Composable
fun ReminderRow(
    config: ReminderConfig,
    onChange: (ReminderConfig) -> Unit,
    onOpenWhen: () -> Unit,
    onOpenAdjust: () -> Unit,
    needsTime: Boolean = false,
    tag: String = "task-reminder-row",
) {
    val cs = MaterialTheme.colorScheme
    var open by rememberSaveable { mutableStateOf(false) }
    val summary = if (config.reminder == ReminderEscalation.OFF) {
        stringResource(R.string.tasks_reminder_none)
    } else {
        ReminderContract.summary(config.reminder, config.reminderSound, config.reminderRepeatMin, config.reminderMaxTries, config.urgent, config.reminderRingMs)
    }
    Surface(
        onClick = { if (needsTime) onOpenWhen() else open = true },
        shape = MaterialTheme.shapes.large,
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).testTag(tag).semantics { role = Role.Button },
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.tasks_reminder).uppercase(), style = Eyebrow, color = cs.onSurfaceVariant)
                Text(
                    if (needsTime) stringResource(R.string.tasks_reminder_needs_time) else summary,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (needsTime) cs.onSurfaceVariant else cs.onSurface,
                )
            }
            Icon(ChevronEnd, null, tint = cs.onSurfaceVariant)
        }
    }
    if (open) ReminderSheet(config, onChange, onDismiss = { open = false }, onOpenAdjust = { open = false; onOpenAdjust() })
}

/** The reminder's own sheet: the three intensities, off, the insistent extras, Adjust and the preview. */
@Composable
fun ReminderSheet(
    config: ReminderConfig,
    onChange: (ReminderConfig) -> Unit,
    onDismiss: () -> Unit,
    onOpenAdjust: () -> Unit,
) {
    val title = stringResource(R.string.tasks_reminder)
    // In a preview this sheet sits inside another sheet's column, so it must not be a full-size surface with its
    // own scrolling.
    if (LocalSheetPreview.current) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            SheetHead(Icons.Rounded.Notifications, title, title)
            Spacer(Modifier.height(16.dp))
            ReminderBody(config, onChange, onOpenAdjust)
        }
    } else {
        AgentSheet(onDismiss) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
                SheetHead(Icons.Rounded.Notifications, title, title)
                Spacer(Modifier.height(16.dp))
                ReminderBody(config, onChange, onOpenAdjust)
            }
        }
    }
}

@Composable
private fun ColumnScope.ReminderBody(config: ReminderConfig, onChange: (ReminderConfig) -> Unit, onOpenAdjust: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val quietState = rememberLoaded(Unit) { runCatching { Wakes.state(context) }.getOrDefault(QuietState()) } ?: QuietState()
    val windowOn = quietState.hours.start != quietState.hours.end
    val dndLabel = stringResource(
        if (quietState.mode == QuietMode.URGENT && windowOn) R.string.svc_reminder_dnd_label_quiet
        else R.string.svc_reminder_dnd_label_total,
    )
    val dndHelp = stringResource(R.string.svc_reminder_dnd_help)
    listOf(
        Triple(ReminderEscalation.GENTLE, stringResource(R.string.svc_reminder_intensity_gentle), Icons.Rounded.NotificationsNone),
        Triple(ReminderEscalation.NORMAL, stringResource(R.string.svc_reminder_intensity_normal), Icons.Rounded.Notifications),
        Triple(ReminderEscalation.INSISTENT, stringResource(R.string.svc_reminder_intensity_insistent), Icons.Rounded.Alarm),
    ).forEach { (id, label, icon) ->
        ChoiceCard(
            icon = icon, title = label,
            // The line is the real behaviour of this choice, built by the same rule the engine runs.
            line = ReminderContract.summary(id, null, null, null, false, config.reminderRingMs),
            selected = config.reminder == id,
            onClick = {
                // Urgency belongs to insistent alone; leaving it clears the flag so a gentle/normal row cannot claim it.
                onChange(config.copy(reminder = id, urgent = if (id == ReminderEscalation.INSISTENT) config.urgent else false))
            },
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        )
    }
    // The off switch stays reachable in every state, so a reminder can always be turned off without changing a time.
    TextButton(onClick = { onChange(config.copy(reminder = ReminderEscalation.OFF)) }, modifier = Modifier.heightIn(min = MinTarget)) {
        Text(stringResource(R.string.tasks_reminder_none))
    }
    if (config.reminder != ReminderEscalation.OFF) {
        // What these values will really do.
        Text(
            ReminderContract.summary(config.reminder, config.reminderSound, config.reminderRepeatMin, config.reminderMaxTries, config.urgent, config.reminderRingMs),
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
        )
        if (config.reminder == ReminderEscalation.INSISTENT) {
            Spacer(Modifier.height(8.dp))
            RingChips(config.reminderRingMs) { onChange(config.copy(reminderRingMs = it)) }
            // T2: insistent keeps the alarm stream and the maximum stream volume, and says so.
            Text(stringResource(R.string.svc_reminder_stream_full), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(4.dp))
            BreakThroughSwitch(config.urgent, dndLabel, dndHelp) { onChange(config.copy(urgent = it)) }
        } else {
            Text(
                stringResource(R.string.svc_reminder_non_insistent),
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
            )
            if (config.urgent) Text(
                stringResource(R.string.svc_reminder_quiet_only),
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
            )
        }
        // Sound, tries and the gap behind one word, in a sheet of its own instead of inline.
        val scope = rememberCoroutineScope()
        Row(Modifier.fillMaxWidth()) {
            TextButton(onClick = onOpenAdjust, modifier = Modifier.weight(1f).heightIn(min = MinTarget)) {
                Text(stringResource(R.string.tasks_reminder_adjust))
            }
            // A5: the same preview the saved row offers, from the values this draft will save (A7 parity).
            TextButton(
                onClick = { scope.launch { withContext(Loads.io) { Reminders.preview(context, config) } } },
                modifier = Modifier.weight(1f).heightIn(min = MinTarget),
            ) { Text(stringResource(R.string.voice_hear)) }
        }
    }
}

/**
 * The Adjust sheet: every value bounded, every change staged in the config. Shared by the task and routine sheets,
 * so the same four values are reachable in the same place on both.
 */
@Composable
fun ReminderAdjustSheet(config: ReminderConfig, onChange: (ReminderConfig) -> Unit, onDismiss: () -> Unit) {
    val rule = config.rule
    AppSheet(Icons.Rounded.Tune, stringResource(R.string.tasks_reminder), stringResource(R.string.tasks_reminder_adjust), onDismiss,
        primary = stringResource(R.string.chat_save), primaryEnabled = true, onPrimary = onDismiss) {
        // A6: the duration is one of the four Adjust values; only the insistent profile has a ring to time.
        if (config.reminder == ReminderEscalation.INSISTENT) {
            RingChips(config.reminderRingMs) { onChange(config.copy(reminderRingMs = it)) }
            Spacer(Modifier.height(8.dp))
        }
        AdjustControls(
            sound = config.reminderSound,
            onSound = { onChange(config.copy(reminderSound = it)) },
            effectiveTries = rule.maxTries,
            onTries = { onChange(config.copy(reminderMaxTries = it)) },
            effectiveRepeatMin = rule.repeatMin,
            onRepeat = { onChange(config.copy(reminderRepeatMin = it)) },
        )
        if (config.reminder == ReminderEscalation.INSISTENT) {
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.svc_reminder_stream_full), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
