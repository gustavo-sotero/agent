package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitPlan
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.ChoiceChips
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetField
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.sidePad
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the screen can ask of a habit; the writes live in the habits route, so the screen stays drawable. */
data class HabitActions(
    val onBack: () -> Unit = {},
    val onCheck: (HabitRow, LocalDate, String) -> Unit = { _, _, _ -> },
    val onUndo: (HabitRow, LocalDate) -> Unit = { _, _ -> },
    val onSave: (HabitRow) -> Unit = {},
    val onArchive: (HabitRow) -> Unit = {},
)

/** One habit's marks, keyed by its local date. */
typealias HabitMarks = Map<Long, Map<LocalDate, String>>

@Composable
fun HabitsScreen(
    habits: List<HabitRow>,
    marks: HabitMarks,
    weekStart: DayOfWeek,
    actions: HabitActions,
    bottomPadding: Dp = 120.dp,
    startTab: Int = 0,
    today: LocalDate = LocalDate.now(),
) {
    val cs = MaterialTheme.colorScheme
    var tab by rememberSaveable { mutableStateOf(startTab) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<HabitRow?>(null) }
    var detail by remember { mutableStateOf<HabitRow?>(null) }
    val active = habits.filter { it.active }
    val dueToday = active.filter { HabitPlan.applies(it, today) }.sortedBy { it.preferredTime }
    SubScreen(
        stringResource(R.string.habits_title),
        stringResource(R.string.habits_sub),
        actions.onBack,
        actions = {
            IconButton(onClick = { adding = true }) { Icon(Icons.Rounded.Add, stringResource(R.string.habits_new)) }
        },
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad),
            contentPadding = PaddingValues(start = sidePad(16.dp), end = sidePad(16.dp), top = 4.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                ChoiceChips(
                    listOf(
                        Triple("0", stringResource(R.string.tasks_today), null),
                        Triple("1", stringResource(R.string.habits_week), null),
                    ),
                    tab.toString(),
                    { tab = it.toIntOrNull() ?: 0 },
                )
            }
            if (active.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.habits_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                    )
                }
            } else if (tab == 1) {
                items(active, key = { it.id }) { habit ->
                    WeekCard(habit, marks[habit.id].orEmpty(), weekStart, today) { detail = habit }
                }
            } else {
                if (dueToday.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.habits_not_today),
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                        )
                    }
                }
                items(dueToday, key = { it.id }) { habit ->
                    TodayCard(
                        habit = habit,
                        today = today,
                        mark = marks[habit.id]?.get(today),
                        onCheck = { actions.onCheck(habit, today, "done") },
                        onUndo = { actions.onUndo(habit, today) },
                        onOpen = { detail = habit },
                    )
                }
            }
        }
    }
    if (adding) HabitEditor(null, onSave = { actions.onSave(it); adding = false }, onDismiss = { adding = false })
    editing?.let { habit -> HabitEditor(habit, onSave = { actions.onSave(it); editing = null }, onDismiss = { editing = null }) }
    detail?.let { habit ->
        HabitDetailSheet(
            habit = habit,
            marks = marks[habit.id].orEmpty(),
            weekStart = weekStart,
            today = today,
            onEdit = { detail = null; editing = habit },
            onArchive = { detail = null; actions.onArchive(habit) },
            onDismiss = { detail = null },
        )
    }
}

