package com.past9.phoneaos.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.triggers.ReminderEscalation
import java.text.NumberFormat

/**
 * What a reminder will actually do, in one line.
 *
 * The intensity chips said "gentle / normal / insistent" and nothing else, so the real contract — how long it rings,
 * how many tries, how often, whether it breaks through Do Not Disturb — was invisible (audit item 3 and the reminder
 * findings). This builds that sentence from the same values the engine persists, never from the chip label alone.
 */
object ReminderContract {
    /** The ring lengths a task can choose, in milliseconds: the delivered 3.5 s, then longer ones up to one minute. */
    val RINGS = listOf(3_500, 10_000, 20_000, 60_000)

    /** The gap between attempts a person can pick, in minutes. */
    val INTERVALS = listOf(2, 5, 10, 15)

    /** The attempts a person can pick: one, up to ten. */
    val TRIES = 1..10

    fun secondsLabel(ms: Int): String {
        val n = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
        return n.format(ms / 1000.0)
    }

    @Composable
    fun intensityLabel(intensity: String): String = when (intensity) {
        ReminderEscalation.GENTLE -> stringResource(R.string.svc_reminder_intensity_gentle)
        ReminderEscalation.INSISTENT -> stringResource(R.string.svc_reminder_intensity_insistent)
        ReminderEscalation.NORMAL -> stringResource(R.string.svc_reminder_intensity_normal)
        else -> stringResource(R.string.tasks_reminder_none)
    }

    @Composable
    fun soundLabel(sound: String?): String = when (sound) {
        ReminderEscalation.SOUND_SOFT -> stringResource(R.string.svc_reminder_sound_soft)
        ReminderEscalation.SOUND_ALARM -> stringResource(R.string.svc_reminder_sound_alarm)
        else -> stringResource(R.string.svc_reminder_sound_default)
    }

    /** One honest line: "insistent · alarm sound · Rings for 3.5 s · every 2 min · Break through Do Not Disturbâ€¦". */
    @Composable
    fun summary(intensity: String, sound: String?, repeatMin: Int?, tries: Int?, urgent: Boolean, ringMs: Int): String {
        if (intensity == ReminderEscalation.OFF) return stringResource(R.string.tasks_reminder_none)
        val rule = ReminderEscalation.rule(intensity, sound, repeatMin, tries, urgent, ringMs)
        val parts = buildList {
            add(intensityLabel(rule.intensity))
            add(soundLabel(rule.sound))
            if (ReminderEscalation.INSISTENT == rule.intensity) add(stringResource(R.string.svc_reminder_rings, secondsLabel(rule.ringMs)))
            if (rule.repeats) add(stringResource(R.string.svc_reminder_every, rule.repeatMin))
            if (rule.urgent) add(stringResource(
                if (rule.intensity == ReminderEscalation.INSISTENT) R.string.svc_reminder_dnd else R.string.svc_reminder_quiet_only,
            ))
        }
        return parts.joinToString(" · ")
    }

    /**
     * A habit's line: it has no ring and no repeat of its own, so it must not borrow the task's "Rings for 3.5 s /
     * every 2 min" sentence. Urgency is named only where it can act: an insistent habit.
     */
    @Composable
    fun habitSummary(intensity: String, urgent: Boolean): String {
        if (intensity == ReminderEscalation.OFF) return stringResource(R.string.tasks_reminder_none)
        val parts = buildList {
            add(intensityLabel(intensity))
            add(soundLabel(null))
            if (urgent) add(stringResource(
                if (intensity == ReminderEscalation.INSISTENT) R.string.svc_reminder_dnd else R.string.svc_reminder_quiet_only,
            ))
        }
        return parts.joinToString(" · ")
    }
}

/** The ring-length choices, as 48dp chips, labelled with the seconds they apply. */
@Composable
fun RingChips(selectedMs: Int, onSelect: (Int) -> Unit) {
    ChoiceChips(
        ReminderContract.RINGS.map { Triple(it.toString(), stringResource(R.string.svc_reminder_rings, ReminderContract.secondsLabel(it)), null) },
        selectedMs.toString(),
        { onSelect(it.toInt()) },
    )
}

/** One switch that says exactly what it does, and writes the task's own `urgent` field. */
@Composable
fun BreakThroughSwitch(checked: Boolean, label: String, help: String, onChange: (Boolean) -> Unit) {
    // The whole row is the target, so TalkBack reads one switch and a touch anywhere on it works.
    Row(
        Modifier.fillMaxWidth().heightIn(min = MinTarget)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(4.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/**
 * Sound, tries and the gap between them: the parts of an escalation the intensity chips alone could not reach.
 * Everything here is staged and leaves with the sheet's own Save, so nothing changes behind the person's back.
 */
@Composable
fun AdjustControls(
    sound: String?,
    onSound: (String?) -> Unit,
    effectiveTries: Int,
    onTries: (Int) -> Unit,
    effectiveRepeatMin: Int,
    onRepeat: (Int) -> Unit,
) {
    ChoiceChips(
        listOf(
            Triple("", stringResource(R.string.svc_reminder_sound_default), null),
            Triple(ReminderEscalation.SOUND_SOFT, stringResource(R.string.svc_reminder_sound_soft), null),
            Triple(ReminderEscalation.SOUND_ALARM, stringResource(R.string.svc_reminder_sound_alarm), null),
        ),
        sound.orEmpty(),
        { onSound(it.ifBlank { null }) },
        label = stringResource(R.string.tasks_reminder_sound),
    )
    // The count is what the engine will really use, so the stepper never shows one number and saves another.
    Row(Modifier.fillMaxWidth().heightIn(min = MinTarget), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.tasks_reminder_tries), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        IconButton(
            onClick = { onTries((effectiveTries - 1).coerceIn(ReminderContract.TRIES.first, ReminderContract.TRIES.last)) },
            modifier = Modifier.size(MinTarget),
        ) { Icon(Icons.Rounded.Remove, stringResource(R.string.tasks_estimate_less), Modifier.size(20.dp)) }
        Text(effectiveTries.toString(), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 8.dp))
        IconButton(
            onClick = { onTries((effectiveTries + 1).coerceIn(ReminderContract.TRIES.first, ReminderContract.TRIES.last)) },
            modifier = Modifier.size(MinTarget),
        ) { Icon(Icons.Rounded.Add, stringResource(R.string.tasks_estimate_more), Modifier.size(20.dp)) }
    }
    ChoiceChips(
        ReminderContract.INTERVALS.map { Triple(it.toString(), stringResource(R.string.chat_call_mins, it), null) },
        effectiveRepeatMin.toString(),
        { onRepeat(it.toInt()) },
        label = stringResource(R.string.tasks_reminder_every),
    )
}
