package com.past9.phoneaos.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.plan.Block
import com.past9.phoneaos.triggers.Routines
import com.past9.phoneaos.ui.AgentAvatar
import com.past9.phoneaos.ui.AppNotice
import com.past9.phoneaos.ui.DrawerMenuButton
import com.past9.phoneaos.ui.Lateness
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.StatusPill
import com.past9.phoneaos.ui.SubField
import com.past9.phoneaos.ui.lateness
import com.past9.phoneaos.ui.subFields
import com.past9.phoneaos.ui.theme.Eyebrow
import com.past9.phoneaos.ui.theme.LocalExtra
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.past9.phoneaos.R

data class HomeState(
    val agentName: String = "Your agent",
    val userName: String = "",
    val status: AgentStatus = AgentStatus(),
    val items: List<ChatItem> = emptyList(),
    val goals: List<GoalRow> = emptyList(),
    val tasks: List<TaskRow> = emptyList(),
    val routines: List<TriggerRow> = emptyList(),
    val notifications24h: Int = 0,
    val notifApps: Int = 0,
    val browserLive: Boolean = false,
    val now: Long = System.currentTimeMillis(),
    /** Live cards the user put on Home. */
    val cards: List<com.past9.phoneaos.cards.Card> = emptyList(),
    /** Mini-apps from the linked computer (pinned ones show as a row, in the sidebar's order). */
    val miniApps: List<com.past9.phoneaos.miniapps.MiniAppInfo> = emptyList(),
    /** People (the personal CRM, issue #13), opened for the row on Home. */
    val people: List<com.past9.phoneaos.people.Person> = emptyList(),
    /** New inbox items waiting for a look: one of the needs block's sources. Empty until the inbox arrives. */
    val inbox: List<com.past9.phoneaos.data.InboxItemRow> = emptyList(),
    /** The next commitment on the calendar, with the mark before it; null until the calendar knows one. */
    val nextCommitment: CommitmentCard? = null,
    /** Today's applied plan; when it has blocks the commitment slot shows the timeline instead. */
    val timeline: List<com.past9.phoneaos.plan.Block> = emptyList(),
)

/**
 * One commitment as Home shows it: what it is, when it begins, how long is left and which mark comes next
 * ([nextMarkLabel] is already in the reader's language, or empty before the marks exist).
 */
data class CommitmentCard(val title: String, val begin: Long, val nextMarkLabel: String, val minutesLeft: Int)

data class HomeActions(
    val onMiniApp: (String) -> Unit = {},
    val onMiniApps: () -> Unit = {},
    val onProfile: () -> Unit = {},
    val onChat: () -> Unit = {},
    val onAnswer: (Long, String) -> Unit = { _, _ -> },
    val onToggleTask: (TaskRow) -> Unit = {},
    val onTasks: () -> Unit = {},
    val onGoal: (GoalRow) -> Unit = {},
    val onRoutines: () -> Unit = {},
    val onSettings: () -> Unit = {},
    val onBrowser: () -> Unit = {},
    val onNotifications: () -> Unit = {},
    val onPeople: () -> Unit = {},
    val onPerson: (com.past9.phoneaos.people.Person) -> Unit = {},
    /** Live voice call with the agent; null when live calls are off. */
    val onCall: (() -> Unit)? = null,
    val onCard: (com.past9.phoneaos.cards.Card) -> Unit = {},
    /** Open what a Needs you card or a to-do is about (the chat at that card, a project chat, that task). */
    val onNeed: (NeedTarget) -> Unit = {},
    /** What he cleared and snoozed on Home, kept on the phone; null keeps it for this screen only. */
    val needs: NeedStore? = null,
    /** The whole inbox, from the needs block's one row or its "all". */
    val onInbox: () -> Unit = {},
    /** The next commitment card. */
    val onNextCommitment: () -> Unit = {},
    /** "Plan my day", the commitment block's empty state (the planner fills it in). */
    val onPlanMyDay: () -> Unit = {},
    val onFocus: () -> Unit = {},
)

