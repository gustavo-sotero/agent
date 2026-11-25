package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.ReminderStateRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.WakeClock
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.ChoiceChips
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.Lateness
import com.past9.phoneaos.ui.NextStep
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetField
import com.past9.phoneaos.ui.StatusPill
import com.past9.phoneaos.ui.SubField
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.TaskFilter
import com.past9.phoneaos.ui.dueLabel as presentationDueLabel
import com.past9.phoneaos.ui.filterTasks
import com.past9.phoneaos.ui.lateness
import com.past9.phoneaos.ui.nextWindow
import com.past9.phoneaos.ui.subFields
import com.past9.phoneaos.ui.theme.Eyebrow
import com.past9.phoneaos.ui.theme.LocalExtra
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.past9.phoneaos.R

data class TaskActions(
    val onBack: () -> Unit = {},
    val onToggle: (TaskRow) -> Unit = {},
    /** An edited row, saved through the same path as any other task write. */
    val onSave: (TaskRow) -> Unit = {},
    /** title, due time (null = no date), reminder intensity */
    val onAdd: (String, Long?, String) -> Unit = { _, _, _ -> },
    val onDelete: (TaskRow) -> Unit = {},
    val onAsk: (String) -> Unit = {},
    val onFocus: (TaskRow) -> Unit = {},
    /** Opens the plan proposal for today, from the sheet of a task the day plans around. */
    val onPlan: () -> Unit = {},
    /** task, new intensity (or "none"), snooze minutes (null = just change the intensity) */
    val onReminder: (TaskRow, String, Long?) -> Unit = { _, _, _ -> },
)

fun dueLabel(ms: Long): String = presentationDueLabel(ms)

