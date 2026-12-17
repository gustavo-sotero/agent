package com.past9.phoneaos.ui.screens

import com.past9.phoneaos.ui.relativeTimeL
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.system.DateText
import com.past9.phoneaos.system.TimeText
import com.past9.phoneaos.tools.parseWhen
import com.past9.phoneaos.triggers.Routines
import com.past9.phoneaos.triggers.ReminderConfig
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.ReminderAdjustSheet
import com.past9.phoneaos.ui.ReminderRow
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.theme.Eyebrow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import com.past9.phoneaos.R

data class RoutineActions(
    val onBack: () -> Unit = {},
    val onToggle: (TriggerRow) -> Unit = {},
    val onRunNow: (TriggerRow) -> Unit = {},
    val onDelete: (TriggerRow) -> Unit = {},
    val onSave: (TriggerRow) -> Unit = {},
)

@Composable
fun whenLabel(t: TriggerRow): String = when (t.kind) {
    "at" -> parseWhen(t.spec)?.let { stringResource(R.string.routines_once_at, dueLabel(it)) } ?: stringResource(R.string.routines_once)
    "daily" -> stringResource(R.string.routines_daily_at, t.spec)
    "weekly" -> Routines.weeklyLabel(t.spec, androidx.compose.ui.platform.LocalContext.current)
    "nightly" -> stringResource(R.string.routines_nightly_from, t.spec)
    "watch" -> (t.spec.toIntOrNull() ?: 1440).let { m -> stringResource(R.string.routines_watch, when { m >= 1440 && m % 1440 == 0 -> if (m == 1440) stringResource(R.string.routines_freq_daily) else pluralStringResource(R.plurals.routines_freq_days, m / 1440, m / 1440); m % 60 == 0 -> stringResource(R.string.routines_freq_hours, m / 60); else -> stringResource(R.string.routines_freq_min, m) }) }
    "interval" -> (t.spec.toIntOrNull() ?: 60).let { if (it % 60 == 0) stringResource(R.string.routines_every_h, it / 60) else stringResource(R.string.routines_every_min, it) }
    "email" -> stringResource(R.string.routines_when_email, t.spec)
    "wake" -> t.spec.toLongOrNull()?.let { stringResource(R.string.routines_wake_once, dueLabel(it)) } ?: stringResource(R.string.routines_once)
    "notification" -> t.spec.split("|").let { it.getOrNull(1)?.takeIf { w -> w.isNotBlank() }?.let { w -> stringResource(R.string.routines_when_notif_about, it[0], w) } ?: stringResource(R.string.routines_when_notif, it[0]) }
    else -> t.kind
}

@Composable
fun inLabel(ms: Long): String = when {
    ms < 60_000 -> stringResource(R.string.routines_in_under_min); ms < 3_600_000 -> stringResource(R.string.routines_in_min, ms / 60_000)
    ms < 86_400_000 -> stringResource(R.string.routines_in_h_min, ms / 3_600_000, (ms % 3_600_000) / 60_000); else -> stringResource(R.string.routines_in_d, ms / 86_400_000)
}

internal fun kindIcon(kind: String): ImageVector = when (kind) { "at" -> Icons.Rounded.Event; "daily" -> Icons.Rounded.WbSunny; "weekly" -> Icons.Rounded.EventRepeat; "nightly" -> Icons.Rounded.Bedtime; "watch" -> Icons.Rounded.TrackChanges; "interval" -> Icons.Rounded.Autorenew; "notification" -> Icons.Rounded.NotificationsActive; else -> Icons.Rounded.Mail }

private val routineShapes = listOf(MaterialShapes.Cookie6Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Sunny, MaterialShapes.Pill, MaterialShapes.Cookie9Sided)

