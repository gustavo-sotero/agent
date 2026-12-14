package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.DraftStore
import com.past9.phoneaos.data.ReminderStateRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.ChoiceCard
import com.past9.phoneaos.ui.ReminderAdjustSheet
import com.past9.phoneaos.ui.ReminderRow
import com.past9.phoneaos.ui.estimateStep
import com.past9.phoneaos.ui.prereqChoices
import com.past9.phoneaos.ui.TaskDraft
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders
import com.past9.phoneaos.triggers.WakeClock
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.ChoiceChips
import com.past9.phoneaos.ui.DateTimeSheet
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.BreakThroughSwitch
import com.past9.phoneaos.ui.ReminderContract
import com.past9.phoneaos.ui.Lateness
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.NextStep
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetField
import com.past9.phoneaos.ui.SnoozeSheet
import com.past9.phoneaos.ui.StatusPill
import com.past9.phoneaos.ui.SubField
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.TaskFilter
import com.past9.phoneaos.ui.WhenRow
import com.past9.phoneaos.ui.dueLabel as presentationDueLabel
import com.past9.phoneaos.ui.filterTasks
import com.past9.phoneaos.ui.lateness
import com.past9.phoneaos.ui.nextWindow
import com.past9.phoneaos.ui.subFields
import com.past9.phoneaos.ui.theme.Eyebrow
import com.past9.phoneaos.ui.theme.LocalExtra
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.past9.phoneaos.R

data class TaskActions(
    val onBack: () -> Unit = {},
    val onToggle: (TaskRow) -> Unit = {},
    /** An edited row, saved through the same path as any other task write. */
    val onSave: (TaskRow) -> Unit = {},
    /** A whole new row: creation and editing write the same fields, through the same one commit. */
    val onAdd: (TaskRow) -> Unit = {},
    val onDelete: (TaskRow) -> Unit = {},
    val onAsk: (String) -> Unit = {},
    val onFocus: (TaskRow) -> Unit = {},
    /** Opens the plan proposal for today, from the sheet of a task the day plans around. */
    val onPlan: () -> Unit = {},
    /** task, new intensity (or "none"), snooze minutes (null = just change the intensity) */
    val onReminder: (TaskRow, String, Long?) -> Unit = { _, _, _ -> },
)

@Composable
fun dueLabel(ms: Long): String = presentationDueLabel(LocalContext.current, ms)

