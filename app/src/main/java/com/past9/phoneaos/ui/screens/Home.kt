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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.plan.Block
import com.past9.phoneaos.system.DateText
import com.past9.phoneaos.triggers.Routines
import com.past9.phoneaos.ui.AgentAvatar
import com.past9.phoneaos.ui.AppNotice
import com.past9.phoneaos.ui.Lateness
import com.past9.phoneaos.ui.MinTarget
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    val focusNextOnly: Boolean = false,
    val cards: List<com.past9.phoneaos.cards.Card> = emptyList(),
    /** Mini-apps from the linked computer (pinned ones show as a row, in the sidebar's order). */
    val miniApps: List<com.past9.phoneaos.miniapps.MiniAppInfo> = emptyList(),
    /** People (the personal CRM, issue #13), opened for the row on Home. */
    val people: List<com.past9.phoneaos.people.Person> = emptyList(),
    /** New inbox items waiting for a look: one of the needs block's sources. Empty until the inbox arrives. */
    val inbox: List<com.past9.phoneaos.data.InboxItemRow> = emptyList(),
    /** The next commitment on the calendar, with the mark before it; null until the calendar knows one. */
    val nextCommitment: CommitmentCard? = null,
    /** The calendar read failed, so "nothing today" would be a claim the phone cannot make. */
    val commitmentFailed: Boolean = false,
    /** The first frame, before the calendar has answered: the slot says it is reading, never "nothing". */
    val commitmentLoading: Boolean = false,
    /** Today's applied plan; when it has blocks the commitment slot shows the timeline instead. */
    val timeline: List<com.past9.phoneaos.plan.Block> = emptyList(),
    /** The habits the digest counts; loaded with the rest of the screen, never queried here. */
    val habits: List<com.past9.phoneaos.data.HabitRow> = emptyList(),
    /** The habit answers for the same window the habits screen reads. */
    val habitMarks: HabitMarks = emptyMap(),
    /** The person's quiet state, so the digest names the same next reminder the scheduler would arm. */
    val quiet: com.past9.phoneaos.triggers.QuietState = com.past9.phoneaos.triggers.QuietState(),
    /** Today's persisted "Precisa de você" audit items (max 3). */
    val needsYou: List<com.past9.phoneaos.data.NeedsYouRow> = emptyList(),
    /** Local encrypted guardian entries: open obligations and subscriptions feed the Home cards. */
    val guardianLocal: List<com.past9.phoneaos.guardian.LocalGuardian.Entry> = emptyList(),
    /** Server-detected subscriptions with price history and raw renewalAt, for the renewals card. */
    val guardianSubscriptions: List<GuardianSubscriptionView> = emptyList(),
    /** Server-detected obligations for the needs-you cards. */
    val guardianObligations: List<GuardianObligationView> = emptyList(),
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
    val onQuestionSubmit: (suspend (Long, com.past9.phoneaos.agent.QuestionAnswer) -> com.past9.phoneaos.agent.AnswerOutcome)? = null,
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
    /** C.11: the calendar read failed; the card offers the read again instead of offering to plan a day it could not read. */
    val onReloadCommitment: () -> Unit = {},
    val onFocus: () -> Unit = {},
    /** The quick capture above the digest: opens the same new-task sheet the list uses. */
    val onCapture: () -> Unit = {},
    /** Proactive needs-you audit card actions. */
    val onNeedsYouOpen: (com.past9.phoneaos.data.NeedsYouRow) -> Unit = {},
    val onNeedsYouSnooze: (com.past9.phoneaos.data.NeedsYouRow) -> Unit = {},
    val onNeedsYouResolve: (com.past9.phoneaos.data.NeedsYouRow) -> Unit = {},
    /** Opens Guardian from the renewals/obligations Home cards. */
    val onGuardian: () -> Unit = {},
)