@Composable
fun RoutinesScreen(routines: List<TriggerRow>, actions: RoutineActions, now: Long = System.currentTimeMillis(), bottomPadding: androidx.compose.ui.unit.Dp = 120.dp, loading: Boolean = false, error: String? = null, onRetry: () -> Unit = {}, serverLinked: Boolean = false) {
    // C.12: a rotation used to close the editor and take the draft with it. Only the identity of the open routine is
    // kept here (0 = a new one); the values the user typed are saved by RoutineEditor itself, so the sheet reopens on
    // them instead of on the row it started from.
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    val editing = editingId?.let { id -> if (id == 0L) TriggerRow(name = "", kind = "daily", spec = "07:00", prompt = "") else routines.firstOrNull { it.id == id } }
    val zNow = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault())
    val clock = setOf("daily", "weekly", "at", "interval", "nightly")
    val running = routines.filter { it.enabled }
    val next = running.filter { it.kind in clock }.mapNotNull { r -> Routines.nextRunIn(r, zNow)?.let { r to it } }.minByOrNull { it.second }
    SubScreen(stringResource(R.string.routines_title), if (running.isEmpty()) stringResource(R.string.routines_sub_empty) else pluralStringResource(R.plurals.routines_running, running.size, running.size), actions.onBack, topLevel = true,
        fab = { ExtendedFloatingActionButton(onClick = { editingId = 0L }, icon = { Icon(Icons.Rounded.Add, null) }, text = { Text(stringResource(R.string.routines_new)) }, modifier = Modifier.padding(bottom = (bottomPadding - 40.dp).coerceAtLeast(0.dp))) }) { pad ->
        if (error != null) {
            Box(Modifier.padding(pad)) {
                com.past9.phoneaos.ui.ErrorState(
                    title = stringResource(R.string.routines_title),
                    line = stringResource(R.string.ui_action_failed),
                    detail = error.ifBlank { null },
                    onRetry = onRetry,
                )
            }
            return@SubScreen
        }
        if (loading) { Box(Modifier.padding(pad)) { com.past9.phoneaos.ui.LoadingState() }; return@SubScreen }
        if (routines.isEmpty()) { Box(Modifier.padding(pad)) { EmptyState(stringResource(R.string.routines_empty), stringResource(R.string.routines_empty_body), shape = MaterialShapes.Sunny) }; return@SubScreen }
        val groups = listOf(
            Triple(stringResource(R.string.routines_group_clock), stringResource(R.string.routines_group_clock_sub), routines.filter { it.enabled && it.kind in clock && it.id != next?.first?.id }),
            Triple(stringResource(R.string.routines_group_watching), stringResource(R.string.routines_group_watching_sub), routines.filter { it.enabled && it.kind !in clock }),
            Triple(stringResource(R.string.routines_group_paused), stringResource(R.string.routines_group_paused_sub), routines.filter { !it.enabled }),
        )
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(start = com.past9.phoneaos.ui.sidePad(16.dp), end = com.past9.phoneaos.ui.sidePad(16.dp), top = 4.dp, bottom = bottomPadding + 72.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            next?.let { (r, ms) -> item(key = "next") { NextUp(r, ms, zNow, { actions.onRunNow(r) }) { editingId = r.id } } }
            groups.forEach { (title, line, list) ->
                if (list.isNotEmpty()) {
                    item(key = "h-$title") { com.past9.phoneaos.ui.SectionHeader(title, line, Modifier.padding(start = 4.dp, top = 14.dp, bottom = 2.dp)) }
                    items(list, key = { it.id }) { r -> RoutineRow(r, actions, zNow) { editingId = r.id } }
                }
            }
        }
    }
    editing?.let { r -> RoutineEditor(r, { editingId = null }, { actions.onSave(it); editingId = null },
        onRunNow = if (r.id != 0L) ({ actions.onRunNow(r); editingId = null }) else null,
        onDelete = if (r.id != 0L) ({ actions.onDelete(r); editingId = null }) else null, serverLinked = serverLinked) }
}

@Composable
private fun clockLabel(ms: Long, now: java.time.ZonedDateTime): Pair<String, String> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val at = now.plusNanos(ms * 1_000_000)
    val time = com.past9.phoneaos.system.DateText.time(context, at.toInstant().toEpochMilli(), at.zone)
    val day = when (at.toLocalDate()) {
        now.toLocalDate() -> stringResource(R.string.routines_day_today)
        now.toLocalDate().plusDays(1) -> stringResource(R.string.routines_day_tomorrow)
        else -> DateText.shortDate(context, at.toInstant().toEpochMilli(), at.zone)
    }
    return time to stringResource(R.string.routines_day_in, day, inLabel(ms))
}