/** What the agent is doing right now, in one human line. */
@Composable
fun nowLine(s: HomeState): String {
    val pending = s.items.count { it.kind == "question" && !JSONObject(it.meta).has("answer") }
    return when {
        pending > 0 -> pluralStringResource(R.plurals.home_now_waiting, pending, pending)
        s.status.working -> if (s.status.helpers > 0) pluralStringResource(R.plurals.home_now_working_helpers, s.status.helpers, s.status.label, s.status.helpers) else s.status.label + "…"
        s.status.helpers > 0 -> pluralStringResource(R.plurals.home_now_helpers, s.status.helpers, s.status.helpers)
        else -> stringResource(R.string.home_now_free)
    }
}

private fun dayKey(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

@Composable
fun HomeScreen(s: HomeState, actions: HomeActions, bottomPadding: Dp = 120.dp,
               /** Cards already found gone (card key to what to say), for previews; a tap fills this in. */
               startGone: Map<String, String> = emptyMap(), startSheet: String? = null) {
    val cs = MaterialTheme.colorScheme
    val today = dayKey(s.now)
    val pending = s.items.filter { it.kind == "question" && !JSONObject(it.meta).has("answer") }
    // Needs you and the to-dos come from the live rows every time: an answered card or a ticked task is simply not
    // here any more. What he cleared or snoozed is filtered out by card.
    val store = actions.needs ?: remember { NeedStore() }
    val hidden by store.hidden.collectAsState()
    val needs = Needs.visible(Needs.needs(s.items, s.tasks, s.inbox), hidden, s.now).take(5)
    val todoNeeds = Needs.visible(Needs.todos(s.tasks), hidden, s.now)
    val myTodos = todoNeeds.mapNotNull { n -> s.tasks.firstOrNull { it.id == n.taskId } }
    LaunchedEffect(s.items, s.tasks, s.inbox) { store.prune(s.items, s.tasks, s.now, s.inbox) }
    var gone by remember { mutableStateOf(startGone) }
    var sheetFor by remember { mutableStateOf(startSheet) }
    val open: (Need) -> Unit = { n ->
        when (val t = Needs.target(n, s.items, s.tasks, s.inbox)) { is NeedTarget.Gone -> gone = gone + (n.key to t.line); else -> actions.onNeed(t) }
    }
    fun clear(n: Need) { store.dismiss(n); gone = gone - n.key }
    // What a swipe means, per kind: a to-do is done (with the bar's undo), a block is acknowledged, a card is dismissed.
    val swipeUndo = stringResource(R.string.ui_undo)
    val swipeGotIt = stringResource(R.string.home_need_got_it)
    fun swipeAway(n: Need) {
        when (n.key.firstOrNull()) {
            't' -> s.tasks.firstOrNull { it.id == n.taskId }?.let(actions.onToggleTask)
            'b' -> { store.dismiss(n); AppNotice.say(swipeGotIt) }
            else -> {
                store.dismiss(n)
                AppNotice.say(n.title, swipeUndo) { store.restore(n.key) }
            }
        }
    }
    val openGoals = s.goals.filter { it.status == "open" }
    val latest = s.items.lastOrNull { it.kind == "agent" || it.kind == "voice" }
    // Four blocks, in this order: what needs you, the next commitment, three to-dos, the last answer. The greeting,
    // the agent's line and your pinned live cards are the header above them.
    // A phone shows them in one column; a landscape tablet side by side.
    val primary: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
        item {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM")).uppercase(), style = Eyebrow, color = cs.primary)
                    Text(greeting(s.userName), style = MaterialTheme.typography.headlineMedium)
                }
                DrawerMenuButton(tint = cs.onSurfaceVariant)
                IconButton(onClick = actions.onSettings) { Icon(Icons.Rounded.Settings, stringResource(R.string.home_settings), tint = cs.onSurfaceVariant) }
            }
        }
        // The agent, right now. Tap for its profile.
        item {
            Surface(onClick = actions.onProfile, shape = MaterialTheme.shapes.extraLarge, color = cs.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AgentAvatar(working = s.status.working, needsYou = pending.isNotEmpty(), size = 76.dp)
                        Spacer(Modifier.width(18.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.home_right_now), style = Eyebrow, color = cs.onPrimaryContainer.copy(alpha = 0.75f))
                            Text(if (s.agentName == "Your agent") stringResource(R.string.home_your_agent) else s.agentName, style = MaterialTheme.typography.titleLarge, color = cs.onPrimaryContainer)
                            AnimatedContent(nowLine(s), transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) }, label = "now") {
                                Text(it, style = MaterialTheme.typography.bodyMedium, color = cs.onPrimaryContainer)
                            }
                        }
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, stringResource(R.string.home_open_profile), tint = cs.onPrimaryContainer)
                    }
                    val focus = openGoals.firstOrNull { g -> s.tasks.any { it.goalId == g.id && it.status == "doing" } } ?: openGoals.firstOrNull()
                    if (focus != null) {
                        val gt = s.tasks.filter { it.goalId == focus.id }; val done = gt.count { it.status == "done" }
                        Spacer(Modifier.height(16.dp))
                        Text(stringResource(R.string.home_working_on), style = Eyebrow, color = cs.onPrimaryContainer.copy(alpha = 0.75f))
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(focus.title, style = MaterialTheme.typography.titleMedium, color = cs.onPrimaryContainer, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("$done/${gt.size}", style = MaterialTheme.typography.labelLarge, color = cs.onPrimaryContainer)
                        }
                        Spacer(Modifier.height(8.dp))
                        LinearWavyProgressIndicator(progress = { if (gt.isEmpty()) 0f else done / gt.size.toFloat() }, modifier = Modifier.fillMaxWidth(), color = cs.onPrimaryContainer, trackColor = cs.onPrimaryContainer.copy(alpha = 0.2f))
                    }
                    // The running list's lines (all projects, the app's one fold): remote/RunningListUi.kt.
                    com.past9.phoneaos.remote.HomeRunning(Modifier.padding(top = 14.dp))
                    if (actions.onCall != null) {
                        Spacer(Modifier.height(14.dp))
                        Button(onClick = actions.onCall, shapes = ButtonDefaults.shapes(), colors = ButtonDefaults.buttonColors(containerColor = cs.onPrimaryContainer, contentColor = cs.primaryContainer)) {
                            Icon(Icons.Rounded.Call, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(s.agentName.takeIf { it != "Your agent" }?.let { stringResource(R.string.home_call_agent, it) } ?: stringResource(R.string.home_call_your_agent))
                        }
                    }
                    if (s.browserLive) {
                        Spacer(Modifier.height(14.dp))
                        FilledTonalButton(onClick = actions.onBrowser, shapes = ButtonDefaults.shapes()) { Icon(Icons.Rounded.Language, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.home_watch_browse)) }
                    }
                }
            }
        }
        // Your pinned live cards stay part of the header, above the four blocks.
        if (s.cards.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.home_cards), stringResource(R.string.home_cards_sub), Modifier.padding(start = 4.dp, top = 6.dp)) }
            item { com.past9.phoneaos.ui.CardTiles(s.cards, actions.onCard, s.now) }
        }
        if (needs.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.home_needs_you), stringResource(R.string.home_needs_you_hint), Modifier.padding(start = 4.dp, top = 6.dp)) }
            items(needs, key = { it.key }) { n ->
                val goneLine = gone[n.key]
                if (goneLine != null) GoneNeedCard(n.title, goneLine) { clear(n) }
                else NeedSwipe(
                    n.title,
                    actionLabel = if (n.key.startsWith("q")) stringResource(R.string.camera_dismiss) else stringResource(R.string.home_need_got_it),
                    icon = if (n.key.startsWith("q")) Icons.Rounded.Close else Icons.Rounded.TaskAlt,
                    onSwiped = { swipeAway(n) },
                ) {
                    Box(Modifier.fillMaxWidth().combinedClickable(onClick = { open(n) }, onLongClick = { sheetFor = n.key }, onLongClickLabel = stringResource(R.string.home_more_label), onClickLabel = stringResource(R.string.ui_open))) {
                        val task = s.tasks.firstOrNull { it.id == n.taskId }
                        val q = s.items.firstOrNull { it.id == n.itemId }
                        if (task != null) BlockedNeedCard(task) { sheetFor = n.key }
                        else if (q != null) NeedsYouCard(q, actions.copy(onChat = { open(n) }))
                    }
                }
            }
        } else item(key = "needs-none") { NothingNeedsYou(Modifier.padding(top = 2.dp)) }
        if (s.timeline.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.tasks_today), stringResource(R.string.home_timeline_sub), Modifier.padding(start = 4.dp, top = 6.dp)) }
            item(key = "timeline") { TimelineBlock(s.timeline, actions.onPlanMyDay) }
        } else {
            // The next commitment, fed by the calendar (Phase IV); until then the block offers the planner.
            item { SectionHeader(stringResource(R.string.home_next_commitment), stringResource(R.string.home_next_commitment_sub), Modifier.padding(start = 4.dp, top = 6.dp)) }
            item(key = "commitment") { CommitmentBlock(s.nextCommitment, actions.onNextCommitment, actions.onPlanMyDay) }
        }
    }
    val secondary: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
        item { SectionHeader(stringResource(R.string.home_todos), if (myTodos.isEmpty()) stringResource(R.string.home_todos_empty) else pluralStringResource(R.plurals.home_todos_open, myTodos.size, myTodos.size), Modifier.padding(start = 4.dp, top = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = actions.onFocus) { Text(stringResource(R.string.focus_title)) }
                TextButton(onClick = actions.onTasks) { Text(stringResource(R.string.home_all)) }
            }
        } }
        item {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(vertical = 6.dp)) {
                    if (myTodos.isEmpty()) Text(stringResource(R.string.home_todos_hint), Modifier.padding(18.dp), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                    myTodos.take(3).forEach { t ->
                        val n = todoNeeds.first { it.taskId == t.id }
                        androidx.compose.runtime.key(n.key) {
                            val goneLine = gone[n.key]
                            if (goneLine != null) GoneNeedCard(n.title, goneLine) { clear(n) }
                            else NeedSwipe(
                                n.title,
                                actionLabel = stringResource(R.string.tasks_done),
                                icon = Icons.Rounded.TaskAlt,
                                onSwiped = { swipeAway(n) },
                            ) {
                                Surface(color = cs.surfaceContainerLow) { TodoLine(t, today, actions.onToggleTask, onOpen = { open(n) }, onMore = { sheetFor = n.key }, emphasizeToday = false) }
                            }
                        }
                    }
                    if (myTodos.size > 3) TextButton(onClick = actions.onTasks, modifier = Modifier.padding(start = 8.dp)) { Text(stringResource(R.string.home_more, myTodos.size - 3)) }
                }
            }
        }
        if (latest != null) {
            item { SectionHeader(stringResource(R.string.home_latest), stringResource(R.string.home_latest_sub), Modifier.padding(start = 4.dp, top = 6.dp)) }
            item {
                Surface(onClick = actions.onChat, shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(18.dp), verticalAlignment = Alignment.Top) {
                        AgentAvatar(working = false, size = 36.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(com.past9.phoneaos.ui.relativeTimeL(latest.createdAt).uppercase().let { if (latest.kind == "voice") stringResource(R.string.home_voice_note, it) else it }, style = Eyebrow, color = cs.primary)
                            Spacer(Modifier.height(4.dp))
                            // The real message, rendered (bold, lists, links), cut to a few lines; no raw markdown.
                            Box(Modifier.heightIn(max = 112.dp)) {
                                com.past9.phoneaos.ui.Markdown(com.past9.phoneaos.voice.Tts.stripEmoji(com.past9.phoneaos.ui.openui.OpenUiLang.plainText(latest.text)).replace(Regex("!\\[[^]]*]\\([^)]*\\)"), "").lines().filter { it.isNotBlank() }.take(4).joinToString("\n"),
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.home_continue_chat), style = MaterialTheme.typography.labelLarge, color = cs.primary)
                        }
                    }
                }
            }
        }
    }
    if (com.past9.phoneaos.ui.widthClass() != com.past9.phoneaos.ui.WidthClass.EXPANDED) {
        val side = com.past9.phoneaos.ui.sidePad(16.dp)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = side, end = side, bottom = bottomPadding), verticalArrangement = Arrangement.spacedBy(14.dp)) { primary(); secondary() }
    } else Row(Modifier.fillMaxSize().padding(horizontal = com.past9.phoneaos.ui.sidePad(24.dp, com.past9.phoneaos.ui.Readable.WIDE)), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(bottom = bottomPadding), verticalArrangement = Arrangement.spacedBy(14.dp)) { primary() }
        LazyColumn(Modifier.weight(1f).fillMaxHeight().statusBarsPadding(), contentPadding = PaddingValues(top = 8.dp, bottom = bottomPadding), verticalArrangement = Arrangement.spacedBy(14.dp)) { secondary() }
    }
    (needs + todoNeeds).firstOrNull { it.key == sheetFor }?.let { n ->
        NeedSheet(n, onDismiss = { sheetFor = null }, onPick = { id ->
            sheetFor = null
            when (id) {
                "open" -> open(n)
                "project" -> Needs.projectTarget(n)?.let(actions.onNeed)
                "done" -> s.tasks.firstOrNull { it.id == n.taskId && it.status != "done" }?.let(actions.onToggleTask)
                "drop" -> clear(n)
                else -> Needs.snoozeUntil(id)?.let { store.snooze(n, it) }
            }
        })
    }
}

