package com.past9.phoneaos.ui.screens

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.past9.phoneaos.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.AgentAvatar
import com.past9.phoneaos.ui.HelperCard
import com.past9.phoneaos.ui.HelperSheet
import com.past9.phoneaos.ui.HelperView
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.StatusPill
import com.past9.phoneaos.ui.theme.Eyebrow
import com.past9.phoneaos.ui.theme.LocalExtra

data class ProfileActions(
    val onBack: () -> Unit = {},
    val onChat: () -> Unit = {},
    val onMemory: () -> Unit = {},
    /** Open one memory page from About, by id (the page/{id} route). */
    val onOpenMemory: (Long) -> Unit = {},
    val onRoutines: () -> Unit = {},
    val onStyle: () -> Unit = {},
    /** Every goal and its steps (the Tasks screen). */
    val onGoals: () -> Unit = {},
    /** Open one of the computer's project chats. */
    val onProjectChat: (chat: String, name: String) -> Unit = { _, _ -> },
    /** Start the main chat fresh, then show it. */
    val onNewMainChat: () -> Unit = {},
)

/** How many goals the profile shows before "See all". */
const val PROFILE_GOALS_MAX = 3

/** The stats range: current goals/routines, and steps/memories inside this window. */
enum class ProfileRange(val days: Long) {
    DAY(1), WEEK(7), MONTH(30), ALL(0);

    /** The start of the window in epoch millis; 0 means all time. */
    fun from(now: Long = System.currentTimeMillis()): Long = if (days <= 0) 0L else now - days * 86_400_000L
}

/** The four numbers, derived once per state: goals/routines are current, steps/memories use their last update. */
data class ProfileStats(val goals: Int, val steps: Int, val memories: Int, val routines: Int)

fun profileStats(goals: List<GoalRow>, tasks: List<TaskRow>, routines: List<com.past9.phoneaos.data.TriggerRow>, memories: Int, from: Long): ProfileStats =
    ProfileStats(
        goals = goals.count { it.status == "open" },
        steps = tasks.count { it.owner == "agent" && it.status == "done" && (from <= 0L || it.updatedAt >= from) },
        memories = memories,
        routines = routines.count { it.enabled },
    )

/** The goals the profile shows: the open ones, blocked first, at most [max]. The rest are behind "See all". */
fun profileGoals(goals: List<GoalRow>, tasks: List<TaskRow>, max: Int = PROFILE_GOALS_MAX): List<GoalRow> =
    goals.filter { it.status == "open" }.sortedByDescending { g -> tasks.any { it.goalId == g.id && it.status == "blocked" } }.take(max)

/** How many memories About shows before "All". */
const val PROFILE_MEMORIES_MAX = 6

/**
 * The agent's profile: what it is doing right now, what it thinks about you, and every goal it
 * is working on with the steps under each, blocked ones first.
 */
