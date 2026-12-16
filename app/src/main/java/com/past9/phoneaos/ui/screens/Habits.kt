package com.past9.phoneaos.ui.screens

import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import com.past9.phoneaos.system.DateText
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitMark
import com.past9.phoneaos.habits.HabitPlan
import com.past9.phoneaos.habits.HabitSchedule
import com.past9.phoneaos.system.TimeText
import com.past9.phoneaos.triggers.QuietState
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.ChoiceChips
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.HabitProgress
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetField
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.TimeSheet
import com.past9.phoneaos.ui.sidePad
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/** What the screen can ask of a habit; the writes live in the habits route, so the screen stays drawable. */
data class HabitActions(
    val onBack: () -> Unit = {},
    val onCheck: (HabitRow, LocalDate, String) -> Unit = { _, _, _ -> },
    val onUndo: (HabitRow, LocalDate) -> Unit = { _, _ -> },
    val onStep: (HabitRow, LocalDate, Int) -> Unit = { _, _, _ -> },
    val onSilence: (HabitRow, LocalDate) -> Unit = { _, _ -> },
    val onSave: (HabitRow) -> Unit = {},
    val onArchive: (HabitRow) -> Unit = {},
)

/** One habit's marks, keyed by its local date. */
typealias HabitMarks = Map<Long, Map<LocalDate, HabitMark>>

