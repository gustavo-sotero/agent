package com.past9.phoneaos.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material3.DatePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material3.TimeInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** The exact instant a person picked: one local date and one local time, never a preset. */
fun combineDateTime(date: LocalDate, hour: Int, minute: Int, zone: ZoneId = ZoneId.systemDefault()): Long =
    date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

/** A stored instant as the date and time the editor opens on. */
fun dateTimeParts(ms: Long?, zone: ZoneId = ZoneId.systemDefault()): Pair<LocalDate, LocalTime> {
    val at = Instant.ofEpochMilli(ms ?: System.currentTimeMillis()).atZone(zone)
    return at.toLocalDate() to at.toLocalTime()
}

/**
 * Pick a date and a time, exactly.
 *
 * The date picker works in UTC day numbers (that is the platform contract), while the time is local, so the two
 * halt at [combineDateTime] instead of being added together by hand. Save is off until a day is chosen: a reminder
 * with no due time is a no-op (audit item 2).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateTimeSheet(
    title: String,
    initial: Long?,
    onDismiss: () -> Unit,
    onPick: (Long) -> Unit,
) {
    val zone = remember { ZoneId.systemDefault() }
    val (startDate, startTime) = remember(initial) { dateTimeParts(initial, zone) }
    val context = LocalContext.current
    val date = rememberDatePickerState(initialSelectedDateMillis = startDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    val time = rememberTimePickerState(initialHour = startTime.hour, initialMinute = startTime.minute, is24Hour = DateFormat.is24HourFormat(context))
    val picked = date.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
    AppSheet(
        icon = androidx.compose.material.icons.Icons.Rounded.Event,
        eyebrow = title,
        title = title,
        onDismiss = onDismiss,
        primary = stringResource(R.string.chat_save),
        primaryEnabled = picked != null,
        onPrimary = { picked?.let { onPick(combineDateTime(it, time.hour, time.minute, zone)) } },
    ) {
        DatePicker(state = date, showModeToggle = false, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(16.dp))
        TimeInput(state = time, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
    }
}

/**
 * Pick one calendar day, with no time: a birthday or an anniversary. Save is off until a day is chosen, and the
 * day is stored as the plain date string the person's book already keeps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateSheet(title: String, initial: LocalDate?, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    val date = rememberDatePickerState(
        initialSelectedDateMillis = (initial ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    val picked = date.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
    AppSheet(
        icon = Icons.Rounded.Event,
        eyebrow = title,
        title = title,
        onDismiss = onDismiss,
        primary = stringResource(R.string.chat_save),
        primaryEnabled = picked != null,
        onPrimary = { picked?.let(onPick) },
    ) {
        DatePicker(state = date, showModeToggle = false, modifier = Modifier.fillMaxWidth())
    }
}