/** Today's applied plan as a short timeline; the planner stays one tap away at its foot. */
@Composable
private fun TimelineBlock(blocks: List<Block>, onPlan: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val zone = ZoneId.systemDefault()
    val fmt = DateTimeFormatter.ofPattern("HH:mm")
    Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 6.dp)) {
            blocks.forEachIndexed { i, b ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${fmt.format(Instant.ofEpochMilli(b.start).atZone(zone))}–${fmt.format(Instant.ofEpochMilli(b.end).atZone(zone))}", style = MaterialTheme.typography.labelLarge, color = cs.primary)
                    Spacer(Modifier.width(14.dp))
                    Text(b.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (i != blocks.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = cs.outlineVariant)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onPlan) { Text(stringResource(R.string.home_plan_my_day)) }
            }
        }
    }
}

/** The commitment block: the next event and the mark before it, or the planner's one tap while the day is empty. */
@Composable
private fun CommitmentBlock(c: CommitmentCard?, onOpen: () -> Unit, onPlan: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    if (c == null) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Event, null, tint = cs.primary)
                Spacer(Modifier.width(14.dp))
                Text(stringResource(R.string.home_commitment_none), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                TextButton(onClick = onPlan) { Text(stringResource(R.string.home_plan_my_day)) }
            }
        }
        return
    }
    Surface(onClick = onOpen, shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Event, null, tint = cs.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(c.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(buildList {
                    add(dueLabel(c.begin))
                    add(stringResource(R.string.home_commitment_minutes, c.minutesLeft))
                    if (c.nextMarkLabel.isNotBlank()) add(c.nextMarkLabel)
                }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun greeting(name: String): String {
    val h = ZonedDateTime.now().hour
    val part = when (h) { in 5..11 -> stringResource(R.string.home_greet_morning); in 12..16 -> stringResource(R.string.home_greet_afternoon); in 17..21 -> stringResource(R.string.home_greet_evening); else -> stringResource(R.string.home_greet_hey) }
    return if (name.isBlank()) stringResource(R.string.home_greeting, part) else stringResource(R.string.home_greeting_named, part, name)
}

@Composable
internal fun NeedsYouCard(q: ChatItem, actions: HomeActions) {
    val cs = MaterialTheme.colorScheme
    val approval = q.text.startsWith("APPROVAL|")
    val parts = q.text.split("|", limit = 3)
    val opts = JSONObject(q.meta).optJSONArray("options")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
    com.past9.phoneaos.tools.ConnectRequest.parse(q.text)?.let { req ->
        Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppLogo(req.name, req.logo, 44.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.home_connect_app), style = Eyebrow, color = cs.onTertiaryContainer)
                        Text(req.summary, style = MaterialTheme.typography.titleMedium, color = cs.onTertiaryContainer, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { actions.onAnswer(q.id, "Decline") }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.home_decline), color = cs.onTertiaryContainer) }
                    Button(onClick = { actions.onAnswer(q.id, "Connect") }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1.4f).heightIn(min = 48.dp)) { Text(stringResource(R.string.home_connect)) }
                }
            }
        }
        return
    }
    if (!approval) {
        val meta = JSONObject(q.meta)
        val yourAgent = stringResource(R.string.home_your_agent)
        val why = meta.optString("why").takeIf { it.isNotBlank() }?.let { "${meta.optString("whyBy").ifBlank { yourAgent }}: $it" }
        com.past9.phoneaos.ui.openui.AskCard(stringResource(R.string.home_needs_you), why, q.text, opts, onPick = { o -> actions.onAnswer(q.id, o) })
        return
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            Text(stringResource(R.string.home_approve_q), style = Eyebrow, color = cs.onTertiaryContainer)
            Spacer(Modifier.height(4.dp))
            Text(parts.getOrElse(1) { "" }, style = MaterialTheme.typography.titleMedium, color = cs.onTertiaryContainer, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            Button(onClick = actions.onChat, modifier = Modifier.fillMaxWidth().height(48.dp), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.home_review_approve)) }
        }
    }
}