@Composable
fun HabitsScreen(
    habits: List<HabitRow>,
    marks: HabitMarks,
    weekStart: DayOfWeek,
    actions: HabitActions,
    bottomPadding: Dp = 120.dp,
    startTab: Int = 0,
    today: LocalDate = LocalDate.now(),
    quiet: QuietState = QuietState(),
    /** Still reading the first page: say so instead of "no habits" or "nothing today". */
    loading: Boolean = false,
    error: String? = null,
    onRetry: () -> Unit = {},
    /** A habit opened from another screen (the calendar): its detail sheet opens once the list is ready. */
    initialHabitId: Long? = null,
) {
    var tab by rememberSaveable { mutableStateOf(startTab) }
    // C.12: a rotation used to close every sheet and take the draft with it. Only who was open is kept here — the new
    // one, one of the three templates, an existing habit, its detail — and the fields themselves are saved by the
    // editors, so the sheet comes back on what the user had typed rather than on the row it started from.
    var adding by rememberSaveable { mutableStateOf(false) }
    var templateIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var detailId by rememberSaveable { mutableStateOf<Long?>(null) }
    var consumedInitial by rememberSaveable { mutableStateOf(false) }
    // Consume the deep-link argument once: a dismissed detail must not reopen after rotation, and an id that no
    // longer exists (deleted habit) safely leaves the normal list on screen.
    LaunchedEffect(initialHabitId, loading, error) {
        if (initialHabitId == null || consumedInitial || loading || error != null) return@LaunchedEffect
        consumedInitial = true
        if (habits.any { it.id == initialHabitId }) detailId = initialHabitId
    }
    val editing = editingId?.let { id -> habits.firstOrNull { it.id == id } }
    val detail = detailId?.let { id -> habits.firstOrNull { it.id == id } }
    val active = habits.filter { it.active }
    // B17: an applicable day is one the frequency predicts and that is not answered "paused" or
    // "not applicable" — otherwise a habit the user already answered today comes back as due.
    val dueHabits = active.filter { HabitPlan.applies(it, today) }
    val dueToday = dueHabits.filter { h ->
        marks[h.id]?.get(today)?.answered != true
    }.sortedBy { it.preferredTime }
    // C.10 / decision 17: a habit outside today's schedule used to be reachable only from the Week tab.
    // It stays on Today, dimmed and still tappable, so the day that is not its own can still be answered.
    val offToday = active.filter { !HabitPlan.applies(it, today) }.sortedBy { it.preferredTime }
    val doneToday = dueHabits.count { HabitPlan.reached(it, marks[it.id]?.get(today)) }
    val dayCount = stringResource(R.string.habits_day_count, doneToday, dueHabits.size)
    val waterTitle = stringResource(R.string.habits_template_water)
    val walkTitle = stringResource(R.string.habits_template_walk)
    val readTitle = stringResource(R.string.habits_template_read)
    val waterUnit = stringResource(R.string.habits_water_unit)
    fun templateRow(title: String, time: String, end: String, every: Int, target: Int, unit: String = "") = HabitRow(
        title = title,
        frequency = "daily",
        preferredTime = time,
        windowEnd = end,
        everyMin = every,
        dailyTarget = target,
        unit = unit,
        createdAt = System.currentTimeMillis(),
    )
    val templates = listOf(
        templateRow(waterTitle, "08:00", "22:00", 120, 8, waterUnit),
        templateRow(walkTitle, "18:00", "", 0, 1),
        templateRow(readTitle, "21:00", "", 0, 1),
    )
    SubScreen(
        stringResource(R.string.habits_title),
        stringResource(R.string.habits_sub) + if (loading) "" else " · " + dayCount,
        actions.onBack,
        topLevel = true,
        // Step 28: adding lives in the same place on every list screen — the FAB — not in the header.
        fab = { ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Rounded.Add, null) }, text = { Text(stringResource(R.string.habits_new)) }, modifier = Modifier.padding(bottom = (bottomPadding - 40.dp).coerceAtLeast(0.dp)).testTag("habits-add")) },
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
            if (error != null) {
                item {
                    com.past9.phoneaos.ui.ErrorState(
                        title = stringResource(R.string.habits_title),
                        line = stringResource(R.string.ui_action_failed),
                        detail = error.ifBlank { null },
                        onRetry = onRetry,
                    )
                }
            } else if (loading) {
                // Nothing has been read yet: an empty list here would be a guess, not a fact.
                item { com.past9.phoneaos.ui.LoadingState() }
            } else if (active.isEmpty()) {
                item {
                    // C: three ready-made habits sit right where the list would start, so an empty screen still
                    // offers a first step without making the user invent one.
                    EmptyState(
                        title = stringResource(R.string.habits_empty),
                        line = stringResource(R.string.habits_sub),
                        action = {
                            // The templates are the one addition to the empty state; the FAB is the screen's only
                            // generic add control (Step 28), so no second "create" button sits here.
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AssistChip(onClick = { templateIndex = 0 }, label = { Text(waterTitle) }, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget))
                                AssistChip(onClick = { templateIndex = 1 }, label = { Text(walkTitle) }, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget))
                                AssistChip(onClick = { templateIndex = 2 }, label = { Text(readTitle) }, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget))
                            }
                        },
                    )
                }
            } else if (tab == 1) {
                items(active, key = { it.id }) { habit ->
                    // Step 28: the card's tap means the same thing on both tabs. A counted habit counts up (its
                    // last step opens the card, as on Today); a done day is undone from the same place; anything
                    // else completes the day. The detail stays one long press away.
                    val mark = marks[habit.id]?.get(today)
                    val target = habit.dailyTarget.coerceIn(1, 99)
                    WeekCard(
                        habit = habit,
                        marks = marks[habit.id].orEmpty(),
                        weekStart = weekStart,
                        today = today,
                        onOpen = { detailId = habit.id },
                        onTap = {
                            when {
                                target > 1 && HabitPlan.reached(habit, mark) -> detailId = habit.id
                                target > 1 -> actions.onStep(habit, today, 1)
                                HabitPlan.reached(habit, mark) -> actions.onUndo(habit, today)
                                else -> actions.onCheck(habit, today, "done")
                            }
                        },
                    )
                }
            } else {
                if (dueToday.isEmpty() && offToday.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.habits_not_today),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                        )
                    }
                }
                items(dueToday, key = { it.id }) { habit ->
                    TodayCard(
                        habit = habit,
                        today = today,
                        mark = marks[habit.id]?.get(today),
                        onStep = { actions.onStep(habit, today, 1) },
                        onCheck = { actions.onCheck(habit, today, "done") },
                        onUndo = { actions.onUndo(habit, today) },
                        onOpen = { detailId = habit.id },
                    )
                }
                if (offToday.isNotEmpty()) {
                    item(key = "not-today") {
                        Text(
                            stringResource(R.string.habits_not_today),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                        )
                    }
                    items(offToday, key = { it.id }) { habit ->
                        TodayCard(
                            habit = habit,
                            today = today,
                            mark = marks[habit.id]?.get(today),
                            dimmed = true,
                            onStep = { actions.onStep(habit, today, 1) },
                            onCheck = { actions.onCheck(habit, today, "done") },
                            onUndo = { actions.onUndo(habit, today) },
                            onOpen = { detailId = habit.id },
                        )
                    }
                }
            }
        }
    }
    if (adding) HabitEditor(null, onSave = { actions.onSave(it); adding = false }, onDismiss = { adding = false }, quiet = quiet)
    templateIndex?.let { i ->
        templates.getOrNull(i)?.let { row ->
            HabitEditor(row, onSave = { actions.onSave(it); templateIndex = null }, onDismiss = { templateIndex = null }, quiet = quiet)
        }
    }
    editing?.let { habit -> HabitEditor(habit, onSave = { actions.onSave(it); editingId = null }, onDismiss = { editingId = null }, quiet = quiet) }
    detail?.let { habit ->
        HabitDetailSheet(
            habit = habit,
            marks = marks[habit.id].orEmpty(),
            weekStart = weekStart,
            today = today,
            onEdit = { detailId = null; editingId = habit.id },
            onArchive = { detailId = null; actions.onArchive(habit) },
            onStep = { delta -> actions.onStep(habit, today, delta) },
            onUndo = { actions.onUndo(habit, today) },
            onComplete = { actions.onCheck(habit, today, "done") },
            onSilence = { actions.onSilence(habit, today) },
            onDismiss = { detailId = null },
        )
    }
}