@Composable
fun TasksScreen(goals: List<GoalRow>, tasks: List<TaskRow>, actions: TaskActions, startTab: Int = 0, bottomPadding: androidx.compose.ui.unit.Dp = 120.dp, states: List<ReminderStateRow> = emptyList(), nextOnly: Boolean = false) {
    var adding by rememberSaveable { mutableStateOf(false) }
    // One step at a time: the next eligible step only, until "Show all steps" is tapped.
    var showAll by rememberSaveable { mutableStateOf(false) }
    val focused = nextOnly && !showAll
    // Opened from a Home card: land on that task's tab with the task itself open.
    val focus = remember { TaskFocus.take() }
    var tab by rememberSaveable { mutableIntStateOf(focus?.let { if (it.agentTab) 1 else 0 } ?: startTab) }
    var openTask by rememberSaveable { mutableStateOf(focus?.taskId) }
    var confirmDelete by remember { mutableStateOf<TaskRow?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(TaskFilter.OPEN) }
    var window by rememberSaveable { mutableIntStateOf(30) }
    LaunchedEffect(filter, query) { window = 30 }
    val mine = tasks.filter { it.owner == "user" }
    val agents = tasks.filter { it.owner == "agent" }
    val open = mine.count { it.status != "done" }
    SubScreen(stringResource(R.string.tasks_title), if (tab == 0) (if (open == 0) stringResource(R.string.tasks_clear) else stringResource(R.string.tasks_open_count, open)) else goals.count { it.status == "open" }.let { pluralStringResource(R.plurals.tasks_goals_count, it, it) }, actions.onBack, topLevel = true,
        fab = { if (tab == 0) ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Rounded.Add, null) }, text = { Text(stringResource(R.string.tasks_add_todo)) }, modifier = Modifier.padding(bottom = (bottomPadding - 40.dp).coerceAtLeast(0.dp))) }) { pad ->
        Column(Modifier.padding(pad)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = com.past9.phoneaos.ui.sidePad(16.dp), vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                listOf(stringResource(R.string.tasks_tab_mine), stringResource(R.string.tasks_tab_agent)).forEachIndexed { i, label ->
                    ToggleButton(tab == i, { tab = i }, modifier = Modifier.weight(1f).height(48.dp),
                        shapes = if (i == 0) ButtonGroupDefaults.connectedLeadingButtonShapes() else ButtonGroupDefaults.connectedTrailingButtonShapes()) { Text(label) }
                }
            }
            if (tab == 0) {
                val today = LocalDate.now()
                val now = System.currentTimeMillis()
                val zone = ZoneId.systemDefault()
                Column(Modifier.fillMaxWidth().padding(horizontal = com.past9.phoneaos.ui.sidePad(16.dp)).padding(top = 8.dp)) {
                    AppTextField(
                        value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text(stringResource(R.string.tasks_search)) },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        trailingIcon = if (query.isBlank()) null else {
                            { IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, stringResource(R.string.camera_dismiss)) } }
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    ChoiceChips(
                        listOf(
                            Triple("open", stringResource(R.string.ui_open), Icons.Rounded.Inbox),
                            Triple("today", stringResource(R.string.tasks_today), Icons.Rounded.Today),
                            Triple("late", stringResource(R.string.tasks_filter_late), Icons.Rounded.ErrorOutline),
                            Triple("done", stringResource(R.string.tasks_done), Icons.Rounded.CheckCircle),
                        ),
                        filter.name.lowercase(), { id ->
                            filter = when (id) {
                                "today" -> TaskFilter.TODAY
                                "late" -> TaskFilter.LATE
                                "done" -> TaskFilter.DONE
                                else -> TaskFilter.OPEN
                            }
                        },
                    )
                    if (focused) TextButton(onClick = { showAll = true }, modifier = Modifier.padding(top = 4.dp)) {
                        Icon(Icons.Rounded.UnfoldMore, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.tasks_show_all_steps))
                    }
                }
                val matching = remember(tasks, query, filter, focused) {
                    val list = filterTasks(mine, filter, query, now, zone)
                    if (focused) listOfNotNull(NextStep.pick(list)) else list
                }
                // The done section keeps its own query pass, so a search reads the same in both sections and the
                // history is always reachable from the list itself (windowed, with its total).
                val done = remember(tasks, query, filter) {
                    if (filter == TaskFilter.DONE) matching else filterTasks(mine, TaskFilter.DONE, query, now, zone)
                }
                // No task at all: the screen has nothing to show, filter or not.
                if (mine.isEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = com.past9.phoneaos.ui.sidePad(16.dp))) {
                        EmptyState(stringResource(R.string.tasks_clear), stringResource(R.string.tasks_empty_body))
                    }
                    return@Column
                }
                LazyColumn(contentPadding = PaddingValues(start = com.past9.phoneaos.ui.sidePad(16.dp), end = com.past9.phoneaos.ui.sidePad(16.dp), top = 8.dp, bottom = bottomPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // A filter or a search that hides every open task says so and offers the way out, above the history
                    // that is still on screen: "Atrasadas" with nothing late used to leave only the done section, as if
                    // there were nothing to explain.
                    if (filter != TaskFilter.DONE && matching.isEmpty()) {
                        item(key = "filter-empty") {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.tasks_none), style = MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.height(4.dp))
                                Text(stringResource(R.string.tasks_none_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                                TextButton(onClick = { query = ""; filter = TaskFilter.OPEN }) { Text(stringResource(R.string.home_need_clear)) }
                            }
                        }
                    } else if (filter != TaskFilter.DONE) {
                        items(matching, key = { "t${it.id}" }, contentType = { "task" }) { t ->
                            TaskRowCard(t, today, mine, actions) { openTask = t.id }
                        }
                    }
                    if (done.isNotEmpty()) {
                        item(key = "done-head") { SectionHeader(stringResource(R.string.tasks_done), stringResource(R.string.tasks_done_sub), Modifier.padding(top = 8.dp, start = 4.dp)) }
                        items(done.take(window), key = { "t${it.id}" }, contentType = { "task" }) { t ->
                            TaskRowCard(t, today, mine, actions) { openTask = t.id }
                        }
                        item(key = "done-more") {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.tasks_done_count, minOf(window, done.size), done.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                if (done.size > window) TextButton(onClick = { window = nextWindow(window, done.size) }) { Text(stringResource(R.string.home_more, done.size - window)) }
                            }
                        }
                    }
                }
            } else {
                val openGoals = goals.filter { it.status == "open" }
                if (openGoals.isEmpty() && agents.isEmpty()) { EmptyState(stringResource(R.string.tasks_none), stringResource(R.string.tasks_none_body)); return@Column }
                val today = LocalDate.now()
                LazyColumn(contentPadding = PaddingValues(start = com.past9.phoneaos.ui.sidePad(16.dp), end = com.past9.phoneaos.ui.sidePad(16.dp), top = 8.dp, bottom = bottomPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(openGoals.sortedByDescending { g -> tasks.any { it.goalId == g.id && it.status == "blocked" } }, key = { "g${it.id}" }) { g ->
                        GoalCard(g, tasks.filter { it.goalId == g.id }, actions, today, onlyNext = focused) { openTask = it.id }
                    }
                    val loose = agents.filter { t -> t.goalId == null || openGoals.none { it.id == t.goalId } }.filter { it.status != "done" }
                    if (loose.isNotEmpty()) {
                        item { SectionHeader(stringResource(R.string.tasks_other), stringResource(R.string.tasks_other_sub), Modifier.padding(top = 8.dp, start = 4.dp)) }
                        items(loose, key = { "t${it.id}" }, contentType = { "task" }) { t -> TaskRowCard(t, today, tasks, actions) { openTask = t.id } }
                    }
                    val achieved = goals.filter { it.status == "achieved" }
                    if (achieved.isNotEmpty()) {
                        item { SectionHeader(stringResource(R.string.tasks_achieved), stringResource(R.string.tasks_achieved_sub), Modifier.padding(top = 12.dp, start = 4.dp)) }
                        items(achieved, key = { "a${it.id}" }) { g -> Text("✓  ${g.title}", style = MaterialTheme.typography.bodyLarge, color = LocalExtra.current.success, modifier = Modifier.padding(horizontal = 8.dp)) }
                    }
                }
            }
        }
    }
    tasks.firstOrNull { it.id == openTask }?.let { t ->
        TaskSheet(t, actions, states.firstOrNull { it.taskId == t.id }, onDelete = { confirmDelete = t; openTask = null }) { openTask = null }
    }
    confirmDelete?.let { t ->
        ConfirmSheet(
            icon = Icons.Rounded.Delete,
            eyebrow = stringResource(R.string.tasks_your_list),
            title = stringResource(R.string.tasks_delete_title, t.title),
            line = stringResource(R.string.tasks_delete_line),
            confirm = stringResource(R.string.routines_delete),
            onConfirm = { actions.onDelete(t); confirmDelete = null },
            onDismiss = { confirmDelete = null },
            destructive = true,
        )
    }
    if (adding) AddTaskSheet({ adding = false }, onAsk = { actions.onAsk(it); adding = false }) { t, due, intensity -> actions.onAdd(t, due, intensity); adding = false }
}

