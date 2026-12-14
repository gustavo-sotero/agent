package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import com.past9.phoneaos.R
import com.past9.phoneaos.calendar.CalendarCell
import com.past9.phoneaos.calendar.CalendarEntry
import com.past9.phoneaos.calendar.CalendarPlan
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.system.DateText
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SubScreen
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * What the calendar can ask the rest of the app to do. Every one of these has a destination: opening a task, opening
 * the habits screen, capturing a task on a day, or planning a day.
 */
data class CalendarActions(
    val onBack: () -> Unit,
    val onOpenTask: (TaskRow) -> Unit,
    val onOpenHabit: (HabitRow) -> Unit,
    val onNewTask: (LocalDate) -> Unit,
    val onPlanDay: (LocalDate) -> Unit,
)

/** How far the agenda reaches: two weeks is enough to answer "what is coming" without reading the whole quarter. */
private const val AGENDA_DAYS = 14

/** More than this many entries and the agenda stops being a glance. */
private const val AGENDA_MAX = 30

/**
 * The calendar: a compact month (or week) where each day says how much it holds, and below it a continuous agenda
 * grouped by day. The grid is the selector; the agenda is the answer.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun CalendarScreen(
    tasks: List<TaskRow>,
    habits: List<HabitRow>,
    habitMarks: HabitMarks,
    weekStart: DayOfWeek,
    actions: CalendarActions,
    modifier: Modifier = Modifier,
    clock: () -> Long = System::currentTimeMillis,
) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    // One instant for the whole screen: the grid, the agenda and "today" cannot disagree about what day it is.
    var now by remember { mutableLongStateOf(clock()) }
    val today = remember(now, zone) { Instant.ofEpochMilli(now).atZone(zone).toLocalDate() }
    // Left open across midnight the screen would keep calling yesterday today; wake at the day change and read the
    // clock again so the grid, the agenda and "today" move together (Review Focus 3).
    LaunchedEffect(zone, now) {
        delay(CalendarPlan.millisUntilDayChange(now, zone))
        now = clock()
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
    val month = monthText?.let { runCatching { YearMonth.parse(it) }.getOrNull() } ?: YearMonth.from(selected)
    // In week mode the grid always follows the selection: after midnight the auto-selected day moves, and a fixed
    // anchor would leave the grid drawing last week while the agenda already shows the new day (rule 9).
    val anchor = if (week) selected else anchorText?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today

    val cells = remember(tasks, habits, month, anchor, week, weekStart, now) {
        if (week) CalendarPlan.weekCells(anchor, weekStart, tasks, habits, now, zone)
        else CalendarPlan.monthCells(month, weekStart, tasks, habits, now, zone)
    }
    val agenda = remember(tasks, habits, selected, weekStart, now) {
        CalendarPlan.agenda(selected, AGENDA_DAYS, weekStart, tasks, habits, now, zone, max = AGENDA_MAX)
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
            var dragged by remember { mutableStateOf(0f) }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .testTag("calendar-grid")
                    // The gesture block closes over `selected`: key it on the selection itself, or a swipe after
                    // midnight (selection still null, so the string keys did not change) pages from yesterday.
                    .pointerInput(week, monthText, anchorText, selected) {
                        // Arrows are the week's only navigation: a horizontal drag there would page the week and the
                        // selection at once, and the plan gives swipe to the month only (decision 25).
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
                                modifier = Modifier.weight(1f),
                            ) {
                                selectedText = cell.date.toString()
                                // A dimmed leading/trailing cell belongs to another month: the title above the grid
                                // must name the month the agenda is now showing, not the one it used to (A.5 again).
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
            Spacer(Modifier.height(8.dp))
            // The grid is a selector: picking a day repositions the agenda. Without this the list kept Thursday's
            // scroll while Tuesday was highlighted (plan step 19 / decision 2).
            val listState = rememberLazyListState()
            LaunchedEffect(selected) { listState.scrollToItem(0) }
            LazyColumn(Modifier.fillMaxSize().testTag("calendar-day"), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
                // The actions belong to the day the grid selected, not to the whole agenda: an empty Tuesday must stay
                // actionable even when next week already has entries.
                if (agenda.firstOrNull()?.date != selected) {
                    // Inside the list, not below the grid: on a short phone the way to fill the day must still be reachable.
                    item(key = "empty") {
                        EmptyState(
                            title = stringResource(R.string.calendar_empty_day),
                            line = stringResource(R.string.calendar_empty_day_line),
                            modifier = Modifier.padding(horizontal = 16.dp),
                            action = {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { actions.onNewTask(selected) }, modifier = Modifier.height(MinTarget)) { Text(stringResource(R.string.tasks_add_todo)) }
                                    TextButton(onClick = { actions.onPlanDay(selected) }, modifier = Modifier.height(MinTarget)) { Text(stringResource(R.string.calendar_plan_day)) }
                                }
                            },
                        )
                    }
                }
                agenda.forEach { cell ->
                    // Sticky: on a 14-day agenda the day a row belongs to must stay readable while its rows scroll.
                    stickyHeader(key = "day-${cell.date}") {
                        Text(
                            text = DateText.longDate(context, cell.date.atStartOfDay(zone).toInstant().toEpochMilli(), zone) +
                                if (cell.date == today) " · " + stringResource(R.string.calendar_today) else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
                        )
                    }
                    // The index is part of the key: two rows of one card can share an id, and a key must be unique.
                    itemsIndexed(cell.entries, key = { index, entry -> "${cell.date}-$index-${entryKey(entry)}" }) { _, entry ->
                        when (entry) {
                            is CalendarEntry.Task -> TaskLine(entry.task, zone) { actions.onOpenTask(entry.task) }
                            is CalendarEntry.Habit -> HabitLine(
                                entry = entry,
                                // `answered` is the paused/not-applicable flag, not "done": a day he ticked must read as
                                // done, and a paused day must not read as ticked (HabitPlan.reached is the only rule).
                                done = com.past9.phoneaos.habits.HabitPlan.reached(entry.habit, habitMarks[entry.habit.id]?.get(cell.date)),
                                onOpen = { actions.onOpenHabit(entry.habit) },
                            )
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

/** A stable key per entry: the agenda can show the same habit on two days, so the day is part of the item key. */
private fun entryKey(entry: CalendarEntry): String = when (entry) {
    is CalendarEntry.Task -> "t${entry.task.id}"
    is CalendarEntry.Habit -> "h${entry.habit.id}"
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
 * One day in the grid. The number says which day; the badge says how much is on it, so the month can be read without
 * tapping anything (audit A.1, A.2).
 */
@Composable
private fun DayCell(cell: CalendarCell, today: LocalDate, month: YearMonth?, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    val outside = month != null && YearMonth.from(cell.date) != month
    val count = cell.entries.size
    val spoken = DateText.longDate(context, cell.date.atStartOfDay(zone).toInstant().toEpochMilli(), zone) +
        if (count == 0) "" else ", " + context.resources.getQuantityString(R.plurals.calendar_day_count, count, count)
    Box(
        modifier
            .aspectRatio(0.86f)
            .padding(2.dp)
            .clip(MaterialTheme.shapes.small)
            .background(
                when {
                    selected -> cs.primaryContainer
                    cell.date == today -> cs.surfaceContainerHighest
                    else -> androidx.compose.ui.graphics.Color.Transparent
                },
            )
            .then(if (cell.date == today) Modifier.border(1.dp, cs.primary, MaterialTheme.shapes.small) else Modifier)
            // A month grid is seven columns wide: at 360 dp a cell is ~42 dp of face. The platform helper widens the
            // TOUCH area to 48 dp without changing what is drawn, which is what rule 15 asks for.
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .testTag("day-cell")
            .semantics {
                contentDescription = spoken
                this.selected = selected
            }
            .padding(4.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = cell.date.dayOfMonth.toString(),
                modifier = Modifier.clearAndSetSemantics {},
                style = MaterialTheme.typography.bodySmall,
                color = if (outside) cs.onSurfaceVariant.copy(alpha = 0.5f) else cs.onSurface,
            )
            if (count > 0) {
                Box(
                    Modifier
                        .padding(top = 2.dp)
                        .testTag("day-count")
                        .clip(CircleShape)
                        .background(if (selected) cs.primary else cs.secondaryContainer)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    // The count is spoken by the cell's own description; the badge is the drawn half of it.
                    Text(
                        text = count.toString(),
                        modifier = Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) cs.onPrimary else cs.onSecondaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun TaskLine(task: TaskRow, zone: ZoneId, onOpen: () -> Unit) {
    val context = LocalContext.current
    val done = task.status == "done"
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 10.dp),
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
private fun HabitLine(entry: CalendarEntry.Habit, done: Boolean, onOpen: () -> Unit) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 10.dp),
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