@Composable
private fun TodayCard(
    habit: HabitRow,
    today: LocalDate,
    mark: HabitMark?,
    dimmed: Boolean = false,
    onStep: () -> Unit,
    onCheck: () -> Unit,
    onUndo: () -> Unit,
    onOpen: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val target = habit.dailyTarget.coerceIn(1, 99)
    val count = HabitPlan.count(mark).coerceAtMost(target)
    val done = HabitPlan.reached(habit, mark)
    val subtitle = buildString {
        append(scheduleLabel(habit))
        if (target > 1) {
            if (habit.windowEnd.isNotBlank()) {
                append(" · ")
                append(habit.preferredTime)
                append("–")
                append(habit.windowEnd)
                if (habit.everyMin > 0) {
                    append(" · ")
                    append(stringResource(R.string.habits_every))
                    append(" ")
                    append(intervalLabel(habit.everyMin))
                }
            }
            append(" · ")
            append(stringResource(R.string.habits_progress, count, target))
            if (habit.unit.isNotBlank()) {
                append(" ")
                append(habit.unit)
            }
        } else {
            append(" · ")
            append(markLabel(habit, mark))
        }
    }
    AppCard(
        modifier = Modifier.alpha(if (dimmed) 0.55f else 1f),
        padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        // A target day is a counter: the tap that is repeated is +1; at the target the same tap opens the card, so
        // the last glass is never a hidden undo and "Concluir"/−1 stay where the numbers are.
        onClick = {
            when {
                target > 1 && !done -> onStep()
                target > 1 -> onOpen()
                done -> onUndo()
                else -> onCheck()
            }
        },
        onLongClick = onOpen,
        // C.14: both gestures are named here as on the week card, or TalkBack reads the same
        // "double tap to activate" twice. The label says what THIS tap will do: at the target it opens the card,
        // a done day undoes, anything else counts it.
        onClickLabel = stringResource(
            when {
                target > 1 && done -> R.string.habits_open_details
                target > 1 -> R.string.tasks_mark_done
                done -> R.string.ui_undo
                else -> R.string.tasks_mark_done
            }
        ),
        onLongClickLabel = stringResource(R.string.habits_open_details),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Loop, null, Modifier.size(22.dp), tint = cs.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(habit.title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            HabitProgress(count, target)
        }
    }
}