@Composable
fun TasksScreen(goals: List<GoalRow>, tasks: List<TaskRow>, actions: TaskActions, startTab: Int = 0, bottomPadding: androidx.compose.ui.unit.Dp = 120.dp, states: List<ReminderStateRow> = emptyList(), nextOnly: Boolean = false) {
    var adding by rememberSaveable { mutableStateOf(false) }
    // One step at a time: the next eligible step only, until "Show all steps" is tapped.
    var showAll by rememberSaveable { mutableStateOf(false) }
    val focused = nextOnly && !showAll
    // Opened from a Home card: land on that task's tab with the task itself open.
    val focus = remember { TaskFocus.take() }
    // A goal asked for from Home opens the agent tab scoped to it, with a way back to every goal.
    val goalFocus = remember { TaskFocus.takeGoal() }
    var goalScope by rememberSaveable { mutableStateOf(goalFocus) }
    var tab by rememberSaveable { mutableIntStateOf(focus?.let { if (it.agentTab) 1 else 0 } ?: if (goalFocus != null) 1 else startTab) }
    var openTask by rememberSaveable { mutableStateOf(focus?.taskId) }
    // Already composed when Home asks again: the flow delivers the id without a second Tasks entry (#67).
    LaunchedEffect(Unit) {
        TaskFocus.id.collect { t ->
            if (t != null) {
                tab = if (TaskFocus.agentTab) 1 else 0
                openTask = t
                TaskFocus.consume(t)
            }
        }
    }
    LaunchedEffect(Unit) {
        TaskFocus.goal.collect { goalId ->
            if (goalId != null) {
                tab = 1
                goalScope = goalId
                TaskFocus.consumeGoal(goalId)
            }
        }
    }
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
                    if (matching.isEmpty()) {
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
                    // Finished work lives behind one filter: under every tab it used to crowd out what is still open.
                    if (filter == TaskFilter.DONE && done.isNotEmpty()) {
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
                val scoped = goalScope?.let { id -> goals.firstOrNull { it.id == id } }
                val shownGoals = if (scoped == null) openGoals else listOfNotNull(scoped)
                if (shownGoals.isEmpty() && agents.isEmpty()) { EmptyState(stringResource(R.string.tasks_none), stringResource(R.string.tasks_none_body)); return@Column }
                val today = LocalDate.now()
                LazyColumn(contentPadding = PaddingValues(start = com.past9.phoneaos.ui.sidePad(16.dp), end = com.past9.phoneaos.ui.sidePad(16.dp), top = 8.dp, bottom = bottomPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (scoped != null) item(key = "goal-scope") {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(scoped.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            TextButton(onClick = { goalScope = null }) { Text(stringResource(R.string.tasks_all_goals)) }
                        }
                    }
                    items(shownGoals.sortedByDescending { g -> tasks.any { it.goalId == g.id && it.status == "blocked" } }, key = { "g${it.id}" }) { g ->
                        GoalCard(g, tasks.filter { it.goalId == g.id }, actions, today, onlyNext = focused) { openTask = it.id }
                    }
                    val loose = if (scoped != null) emptyList() else agents.filter { t -> t.goalId == null || openGoals.none { it.id == t.goalId } }.filter { it.status != "done" }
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
        TaskSheet(t, actions, states.firstOrNull { it.taskId == t.id }, others = tasks, onDelete = { openTask = null; actions.onDelete(t) }) { openTask = null }
    }
    if (adding) AddTaskSheet({ adding = false }, onAsk = { actions.onAsk(it); adding = false }) { row -> actions.onAdd(row); adding = false }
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
        val visible = if (onlyNext) listOfNotNull(next) else tasks.filter { it.status != "done" }
        visible.forEach { t ->
            TodoLine(NextStep.shown(t, tasks), today, actions.onToggle, onOpen = { onOpen(t) }, onMore = { onOpen(t) })
        }
    }
}

/** One task, opened from Home or the list: what it is, what it waits on, the reminder, and how to change or delete it. */
@Composable
internal fun TaskSheet(t: TaskRow, actions: TaskActions, state: ReminderStateRow? = null, others: List<TaskRow> = emptyList(), onDelete: () -> Unit = {}, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val done = t.status == "done"
    var editing by rememberSaveable(t.id) { mutableStateOf(false) }
    // Red only once the person has touched the title, never on a sheet that just opened.
    var titleTouched by rememberSaveable(t.id) { mutableStateOf(false) }
    // Everything the sheet edits lives in one draft: rotation keeps the exact instant, and Save writes it once.
    // A closed sheet keeps its words too: the same task reopens on what was typed, not on what was last saved.
    val draftKey = "task-draft:${t.id}"
    var draft by rememberSaveable(t.id, stateSaver = TaskDraft.Saver) {
        mutableStateOf(TaskDraft.fromJson(DraftStore.cell(draftKey).value) ?: TaskDraft.from(t))
    }
    val onDraft = { next: TaskDraft ->
        draft = next
        DraftStore.cell(draftKey).value = next.toJson()
    }
    var snoozeAsk by rememberSaveable(t.id) { mutableStateOf(false) }
    // The Explain sheet only reads: it never writes a row, so opening it cannot lose an edit.
    var explainOpen by rememberSaveable(t.id) { mutableStateOf(false) }
    AppSheet(Icons.Rounded.TaskAlt, if (t.owner == "user") stringResource(R.string.tasks_your_list) else stringResource(R.string.tasks_agent_step), t.title, onDismiss,
        primary = when {
            editing -> stringResource(R.string.chat_save)
            done -> stringResource(R.string.tasks_reopen)
            else -> stringResource(R.string.tasks_mark_done)
        }, primaryEnabled = !editing || draft.canCommit, onPrimary = {
            if (editing) {
                // One commit: the whole row the sheet showed, including the exact instant it showed.
                DraftStore.cell(draftKey).value = ""
                actions.onSave(draft.applyTo(t))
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
                Icon(Icons.Rounded.Timer, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.tasks_start_focus, 25))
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
            // What the row itself proves, worded as sentences; no generated paragraph, no write.
            TextButton(onClick = { explainOpen = true }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Rounded.Info, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.tasks_explain))
            }
            Row(Modifier.fillMaxWidth()) {
                TextButton(onClick = { editing = !editing }, modifier = Modifier.weight(1f)) { Text(if (editing) stringResource(R.string.onb_not_now) else stringResource(R.string.tasks_edit)) }
                TextButton(onClick = { DraftStore.cell(draftKey).value = ""; onDelete() }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.routines_delete), color = cs.error) }
            }
        }) {
        if (editing) {
            TaskDraftFields(
                draft = draft,
                onChange = onDraft,
                others = others,
                taskId = t.id,
                titleTouched = titleTouched,
                onTitleTouched = { titleTouched = true },
            )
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
        // Read-only here: the reminder is configured in the draft while editing, never written by a chip on sight.
        if (t.owner == "user" && !editing) {
            Spacer(Modifier.height(8.dp))
            // What the saved row will actually do, from the stored values — not from an adjective.
            Text(
                ReminderContract.summary(t.reminder, t.reminderSound, t.reminderRepeatMin, t.reminderMaxTries, t.urgent, t.reminderRingMs),
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            )
            val live = state?.takeIf { ReminderEscalation.active(it) && it.nextAt != null }
            if (live != null) {
                val rule = ReminderEscalation.rule(t.reminder, t.reminderSound, t.reminderRepeatMin, t.reminderMaxTries, t.urgent, t.reminderRingMs)
                Text(stringResource(R.string.svc_reminder_try, live.tries.coerceAtLeast(1), rule.maxTries) + " · " +
                    stringResource(R.string.svc_reminder_next, WakeClock.label(live.nextAt!!)),
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
            if (t.reminder != ReminderEscalation.OFF) {
                // A5: hear exactly the saved reminder — sound, duration, tries, gap and the DND exception.
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                TextButton(
                    onClick = { scope.launch { withContext(Loads.io) { Reminders.preview(context, t) } } },
                    modifier = Modifier.heightIn(min = MinTarget),
                ) { Text(stringResource(R.string.voice_hear)) }
                Row(Modifier.fillMaxWidth()) {
                    // Snooze asks how long, through the app's one snooze sheet, instead of the hidden fixed hour (D8).
                    TextButton(onClick = { snoozeAsk = true }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.inbox_snooze)) }
                    TextButton(onClick = { actions.onReminder(t, ReminderEscalation.OFF, null) }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.tasks_reminder_stop)) }
                }
            }
        }
    }
    if (snoozeAsk) SnoozeSheet(
        title = t.title,
        onDismiss = { snoozeAsk = false },
        onPick = { minutes -> snoozeAsk = false; actions.onReminder(t, t.reminder, minutes.toLong()) },
    )
    if (explainOpen) TaskExplainSheet(t) { explainOpen = false }
}