@Composable
fun ProfileScreen(home: HomeState, memories: List<MemoryRow>, actions: ProfileActions, projects: ProfileProjects = rememberProfileProjects(),
                  memoryTotal: Int = memories.size, memoryInRange: Int? = null, range: ProfileRange = ProfileRange.MONTH, onRange: (ProfileRange) -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    val openGoals = home.goals.filter { it.status == "open" }
        .sortedByDescending { g -> home.tasks.any { it.goalId == g.id && it.status == "blocked" } }
    val shownGoals = profileGoals(home.goals, home.tasks)
    val achieved = home.goals.count { it.status == "achieved" }
    val helpers = remember(home.items) { HelperView.from(home.items) }
    // ONE rule for the header and the list under it (9 Nov 2026: the header said "12 working for you right now" over
    // ghosts that had died days before). HelperLive counts only rows that are really at work, and returns the same
    // rows the list draws, so the number can never disagree with what he sees.
    val running = remember(helpers) { com.past9.phoneaos.ui.HelperLive.running(helpers, home.now) }
    var openHelper by remember { mutableStateOf<Long?>(null) }
    val stop = LocalStopHelper.current
    val dismiss = LocalDismissHelper.current
    helpers.firstOrNull { it.id == openHelper }?.let { h -> HelperSheet(h, stop, onDismiss = { openHelper = null }, now = home.now) }
    // Pinned pages first, then the newest: the six the agent leans on most.
    val about = (memories.filter { it.pinned } + memories.filter { !it.pinned }.sortedByDescending { it.updatedAt }).distinctBy { it.id }.take(PROFILE_MEMORIES_MAX)
    val stats = profileStats(home.goals, home.tasks, home.routines, memoryInRange ?: memoryTotal, range.from(home.now))
    val rangeLabel = when (range) {
        ProfileRange.DAY -> stringResource(R.string.profile_range_day)
        ProfileRange.WEEK -> stringResource(R.string.profile_range_week)
        ProfileRange.MONTH -> stringResource(R.string.profile_range_month)
        ProfileRange.ALL -> stringResource(R.string.profile_range_all)
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = com.past9.phoneaos.ui.sidePad(0.dp), end = com.past9.phoneaos.ui.sidePad(0.dp), bottom = 48.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Box(Modifier.fillMaxWidth().background(cs.primaryContainer, MaterialTheme.shapes.extraLarge.copy(topStart = androidx.compose.foundation.shape.CornerSize(0.dp), topEnd = androidx.compose.foundation.shape.CornerSize(0.dp)))) {
                Column(Modifier.fillMaxWidth().statusBarsPadding().padding(bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                        IconButton(onClick = actions.onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.profile_back), tint = cs.onPrimaryContainer) }
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = actions.onStyle) { Icon(Icons.Rounded.Palette, stringResource(R.string.profile_change_look), tint = cs.onPrimaryContainer) }
                    }
                    AgentAvatar(working = home.status.working, needsYou = home.items.any { it.kind == "question" && !org.json.JSONObject(it.meta).has("answer") }, size = 128.dp)
                    Spacer(Modifier.height(16.dp))
                    Text(if (home.agentName == "Your agent") stringResource(R.string.profile_your_agent) else home.agentName, style = MaterialTheme.typography.headlineMedium, color = cs.onPrimaryContainer)
                    Spacer(Modifier.height(4.dp))
                    Text(nowLine(home), style = MaterialTheme.typography.bodyLarge, color = cs.onPrimaryContainer, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 32.dp))
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Stat("${stats.goals}", pluralStringResource(R.plurals.profile_stat_goals, stats.goals), Modifier.clickable { actions.onGoals() })
                        Stat("${stats.steps}", pluralStringResource(R.plurals.profile_stat_steps, stats.steps), Modifier.clickable { actions.onGoals() })
                        Stat("${stats.memories}", pluralStringResource(R.plurals.profile_stat_memories, stats.memories), Modifier.clickable { actions.onMemory() })
                        Stat("${stats.routines}", pluralStringResource(R.plurals.profile_stat_routines, stats.routines), Modifier.clickable { actions.onRoutines() })
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        if (range == ProfileRange.ALL) stringResource(R.string.profile_stats_all) else stringResource(R.string.profile_stats_range, rangeLabel),
                        style = MaterialTheme.typography.bodySmall, color = cs.onPrimaryContainer, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(ProfileRange.DAY, ProfileRange.WEEK, ProfileRange.MONTH, ProfileRange.ALL).forEach { r ->
                            com.past9.phoneaos.ui.AppFilterChip(selected = range == r, onClick = { onRange(r) }, shape = androidx.compose.foundation.shape.RoundedCornerShape(50), modifier = Modifier.heightIn(min = 48.dp),
                                label = {
                                    Text(when (r) {
                                        ProfileRange.DAY -> stringResource(R.string.profile_range_1d)
                                        ProfileRange.WEEK -> stringResource(R.string.profile_range_7d)
                                        ProfileRange.MONTH -> stringResource(R.string.profile_range_30d)
                                        ProfileRange.ALL -> stringResource(R.string.profile_range_all_short)
                                    }, style = MaterialTheme.typography.labelLarge)
                                })
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Button(onClick = actions.onChat, shapes = ButtonDefaults.shapes(), colors = ButtonDefaults.buttonColors(containerColor = cs.onPrimaryContainer, contentColor = cs.primaryContainer)) {
                        Text(if (home.agentName == "Your agent") stringResource(R.string.profile_talk_to_your_agent) else stringResource(R.string.profile_talk_to, home.agentName))
                        Spacer(Modifier.width(8.dp)); Icon(Icons.AutoMirrored.Rounded.ArrowForward, null)
                    }
                }
            }
        }
        item {
            SectionHeader(stringResource(R.string.profile_helpers), if (running.isEmpty()) stringResource(R.string.profile_helpers_none) else stringResource(R.string.profile_helpers_running, running.size),
                Modifier.padding(horizontal = 20.dp))
        }
        items(running, key = { "h${it.id}" }) { h ->
            // A visible action replaces the swipe-away: stopping a running helper throws away its work, so it asks first.
            var confirmStop by remember(h.id) { mutableStateOf(false) }
            Column(Modifier.padding(horizontal = 16.dp).animateItem()) {
                HelperCard(h, onClick = { openHelper = h.id }, now = home.now)
                if (dismiss != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { confirmStop = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.camera_dismiss), color = cs.error)
                    }
                }
            }
            if (confirmStop && dismiss != null) com.past9.phoneaos.ui.ConfirmSheet(Icons.Rounded.Stop, stringResource(R.string.ui_helper_eyebrow),
                stringResource(R.string.profile_helper_stop_confirm_title, h.label), stringResource(R.string.profile_helper_stop_confirm_line),
                confirm = stringResource(R.string.chat_stop), onConfirm = { confirmStop = false; dismiss(h.id) }, onDismiss = { confirmStop = false }, destructive = true)
        }
        item { ProjectsSection(projects, actions, home.now) }
        item {
            val aboutLine = if (memoryTotal > about.size) stringResource(R.string.profile_about_of, about.size, memoryTotal) else stringResource(R.string.profile_about_sub)
            SectionHeader(stringResource(R.string.profile_about), aboutLine, Modifier.padding(horizontal = 20.dp)) { TextButton(onClick = actions.onMemory) { Text(stringResource(R.string.profile_all)) } }
        }
        item {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Column(Modifier.padding(vertical = 8.dp)) {
                    if (about.isEmpty()) Text(stringResource(R.string.profile_about_empty), Modifier.padding(18.dp), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                    about.forEach { m ->
                        Surface(onClick = { actions.onOpenMemory(m.id) }, color = androidx.compose.ui.graphics.Color.Transparent, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
                                Icon(if (m.pinned) Icons.Rounded.PushPin else Icons.Rounded.Psychology, null, Modifier.size(18.dp).padding(top = 2.dp), tint = cs.primary)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(m.title, style = MaterialTheme.typography.titleSmall)
                                    Text(summaryOf(m.body), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                Icon(com.past9.phoneaos.ui.ChevronEnd, null, tint = cs.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        item {
            val goalsLine = when {
                openGoals.isEmpty() -> if (achieved > 0) stringResource(R.string.profile_goals_none_achieved, achieved) else stringResource(R.string.profile_goals_none)
                openGoals.size > shownGoals.size -> stringResource(R.string.profile_goals_shown, shownGoals.size, openGoals.size)
                achieved > 0 -> stringResource(R.string.profile_goals_open_achieved, openGoals.size, achieved)
                else -> stringResource(R.string.profile_goals_open, openGoals.size)
            }
            SectionHeader(stringResource(R.string.profile_goals), goalsLine, Modifier.padding(horizontal = 20.dp, vertical = 2.dp)) {
                if (openGoals.size > shownGoals.size) TextButton(onClick = actions.onGoals, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.profile_goals_see_all)) }
            }
        }
        if (openGoals.isEmpty()) item {
            Text(stringResource(R.string.profile_goals_empty), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        }
        items(shownGoals, key = { it.id }) { g -> GoalDetail(g, home.tasks.filter { it.goalId == g.id }) }
    }
}

@Composable
private fun Stat(value: String, label: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = cs.surface.copy(alpha = 0.55f), modifier = modifier.heightIn(min = 48.dp)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
            Text(label, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun GoalDetail(g: GoalRow, tasks: List<TaskRow>) {
    val cs = MaterialTheme.colorScheme
    val done = tasks.count { it.status == "done" }
    val blocked = tasks.filter { it.status == "blocked" }
    val p = if (tasks.isEmpty()) 0f else done / tasks.size.toFloat()
    Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(vertical = 16.dp)) {
            Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (blocked.isNotEmpty()) stringResource(R.string.profile_goal_blocked, done, tasks.size) else stringResource(R.string.profile_goal_done, done, tasks.size), style = Eyebrow, color = if (blocked.isNotEmpty()) cs.tertiary else cs.primary)
                    Text(g.title, style = MaterialTheme.typography.titleLarge)
                    if (g.why.isNotBlank()) Text(g.why, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                }
                Box(contentAlignment = Alignment.Center) {
                    CircularWavyProgressIndicator(progress = { p }, modifier = Modifier.size(52.dp))
                    Text("${(p * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                }
            }
            blocked.forEach { b ->
                Surface(shape = MaterialTheme.shapes.large, color = cs.tertiaryContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        Text(stringResource(R.string.profile_stuck_on, b.title.uppercase()), style = Eyebrow, color = cs.onTertiaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(b.blocker.ifBlank { stringResource(R.string.profile_waiting) }, style = MaterialTheme.typography.bodyMedium, color = cs.onTertiaryContainer)
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            tasks.sortedBy { when (it.status) { "doing" -> 0; "blocked" -> 1; "todo" -> 2; else -> 3 } }.forEach { t -> StepLine(t) }
        }
    }
}

@Composable
private fun StepLine(t: TaskRow) {
    val cs = MaterialTheme.colorScheme
    val extra = LocalExtra.current
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        when (t.status) {
            "done" -> Icon(Icons.Rounded.CheckCircle, stringResource(R.string.profile_done), Modifier.size(22.dp), tint = extra.success)
            "doing" -> LoadingIndicator(Modifier.size(24.dp))
            "blocked" -> Icon(Icons.Rounded.PauseCircle, stringResource(R.string.profile_blocked), Modifier.size(22.dp), tint = cs.tertiary)
            else -> Box(Modifier.size(20.dp).clip(CircleShape).background(cs.outlineVariant))
        }
        Spacer(Modifier.width(14.dp))
        Text(t.title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
            textDecoration = if (t.status == "done") TextDecoration.LineThrough else null, color = if (t.status == "done") cs.onSurfaceVariant else cs.onSurface)
        if (t.owner == "user") StatusPill(stringResource(R.string.profile_you), cs.primaryContainer, cs.onPrimaryContainer)
    }
}