@Composable
private fun WeekCard(
    habit: HabitRow,
    marks: Map<LocalDate, HabitMark>,
    weekStart: DayOfWeek,
    today: LocalDate,
    onOpen: () -> Unit,
    onTap: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val first = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(weekStart))
    val done = (0..6).count { HabitPlan.reached(habit, marks[first.plusDays(it.toLong())]) }
    val target = HabitPlan.weeklyProgress(habit, marks, today, weekStart).second
    // Same rule as the Today card: the spoken label is the action this tap performs, not a fixed "mark done".
    val dayTarget = habit.dailyTarget.coerceIn(1, 99)
    val marked = HabitPlan.reached(habit, marks[today])
    AppCard(
        padding = PaddingValues(16.dp),
        onClick = onTap,
        onLongClick = onOpen,
        onClickLabel = stringResource(
            when {
                dayTarget > 1 && marked -> R.string.habits_open_details
                dayTarget > 1 -> R.string.tasks_mark_done
                marked -> R.string.ui_undo
                else -> R.string.tasks_mark_done
            }
        ),
        onLongClickLabel = stringResource(R.string.habits_open_details),
    ) {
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
    marks: Map<LocalDate, HabitMark>,
    weekStart: DayOfWeek,
    today: LocalDate,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val first = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(weekStart))
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        (0..6).forEach { offset ->
            val date = first.plusDays(offset.toLong())
            val mark = marks[date]
            val weekday = DateText.weekdayNarrow(context, date.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
            // C.14: colour alone said nothing to a screen reader. Each day is spoken as the habit, its weekday and,
            // when it has an answer, that answer — the same words the card's subtitle uses.
            val spoken = habit.title + ", " + weekday + if (mark?.state == null) "" else ", " + markLabel(habit, mark, date == today)
            val fill = when {
                HabitPlan.reached(habit, mark) -> cs.primary
                mark?.state == HabitPlan.PARTIAL -> cs.primaryContainer
                mark?.answered == true -> cs.outline
                else -> cs.surfaceContainerHighest
            }
            Column(Modifier.clearAndSetSemantics { contentDescription = spoken }, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    weekday,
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
    marks: Map<LocalDate, HabitMark>,
    weekStart: DayOfWeek,
    today: LocalDate,
    onEdit: () -> Unit,
    onArchive: () -> Unit,
    onStep: (Int) -> Unit = {},
    onUndo: () -> Unit = {},
    onComplete: () -> Unit = {},
    onSilence: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    var range by rememberSaveable { mutableStateOf(7) }
    val rate = HabitPlan.rate(habit, marks, range, today)
    val target = habit.dailyTarget.coerceIn(1, 99)
    val count = HabitPlan.count(marks[today]).coerceAtMost(target)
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
        Spacer(Modifier.height(10.dp))
        // B3: the two counter moves and today's "Silenciar hoje" live with the history, not behind a long press.
        Row(Modifier.fillMaxWidth()) {
            // The last minus is a removal, so it takes the same undo notice as every other deletion.
            TextButton(onClick = { if (count <= 1) onUndo() else onStep(-1) }, enabled = count > 0, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget)) { Text("−1") }
            TextButton(onClick = onComplete, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget)) { Text(stringResource(R.string.tasks_done)) }
            TextButton(onClick = onSilence, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget)) { Text(stringResource(R.string.habits_silence_today)) }
        }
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
                val at = date.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                Text(
                    if (date == today) stringResource(R.string.tasks_today)
                    else DateText.weekdayShort(context, at) + " " + DateText.shortDate(context, at),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(markLabel(habit, mark, isToday = date == today), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
            }
        }
    }
}