/**
 * The fields both task sheets edit: title, notes, the exact date and time, the planning numbers, and the reminder
 * contract. One draft in, one draft out — there is no second place a value is read from or written to.
 */
@Composable
private fun TaskDraftFields(
    draft: TaskDraft,
    onChange: (TaskDraft) -> Unit,
    others: List<TaskRow>,
    taskId: Long,
    titleTouched: Boolean,
    onTitleTouched: () -> Unit,
    focusRequester: FocusRequester? = null,
    bigTitle: Boolean = false,
    /** Starts dictation and hands the final transcript to the sink; null hides the mic. */
    dictate: (((String) -> Unit) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    var adjustOpen by rememberSaveable { mutableStateOf(false) }
    val whenOpen = remember { mutableStateOf(false) }
    var pickingPrereq by rememberSaveable { mutableStateOf(false) }
    var prereqQuery by rememberSaveable { mutableStateOf("") }
    SheetField(draft.title, { onChange(draft.copy(title = it)); onTitleTouched() }, stringResource(R.string.tasks_what), stringResource(R.string.tasks_what_hint),
        singleLine = true, big = bigTitle, minLines = if (bigTitle) 2 else 1,
        modifier = if (focusRequester == null) Modifier else Modifier.focusRequester(focusRequester),
        isError = titleTouched && draft.title.isBlank(),
        supportingText = if (titleTouched && draft.title.isBlank()) stringResource(R.string.tasks_what_hint) else null)
    if (dictate != null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            IconButton(onClick = {
                dictate { spoken ->
                    val joined = (draft.title.trim() + " " + spoken.trim()).trim().take(2_000)
                    onChange(draft.copy(title = joined))
                    onTitleTouched()
                }
            }) {
                Icon(Icons.Rounded.Mic, stringResource(R.string.capture_dictate), Modifier.size(20.dp))
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    // A3: one date field, one control. Clearing it also turns the reminder off, because a reminder needs a time.
    WhenRow(draft.dueAt, { onChange(draft.copy(dueAt = it, reminder = if (it == null) ReminderEscalation.OFF else draft.reminder)) }, whenOpen)
    Spacer(Modifier.height(8.dp))
    // E3: one required decision per row; the reminder's own sheet holds the intensities and their extras.
    ReminderRow(draft.reminderConfig(), { onChange(draft.withReminder(it)) }, onOpenWhen = { whenOpen.value = true }, onOpenAdjust = { adjustOpen = true }, needsTime = draft.dueAt == null)
    Spacer(Modifier.height(8.dp))
    // Notes are optional, so they stay behind one row until this task has something to say.
    var notesOpen by rememberSaveable { mutableStateOf(draft.notes.isNotBlank()) }
    val notesFocus = remember { FocusRequester() }
    LaunchedEffect(notesOpen) { if (notesOpen) runCatching { notesFocus.requestFocus() } }
    if (notesOpen) {
        SheetField(draft.notes, { onChange(draft.copy(notes = it)) }, stringResource(R.string.tasks_notes), "", minLines = 2,
            modifier = Modifier.focusRequester(notesFocus))
    } else {
        ExpandableRow(stringResource(R.string.tasks_notes), "", expanded = false, icon = Icons.Rounded.Add) { notesOpen = true }
    }
    Spacer(Modifier.height(8.dp))
    // Planning numbers matter on some tasks, never on all: one row states them when set and hides them otherwise.
    var moreOpen by rememberSaveable {
        mutableStateOf(
            draft.estimateMin != null || draft.difficulty != null || draft.prereq.isNotBlank() ||
                draft.priority != "normal" || draft.scheduledAt != null || draft.repeat != com.past9.phoneaos.tasks.RepeatRule.None
        )
    }
    val estimateLabel = draft.estimateMin?.let { stringResource(R.string.ui_span_min, it) }
    val difficultyLabel = draft.difficulty?.let {
        when (it) {
            "easy" -> stringResource(R.string.tasks_easy)
            "hard" -> stringResource(R.string.tasks_hard)
            else -> stringResource(R.string.tasks_medium)
        }
    }
    val extras = listOfNotNull(
        draft.estimateMin?.let { stringResource(R.string.ui_span_min, it) },
        difficultyLabel,
        draft.prereq.takeIf { it.isNotBlank() },
        draft.priority.takeIf { it != "normal" }?.let { priorityLabel(it) },
        draft.scheduledAt?.let { stringResource(R.string.tasks_scheduled, dueLabel(it)) },
        draft.repeat.takeIf { it != com.past9.phoneaos.tasks.RepeatRule.None }?.let { repeatLabel(it) },
    )
    val firstTwo = if (extras.size >= 2) stringResource(R.string.tasks_more_summary, extras[0], extras[1]) else extras.firstOrNull().orEmpty()
    val moreSummary = (listOf(firstTwo) + extras.drop(2)).filter { it.isNotBlank() }.joinToString(" · ")
    ExpandableRow(stringResource(R.string.tasks_more_options), moreSummary, moreOpen, icon = Icons.Rounded.Tune) { moreOpen = !moreOpen }
    if (moreOpen) {
        Spacer(Modifier.height(16.dp))
        // Bounded: five minutes to eight hours, in five-minute steps. Never a number the engine cannot hold.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.tasks_estimate), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { onChange(draft.copy(estimateMin = estimateStep(draft.estimateMin, up = false))) }, modifier = Modifier.size(MinTarget)) {
                Icon(Icons.Rounded.Remove, contentDescription = stringResource(R.string.tasks_estimate_less), modifier = Modifier.size(20.dp))
            }
            Text(estimateLabel ?: "—", style = MaterialTheme.typography.titleMedium, modifier = Modifier.widthIn(min = 72.dp), textAlign = TextAlign.Center)
            IconButton(onClick = { onChange(draft.copy(estimateMin = estimateStep(draft.estimateMin, up = true))) }, modifier = Modifier.size(MinTarget)) {
                Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.tasks_estimate_more), modifier = Modifier.size(20.dp))
            }
        }
        Spacer(Modifier.height(16.dp))
        ChoiceChips(listOf(
            Triple("easy", stringResource(R.string.tasks_easy), null), Triple("medium", stringResource(R.string.tasks_medium), null),
            Triple("hard", stringResource(R.string.tasks_hard), null), Triple("none", stringResource(R.string.chat_field_none), Icons.Rounded.AllInclusive),
        ), draft.difficulty ?: "none", { onChange(draft.copy(difficulty = it.takeIf { d -> d != "none" })) }, label = stringResource(R.string.tasks_difficulty))
        Spacer(Modifier.height(16.dp))
        // An earlier step that must be done first, chosen from the open ones instead of typed from memory.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(draft.prereq.ifBlank { stringResource(R.string.tasks_prereq_none) }, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { pickingPrereq = !pickingPrereq }, modifier = Modifier.heightIn(min = MinTarget)) { Text(stringResource(R.string.tasks_prereq)) }
        }
        // The open steps, searched as he types; the list is bounded and holds titles the engine can match.
        if (pickingPrereq) {
            SheetField(prereqQuery, { prereqQuery = it }, stringResource(R.string.tasks_prereq), "", singleLine = true)
            if (draft.prereq.isNotBlank()) TextButton(onClick = { onChange(draft.copy(prereq = "")); pickingPrereq = false }, modifier = Modifier.heightIn(min = MinTarget)) {
                Text(stringResource(R.string.tasks_prereq_none))
            }
            val choices = prereqChoices(others, taskId, prereqQuery)
            if (choices.isEmpty()) {
                Text(stringResource(R.string.chat_field_none), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            choices.forEach { c ->
                TextButton(onClick = { onChange(draft.copy(prereq = c.title.trim())); pickingPrereq = false }, modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget)) {
                    Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        // How pressing it is, stated once and stored as a word the engine knows.
        ChoiceChips(
            listOf(
                Triple("high", stringResource(R.string.tasks_priority_high), null),
                Triple("normal", stringResource(R.string.tasks_priority_normal), null),
                Triple("low", stringResource(R.string.tasks_priority_low), null),
            ),
            draft.priority, { onChange(draft.copy(priority = it)) }, label = stringResource(R.string.tasks_priority),
        )
        Spacer(Modifier.height(16.dp))
        // When the person plans to work on it, separate from the deadline: an exact instant, never a preset word.
        var scheduleOpen by rememberSaveable { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                draft.scheduledAt?.let { stringResource(R.string.tasks_scheduled, dueLabel(it)) } ?: stringResource(R.string.tasks_schedule_none),
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
            )
            if (draft.scheduledAt != null) TextButton(onClick = { onChange(draft.copy(scheduledAt = null)) }, modifier = Modifier.heightIn(min = MinTarget)) {
                Text(stringResource(R.string.tasks_schedule_clear))
            }
            TextButton(onClick = { scheduleOpen = true }, modifier = Modifier.heightIn(min = MinTarget)) { Text(stringResource(R.string.tasks_schedule)) }
        }
        if (scheduleOpen) DateTimeSheet(
            title = stringResource(R.string.tasks_schedule),
            initial = draft.scheduledAt ?: draft.dueAt,
            onDismiss = { scheduleOpen = false },
            onPick = { onChange(draft.copy(scheduledAt = it)); scheduleOpen = false },
        )
        // Repeat is hidden while a computer is linked: the desktop protocol cannot carry it yet (D31).
        val linked = com.past9.phoneaos.remote.RemoteHub.session.collectAsStateWithLifecycle().value != null
        if (!linked) {
            Spacer(Modifier.height(16.dp))
            RepeatField(draft, onChange)
        }
    }
    if (adjustOpen) ReminderAdjustSheet(draft.reminderConfig(), { onChange(draft.withReminder(it)) }) { adjustOpen = false }
}

/** One optional section behind one row: a single button, with "show more/less" as its state, never a bare link. */
@Composable
private fun ExpandableRow(label: String, value: String, expanded: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val state = stringResource(if (expanded) R.string.ui_show_less else R.string.ui_show_more)
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).semantics { role = Role.Button; stateDescription = state },
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (expanded) Icons.Rounded.ExpandLess else icon, null, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                if (value.isNotBlank()) Text(value, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            if (expanded) Icon(Icons.Rounded.ExpandLess, null, tint = cs.onSurfaceVariant)
        }
    }
}