/** One row of the list: the same [TodoLine] Home draws, on the list's own card. */
@Composable
private fun TaskRowCard(t: TaskRow, today: LocalDate, all: List<TaskRow>, actions: TaskActions, onOpen: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        TodoLine(NextStep.shown(t, all), today, actions.onToggle, onOpen = onOpen, onMore = onOpen)
    }
}

@Composable
private fun GoalCard(g: GoalRow, tasks: List<TaskRow>, actions: TaskActions, today: LocalDate, onlyNext: Boolean = false, onOpen: (TaskRow) -> Unit) {
    val done = tasks.count { it.status == "done" }
    val progress = if (tasks.isEmpty()) 0f else done / tasks.size.toFloat()
    val next = NextStep.pick(tasks)
    AppCard(padding = PaddingValues(top = 18.dp, bottom = 8.dp)) {
        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.tasks_goal_eyebrow, done, tasks.size), style = Eyebrow, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(4.dp))
                Text(g.title, style = MaterialTheme.typography.titleLarge)
                if (g.why.isNotBlank()) Text(g.why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // What comes next, with the time it asks for, so a big goal reads as one small step.
                if (next != null) Text(
                    next.estimateMin?.let { stringResource(R.string.tasks_next_step_min, next.title, it) } ?: stringResource(R.string.tasks_next_step, next.title),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Box(contentAlignment = Alignment.Center) {
                CircularWavyProgressIndicator(progress = { progress }, modifier = Modifier.size(52.dp))
                Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
            }
        }
        Spacer(Modifier.height(8.dp))
        val visible = if (onlyNext) listOfNotNull(next) else tasks
        visible.sortedBy { it.status == "done" }.forEach { t ->
            TodoLine(NextStep.shown(t, tasks), today, actions.onToggle, onOpen = { onOpen(t) }, onMore = { onOpen(t) })
        }
    }
}