/** The one loud thing on the page: what your agent does next, and when. */
@Composable
private fun NextUp(r: TriggerRow, ms: Long, now: java.time.ZonedDateTime, onRun: () -> Unit, onOpen: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val (time, day) = clockLabel(ms, now)
    Surface(onClick = onOpen, shape = MaterialTheme.shapes.extraLarge, color = cs.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.routines_next_up), style = Eyebrow, color = cs.onPrimaryContainer.copy(alpha = 0.8f), modifier = Modifier.weight(1f))
                Icon(kindIcon(r.kind), null, tint = cs.onPrimaryContainer, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.height(6.dp))
            Text(time, style = MaterialTheme.typography.displayMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = cs.onPrimaryContainer)
            Text(day, style = MaterialTheme.typography.bodyMedium, color = cs.onPrimaryContainer.copy(alpha = 0.8f))
            Spacer(Modifier.height(16.dp))
            Text(r.name, style = MaterialTheme.typography.titleLarge, color = cs.onPrimaryContainer, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(r.prompt, style = MaterialTheme.typography.bodyMedium, color = cs.onPrimaryContainer.copy(alpha = 0.85f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(16.dp))
            Button(onClick = onRun, shapes = ButtonDefaults.shapes(), colors = ButtonDefaults.buttonColors(containerColor = cs.primary, contentColor = cs.onPrimary)) {
                Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.routines_run_it_now))
            }
        }
    }
}

