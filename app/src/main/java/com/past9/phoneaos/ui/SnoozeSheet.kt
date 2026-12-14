package com.past9.phoneaos.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Snooze
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import java.time.ZoneId

/**
 * Snooze, the one shape every surface offers (H2): ten minutes, one hour, or a value the person
 * types, bounded to a day. No path is a hidden fixed hour any more.
 */
object Snooze {
    const val TEN_MIN = 10
    const val HOUR_MIN = 60

    /** A snooze never outruns a day: past that it is a reschedule, not a snooze. */
    const val MAX_MINUTES = 24 * 60

    fun clamp(minutes: Int): Int = minutes.coerceIn(1, MAX_MINUTES)

    /** When a snooze of [minutes] from [now] lands. */
    fun until(now: Long, minutes: Int): Long = now + clamp(minutes) * 60_000L

    /** The chosen length in words: "10 min", "1 hour", "1 h 30 min". */
    fun label(minutes: Int): String {
        val m = clamp(minutes)
        return when {
            m < 60 -> "$m min"
            m % 60 == 0 && m / 60 == 1 -> "1 hour"
            m % 60 == 0 -> "${m / 60} hours"
            else -> "${m / 60} h ${m % 60} min"
        }
    }
}

/** The shared snooze sheet: the two presets, a custom value up to a day, and the time it lands. */
@Composable
fun SnoozeSheet(
    title: String,
    now: Long = System.currentTimeMillis(),
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
) {
    var choice by rememberSaveable { mutableStateOf(Snooze.HOUR_MIN.toString()) }
    var custom by rememberSaveable { mutableStateOf("") }
    val typed = custom.trim().toIntOrNull()
    val typedValid = typed != null && typed in 1..Snooze.MAX_MINUTES
    val minutes = when (choice) {
        "custom" -> typed?.takeIf { typedValid }
        else -> choice.toIntOrNull()
    }
    AppSheet(
        icon = Icons.Rounded.Snooze,
        eyebrow = title,
        title = stringResource(R.string.snooze_title),
        onDismiss = onDismiss,
        primary = stringResource(R.string.snooze_save),
        primaryEnabled = minutes != null,
        onPrimary = { minutes?.let(onPick) },
    ) {
        ChoiceChips(
            listOf(
                Triple(Snooze.TEN_MIN.toString(), stringResource(R.string.snooze_ten), null),
                Triple(Snooze.HOUR_MIN.toString(), stringResource(R.string.snooze_hour), null),
                Triple("custom", stringResource(R.string.snooze_custom), null),
            ),
            selected = choice,
            onSelect = { choice = it },
        )
        if (choice == "custom") {
            Spacer(Modifier.height(14.dp))
            SheetField(
                custom, { custom = it.filter(Char::isDigit).take(4).ifBlank { "" } },
                stringResource(R.string.snooze_minutes), stringResource(R.string.snooze_minutes_hint),
                singleLine = true,
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = typed != null && typed > Snooze.MAX_MINUTES,
                supportingText = if (typed != null && typed > Snooze.MAX_MINUTES) stringResource(R.string.snooze_too_long) else null,
            )
        }
        minutes?.let {
            Spacer(Modifier.height(14.dp))
            Text(
                stringResource(
                    R.string.snooze_until,
                    Snooze.label(it),
                    clockAt(androidx.compose.ui.platform.LocalContext.current, Snooze.until(now, it)),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A stored instant as HH:mm, the time the person will see the card again. */
fun clockAt(context: android.content.Context, at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    com.past9.phoneaos.system.DateText.time(context, at, zone)
