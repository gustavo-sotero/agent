package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.calendar.CalendarCell
import com.past9.phoneaos.calendar.CalendarEntry
import com.past9.phoneaos.calendar.CalendarPlan
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.habits.HabitPlan
import com.past9.phoneaos.system.DateText
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppFilterChip
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SubScreen
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.delay

/**
 * What the calendar can ask the rest of the app to do. Every one of these has a destination: opening a task, opening
 * the habits screen, capturing a task on a day, or planning a day.
 */
data class CalendarActions(
    val onBack: () -> Unit,
    val onOpenTask: (TaskRow) -> Unit,
    val onOpenHabit: (Long) -> Unit,
    val onNewTask: (LocalDate) -> Unit,
    val onPlanDay: (LocalDate) -> Unit,
)

/** Prep card for a calendar event's meeting: citations-only brief from the server or an offline marker. */
data class CalendarMeetingPrep(
    val title: String,
    val items: List<MeetingBriefItemView> = emptyList(),
    val citations: Int = 0,
    val empty: Boolean = true,
    val note: String = "",
    val offline: Boolean = false,
)

/**
 * The calendar: a month (or week) where each day shows up to three coloured chips and a +N overflow, and below it the
 * full list of the selected day with its quick actions. The grid is the selector; the selected-day panel is the answer.
 */