/** One task, opened from Home or the list: what it is, what it waits on, the reminder, and how to change or delete it. */
@Composable
internal fun TaskSheet(t: TaskRow, actions: TaskActions, state: ReminderStateRow? = null, onDelete: () -> Unit = {}, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val done = t.status == "done"
    var editing by rememberSaveable(t.id) { mutableStateOf(false) }
    // Red only once the person has touched the title, never on a sheet that just opened.
    var titleTouched by rememberSaveable(t.id) { mutableStateOf(false) }
    var title by rememberSaveable(t.id) { mutableStateOf(t.title) }
    var notes by rememberSaveable(t.id) { mutableStateOf(t.notes) }
    var due by rememberSaveable(t.id) { mutableStateOf(dueId(t.dueAt)) }
    var estimate by rememberSaveable(t.id) { mutableStateOf(t.estimateMin?.toString().orEmpty()) }
    var difficulty by rememberSaveable(t.id) { mutableStateOf(t.difficulty ?: "none") }
    var prereq by rememberSaveable(t.id) { mutableStateOf(t.prereq) }
    AppSheet(Icons.Rounded.TaskAlt, if (t.owner == "user") stringResource(R.string.tasks_your_list) else stringResource(R.string.tasks_agent_step), t.title, onDismiss,
        primary = when {
            editing -> stringResource(R.string.chat_save)
            done -> stringResource(R.string.tasks_reopen)
            else -> stringResource(R.string.tasks_mark_done)
        }, primaryEnabled = !editing || title.isNotBlank(), onPrimary = {
            if (editing) {
                actions.onSave(t.copy(title = title.trim(), notes = notes.trim(), dueAt = dueChoice(due),
                    estimateMin = estimate.trim().toIntOrNull()?.takeIf { it > 0 },
                    difficulty = difficulty.takeIf { it != "none" }, prereq = prereq.trim(),
                    updatedAt = System.currentTimeMillis()))
                onDismiss()
            } else {
                actions.onToggle(t)
                onDismiss()
            }
        },
        shape = MaterialShapes.Cookie7Sided,
        secondary = {
            // Focus starts the phone's own 25 minute block for this step (B12 sets the task to doing).
            if (!done && t.owner == "user") TextButton(onClick = { actions.onFocus(t); onDismiss() }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Rounded.Timer, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.focus_title))
            }
            // The planner works around this step's own estimate; it only proposes.
            if (!done && t.owner == "user") TextButton(onClick = { actions.onPlan(); onDismiss() }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Rounded.Event, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.home_plan_my_day))
            }
            if (!done && t.owner == "user") TextButton(onClick = { actions.onAsk("Help me with task #${t.id}: ${t.title}"); onDismiss() }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.tasks_ask_agent))
            }
            // The proposal card's entry point: the agent replies with steps, and adding them still goes through task_add.
            if (!done && t.owner == "user") TextButton(onClick = { actions.onAsk("Break task #${t.id} into steps: ${t.title}"); onDismiss() }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Rounded.AccountTree, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.tasks_break_down))
            }
            Row(Modifier.fillMaxWidth()) {
                TextButton(onClick = { editing = !editing }, modifier = Modifier.weight(1f)) { Text(if (editing) stringResource(R.string.onb_not_now) else stringResource(R.string.tasks_edit)) }
                TextButton(onClick = onDelete, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.routines_delete), color = cs.error) }
            }
        }) {
        if (editing) {
            SheetField(title, { title = it; titleTouched = true }, stringResource(R.string.tasks_what), stringResource(R.string.tasks_what_hint), singleLine = true,
                isError = titleTouched && title.isBlank(), supportingText = if (titleTouched && title.isBlank()) stringResource(R.string.tasks_what_hint) else null)
            Spacer(Modifier.height(16.dp))
            SheetField(notes, { notes = it }, stringResource(R.string.tasks_notes), "", minLines = 2)
            Spacer(Modifier.height(20.dp))
            ChoiceChips(listOf(
                Triple("none", stringResource(R.string.tasks_no_date), Icons.Rounded.AllInclusive), Triple("today", stringResource(R.string.tasks_today), Icons.Rounded.WbTwilight),
                Triple("tomorrow", stringResource(R.string.tasks_tomorrow), Icons.Rounded.WbSunny), Triple("weekend", stringResource(R.string.tasks_weekend), Icons.Rounded.Weekend),
                Triple("nextweek", stringResource(R.string.tasks_next_week), Icons.Rounded.DateRange),
            ), due, { due = it }, label = stringResource(R.string.tasks_when))
            Spacer(Modifier.height(16.dp))
            SheetField(estimate, { estimate = it.filter(Char::isDigit) }, stringResource(R.string.tasks_estimate), "15", singleLine = true,
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Number))
            Spacer(Modifier.height(16.dp))
            ChoiceChips(listOf(
                Triple("easy", stringResource(R.string.tasks_easy), null), Triple("medium", stringResource(R.string.tasks_medium), null),
                Triple("hard", stringResource(R.string.tasks_hard), null), Triple("none", stringResource(R.string.chat_field_none), Icons.Rounded.AllInclusive),
            ), difficulty, { difficulty = it }, label = stringResource(R.string.tasks_difficulty))
            Spacer(Modifier.height(16.dp))
            // The title of an earlier step that must be done first; empty = no prerequisite.
            SheetField(prereq, { prereq = it }, stringResource(R.string.tasks_prereq), "", singleLine = true)
        } else {
            // The same sub-line Home and the list draw, from the same source, so one task never reads two ways.
            val zone = ZoneId.systemDefault()
            val now = System.currentTimeMillis()
            val fields = subFields(t, now, zone)
            val tone = when (lateness(t.dueAt, now, zone)) {
                Lateness.LATE -> cs.error
                Lateness.TODAY -> cs.tertiary
                else -> cs.onSurfaceVariant
            }
            val lines = buildList {
                if (done) add(stringResource(R.string.rt_done) to cs.onSurfaceVariant)
                if (SubField.BLOCKED in fields) add(stringResource(R.string.tasks_needs, t.blocker) to cs.onSurface)
                if (SubField.LATE in fields) t.dueAt?.let { add(stringResource(R.string.tasks_late, dueLabel(it)) to tone) }
                else if (SubField.DUE in fields) t.dueAt?.let { add(dueLabel(it) to tone) }
                if (SubField.SCHEDULED in fields) t.scheduledAt?.let { add(stringResource(R.string.tasks_scheduled, dueLabel(it)) to cs.onSurfaceVariant) }
                if (SubField.NOTES in fields) add(t.notes to cs.onSurface)
                if (SubField.YOURS in fields) add(stringResource(R.string.tasks_you) to cs.onSurface)
            }
            if (lines.isEmpty()) Text(stringResource(R.string.tasks_no_date_notes), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            lines.forEach { (line, color) -> Text(line, style = MaterialTheme.typography.bodyLarge, color = color, modifier = Modifier.padding(bottom = 8.dp)) }
        }
        if (t.owner == "user") {
            Spacer(Modifier.height(8.dp))
            ChoiceChips(listOf(
                Triple(ReminderEscalation.OFF, stringResource(R.string.tasks_reminder_none), Icons.Rounded.NotificationsOff),
                Triple(ReminderEscalation.GENTLE, stringResource(R.string.svc_reminder_intensity_gentle), Icons.Rounded.NotificationsNone),
                Triple(ReminderEscalation.NORMAL, stringResource(R.string.svc_reminder_intensity_normal), Icons.Rounded.Notifications),
                Triple(ReminderEscalation.INSISTENT, stringResource(R.string.svc_reminder_intensity_insistent), Icons.Rounded.Alarm),
            ), t.reminder, { actions.onReminder(t, it, null) }, label = stringResource(R.string.tasks_reminder))
            val live = state?.takeIf { ReminderEscalation.active(it) && it.nextAt != null }
            if (live != null) {
                val rule = ReminderEscalation.rule(t.reminder, t.reminderSound, t.reminderRepeatMin, t.reminderMaxTries, t.urgent)
                Text(stringResource(R.string.svc_reminder_try, live.tries.coerceAtLeast(1), rule.maxTries) + " · " +
                    stringResource(R.string.svc_reminder_next, WakeClock.label(live.nextAt!!)),
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
            if (t.reminder != ReminderEscalation.OFF) {
                Row(Modifier.fillMaxWidth()) {
                    TextButton(onClick = { actions.onReminder(t, t.reminder, 60L) }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.svc_reminder_later)) }
                    TextButton(onClick = { actions.onReminder(t, ReminderEscalation.OFF, null) }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.tasks_reminder_stop)) }
                }
            }
        }
    }
}