/** What the agent is doing right now, in one human line. */
@Composable
fun nowLine(s: HomeState): String {
    val pending = s.items.count { Needs.waiting(it) }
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
    val context = LocalContext.current
    val today = dayKey(s.now)
    val pending = s.items.filter { Needs.waiting(it) }
    // Needs you and the to-dos come from the live rows every time: an answered card or a ticked task is simply not
    // here any more. What he cleared or snoozed is filtered out by card.
    val store = actions.needs ?: remember { NeedStore() }
    val hidden by store.hidden.collectAsState()
    // Five needs at a time, with the exact total and a way to see the rest (D5/D6): the silent take(5) hid cards.
    var allNeeds by rememberSaveable { mutableStateOf(false) }
    val needList = Needs.visible(Needs.needs(s.items, s.tasks, s.inbox), hidden, s.now)
    val needs = if (allNeeds) needList else needList.take(2)
    val allTodoNeeds = Needs.visible(Needs.todos(s.tasks), hidden, s.now)
    // Focus mode shows one step, and says so, until "Show all" widens it for this screen.
    var showAllSteps by rememberSaveable { mutableStateOf(false) }
    val focused = s.focusNextOnly && !showAllSteps
    val todoNeeds = if (focused) {
        val next = com.past9.phoneaos.ui.NextStep.pick(s.tasks.filter { it.owner == "user" })
        if (next == null) emptyList() else allTodoNeeds.filter { it.taskId == next.id }
    } else allTodoNeeds
    val myTodos = todoNeeds.mapNotNull { n -> s.tasks.firstOrNull { it.id == n.taskId }?.let { com.past9.phoneaos.ui.NextStep.shown(it, s.tasks) } }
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
    val focusGoal = openGoals.firstOrNull { g -> s.tasks.any { it.goalId == g.id && it.status == "doing" } } ?: openGoals.firstOrNull()
    val latest = s.items.lastOrNull { it.kind == "agent" || it.kind == "voice" }
    // A short date says the day without taking the width of the greeting; the long form was the first thing on a
    // screen that should open with what the day asks, not with a calendar line (A.5).
    val headerDate = DateText.weekdayShort(context, s.now) + " " + DateText.shortDate(context, s.now)
    val day = remember(s.tasks, s.habits, s.habitMarks, s.now, today) {
        com.past9.phoneaos.ui.digest(s, s.habits, s.habitMarks, today)
    }
    val homeZone = ZoneId.systemDefault()
    val homeMonth = java.time.YearMonth.from(Instant.ofEpochMilli(s.now).atZone(homeZone))
    val renewals = remember(s.guardianLocal, s.guardianSubscriptions, homeMonth) {
        GuardianHome.renewalsForMonth(s.guardianLocal, s.guardianSubscriptions, homeMonth, homeZone)
    }
    val guardianObligations = remember(s.guardianLocal, s.guardianObligations) {
        GuardianHome.obligations(s.guardianLocal, s.guardianObligations)
    }
    // Four blocks, in this order: what needs you, the next commitment, three to-dos, the last answer. The greeting,
    // the agent's line and your pinned live cards are the header above them.
    // A phone shows them in one column; a landscape tablet side by side.
    val primary: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
        item {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                // Home is a row of the sidebar, so it opens the drawer; there is no page to go back to.
                com.past9.phoneaos.ui.DrawerMenuButton()
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(headerDate, style = MaterialTheme.typography.labelLarge, color = cs.primary)
                    Text(greeting(s.userName), style = MaterialTheme.typography.headlineMedium)
                }
                IconButton(onClick = actions.onSettings) { Icon(Icons.Rounded.Settings, stringResource(R.string.home_settings), tint = cs.onSurfaceVariant) }
            }
        }
        // The agent, right now: one line, not a card that pushes the day off the first screen. Tap for its profile.
        item {
            Surface(onClick = actions.onProfile, shape = MaterialTheme.shapes.extraLarge, color = cs.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    AgentAvatar(working = s.status.working, needsYou = pending.isNotEmpty(), size = 48.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.home_right_now), style = Eyebrow, color = cs.onPrimaryContainer.copy(alpha = 0.75f))
                        Text(if (s.agentName == "Your agent") stringResource(R.string.home_your_agent) else s.agentName, style = MaterialTheme.typography.titleMedium, color = cs.onPrimaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        AnimatedContent(nowLine(s), transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) }, label = "now") {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onPrimaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (s.browserLive) IconButton(onClick = actions.onBrowser) { Icon(Icons.Rounded.Language, stringResource(R.string.home_watch_browse), tint = cs.onPrimaryContainer) }
                    actions.onCall?.let { call ->
                        IconButton(onClick = call) {
                            Icon(Icons.Rounded.Call, s.agentName.takeIf { it != "Your agent" }?.let { stringResource(R.string.home_call_agent, it) } ?: stringResource(R.string.home_call_your_agent), tint = cs.onPrimaryContainer)
                        }
                    }
                }
            }
        }
        // The goal being worked on, on its own strip, so the agent row stays one line.
        focusGoal?.let { focus ->
            item {
                val gt = s.tasks.filter { it.goalId == focus.id }
                val done = gt.count { it.status == "done" }
                Surface(onClick = { actions.onGoal(focus) }, shape = MaterialTheme.shapes.extraLarge, color = cs.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.home_working_on), style = Eyebrow, color = cs.onSecondaryContainer.copy(alpha = 0.75f), modifier = Modifier.weight(1f))
                            Text("$done/${gt.size}", style = MaterialTheme.typography.labelLarge, color = cs.onSecondaryContainer)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(focus.title, style = MaterialTheme.typography.titleMedium, color = cs.onSecondaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(8.dp))
                        LinearWavyProgressIndicator(progress = { if (gt.isEmpty()) 0f else done / gt.size.toFloat() }, modifier = Modifier.fillMaxWidth(), color = cs.onSecondaryContainer, trackColor = cs.onSecondaryContainer.copy(alpha = 0.2f))
                    }
                }
            }
        }
        // The running list's lines (all projects, the app's one fold): remote/RunningListUi.kt.
        item { com.past9.phoneaos.remote.HomeRunning(Modifier.padding(top = 2.dp)) }
        // Your pinned live cards stay part of the header, above the four blocks.
        if (s.cards.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.home_cards), stringResource(R.string.home_cards_sub), Modifier.padding(start = 4.dp, top = 6.dp)) }
            item { com.past9.phoneaos.ui.CardTiles(s.cards, actions.onCard, s.now) }
        }
        // "Now": the day's commitment (or its timeline), and one tap into the full list.
        if (s.timeline.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.tasks_today), stringResource(R.string.home_timeline_sub), Modifier.padding(start = 4.dp, top = 6.dp)) }
            item(key = "timeline") { TimelineBlock(s.timeline, actions.onPlanMyDay, actions.onTasks) }
        } else {
            // The next commitment, fed by the calendar (Phase IV); until then the block offers the planner.
            item { SectionHeader(stringResource(R.string.home_next_commitment), stringResource(R.string.home_next_commitment_sub), Modifier.padding(start = 4.dp, top = 6.dp)) }
            item(key = "commitment") { CommitmentBlock(s.nextCommitment, actions.onNextCommitment, actions.onPlanMyDay, failed = s.commitmentFailed, loading = s.commitmentLoading, onRetry = actions.onReloadCommitment) }
        }
        if (needs.isNotEmpty() || s.needsYou.isNotEmpty() || guardianObligations.isNotEmpty()) {
            item {
                SectionHeader(stringResource(R.string.home_needs_you), stringResource(R.string.home_needs_you_hint), Modifier.padding(start = 4.dp, top = 6.dp)) {
                    // The inbox is one of the two ways in (V14); the block only shows three of its items.
                    if (s.inbox.isNotEmpty()) TextButton(onClick = actions.onInbox) { Text(stringResource(R.string.inbox_title)) }
                }
            }
            if (needList.size > 2) {
                // The exact count and the way to the rest, said before the cards instead of after them (D5/D6).
                item(key = "needs-count") {
                    Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.home_needs_shown, needs.size, needList.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { allNeeds = !allNeeds }, modifier = Modifier.heightIn(min = MinTarget)) {
                            Text(stringResource(if (allNeeds) R.string.home_show_fewer else R.string.home_show_all))
                        }
                    }
                }
            }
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
                        val inboxItem = if (n.kind == "inbox") s.inbox.firstOrNull { it.id == n.itemId } else null
                        if (task != null) BlockedNeedCard(task) { sheetFor = n.key }
                        else if (q != null) NeedsYouCard(q, actions.copy(onChat = { open(n) }), onMore = { sheetFor = n.key })
                        else if (inboxItem != null) InboxNeedCard(inboxItem, onClick = { open(n) }, onMore = { sheetFor = n.key })
                    }
                }
            }
            items(s.needsYou, key = { "ny-${it.id}" }) { row ->
                NeedsYouAuditCard(row, onOpen = { actions.onNeedsYouOpen(row) }, onSnooze = { actions.onNeedsYouSnooze(row) }, onResolve = { actions.onNeedsYouResolve(row) })
            }
            items(guardianObligations, key = { "go-${it.id}" }) { obligation ->
                GuardianObligationHomeCard(obligation, actions.onGuardian)
            }
        } else item(key = "needs-none") { NothingNeedsYou(Modifier.padding(top = 2.dp)) }
        if (renewals.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.home_renewals_this_month), null, Modifier.padding(start = 4.dp, top = 6.dp)) }
            items(renewals, key = { "gr-${it.id}" }) { renewal -> GuardianRenewalHomeCard(renewal, actions.onGuardian) }
        }
    }
    val secondary: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
        if (s.focusNextOnly) item(key = "focus-banner") {
            // The one-step mode is a mode: it says so and offers the way out, instead of looking like a short list (D6).
            Surface(shape = MaterialTheme.shapes.large, color = cs.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.FilterAlt, null, Modifier.size(18.dp), tint = cs.onSecondaryContainer)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.home_focus_banner), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = cs.onSecondaryContainer)
                    TextButton(onClick = { showAllSteps = !showAllSteps }, modifier = Modifier.heightIn(min = MinTarget)) {
                        Text(stringResource(if (showAllSteps) R.string.home_show_one else R.string.home_show_all), color = cs.onSecondaryContainer)
                    }
                }
            }
        }
        item { SectionHeader(stringResource(R.string.home_todos), if (myTodos.isEmpty()) stringResource(R.string.home_todos_empty) else pluralStringResource(R.plurals.home_todos_open, myTodos.size, myTodos.size), Modifier.padding(start = 4.dp, top = 6.dp), count = myTodos.size) {
            // D6: a count and one visible control. Focus and the full list are the same decision — where this
            // section continues — so they live in that control's menu instead of squeezing the header to two rows.
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.testTag("home-todos-menu")) {
                    Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_more_label))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.home_open_focus)) },
                        onClick = { menu = false; actions.onFocus() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.home_all)) },
                        onClick = { menu = false; actions.onTasks() },
                    )
                }
            }
        } }
        item {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(vertical = 6.dp)) {
                    // The one action the day usually needs sits with the to-dos, not below the digest where it falls
                    // off the first screen.
                    Button(onClick = actions.onCapture, shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.home_capture))
                    }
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
        // Capture first, digest after: the one action the day usually needs is adding the thing it just told you.
        item { SectionHeader(stringResource(R.string.home_digest), null, Modifier.padding(start = 4.dp, top = 6.dp)) }
        item(key = "digest") {
            val digestContext = androidx.compose.ui.platform.LocalContext.current
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                day.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { item ->
                            val label = when (item.key) {
                                com.past9.phoneaos.ui.DigestKeys.TASKS -> stringResource(R.string.home_digest_tasks)
                                com.past9.phoneaos.ui.DigestKeys.OVERDUE -> stringResource(R.string.home_digest_overdue)
                                com.past9.phoneaos.ui.DigestKeys.HABITS -> stringResource(R.string.home_digest_habits)
                                else -> stringResource(R.string.home_digest_next)
                            }
                            val value = when (item.key) {
                                com.past9.phoneaos.ui.DigestKeys.HABITS -> "${item.value}/${item.target ?: item.value}"
                                com.past9.phoneaos.ui.DigestKeys.NEXT -> if (item.value < 0) "—" else {
                                    val zone = java.time.ZoneId.systemDefault()
                                    val midnight = java.time.LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
                                    com.past9.phoneaos.system.DateText.time(digestContext, midnight + item.value * 60_000L)
                                }
                                else -> item.value.toString()
                            }
                            DigestChip(label, value, Modifier.weight(1f))
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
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
private fun TimelineBlock(blocks: List<Block>, onPlan: () -> Unit, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    Surface(onClick = onClick, shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 6.dp)) {
            blocks.forEachIndexed { i, b ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${DateText.time(context, b.start)}–${DateText.time(context, b.end)}", style = MaterialTheme.typography.labelLarge, color = cs.primary)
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
private fun CommitmentBlock(c: CommitmentCard?, onOpen: () -> Unit, onPlan: () -> Unit, failed: Boolean = false, loading: Boolean = false, onRetry: () -> Unit = {}) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    // C.11: "Nothing on your calendar yet" on the frame before the calendar answers is the app asserting something it
    // has not read. Until it has, the strip shows a spinner and makes no claim.
    if (loading && c == null && !failed) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            com.past9.phoneaos.ui.LoadingState()
        }
        return
    }
    if (c == null) {
        // A read that failed is not an empty day: the card says which of the two it is, and offers the read again
        // through the shared ErrorState rather than a planner that has nothing to plan from.
        if (failed) {
            com.past9.phoneaos.ui.ErrorState(
                title = stringResource(R.string.home_commitment_failed),
                line = stringResource(R.string.ui_action_failed),
                onRetry = onRetry,
            )
            return
        }
        Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Event, null, tint = cs.primary)
                Spacer(Modifier.width(14.dp))
                Text(
                    stringResource(R.string.home_commitment_none),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
                TextButton(onClick = onPlan, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget)) { Text(stringResource(R.string.home_plan_my_day)) }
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
                    add(com.past9.phoneaos.ui.dueLabel(context, c.begin))
                    add(stringResource(R.string.home_commitment_minutes, c.minutesLeft))
                    if (c.nextMarkLabel.isNotBlank()) add(c.nextMarkLabel)
                }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = cs.onSurfaceVariant)
        }
    }
}