@Composable
fun CalendarScreen(
    tasks: List<TaskRow>,
    habits: List<HabitRow>,
    habitMarks: HabitMarks,
    weekStart: DayOfWeek,
    actions: CalendarActions,
    modifier: Modifier = Modifier,
    clock: () -> Long = System::currentTimeMillis,
    showHabits: Boolean = false,
    onShowHabitsChange: (Boolean) -> Unit = {},
    meetingPrep: CalendarMeetingPrep? = null,
    onDaySelected: (LocalDate) -> Unit = {},
) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    // One instant for the whole screen: the grid, the panel and "today" cannot disagree about what day it is.
    var now by remember { mutableLongStateOf(clock()) }
    val today = remember(now, zone) { Instant.ofEpochMilli(now).atZone(zone).toLocalDate() }
    // Left open across midnight the screen would keep calling yesterday today; wake at the day change and read the
    // clock again so the grid, the panel and "today" move together (Review Focus 3).
    LaunchedEffect(zone) {
        while (true) {
            val current = clock()
            if (current != now) now = current
            delay(CalendarPlan.millisUntilDayChange(current, zone))
        }
    }
    // Doze can hold that delay while real time moves on, so coming back to the screen also re-reads the clock: the
    // first thing drawn after a long sleep is the day the user is actually in.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val watcher = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) now = clock()
        }
        lifecycle.addObserver(watcher)
        onDispose { lifecycle.removeObserver(watcher) }
    }

    var week by rememberSaveable { mutableStateOf(false) }
    var monthText by rememberSaveable { mutableStateOf<String?>(null) }
    var anchorText by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedText by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }

    // Rule 9: the selection is always a day the grid draws. The month follows the selection (not the clock) when the
    // user has not moved it, so a screen left open past midnight keeps its picked day inside the grid it shows.
    val selected = selectedText?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
    LaunchedEffect(selected) { onDaySelected(selected) }
    val month = monthText?.let { runCatching { YearMonth.parse(it) }.getOrNull() } ?: YearMonth.from(selected)
    // In week mode the grid always follows the selection: after midnight the auto-selected day moves, and a fixed
    // anchor would leave the grid drawing last week while the panel already shows the new day (rule 9).
    val anchor = if (week) selected else anchorText?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today

    val cells = remember(tasks, habits, month, anchor, week, weekStart, now, showHabits) {
        if (week) CalendarPlan.weekCells(anchor, weekStart, tasks, habits, now, zone, includeHabits = showHabits)
        else CalendarPlan.monthCells(month, weekStart, tasks, habits, now, zone, includeHabits = showHabits)
    }
    val day = remember(tasks, habits, selected, now, showHabits) {
        CalendarPlan.dayCell(selected, tasks, habits, now, zone, includeHabits = showHabits)
    }
    val monthLabel = DateText.monthTitle(context, month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli(), zone)
    val weekLabel = cells.firstOrNull()?.date?.let { first ->
        val last = cells.lastOrNull()?.date ?: first
        DateText.shortDate(context, first.atStartOfDay(zone).toInstant().toEpochMilli(), zone) + " – " +
            DateText.shortDate(context, last.atStartOfDay(zone).toInstant().toEpochMilli(), zone)
    }.orEmpty()

    fun down() = if (week) {
        anchorText = anchor.minusWeeks(1).toString()
        // The selection follows the week on screen: it can never point at a day the grid is not drawing (rule 9).
        selectedText = selected.minusWeeks(1).toString()
    } else {
        val step = CalendarPlan.monthStep(selected, -1)
        monthText = java.time.YearMonth.from(step).toString()
        selectedText = step.toString()
    }

    fun up() = if (week) {
        anchorText = anchor.plusWeeks(1).toString()
        selectedText = selected.plusWeeks(1).toString()
    } else {
        val step = CalendarPlan.monthStep(selected, 1)
        monthText = java.time.YearMonth.from(step).toString()
        selectedText = step.toString()
    }

    SubScreen(
        title = stringResource(R.string.calendar_title),
        subtitle = if (week) weekLabel else monthLabel,
        onBack = actions.onBack,
        topLevel = true,
        actions = {
            IconButton(onClick = { picking = true }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.Event, stringResource(R.string.calendar_jump))
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            // Fixed controls: paging and the mode stay reachable while the page scrolls.
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    week = !week
                    if (week) {
                        // The week that holds the day he was reading, with that same day selected.
                        anchorText = selected.toString()
                    } else {
                        // Back to a month: the month of the day he is reading (a day picked inside the week grid
                        // only moves the selection, so reading `anchor` would throw that pick away), never the
                        // month he left behind.
                        monthText = java.time.YearMonth.from(selected).toString()
                        selectedText = selected.toString()
                    }
                }, modifier = Modifier.heightIn(min = MinTarget)) {
                    Text(stringResource(if (week) R.string.calendar_month else R.string.calendar_week))
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { down() }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.ChevronLeft, stringResource(R.string.calendar_previous))
                }
                TextButton(onClick = {
                    monthText = null
                    anchorText = null
                    selectedText = today.toString()
                }, modifier = Modifier.heightIn(min = MinTarget)) { Text(stringResource(R.string.calendar_today)) }
                IconButton(onClick = { up() }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.ChevronRight, stringResource(R.string.calendar_next))
                }
            }
            // The habits filter lives on its own fixed row: it stays visible on narrow phones and large fonts, and
            // starts off so the grid stays about tasks until the user asks for habits.
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                AppFilterChip(
                    selected = showHabits,
                    onClick = { onShowHabitsChange(!showHabits) },
                    label = { Text(stringResource(R.string.habits_title)) },
                    leadingIcon = { Icon(Icons.Rounded.Repeat, null, Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("calendar-habits-toggle"),
                )
            }

            LazyColumn(
                Modifier.fillMaxWidth().weight(1f).testTag("calendar-page"),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                item(key = "grid") {
                    var dragged by remember { mutableStateOf(0f) }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .testTag("calendar-grid")
                            // The gesture block closes over `selected`: key it on the selection itself, or a swipe
                            // after midnight (selection still null, so the string keys did not change) pages from
                            // yesterday.
                            .pointerInput(week, monthText, anchorText, selected) {
                                // Arrows are the week's only navigation: a horizontal drag there would page the week
                                // and the selection at once, and the plan gives swipe to the month only (decision 25).
                                if (!week) detectHorizontalDragGestures(
                                    onDragStart = { dragged = 0f },
                                    onDragCancel = { dragged = 0f },
                                    onHorizontalDrag = { _, delta -> dragged += delta },
                                    onDragEnd = {
                                        if (dragged > 120f) down() else if (dragged < -120f) up()
                                        dragged = 0f
                                    },
                                )
                            },
                    ) {
                        WeekdayHeader(cells.firstOrNull()?.date)
                        cells.chunked(7).forEach { rowCells ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                rowCells.forEach { cell ->
                                    DayCell(
                                        cell = cell,
                                        today = today,
                                        month = if (week) null else month,
                                        selected = cell.date == selected,
                                        zone = zone,
                                        habitMarks = habitMarks,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        selectedText = cell.date.toString()
                                        // A dimmed leading/trailing cell belongs to another month: the title above
                                        // the grid must name the month the panel is now showing, not the one it used
                                        // to (A.5 again).
                                        if (!week) {
                                            val cellMonth = java.time.YearMonth.from(cell.date)
                                            if (cellMonth != month) monthText = cellMonth.toString()
                                        }
                                    }
                                }
                                // A short last row keeps its columns aligned with the header.
                                repeat(7 - rowCells.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                item(key = "day-panel") {
                    val panelModifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("calendar-day")
                    Column(panelModifier) {
                        Text(
                            text = DateText.longDate(context, selected.atStartOfDay(zone).toInstant().toEpochMilli(), zone) +
                                if (selected == today) " · " + stringResource(R.string.calendar_today) else "",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .testTag("calendar-day-title"),
                        )
                        // The actions belong to the selected day and stay visible whether it is busy or empty.
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                onClick = { actions.onNewTask(selected) },
                                modifier = Modifier.heightIn(min = MinTarget).testTag("calendar-add-on"),
                            ) {
                                Icon(Icons.Rounded.Event, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(
                                        R.string.calendar_add_on,
                                        DateText.shortDate(context, selected.atStartOfDay(zone).toInstant().toEpochMilli(), zone),
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(
                                onClick = { actions.onPlanDay(selected) },
                                modifier = Modifier.heightIn(min = MinTarget).testTag("calendar-plan-day"),
                            ) {
                                Text(stringResource(R.string.calendar_plan_day), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        meetingPrep?.let { MeetingPrepCard(it) }
                        if (day.entries.isEmpty()) {
                            EmptyState(
                                title = stringResource(R.string.calendar_empty_day),
                                line = stringResource(R.string.calendar_empty_day_line),
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        } else {
                            day.entries.forEach { entry ->
                                when (entry) {
                                    is CalendarEntry.Task -> TaskLine(
                                        task = entry.task,
                                        zone = zone,
                                        modifier = Modifier.testTag("day-row-task-${entry.task.id}"),
                                    ) { actions.onOpenTask(entry.task) }
                                    is CalendarEntry.Habit -> HabitLine(
                                        entry = entry,
                                        // `answered` is the paused/not-applicable flag, not "done": a day he ticked
                                        // must read as done, and a paused day must not read as ticked
                                        // (HabitPlan.reached is the only rule).
                                        done = HabitPlan.reached(entry.habit, habitMarks[entry.habit.id]?.get(selected)),
                                        modifier = Modifier.testTag("day-row-habit-${entry.habit.id}"),
                                    ) { actions.onOpenHabit(entry.habit.id) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (picking) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = selected.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    val picked = state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneId.of("UTC")).toLocalDate() }
                    if (picked != null) {
                        monthText = YearMonth.from(picked).toString()
                        anchorText = picked.toString()
                        selectedText = picked.toString()
                    }
                    picking = false
                }) { Text(stringResource(R.string.calendar_go)) }
            },
            dismissButton = {
                TextButton(onClick = { picking = false }) { Text(stringResource(R.string.ui_cancel)) }
            },
        ) {
            DatePicker(state = state, title = { Text(stringResource(R.string.calendar_jump), modifier = Modifier.padding(start = 16.dp, top = 16.dp)) })
        }
    }
}

@Composable
private fun MeetingPrepCard(prep: CalendarMeetingPrep) {
    SectionHeader(
        stringResource(R.string.meetings_brief_title),
        if (!prep.offline && prep.citations > 0) stringResource(R.string.meetings_citations_count, prep.citations) else null,
        Modifier.padding(start = 4.dp, top = 6.dp),
    )
    AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("calendar-meeting-prep")) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(prep.title, style = MaterialTheme.typography.titleSmall)
            if (prep.offline) {
                Text(stringResource(R.string.meetings_offline_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp).testTag("calendar-meeting-prep-offline"))
            } else if (prep.items.isEmpty()) {
                Text(if (prep.empty && prep.note.isNotBlank()) prep.note else stringResource(R.string.meetings_brief_empty),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            } else {
                prep.items.forEach { item ->
                    val c = item.citation
                    Column(Modifier.fillMaxWidth().padding(top = 6.dp).testTag("meeting-brief-item-${item.title.take(24)}")) {
                        Text(stringResource(R.string.meetings_section, item.section), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        if (item.title.isNotBlank()) Text(item.title, style = MaterialTheme.typography.titleSmall)
                        if (item.text.isNotBlank()) Text(item.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (c != null) {
                            Text(stringResource(R.string.meetings_citation, c.source, c.kind, c.title.ifBlank { c.url }), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (c.url.isNotBlank()) Text(c.url, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WeekdayHeader(first: LocalDate?) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    val days = remember(first) { first?.let { f -> (0L until 7L).map { f.plusDays(it) } } ?: emptyList() }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        days.forEach { date ->
            Text(
                text = DateText.weekdayNarrow(context, date.atStartOfDay(zone).toInstant().toEpochMilli(), zone),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * One day in the grid. The number says which day; up to three coloured chips say what is on it, and the +N says how
 * much more the selected-day panel holds.
 */
@Composable
private fun DayCell(
    cell: CalendarCell,
    today: LocalDate,
    month: YearMonth?,
    selected: Boolean,
    zone: ZoneId,
    habitMarks: HabitMarks,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val outside = month != null && YearMonth.from(cell.date) != month
    val count = cell.entries.size
    val weekend = cell.date.dayOfWeek == DayOfWeek.SATURDAY || cell.date.dayOfWeek == DayOfWeek.SUNDAY
    val spoken = DateText.longDate(context, cell.date.atStartOfDay(zone).toInstant().toEpochMilli(), zone) +
        if (count == 0) "" else ", " + context.resources.getQuantityString(R.plurals.calendar_day_count, count, count)
    val shape = RoundedCornerShape(8.dp)
    val background = when {
        selected -> cs.primaryContainer
        cell.date == today -> cs.surfaceContainerHighest
        weekend -> cs.surfaceContainerLow
        else -> Color.Transparent
    }
    Box(
        modifier
            .heightIn(min = 84.dp)
            .padding(2.dp)
            .clip(shape)
            .background(background)
            .then(if (cell.date == today) Modifier.border(1.dp, cs.primary, shape) else Modifier)
            // A month grid is seven columns wide: at 360 dp a cell is ~42 dp of face. The platform helper widens the
            // TOUCH area to 48 dp without changing what is drawn, which is what rule 15 asks for.
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .testTag("day-cell")
            .semantics {
                contentDescription = spoken
                this.selected = selected
            }
            .padding(3.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                text = cell.date.dayOfMonth.toString(),
                modifier = Modifier.clearAndSetSemantics {},
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (cell.date == today || selected) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    outside -> cs.onSurfaceVariant.copy(alpha = 0.5f)
                    selected -> cs.onPrimaryContainer
                    cell.date == today -> cs.primary
                    weekend -> cs.tertiary
                    else -> cs.onSurface
                },
            )
            cell.preview.forEachIndexed { index, entry ->
                val chip = when (entry) {
                    is CalendarEntry.Task -> {
                        val isDone = entry.task.status == "done"
                        CellChip(
                            title = entry.task.title,
                            background = if (isDone) cs.surfaceVariant else cs.secondaryContainer,
                            foreground = if (isDone) cs.onSurfaceVariant else cs.onSecondaryContainer,
                            done = isDone,
                        )
                    }
                    is CalendarEntry.Habit -> {
                        val isDone = HabitPlan.reached(entry.habit, habitMarks[entry.habit.id]?.get(cell.date))
                        CellChip(
                            title = entry.habit.title,
                            background = cs.tertiaryContainer,
                            foreground = cs.onTertiaryContainer,
                            done = isDone,
                            habit = true,
                        )
                    }
                }
                CellChipRow(
                    chip = chip,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 1.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(chip.background)
                        .clearAndSetSemantics {}
                        .testTag("day-chip-${cell.date}-$index"),
                )
            }
            if (cell.overflow > 0) {
                Text(
                    text = "+${cell.overflow}",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .clearAndSetSemantics {}
                        .testTag("day-overflow-${cell.date}"),
                )
            }
        }
    }
}

private data class CellChip(
    val title: String,
    val background: Color,
    val foreground: Color,
    val done: Boolean,
    val habit: Boolean = false,
)

@Composable
private fun CellChipRow(
    chip: CellChip,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.padding(horizontal = 3.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (chip.habit) {
            Icon(
                Icons.Rounded.Repeat,
                null,
                tint = chip.foreground,
                modifier = Modifier.size(9.dp),
            )
            Spacer(Modifier.width(2.dp))
        }
        Text(
            text = chip.title,
            style = MaterialTheme.typography.labelSmall,
            color = chip.foreground,
            textDecoration = if (chip.done) TextDecoration.LineThrough else null,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TaskLine(task: TaskRow, zone: ZoneId, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val context = LocalContext.current
    val done = task.status == "done"
    Row(
        modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Event, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = task.title,
                style = MaterialTheme.typography.titleSmall,
                textDecoration = if (done) TextDecoration.LineThrough else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val whenText = task.dueAt?.let { clock(context, it, zone) }
            Text(
                text = listOfNotNull(whenText, stringResource(if (done) R.string.tasks_state_done else R.string.tasks_state_todo)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HabitLine(entry: CalendarEntry.Habit, done: Boolean, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    Row(
        modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.Repeat,
            null,
            tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.habit.title,
                style = MaterialTheme.typography.titleSmall,
                textDecoration = if (done) TextDecoration.LineThrough else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(clock(context, entry.dueAt, zone), if (done) stringResource(R.string.tasks_state_done) else null).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun clock(context: android.content.Context, ms: Long, zone: ZoneId) = DateText.time(context, ms, zone)