@Composable
fun TodoLine(t: TaskRow, today: LocalDate, onToggle: (TaskRow) -> Unit,
             /** A tap opens the task and a hold (or the more button) opens its sheet; the box alone ticks it. */
             onOpen: () -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier,
             /** Home keeps amber for the needs block alone; the list still marks today with it. */
             emphasizeToday: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    // The one source of a task's sub-line, everywhere it is drawn.
    val zone = ZoneId.systemDefault()
    val now = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    val fields = subFields(t, now, zone)
    val parts = mutableListOf<String>()
    if (SubField.BLOCKED in fields) parts.add(stringResource(R.string.tasks_needs, t.blocker))
    if (SubField.LATE in fields) { val due = t.dueAt; if (due != null) parts.add(stringResource(R.string.tasks_late, dueLabel(due))) }
    else if (SubField.DUE in fields) { val due = t.dueAt; if (due != null) parts.add(dueLabel(due)) }
    if (SubField.SCHEDULED in fields) { val at = t.scheduledAt; if (at != null) parts.add(stringResource(R.string.tasks_scheduled, dueLabel(at))) }
    if (SubField.NOTES in fields) parts.add(t.notes)
    if (SubField.YOURS in fields) parts.add(stringResource(R.string.tasks_you))
    val label = parts.joinToString(" - ").takeIf { it.isNotBlank() }
    val color = when (lateness(t.dueAt, now, zone)) {
        Lateness.LATE -> cs.error
        Lateness.TODAY -> if (emphasizeToday) cs.tertiary else cs.onSurface
        else -> cs.onSurfaceVariant
    }
    Row(modifier.fillMaxWidth().combinedClickable(onClick = onOpen, onLongClick = onMore, onClickLabel = stringResource(R.string.ui_open), onLongClickLabel = stringResource(R.string.home_more_label))
        .heightIn(min = 56.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = t.status == "done", onCheckedChange = { onToggle(t) })
        Column(Modifier.weight(1f)) {
            Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                textDecoration = if (t.status == "done") TextDecoration.LineThrough else null,
                color = if (t.status == "done") cs.onSurfaceVariant else cs.onSurface)
            if (label != null) Text(label, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (t.status == "blocked") StatusPill(stringResource(R.string.home_task_blocked), cs.surfaceContainerHighest, cs.onSurfaceVariant, Modifier.padding(end = 8.dp))
        IconButton(onClick = onMore) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_more_label), tint = cs.onSurfaceVariant) }
    }
}

/** The floating bar: the four places you live in, with the one you are on marked. */