@Composable
private fun TodayCard(
    habit: HabitRow,
    today: LocalDate,
    mark: String?,
    onCheck: () -> Unit,
    onUndo: () -> Unit,
    onOpen: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val done = mark == "done"
    AppCard(padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), onClick = { if (done) onUndo() else onCheck() }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Loop, null, Modifier.size(22.dp), tint = cs.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(habit.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    "${scheduleLabel(habit)} · ${markLabel(habit, mark)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                if (done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = stringResource(if (done) R.string.habits_done_today else R.string.rt_done),
                Modifier.size(26.dp),
                tint = if (done) cs.primary else cs.onSurfaceVariant,
            )
            IconButton(onClick = onOpen) {
                Icon(Icons.Rounded.MoreVert, null, Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun WeekCard(
    habit: HabitRow,
    marks: Map<LocalDate, String>,
    weekStart: DayOfWeek,
    today: LocalDate,
    onOpen: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val first = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(weekStart))
    val done = (0..6).count { marks[first.plusDays(it.toLong())] == "done" }
    val target = HabitPlan.weeklyProgress(habit, marks, today, weekStart).second
    AppCard(padding = PaddingValues(16.dp), onClick = onOpen) {
        Text(habit.title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(2.dp))
        Text(
            stringResource(R.string.habits_marked, done, target),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        HabitWeekGrid(habit, marks, weekStart, today)
    }
}

/** The last seven local days of one habit: a filled dot for done, a lighter one for partial. */
@Composable
fun HabitWeekGrid(
    habit: HabitRow,
    marks: Map<LocalDate, String>,
    weekStart: DayOfWeek,
    today: LocalDate,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val first = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(weekStart))
    val names = DateTimeFormatter.ofPattern("EEEEE", Locale.getDefault())
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        (0..6).forEach { offset ->
            val date = first.plusDays(offset.toLong())
            val mark = marks[date]
            val fill = when (mark) {
                "done" -> cs.primary
                "partial" -> cs.primaryContainer
                "paused", "not_applicable" -> cs.outline
                else -> cs.surfaceContainerHighest
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    names.format(date),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (date == today) cs.primary else cs.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Box(Modifier.size(22.dp).clip(CircleShape).background(fill))
            }
        }
    }
}

/** History and the 7/30/90 rate; the copy stays neutral, never a scolding. */
@Composable
fun HabitDetailSheet(
    habit: HabitRow,
    marks: Map<LocalDate, String>,
    weekStart: DayOfWeek,
    today: LocalDate,
    onEdit: () -> Unit,
    onArchive: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var range by rememberSaveable { mutableStateOf(7) }
    val rate = HabitPlan.rate(habit, marks, range, today)
    AppSheet(
        Icons.Rounded.Loop, stringResource(R.string.habits_title), habit.title, onDismiss,
        primary = stringResource(R.string.habits_edit),
        primaryEnabled = true,
        onPrimary = onEdit,
        secondary = {
            TextButton(onClick = onArchive, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text(stringResource(R.string.habits_archive), color = cs.error)
            }
        },
    ) {
        Text(scheduleLabel(habit), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(14.dp))
        HabitWeekGrid(habit, marks, weekStart, today)
        Spacer(Modifier.height(16.dp))
        ChoiceChips(
            listOf(
                Triple("7", "7", null),
                Triple("30", "30", null),
                Triple("90", "90", null),
            ),
            range.toString(),
            { range = it.toIntOrNull() ?: 7 },
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.habits_rate, range), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(
                rate?.let { stringResource(R.string.habits_rate_value, (it * 100).toInt()) } ?: "—",
                style = MaterialTheme.typography.titleMedium,
            )
        }
        Spacer(Modifier.height(16.dp))
        SectionHeader(stringResource(R.string.habits_history), null, Modifier.padding(start = 4.dp, top = 4.dp))
        val past = marks.entries.sortedByDescending { it.key }.take(14)
        if (past.isEmpty()) {
            Text("—", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
        }
        past.forEach { (date, mark) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(date.toString(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text(markLabel(habit, mark, isToday = date == today), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
            }
        }
    }
}

/** Create or change one habit; no free-form copy, only the fields the model also uses. */
@Composable
fun HabitEditor(existing: HabitRow?, onSave: (HabitRow) -> Unit, onDismiss: () -> Unit) {
    var title by rememberSaveable(existing?.id) { mutableStateOf(existing?.title.orEmpty()) }
    var frequency by rememberSaveable(existing?.id) { mutableStateOf(existing?.frequency ?: "daily") }
    var days by rememberSaveable(existing?.id) { mutableStateOf(existing?.daysOfWeek.orEmpty()) }
    var perWeek by rememberSaveable(existing?.id) { mutableStateOf(existing?.perWeek?.takeIf { it > 0 } ?: 3) }
    var time by rememberSaveable(existing?.id) { mutableStateOf(existing?.preferredTime ?: "08:00") }
    var intensity by rememberSaveable(existing?.id) { mutableStateOf(existing?.reminderIntensity ?: "normal") }
    val chosen = days.split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()
    AppSheet(
        Icons.Rounded.Loop,
        stringResource(R.string.habits_title),
        stringResource(if (existing == null) R.string.habits_new else R.string.habits_edit),
        onDismiss,
        primary = stringResource(R.string.settings_save),
        primaryEnabled = title.isNotBlank(),
        onPrimary = {
            val parsed = runCatching { LocalTime.parse(time) }.getOrNull() ?: LocalTime.of(8, 0)
            val row = (existing ?: HabitRow(title = title.trim(), frequency = frequency, createdAt = System.currentTimeMillis())).copy(
                title = title.trim(),
                frequency = frequency,
                daysOfWeek = if (frequency == "weekly") chosen.sorted().joinToString(",") else "",
                perWeek = if (frequency == "times_per_week") perWeek else 0,
                preferredTime = "%02d:%02d".format(parsed.hour, parsed.minute),
                reminderIntensity = intensity,
            )
            onSave(row)
        },
    ) {
        SheetField(title, { title = it }, stringResource(R.string.tasks_title), "", singleLine = true)
        Spacer(Modifier.height(14.dp))
        Text(stringResource(R.string.habits_frequency), style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(6.dp))
        ChoiceChips(
            listOf(
                Triple("daily", stringResource(R.string.habits_freq_daily), null),
                Triple("weekly", stringResource(R.string.habits_freq_weekly), null),
                Triple("times_per_week", stringResource(R.string.habits_freq_times), null),
            ),
            frequency,
            { frequency = it },
        )
        if (frequency == "weekly") {
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.habits_days), style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val names = DateTimeFormatter.ofPattern("EEEEE", Locale.getDefault())
                DayOfWeek.entries.forEach { day ->
                    FilterChip(
                        selected = day.value in chosen,
                        onClick = {
                            days = (if (day.value in chosen) chosen - day.value else chosen + day.value).sorted().joinToString(",")
                        },
                        label = { Text(names.format(todayFor(day))) },
                    )
                }
            }
        }
        if (frequency == "times_per_week") {
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.habits_per_week), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            ChoiceChips((1..7).map { Triple(it.toString(), it.toString(), null) }, perWeek.toString(), { perWeek = it.toIntOrNull() ?: 3 })
        }
        Spacer(Modifier.height(14.dp))
        SheetField(time, { time = it }, stringResource(R.string.habits_at), "08:00", singleLine = true)
        Spacer(Modifier.height(14.dp))
        Text(stringResource(R.string.habits_reminder), style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(6.dp))
        ChoiceChips(
            listOf(
                Triple("gentle", stringResource(R.string.svc_reminder_intensity_gentle), null),
                Triple("normal", stringResource(R.string.svc_reminder_intensity_normal), null),
                Triple("insistent", stringResource(R.string.svc_reminder_intensity_insistent), null),
                Triple("none", stringResource(R.string.habits_off), null),
            ),
            intensity,
            { intensity = it },
        )
    }
}