/** The Adjust sheet lives with the reminder row (ui/ReminderSheet.kt), so a routine gets the same one. */

/** The priority in the user's words; the editor's chips and the collapsed summary read the same labels. */
@Composable
private fun priorityLabel(priority: String): String = when (priority) {
    "high" -> stringResource(R.string.tasks_priority_high)
    "low" -> stringResource(R.string.tasks_priority_low)
    else -> stringResource(R.string.tasks_priority_normal)
}

/** The repeat rule as five chips plus the number the chosen form needs; a date is what makes any of them repeat. */
@Composable
private fun RepeatField(draft: TaskDraft, onChange: (TaskDraft) -> Unit) {
    val rule = draft.repeat
    val kind = when (rule) {
        com.past9.phoneaos.tasks.RepeatRule.None -> "none"
        com.past9.phoneaos.tasks.RepeatRule.Daily -> "daily"
        com.past9.phoneaos.tasks.RepeatRule.Weekdays -> "weekdays"
        is com.past9.phoneaos.tasks.RepeatRule.Every -> "every"
        is com.past9.phoneaos.tasks.RepeatRule.Monthly -> "monthly"
    }
    ChoiceChips(
        listOf(
            Triple("none", stringResource(R.string.tasks_repeat_none), null),
            Triple("daily", stringResource(R.string.tasks_repeat_daily), null),
            Triple("every", stringResource(R.string.tasks_repeat_every_label), null),
            Triple("monthly", stringResource(R.string.tasks_repeat_monthly_label), null),
            Triple("weekdays", stringResource(R.string.tasks_repeat_weekdays), null),
        ),
        kind,
        { picked ->
            onChange(draft.copy(repeatRule = when (picked) {
                "daily" -> "daily"
                "weekdays" -> "weekdays"
                // The number already chosen survives a trip through another chip.
                "every" -> "every:" + ((rule as? com.past9.phoneaos.tasks.RepeatRule.Every)?.days ?: 2)
                "monthly" -> "monthly:" + ((rule as? com.past9.phoneaos.tasks.RepeatRule.Monthly)?.day ?: defaultMonthDay(draft))
                else -> "none"
            }))
        },
        label = stringResource(R.string.tasks_repeat),
    )
    if (rule is com.past9.phoneaos.tasks.RepeatRule.Every) {
        Spacer(Modifier.height(12.dp))
        NumberStepper(stringResource(R.string.tasks_repeat_every_label), rule.days, 1, 365) { onChange(draft.copy(repeatRule = "every:$it")) }
    }
    if (rule is com.past9.phoneaos.tasks.RepeatRule.Monthly) {
        Spacer(Modifier.height(12.dp))
        NumberStepper(stringResource(R.string.tasks_repeat_monthly_label), rule.day, 1, 31) { onChange(draft.copy(repeatRule = "monthly:$it")) }
    }
    if (rule != com.past9.phoneaos.tasks.RepeatRule.None && draft.dueAt == null) {
        Text(stringResource(R.string.tasks_repeat_needs_date), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
    }
}

/** The day the monthly form starts from: the date already chosen, so "day 25" matches a task due on the 25th. */
private fun defaultMonthDay(draft: TaskDraft): Int =
    draft.dueAt?.let { java.time.LocalDate.ofInstant(java.time.Instant.ofEpochMilli(it), java.time.ZoneId.systemDefault()).dayOfMonth } ?: 1

/** One bounded whole number with a minus and a plus: the only way the engine's limits are ever reached. */
@Composable
private fun NumberStepper(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        IconButton(onClick = { onChange((value - 1).coerceAtLeast(min)) }, modifier = Modifier.size(MinTarget)) {
            Icon(Icons.Rounded.Remove, contentDescription = stringResource(R.string.tasks_estimate_less), modifier = Modifier.size(20.dp))
        }
        Text("$value", style = MaterialTheme.typography.titleMedium, modifier = Modifier.widthIn(min = 56.dp), textAlign = TextAlign.Center)
        IconButton(onClick = { onChange((value + 1).coerceAtMost(max)) }, modifier = Modifier.size(MinTarget)) {
            Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.tasks_estimate_more), modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun AddTaskSheet(
    onDismiss: () -> Unit,
    onAsk: (String) -> Unit,
    initial: TaskDraft = TaskDraft(),
    onDictate: (((String) -> Unit) -> Unit)? = null,
    onAdd: (TaskRow) -> Unit,
) {
    // A new task starts with no reminder: one only exists once the person sets a time and asks for it.
    // A sheet closed by accident reopens on what was typed; a capture hands its own words in.
    val key = "task-draft:new"
    var draft by rememberSaveable(stateSaver = TaskDraft.Saver) {
        mutableStateOf(
            initial.takeIf { it.title.isNotBlank() || it.dueAt != null }
                ?: TaskDraft.fromJson(DraftStore.cell(key).value)
                ?: initial
        )
    }
    val onDraft = { next: TaskDraft ->
        draft = next
        DraftStore.cell(key).value = next.toJson()
    }
    // The hint under the field is the reason the primary is off, but only once the person has tried to write.
    var touched by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AppSheet(Icons.Rounded.TaskAlt, stringResource(R.string.tasks_your_list), stringResource(R.string.tasks_new_todo), onDismiss,
        primary = if (draft.dueAt == null) stringResource(R.string.tasks_add_to_list) else stringResource(R.string.tasks_add_for, dueLabel(draft.dueAt!!)),
        primaryEnabled = draft.canCommit,
        onPrimary = { DraftStore.cell(key).value = ""; onAdd(draft.toNewRow()) },
        shape = MaterialShapes.Cookie7Sided,
        secondary = {
            TextButton(onClick = { onAsk("Please take care of this for me: ${draft.title.trim()}") }, enabled = draft.title.isNotBlank(), modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.tasks_agent_instead))
            }
        }) {
        TaskDraftFields(
            draft = draft,
            onChange = onDraft,
            others = emptyList(),
            taskId = 0,
            titleTouched = touched,
            onTitleTouched = { touched = true },
            focusRequester = focus,
            bigTitle = true,
            dictate = onDictate,
        )
    }
}