/** Create or change one habit; no free-form copy, only the fields the model also uses. */
@Composable
fun HabitEditor(existing: HabitRow?, onSave: (HabitRow) -> Unit, onDismiss: () -> Unit, quiet: QuietState = QuietState()) {
    var title by rememberSaveable(existing?.id) { mutableStateOf(existing?.title.orEmpty()) }
    var frequency by rememberSaveable(existing?.id) { mutableStateOf(existing?.frequency ?: "daily") }
    var days by rememberSaveable(existing?.id) { mutableStateOf(existing?.daysOfWeek.orEmpty()) }
    var perWeek by rememberSaveable(existing?.id) { mutableStateOf(existing?.perWeek?.takeIf { it > 0 } ?: 3) }
    var time by rememberSaveable(existing?.id) { mutableStateOf(existing?.preferredTime ?: "08:00") }
    var intensity by rememberSaveable(existing?.id) { mutableStateOf(existing?.reminderIntensity?.takeIf { it != "none" } ?: "normal") }
    var urgent by rememberSaveable(existing?.id) { mutableStateOf(existing?.urgent == true) }
    var target by rememberSaveable(existing?.id) { mutableStateOf(existing?.dailyTarget ?: 1) }
    var customTarget by rememberSaveable(existing?.id) { mutableStateOf("") }
    var customOpen by rememberSaveable(existing?.id) { mutableStateOf(false) }
    var unit by rememberSaveable(existing?.id) { mutableStateOf(existing?.unit.orEmpty()) }
    var mode by rememberSaveable(existing?.id) {
        mutableStateOf(
            when {
                existing?.reminderIntensity == "none" -> "off"
                existing != null && existing.windowEnd.isNotBlank() && existing.everyMin >= 15 -> "window"
                else -> "once"
            },
        )
    }
    var windowStart by rememberSaveable(existing?.id) { mutableStateOf(existing?.preferredTime ?: "08:00") }
    var windowEnd by rememberSaveable(existing?.id) { mutableStateOf(existing?.windowEnd?.takeIf { it.isNotBlank() } ?: "22:00") }
    var everyMin by rememberSaveable(existing?.id) { mutableStateOf(existing?.everyMin?.takeIf { it >= 15 } ?: 120) }
    var whenOpen by rememberSaveable(existing?.id) { mutableStateOf(false) }
    val chosen = days.split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()
    val startText = if (mode == "window") windowStart else time
    val clock = remember(startText) { parseClock(startText) }
    val endClock = remember(windowEnd) { parseClock(windowEnd) }
    val windowValid = mode != "window" || (clock != null && endClock != null && endClock.isAfter(clock) && everyMin in 15..720)
    val previewRow = remember(mode, time, windowStart, windowEnd, everyMin, intensity, urgent) {
        HabitRow(
            title = "", frequency = "daily",
            preferredTime = if (mode == "window") windowStart else time,
            windowEnd = if (mode == "window") windowEnd else "",
            everyMin = if (mode == "window") everyMin else 0,
            reminderIntensity = intensity,
            urgent = urgent,
            createdAt = 0,
        )
    }
    val slotCount = remember(mode, previewRow, quiet) {
        if (mode == "off") 0 else HabitSchedule.slots(previewRow, LocalDate.now(), quiet).size
    }
    AppSheet(
        Icons.Rounded.Loop,
        stringResource(R.string.habits_title),
        stringResource(if (existing == null || existing.id == 0L) R.string.habits_new else R.string.habits_edit),
        onDismiss,
        primary = stringResource(R.string.settings_save),
        // A weekly habit with no day never fires, so it cannot be saved: the sheet says why under the chips (audit C.12).
        primaryEnabled = title.isNotBlank() && clock != null && windowValid && (frequency != "weekly" || chosen.isNotEmpty()),
        onPrimary = {
            val at = clock ?: return@AppSheet
            val row = (existing ?: HabitRow(title = title.trim(), frequency = frequency, createdAt = System.currentTimeMillis())).copy(
                title = title.trim(),
                frequency = frequency,
                daysOfWeek = if (frequency == "weekly") chosen.sorted().joinToString(",") else "",
                perWeek = if (frequency == "times_per_week") perWeek else 0,
                preferredTime = TimeText.clock(at),
                windowEnd = if (mode == "window") windowEnd else "",
                everyMin = if (mode == "window") everyMin else 0,
                dailyTarget = target.coerceIn(1, 99),
                unit = unit.trim().take(12),
                reminderIntensity = if (mode == "off") "none" else intensity,
                urgent = urgent,
            )
            onSave(HabitSchedule.normalise(row))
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
                DayOfWeek.entries.forEach { day ->
                    com.past9.phoneaos.ui.AppFilterChip(
                        selected = day.value in chosen,
                        onClick = {
                            days = (if (day.value in chosen) chosen - day.value else chosen + day.value).sorted().joinToString(",")
                        },
                        label = {
                            val at = todayFor(day).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                            Text(DateText.weekdayNarrow(LocalContext.current, at))
                        },
                        modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget),
                    )
                }
            }
            if (chosen.isEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.habits_pick_day), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        if (frequency == "times_per_week") {
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.habits_per_week), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            ChoiceChips((1..7).map { Triple(it.toString(), it.toString(), null) }, perWeek.toString(), { perWeek = it.toIntOrNull() ?: 3 })
        }
        Spacer(Modifier.height(14.dp))
        // B1: how many times the day asks for, from the common counts or a typed one, and what is counted.
        Text(stringResource(R.string.habits_target), style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(6.dp))
        val commonTargets = listOf(1, 2, 3, 5, 8)
        ChoiceChips(
            commonTargets.map { Triple(it.toString(), it.toString(), null) } + Triple("other", "…", null),
            if (target in commonTargets && !customOpen) target.toString() else "other",
            { id ->
                if (id == "other") {
                    customOpen = true
                    customTarget = target.toString()
                } else {
                    customOpen = false
                    id.toIntOrNull()?.let { target = it }
                }
            },
        )
        if (customOpen) {
            Spacer(Modifier.height(8.dp))
            SheetField(customTarget, { text ->
                customTarget = text.filter { it.isDigit() }.take(2)
                customTarget.toIntOrNull()?.let { if (it in 1..99) target = it }
            }, stringResource(R.string.habits_target), "", singleLine = true,
                keyboard = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
        }
        Spacer(Modifier.height(8.dp))
        SheetField(unit, { unit = it.take(12) }, stringResource(R.string.habits_unit), "", singleLine = true)
        Spacer(Modifier.height(14.dp))
        // B1: one mode decides whether there is a time, a window with a cadence, or nothing at all.
        Text(stringResource(R.string.habits_reminder), style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(6.dp))
        ChoiceChips(
            listOf(
                Triple("once", stringResource(R.string.habits_at), null),
                Triple("window", stringResource(R.string.habits_window), null),
                Triple("off", stringResource(R.string.habits_off), null),
            ),
            mode,
            { mode = it },
        )
        if (mode == "window") {
            Spacer(Modifier.height(8.dp))
            Surface(
                onClick = { whenOpen = true },
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth().heightIn(min = com.past9.phoneaos.ui.MinTarget),
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.habits_window), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "$windowStart–$windowEnd · ${stringResource(R.string.habits_every)} ${intervalLabel(everyMin)}",
                            style = MaterialTheme.typography.titleMedium,
                            color = if (windowValid) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                        )
                    }
                    TextButton(onClick = { whenOpen = true }, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget)) {
                        Text(stringResource(R.string.tasks_when_exact))
                    }
                }
            }
        }
        if (mode == "once") {
            Spacer(Modifier.height(14.dp))
            var pickingTime by rememberSaveable { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.habits_at), style = MaterialTheme.typography.labelLarge)
                    Text(
                        clock?.let { TimeText.clock(it) } ?: stringResource(R.string.habits_time_invalid),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (clock == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                }
                TextButton(onClick = { pickingTime = true }, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget)) {
                    Text(stringResource(R.string.routines_pick_time))
                }
            }
            if (pickingTime) TimeSheet(clock ?: java.time.LocalTime.of(8, 0), stringResource(R.string.habits_at), stringResource(R.string.habits_at)) { picked ->
                pickingTime = false
                if (picked != null) time = TimeText.clock(picked)
            }
        }
        if (mode != "off") {
            Spacer(Modifier.height(10.dp))
            // The anti-spam line: what today really means, before Save.
            val where = if (mode == "window") "$windowStart–$windowEnd" else clock?.let { TimeText.clock(it) }.orEmpty()
            val cadence = buildString {
                append(stringResource(R.string.habits_preview, where))
                if (mode == "window") {
                    append(", ")
                    append(stringResource(R.string.habits_every))
                    append(" ")
                    append(intervalLabel(everyMin))
                }
                append(" · ")
                append(pluralStringResource(R.plurals.habits_cadence_count, slotCount, slotCount))
                append(" · ")
                append(stringResource(R.string.habits_target))
                append(" ")
                append(target)
                if (unit.isNotBlank()) {
                    append(" ")
                    append(unit.trim())
                }
            }
            Text(cadence, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!windowValid) {
                Text(stringResource(R.string.habits_time_invalid), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (slotCount in 1..99 && slotCount != target) {
                TextButton(onClick = { target = slotCount }, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget)) {
                    Text(stringResource(R.string.habits_target_suggested, slotCount))
                }
            }
            if (target > slotCount) {
                Text(stringResource(R.string.habits_target_mismatch), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(14.dp))
            ChoiceChips(
                listOf(
                    Triple("gentle", stringResource(R.string.svc_reminder_intensity_gentle), null),
                    Triple("normal", stringResource(R.string.svc_reminder_intensity_normal), null),
                    Triple("insistent", stringResource(R.string.svc_reminder_intensity_insistent), null),
                ),
                intensity,
                { intensity = it; if (it != "insistent") urgent = false },
            )
            Spacer(Modifier.height(6.dp))
            if (intensity == "insistent") {
                // The switch exists only where it can act: gentle and normal have no urgent profile.
                val context = LocalContext.current
                val windowOn = quiet.hours.start != quiet.hours.end
                val dndLabel = stringResource(
                    if (quiet.mode == com.past9.phoneaos.triggers.QuietMode.URGENT && windowOn) R.string.svc_reminder_dnd_label_quiet
                    else R.string.svc_reminder_dnd_label_total,
                )
                val dndHelp = stringResource(R.string.svc_reminder_dnd_help)
                com.past9.phoneaos.ui.BreakThroughSwitch(urgent, dndLabel, dndHelp) { on ->
                    urgent = on
                    // Turning it on without access would be a promise the system ignores: ask for it once.
                    if (on && context.getSystemService(NotificationManager::class.java)
                            ?.isNotificationPolicyAccessGranted != true
                    ) {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                com.past9.phoneaos.ui.ReminderContract.habitSummary(intensity, urgent),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (whenOpen) com.past9.phoneaos.ui.HabitWhenSheet(
        start = windowStart,
        end = windowEnd,
        everyMin = everyMin,
        slotCount = slotCount,
        onDismiss = { whenOpen = false },
        onSave = { s, e, every ->
            windowStart = s
            windowEnd = e
            everyMin = every
            whenOpen = false
        },
        urgent = urgent,
        intensity = intensity,
        quiet = quiet,
    )
}

/** "30 min", "2 h", "1 h 30 min": the one cadence label the window row and the preview share. */
@Composable
private fun intervalLabel(minutes: Int): String = when {
    minutes < 60 -> stringResource(R.string.ui_span_min, minutes)
    minutes % 60 == 0 -> stringResource(R.string.ui_span_h, minutes / 60)
    else -> stringResource(R.string.ui_span_h_min, minutes / 60, minutes % 60)
}


@Composable
private fun scheduleLabel(habit: HabitRow): String = when (habit.frequency) {
    "weekly" -> stringResource(R.string.habits_schedule_weekly, dayNames(habit.daysOfWeek))
    "times_per_week" -> stringResource(R.string.habits_schedule_times, habit.perWeek.coerceAtLeast(1))
    else -> stringResource(R.string.habits_schedule_daily)
}

@Composable
private fun markLabel(habit: HabitRow, mark: HabitMark?, isToday: Boolean = true): String {
    // B3: a target day reads as a count, so history and today agree with the card.
    if (mark != null && habit.dailyTarget > 1 && !mark.answered) {
        return stringResource(R.string.habits_progress, mark.count, habit.dailyTarget)
    }
    return when (mark?.state) {
        "done" -> stringResource(if (isToday) R.string.habits_done_today else R.string.rt_done)
        "partial" -> stringResource(R.string.focus_partial)
        "paused" -> stringResource(R.string.focus_paused)
        "not_applicable" -> stringResource(R.string.habits_not_today)
        else -> habit.preferredTime
    }
}

@Composable
private fun dayNames(days: String): String {
    val context = LocalContext.current
    val values = days.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }.sorted()
    if (values.isEmpty()) return ""
    return values.joinToString(", ") {
        val at = todayFor(DayOfWeek.of(it)).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        DateText.weekdayShort(context, at)
    }
}

private fun todayFor(day: DayOfWeek): LocalDate {
    val monday = LocalDate.of(2024, 1, 1)
    return monday.plusDays((day.value - monday.dayOfWeek.value).toLong())
}

/**
 * "7:05", "07:05" and "7.05" are all 07:05; anything else is not a time.
 *
 * The editor used to fall back to 08:00 on a typo, which silently moved a habit's reminder without saying so
 * (audit item 3 / Appendix B task A11).
 */
internal fun parseClock(text: String): LocalTime? {
    val t = text.trim().replace('.', ':').replace(Char(0x00A0), ' ')
    if (!t.matches(Regex("[0-9]{1,2}:[0-9]{2}"))) return null
    val h = t.substringBefore(':').toIntOrNull() ?: return null
    val m = t.substringAfter(':').toIntOrNull() ?: return null
    if (h !in 0..23 || m !in 0..59) return null
    return LocalTime.of(h, m)
}