/** One number on the digest strip: the value first, the label under it. */
@Composable
private fun DigestChip(label: String, value: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerLow, modifier = modifier) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(value, style = MaterialTheme.typography.titleLarge, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(label, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
internal fun InboxNeedCard(i: InboxItemRow, onClick: () -> Unit, onMore: () -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 18.dp, top = 18.dp, bottom = 18.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.inbox_title), style = Eyebrow, color = cs.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Text(i.title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (i.app.isNotBlank()) Text(i.app, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // Every card keeps a visible way in besides the long press (D6).
            IconButton(onClick = onMore) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_more_label), tint = cs.onSurfaceVariant) }
        }
    }
}

@Composable
internal fun NeedsYouCard(q: ChatItem, actions: HomeActions, onMore: () -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    val approval = Approval.isApproval(q)
    val action = if (approval) Approval.of(q, LocalContext.current).summary else q.text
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
                    IconButton(onClick = onMore) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_more_label), tint = cs.onTertiaryContainer) }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { actions.onAnswer(q.id, "Decline") }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.home_decline), color = cs.onTertiaryContainer) }
                    Button(onClick = { actions.onAnswer(q.id, "Connect") }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.home_connect)) }
                }
            }
        }
        return
    }
    if (!approval) {
        val meta = JSONObject(q.meta)
        val yourAgent = stringResource(R.string.home_your_agent)
        val why = meta.optString("why").takeIf { it.isNotBlank() }?.let { "${meta.optString("whyBy").ifBlank { yourAgent }}: $it" }
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = onMore) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_more_label), tint = cs.onSurfaceVariant) }
            }
            com.past9.phoneaos.ui.AskUserCard(
                question = q,
                title = stringResource(R.string.home_needs_you),
                why = why,
                onSubmit = actions.onQuestionSubmit?.let { submit -> { a -> submit(q.id, a) } },
                onFallbackAnswer = { o -> actions.onAnswer(q.id, o) },
            )
        }
        return
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.home_needs_you), style = Eyebrow, color = cs.onTertiaryContainer, modifier = Modifier.weight(1f))
                IconButton(onClick = onMore) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_more_label), tint = cs.onTertiaryContainer) }
            }
            Spacer(Modifier.height(4.dp))
            Text(action, style = MaterialTheme.typography.titleMedium, color = cs.onTertiaryContainer, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            Button(onClick = actions.onChat, modifier = Modifier.fillMaxWidth().height(48.dp), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.chat_review)) }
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
    val context = LocalContext.current
    // The one source of a task's sub-line, everywhere it is drawn.
    val zone = ZoneId.systemDefault()
    val now = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    val fields = subFields(t, now, zone)
    val parts = mutableListOf<String>()
    if (SubField.BLOCKED in fields) parts.add(stringResource(R.string.tasks_needs, t.blocker))
    if (SubField.LATE in fields) { val due = t.dueAt; if (due != null) parts.add(stringResource(R.string.tasks_late, com.past9.phoneaos.ui.dueLabel(context, due))) }
    else if (SubField.DUE in fields) { val due = t.dueAt; if (due != null) parts.add(com.past9.phoneaos.ui.dueLabel(context, due)) }
    if (SubField.SCHEDULED in fields) { val at = t.scheduledAt; if (at != null) parts.add(stringResource(R.string.tasks_scheduled, com.past9.phoneaos.ui.dueLabel(context, at))) }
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
        // The box says what it does and to which task: a bare checkbox reads as "checkbox, checked" (D6).
        val checkLabel = stringResource(
            if (t.status == "done") R.string.tasks_check_reopen else R.string.tasks_check_done, t.title,
        )
        Checkbox(
            checked = t.status == "done",
            onCheckedChange = { onToggle(t) },
            modifier = Modifier.semantics { contentDescription = checkLabel },
        )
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