@Composable
private fun scheduleLabel(habit: HabitRow): String = when (habit.frequency) {
    "weekly" -> stringResource(R.string.habits_schedule_weekly, dayNames(habit.daysOfWeek))
    "times_per_week" -> stringResource(R.string.habits_schedule_times, habit.perWeek.coerceAtLeast(1))
    else -> stringResource(R.string.habits_schedule_daily)
}

@Composable
private fun markLabel(habit: HabitRow, mark: String?, isToday: Boolean = true): String = when (mark) {
    "done" -> stringResource(if (isToday) R.string.habits_done_today else R.string.rt_done)
    "partial" -> stringResource(R.string.focus_partial)
    "paused" -> stringResource(R.string.focus_paused)
    "not_applicable" -> stringResource(R.string.habits_not_today)
    else -> habit.preferredTime
}

private fun dayNames(days: String): String {
    val names = DateTimeFormatter.ofPattern("EEE", Locale.getDefault())
    val values = days.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }.sorted()
    if (values.isEmpty()) return ""
    return values.joinToString(", ") { names.format(todayFor(DayOfWeek.of(it))) }
}

private fun todayFor(day: DayOfWeek): LocalDate {
    val monday = LocalDate.of(2024, 1, 1)
    return monday.plusDays((day.value - monday.dayOfWeek.value).toLong())
}