@Composable
private fun RoutineRow(r: TriggerRow, actions: RoutineActions, now: java.time.ZonedDateTime, onEdit: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val next = if (r.enabled) Routines.nextRunIn(r, now) else null
    val shape = remember(r.id) { val p = routineShapes[(r.id % routineShapes.size).toInt()].normalized(); com.past9.phoneaos.ui.MorphShape(androidx.graphics.shapes.Morph(p, p), 0f) }
    val status = when {
        !r.enabled -> stringResource(R.string.routines_status_paused)
        r.kind == "email" -> stringResource(R.string.routines_status_email)
        r.kind == "notification" -> stringResource(R.string.routines_status_listening)
        r.kind == "watch" -> stringResource(R.string.routines_status_watch)
        next != null -> clockLabel(next, now).let { (t, d) -> stringResource(R.string.routines_status_at, d.substringBefore(","), t) }
        else -> stringResource(R.string.routines_status_finished)
    }
    Surface(onClick = onEdit, shape = MaterialTheme.shapes.large, color = if (r.enabled) cs.surfaceContainerLow else cs.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(shape).background(if (r.enabled) cs.secondaryContainer else cs.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                    Icon(kindIcon(r.kind), null, tint = if (r.enabled) cs.onSecondaryContainer else cs.onSurfaceVariant, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.name, style = MaterialTheme.typography.titleMedium, color = if (r.enabled) cs.onSurface else cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(whenLabel(r), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                Switch(r.enabled, { actions.onToggle(r) })
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.padding(start = 62.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(status, style = MaterialTheme.typography.labelMedium, color = if (r.enabled) cs.primary else cs.onSurfaceVariant)
                if (r.lastRunAt != null) {
                    Text("  ·  ", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                    Text(stringResource(R.string.routines_last, r.lastResult.ifBlank { relativeTimeL(r.lastRunAt) }.lineSequence().first()), style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                }
            }
            val flowSteps = remember(r.flowJson) { com.past9.phoneaos.triggers.RoutineFlow.preview(r.flowJson) }
            if (flowSteps.isNotEmpty()) {
                Text(stringResource(R.string.routine_flow_summary, flowSteps.joinToString(" → ")), style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 62.dp, top = 4.dp).testTag("routine-flow"))
            }
        }
    }
}

private data class Template(val name: String, val kind: String, val spec: String, val prompt: String, val icon: ImageVector)
private val templates = listOf(
    Template("Morning brief", "daily", "07:00", "Brief me on today: my calendar, what's due, and news that matters to me. Keep it short.", Icons.Rounded.WbSunny),
    Template("Sunday plan", "weekly", "SUN 18:00", "Look at my open tasks and the week ahead and give me a simple plan for the week.", Icons.Rounded.EventNote),
    Template("Bank watch", "email", "from:alerts@mybank.co.za", "Tell me what changed and flag anything over R 1,000.", Icons.Rounded.AccountBalance),
    Template("Price drop", "interval", "180", "Check the price of the thing I'm watching and tell me if it drops below my target.", com.past9.phoneaos.ui.TrendingDownIcon),
)

/** Rotation keeps a half-filled draft: the fields are primitives, and the reminder is six of them. */
private val ReminderSaver = androidx.compose.runtime.saveable.listSaver<ReminderConfig, Any?>(
    save = { listOf(it.reminder, it.reminderSound, it.reminderMaxTries, it.reminderRepeatMin, it.reminderRingMs, it.urgent) },
    restore = { listOf ->
        ReminderConfig(
            reminder = listOf[0] as String,
            reminderSound = listOf[1] as String?,
            reminderMaxTries = listOf[2] as Int?,
            reminderRepeatMin = listOf[3] as Int?,
            reminderRingMs = listOf[4] as Int,
            urgent = listOf[5] as Boolean,
        )
    },
)

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun RoutineEditor(r: TriggerRow, onDismiss: () -> Unit, onSave: (TriggerRow) -> Unit, onRunNow: (() -> Unit)?, onDelete: (() -> Unit)?, serverLinked: Boolean = false) {
    // C.12: a rotation used to throw away the whole draft. These are the values the user typed, so they are saved.
    var name by rememberSaveable(r.id) { mutableStateOf(r.name) }
    var prompt by rememberSaveable(r.id) { mutableStateOf(r.prompt) }
    var kind by rememberSaveable(r.id) { mutableStateOf(r.kind) }
    var spec by rememberSaveable(r.id) { mutableStateOf(r.spec) }
    var location by rememberSaveable(r.id) { mutableStateOf(r.location.takeIf { it in setOf("phone", "server", "auto") } ?: "phone") }
    // The shared pickers, so a time or a date is chosen rather than typed in a shape the runner cannot read.
    var pickingTime by rememberSaveable(r.id) { mutableStateOf(false) }
    var pickingAt by rememberSaveable(r.id) { mutableStateOf(false) }
    var whenOpen by rememberSaveable(r.id) { mutableStateOf(false) }
    // The alert the routine fires when it runs: the same values, row and sheet a task reminder uses.
    var reminder by rememberSaveable(r.id, stateSaver = ReminderSaver) { mutableStateOf(ReminderConfig.of(r)) }
    var adjustOpen by rememberSaveable(r.id) { mutableStateOf(false) }
    val valid = name.isNotBlank() && prompt.isNotBlank() && when (kind) {
        "daily", "nightly" -> Routines.parseClock(spec) != null; "weekly" -> Routines.parseWeekly(spec) != null; "interval", "watch" -> (spec.trim().toIntOrNull() ?: 0) >= 15
        // A date and time that cannot run, or is already past, is refused next to its field.
        "at" -> Routines.parseAt(spec)?.let { it.isAfter(java.time.LocalDateTime.now()) } == true; else -> spec.isNotBlank()
    }
    com.past9.phoneaos.ui.AppSheet(kindIcon(kind), if (r.id == 0L) stringResource(R.string.routines_runs_own) else whenLabel(r.copy(kind = kind, spec = spec)), if (r.id == 0L) stringResource(R.string.routines_new) else stringResource(R.string.routines_edit), onDismiss,
        primary = if (r.id == 0L) stringResource(R.string.routines_start) else stringResource(R.string.routines_save), primaryEnabled = valid, shape = MaterialShapes.Sunny,
        onPrimary = { onSave(r.copy(name = name.trim(), prompt = prompt.trim(), kind = kind, spec = spec.trim(), cursor = if (kind != r.kind || spec != r.spec) "" else r.cursor, enabled = true,
            reminder = reminder.reminder, reminderSound = reminder.reminderSound, reminderRepeatMin = reminder.reminderRepeatMin,
            reminderMaxTries = reminder.reminderMaxTries, reminderRingMs = reminder.reminderRingMs, urgent = reminder.urgent,
            location = if (serverLinked && kind in com.past9.phoneaos.server.RoutineSync.SERVER_KINDS) location else "phone")) },
        secondary = if (onRunNow == null && onDelete == null) null else ({
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                if (onRunNow != null) TextButton(onClick = onRunNow, modifier = Modifier.weight(1f).height(52.dp)) { Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.routines_run_now)) }
                if (onDelete != null) TextButton(onClick = onDelete, modifier = Modifier.weight(1f).height(52.dp)) { Text(stringResource(R.string.routines_delete), color = MaterialTheme.colorScheme.error) }
            }
        })) {
        if (!valid) Text(stringResource(R.string.routines_need_fields), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(start = 4.dp, bottom = 12.dp))
        if (r.id == 0L) {
            Text(stringResource(R.string.routines_start_from), style = Eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                templates.forEach { t ->
                    AssistChip(onClick = { name = t.name; prompt = t.prompt; kind = t.kind; spec = t.spec }, label = { Text(t.name) },
                        leadingIcon = { Icon(t.icon, null, Modifier.size(18.dp)) }, shape = RoundedCornerShape(50), modifier = Modifier.height(48.dp))
                }
            }
            Spacer(Modifier.height(20.dp))
        }
        com.past9.phoneaos.ui.SheetField(name, { name = it }, stringResource(R.string.routines_name), stringResource(R.string.routines_name_hint), big = true, singleLine = true)
        Spacer(Modifier.height(16.dp))
        com.past9.phoneaos.ui.SheetField(prompt, { prompt = it }, stringResource(R.string.routines_what), stringResource(R.string.routines_what_hint), minLines = 3)
        val flowSteps = remember(r.flowJson) { com.past9.phoneaos.triggers.RoutineFlow.preview(r.flowJson) }
        if (flowSteps.isNotEmpty()) {
            Text(stringResource(R.string.routine_flow_summary, flowSteps.joinToString(" → ")), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 6.dp).testTag("routine-flow"))
        }
        if (serverLinked && kind in com.past9.phoneaos.server.RoutineSync.SERVER_KINDS) {
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.routine_location_title), style = Eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
            com.past9.phoneaos.ui.ChoiceChips(
                listOf(
                    Triple("phone", stringResource(R.string.routine_location_phone), null),
                    Triple("auto", stringResource(R.string.routine_location_auto), null),
                    Triple("server", stringResource(R.string.routine_location_server), null),
                ),
                location, { location = it }, label = null,
            )
            Text(stringResource(R.string.routine_location_note), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
        }
        Spacer(Modifier.height(16.dp))
        // B1: the alert this routine fires when it runs, with the same row, sheet and engine a task reminder has.
        // It sits above WHEN because it is the other half of the same question: the run, and how it reaches you.
        ReminderRow(reminder, { reminder = it }, onOpenWhen = {}, onOpenAdjust = { adjustOpen = true }, tag = "routine-reminder-row")
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.routines_when), style = Eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        // E4: one question, one row; the forms and their explanations live in the sheet it opens.
        Surface(onClick = { whenOpen = true }, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().heightIn(min = com.past9.phoneaos.ui.MinTarget)) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(kindIcon(kind), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                Text(kindTitle(kind), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Icon(com.past9.phoneaos.ui.ChevronEnd, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (whenOpen) RoutineWhenSheet(
            current = kind,
            nightly = r.kind == "nightly",
            watch = r.kind == "watch",
            onPick = { k ->
                if (kind != k) {
                    kind = k
                    spec = when (k) { "daily" -> "07:00"; "weekly" -> "SUN 18:00"; "nightly" -> "02:00"; "interval" -> "60"; "at" -> java.time.LocalDate.now().plusDays(1).toString() + "T09:00"; else -> "" }
                }
                whenOpen = false
            },
            onDismiss = { whenOpen = false },
        )
        when (kind) {
            "daily", "nightly" -> {
                com.past9.phoneaos.ui.ChoiceChips(listOf("06:00", "07:00", "08:00", "12:00", "18:00", "21:00").let { if (spec in it) it else it + spec }.map { Triple(it, it, null) }, spec, { spec = it }, label = stringResource(R.string.routines_time))
                // Any other time, picked instead of typed.
                TextButton(onClick = { pickingTime = true }, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget)) {
                    Text(stringResource(R.string.routines_pick_time))
                }
            }
            "weekly" -> {
                val parsed = Routines.parseWeekly(spec)
                val days = parsed?.first ?: setOf(7)
                val time = parsed?.let { TimeText.clock(it.second, it.third) } ?: "18:00"
                val codes = listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")
                fun put(d: Set<Int>, t: String) { spec = d.sorted().joinToString(",") { codes[it - 1] } + " " + t }
                Text(stringResource(R.string.routines_days), style = Eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
                // Seven circles across a 360 dp sheet left each one ~39 dp — under the 48 dp floor every other control
                // in the app meets (plan step 29). They wrap instead of shrinking.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    java.time.DayOfWeek.values().map { it.getDisplayName(java.time.format.TextStyle.NARROW, androidx.compose.ui.platform.LocalConfiguration.current.locales[0]) }.forEachIndexed { i, l ->
                        val on = (i + 1) in days
                        Surface(onClick = { val n = if (on) days - (i + 1) else days + (i + 1); if (n.isNotEmpty()) put(n, time) }, shape = androidx.compose.foundation.shape.CircleShape,
                            color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(com.past9.phoneaos.ui.MinTarget).testTag("routine-day")) {
                            Box(contentAlignment = Alignment.Center) { Text(l, style = MaterialTheme.typography.titleSmall, color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                com.past9.phoneaos.ui.ChoiceChips(listOf("07:00", "08:00", "12:00", "17:00", "18:00", "20:00").let { if (time in it) it else it + time }.map { Triple(it, it, null) }, time, { put(days, it) }, label = stringResource(R.string.routines_time))
            }
            "interval", "watch" -> com.past9.phoneaos.ui.ChoiceChips(listOf("15" to stringResource(R.string.routines_int_15), "60" to stringResource(R.string.routines_int_hour), "180" to stringResource(R.string.routines_int_3h), "360" to stringResource(R.string.routines_int_6h), "720" to stringResource(R.string.routines_int_12h), "1440" to stringResource(R.string.routines_int_daily)).let { l -> if (l.any { it.first == spec }) l else l + (spec to stringResource(R.string.routines_int_min, spec)) }.map { Triple(it.first, it.second, null) }, spec, { spec = it }, label = stringResource(R.string.routines_how_often))
            "at" -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // The exact date and time, shown as words; the picker is the only way in, so the spec is never malformed.
                Text(
                    parseWhen(spec)?.let { stringResource(R.string.routines_once_at, dueLabel(it)) } ?: stringResource(R.string.routines_datetime),
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { pickingAt = true }, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget)) {
                    Text(stringResource(R.string.routines_pick_time))
                }
            }
            else -> {
                com.past9.phoneaos.ui.SheetField(spec, { spec = it }, stringResource(R.string.routines_gmail_search), "from:bank@mybank.co.za", singleLine = true)
                Text(stringResource(R.string.routines_gmail_needed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
            }
        }
    }
    if (adjustOpen) ReminderAdjustSheet(reminder, { reminder = it }) { adjustOpen = false }
    if (pickingTime) com.past9.phoneaos.ui.DateTimeSheet(
        title = stringResource(R.string.routines_time),
        initial = Routines.parseClock(spec)?.let { (h, m) -> com.past9.phoneaos.ui.combineDateTime(java.time.LocalDate.now(), h, m) },
        onDismiss = { pickingTime = false },
        onPick = { ms ->
            val t = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
            spec = Routines.clockSpec(t.hour, t.minute); pickingTime = false
        },
    )
    if (pickingAt) com.past9.phoneaos.ui.DateTimeSheet(
        title = stringResource(R.string.routines_datetime),
        initial = Routines.parseAt(spec)?.atZone(java.time.ZoneId.systemDefault())?.toInstant()?.toEpochMilli(),
        onDismiss = { pickingAt = false },
        onPick = { ms ->
            spec = Routines.atSpec(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()); pickingAt = false
        },
    )
}

/** The chosen form's name, from the same labels the sheet lists. */
@Composable
private fun kindTitle(kind: String): String = stringResource(
    when (kind) {
        "nightly" -> R.string.routines_kind_nightly
        "watch" -> R.string.routines_kind_watch
        "weekly" -> R.string.routines_kind_weekly
        "at" -> R.string.routines_kind_at
        "interval" -> R.string.routines_kind_interval
        "email" -> R.string.routines_kind_email
        else -> R.string.routines_kind_daily
    },
)