/**
 * Pure derivation for the Guardian Home cards: renewals due in a calendar month and open obligations, both from
 * local encrypted entries and server-extracted lists, keeping source and price history visible.
 */
object GuardianHome {
    data class Renewal(val id: String, val name: String, val amount: String, val next: String, val source: String, val history: List<String>)
    data class Obligation(val id: String, val title: String, val kind: String, val detail: String, val due: String, val source: String)

    fun renewalsForMonth(
        local: List<com.past9.phoneaos.guardian.LocalGuardian.Entry>,
        server: List<GuardianSubscriptionView>,
        month: java.time.YearMonth,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<Renewal> {
        val out = mutableListOf<Renewal>()
        for (s in server) {
            val due = com.past9.phoneaos.guardian.LocalGuardian.parseDueAt(s.renewalAt.ifBlank { s.next }, zone) ?: continue
            if (java.time.YearMonth.from(Instant.ofEpochMilli(due).atZone(zone)) != month) continue
            out += Renewal(
                id = "s:${s.id}", name = s.name.ifBlank { s.id }, amount = s.amount,
                next = s.renewalAt.ifBlank { s.next }.take(16).replace('T', ' '),
                source = "server", history = s.priceHistory,
            )
        }
        for (e in local) {
            if (e.kind != "subscription" || e.state == "acknowledged") continue
            val due = com.past9.phoneaos.guardian.LocalGuardian.parseDueAt(e.dueAt, zone) ?: continue
            if (java.time.YearMonth.from(Instant.ofEpochMilli(due).atZone(zone)) != month) continue
            val amount = e.amountCents?.let { "%.2f %s".format(it / 100.0, e.currency) }.orEmpty()
            out += Renewal(
                id = "l:${e.id}", name = e.name, amount = amount, next = e.dueAt.orEmpty(),
                source = "phone", history = if (amount.isNotBlank()) listOf(amount) else emptyList(),
            )
        }
        return out
    }

    fun obligations(
        local: List<com.past9.phoneaos.guardian.LocalGuardian.Entry>,
        server: List<GuardianObligationView>,
    ): List<Obligation> {
        val out = mutableListOf<Obligation>()
        for (e in local) {
            if (e.kind != "obligation" || (e.state != "open" && e.state != "snoozed")) continue
            val detail = buildString {
                e.amountCents?.let { append("%.2f %s".format(it / 100.0, e.currency)) }
                if (e.note.isNotBlank()) { if (isNotEmpty()) append(" · "); append(e.note) }
            }
            out += Obligation("l:${e.id}", e.name, e.kind, detail, e.dueAt.orEmpty(), "phone")
        }
        for (o in server) {
            if (o.status != "open" && o.status != "snoozed") continue
            out += Obligation("s:${o.id}", o.title.ifBlank { o.id }, o.kind, "", o.due, o.source.ifBlank { "server" })
        }
        return out
    }
}

@Composable
private fun GuardianRenewalHomeCard(r: GuardianHome.Renewal, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth().testTag("home-guardian-renewal-${r.id}")) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            Text(r.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (r.amount.isNotBlank()) Text(stringResource(R.string.guardian_price, r.amount), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            if (r.history.isNotEmpty()) Text(stringResource(R.string.guardian_price_history, r.history.joinToString(" -> ")), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, modifier = Modifier.testTag("home-guardian-renewal-history-${r.id}"))
            if (r.next.isNotBlank()) Text(stringResource(R.string.guardian_next_charge, r.next), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            if (r.source.isNotBlank()) Text(stringResource(R.string.guardian_source, r.source), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun GuardianObligationHomeCard(o: GuardianHome.Obligation, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth().testTag("home-guardian-obligation-${o.id}")) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            Text(o.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val line = listOfNotNull(o.kind.takeIf { it.isNotBlank() }, o.detail.takeIf { it.isNotBlank() }).joinToString(" · ")
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            if (o.due.isNotBlank()) Text(stringResource(R.string.guardian_due, o.due), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            if (o.source.isNotBlank()) Text(stringResource(R.string.guardian_source, o.source), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
    }
}

/** The floating bar: the four places you live in, with the one you are on marked. */