/** Which date chip a stored due time maps to, so the editor opens on the closest choice. */
private fun dueId(ms: Long?): String {
    if (ms == null) return "none"
    val date = java.time.Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = LocalDate.now()
    return when {
        date == today -> "today"
        date == today.plusDays(1) -> "tomorrow"
        date.dayOfWeek == java.time.DayOfWeek.SATURDAY || date.dayOfWeek == java.time.DayOfWeek.SUNDAY -> "weekend"
        else -> "nextweek"
    }
}

/** When a to-do is due, in plain choices. Times are local: 18:00 today, 09:00 otherwise. */
internal fun dueChoice(id: String, now: ZonedDateTime = ZonedDateTime.now()): Long? {
    val d = now.toLocalDate()
    val at = when (id) {
        "today" -> d.atTime(18, 0).let { if (it.isBefore(now.toLocalDateTime())) now.toLocalDateTime().plusHours(2).withMinute(0) else it }
        "tomorrow" -> d.plusDays(1).atTime(9, 0)
        "weekend" -> d.with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.SATURDAY)).atTime(9, 0)
        "nextweek" -> d.with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY)).atTime(9, 0)
        else -> return null
    }
    return at.atZone(now.zone).toInstant().toEpochMilli()
}

@Composable
internal fun AddTaskSheet(onDismiss: () -> Unit, onAsk: (String) -> Unit, onAdd: (String, Long?, String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    // The hint under the field is the reason the primary is off, but only once the person has tried to write.
    var touched by rememberSaveable { mutableStateOf(false) }
    var due by rememberSaveable { mutableStateOf("none") }
    var intensity by rememberSaveable { mutableStateOf(ReminderEscalation.NORMAL) }
    val dueAt = dueChoice(due)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AppSheet(Icons.Rounded.TaskAlt, stringResource(R.string.tasks_your_list), stringResource(R.string.tasks_new_todo), onDismiss,
        primary = if (dueAt == null) stringResource(R.string.tasks_add_to_list) else stringResource(R.string.tasks_add_for, dueLabel(dueAt)), primaryEnabled = text.isNotBlank(), onPrimary = { onAdd(text.trim(), dueAt, intensity) },
        shape = MaterialShapes.Cookie7Sided,
        secondary = {
            TextButton(onClick = { onAsk("Please take care of this for me: ${text.trim()}") }, enabled = text.isNotBlank(), modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.tasks_agent_instead))
            }
        }) {
        SheetField(text, { text = it; touched = true }, stringResource(R.string.tasks_what), stringResource(R.string.tasks_what_hint), big = true, minLines = 2,
            modifier = Modifier.focusRequester(focus), isError = touched && text.isBlank(),
            supportingText = if (touched && text.isBlank()) stringResource(R.string.tasks_what_hint) else null)
        Spacer(Modifier.height(20.dp))
        ChoiceChips(listOf(
            Triple("none", stringResource(R.string.tasks_no_date), Icons.Rounded.AllInclusive), Triple("today", stringResource(R.string.tasks_today), Icons.Rounded.WbTwilight),
            Triple("tomorrow", stringResource(R.string.tasks_tomorrow), Icons.Rounded.WbSunny), Triple("weekend", stringResource(R.string.tasks_weekend), Icons.Rounded.Weekend),
            Triple("nextweek", stringResource(R.string.tasks_next_week), Icons.Rounded.DateRange),
        ), due, { due = it }, label = stringResource(R.string.tasks_when))
        Spacer(Modifier.height(12.dp))
        ChoiceChips(listOf(
            Triple(ReminderEscalation.OFF, stringResource(R.string.tasks_reminder_none), Icons.Rounded.NotificationsOff),
            Triple(ReminderEscalation.GENTLE, stringResource(R.string.svc_reminder_intensity_gentle), Icons.Rounded.NotificationsNone),
            Triple(ReminderEscalation.NORMAL, stringResource(R.string.svc_reminder_intensity_normal), Icons.Rounded.Notifications),
            Triple(ReminderEscalation.INSISTENT, stringResource(R.string.svc_reminder_intensity_insistent), Icons.Rounded.Alarm),
        ), intensity, { intensity = it }, label = stringResource(R.string.tasks_reminder))
    }
}
