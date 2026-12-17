package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import com.past9.phoneaos.R
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.ChoiceSheet
import com.past9.phoneaos.ui.SheetChoice
import com.past9.phoneaos.ui.theme.Eyebrow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.ZonedDateTime

/**
 * One thing on Home that waits for the person: a card that asks (approval, question, connect an app), a step the
 * agent is blocked on, or one of his own to-dos. Always derived from the live rows, never kept: when the row is
 * answered, done or gone, the need is gone too.
 * [key] names the card (kind letter plus the row id); [sig] names this need for it, so a card he cleared comes back
 * when the same row needs him again for something new (a new blocker, a task opened again).
 */
data class Need(
    val key: String,
    /** approval | question | connect | blocked | todo */
    val kind: String,
    val title: String,
    val sig: String = "open",
    val itemId: Long? = null,
    val taskId: Long? = null,
    /** The project chat the card was asked in ("" for the main chat). */
    val chat: String = "",
    /** The helper that asks ("" when the agent itself asks). */
    val helper: String = "",
    /** Who signed the ask, when the row names it (a project or a helper's job). */
    val askedBy: String = "",
    /** Why it is asked, when the row carries a reason worth showing. */
    val why: String = "",
) {
    val isTask get() = taskId != null
}

/** Where a tap on a need goes. */
sealed interface NeedTarget {
    /** The chat, scrolled to that card (approvals, questions and helper cards are answered there). */
    data class ChatAt(val itemId: Long) : NeedTarget
    /** The project chat a card was asked in. */
    data class ProjectChat(val chat: String) : NeedTarget
    /** The task, opened on the Tasks screen (the agent's tab for its own steps). */
    data class Task(val taskId: Long, val agentTab: Boolean) : NeedTarget
    /** The approvals queue: every approval and question that still waits, one screen (plan D35). */
    data object Approvals : NeedTarget
    /** That inbox item, opened in the Inbox (Phase VIII fills the screen; the notifications list leads there until then). */
    data class Inbox(val itemId: Long) : NeedTarget
    /** Nothing to open any more; [line] says so plainly. */
    data class Gone(val line: String) : NeedTarget
}

/** What he cleared (card key to the need's sig) and what he snoozed (card key to when it comes back). */
data class NeedHidden(val dismissed: Map<String, String> = emptyMap(), val snoozed: Map<String, Long> = emptyMap()) {
    fun hides(n: Need, now: Long) = dismissed[n.key] == n.sig || (snoozed[n.key] ?: 0L) > now
}

object Needs {
    const val HANDLED = "This was already handled"
    const val MISSING = "This is no longer there"

    private fun meta(i: ChatItem) = runCatching { JSONObject(i.meta) }.getOrDefault(JSONObject())
    internal fun waiting(i: ChatItem) = (i.kind == "question" || Approval.isApproval(i)) &&
        !meta(i).has("answer") && !meta(i).optBoolean(Approval.CLEARED_KEY)

    /** The cards, blocked steps and inbox items that need him, from the live rows, oldest ask first. */
    fun needs(items: List<ChatItem>, tasks: List<TaskRow>, inbox: List<InboxItemRow> = emptyList()): List<Need> =
        items.filter { waiting(it) }.map { q ->
            val m = meta(q)
            val connect = com.past9.phoneaos.tools.ConnectRequest.parse(q.text)
            val kind = when { connect != null -> "connect"; Approval.isApproval(q) -> "approval"; else -> "question" }
            val title = when (kind) { "connect" -> connect!!.summary; "approval" -> Approval.of(q).summary; else -> q.text }
            // A stock helper reason ("a helper is waiting on this") explains nothing; only a written one is a line.
            val why = m.optString("why").takeIf { it.isNotBlank() && it != "a helper is waiting on this" }.orEmpty()
            Need("q${q.id}", kind, title.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim(), itemId = q.id,
                chat = m.optString("chat").takeIf { it != "main" }.orEmpty(), helper = m.optString("helper"),
                askedBy = m.optString("by").ifBlank { m.optString("whyBy") }, why = why)
        } + tasks.filter { it.status == "blocked" && it.blocker.isNotBlank() && it.owner == "agent" }.map { t -> Need("b${t.id}", "blocked", t.title, sig = t.blocker, taskId = t.id) } +
            // Unread inbox items are one more source (Phase VIII): only the three highest-priority ones reach
            // this block, and the row's id names the card while its reference keeps a cleared item from coming
            // back while the row itself stays new.
            inbox.filter { it.state == "new" }.sortedWith(compareBy({ rank(it.priority) }, { -it.receivedAt })).take(3)
                .map { i -> Need("i${i.id}", "inbox", i.title, sig = i.sourceRef, itemId = i.id) }

    private fun rank(priority: String) = when (priority) { "high" -> 0; "low" -> 2; else -> 1 }

    /** His open to-dos, soonest first. */
    fun todos(tasks: List<TaskRow>): List<Need> = tasks.filter { it.owner == "user" && it.status != "done" }
        .sortedWith(compareBy({ it.dueAt ?: Long.MAX_VALUE }, { it.createdAt })).map { t -> Need("t${t.id}", "todo", t.title, taskId = t.id) }

    fun visible(all: List<Need>, hidden: NeedHidden, now: Long) = all.filterNot { hidden.hides(it, now) }

    /** Where a tap goes, checked against the rows as they are now: a row that is answered, done, read or deleted gives [NeedTarget.Gone]. */
    fun target(n: Need, items: List<ChatItem>, tasks: List<TaskRow>, inbox: List<InboxItemRow> = emptyList()): NeedTarget {
        if (n.isTask) {
            val t = tasks.firstOrNull { it.id == n.taskId } ?: return NeedTarget.Gone(MISSING)
            if (t.status == "done" || (n.kind == "blocked" && t.status != "blocked")) return NeedTarget.Gone(HANDLED)
            return NeedTarget.Task(t.id, agentTab = t.owner == "agent")
        }
        if (n.key.startsWith("i")) {
            val id = n.key.drop(1).toLongOrNull() ?: return NeedTarget.Gone(MISSING)
            val item = inbox.firstOrNull { it.id == id } ?: return NeedTarget.Gone(MISSING)
            return if (item.state == "new") NeedTarget.Inbox(item.id) else NeedTarget.Gone(HANDLED)
        }
        val q = items.firstOrNull { it.id == n.itemId } ?: return NeedTarget.Gone(MISSING)
        if (!waiting(q)) return NeedTarget.Gone(HANDLED)
        // An approval opens the queue that shows the same rows as the drawer badge; a question opens the chat at its card.
        return if (n.kind == "approval") NeedTarget.Approvals else NeedTarget.ChatAt(q.id)
    }

    /** The project chat a card came from, when it came from one. */
    fun projectTarget(n: Need): NeedTarget.ProjectChat? = n.chat.takeIf { it.isNotBlank() }?.let { NeedTarget.ProjectChat(it) }

    /** When a snoozed card comes back; null when that choice makes no sense now (this evening, after 18:00). */
    fun snoozeUntil(choice: String, now: ZonedDateTime = ZonedDateTime.now()): Long? = when (choice) {
        "hour" -> now.plusHours(1)
        "evening" -> now.toLocalDate().atTime(18, 0).atZone(now.zone).takeIf { it.isAfter(now) }
        "morning" -> now.toLocalDate().plusDays(1).atTime(8, 0).atZone(now.zone)
        else -> null
    }?.toInstant()?.toEpochMilli()

    /** English without a context (tests), the app's language with one. */
    fun kindLabel(n: Need, ctx: android.content.Context? = null): String {
        fun t(id: Int, en: String) = ctx?.getString(id) ?: en
        return when (n.kind) {
            "approval" -> t(R.string.home_need_approval, "Approval"); "connect" -> t(R.string.home_need_connect, "Connect an app")
            "blocked" -> t(R.string.home_need_blocked, "Blocked step"); "todo" -> t(R.string.home_need_todo, "Your to-do")
            "inbox" -> t(R.string.home_need_inbox, "From your inbox")
            else -> if (n.helper.isNotBlank()) t(R.string.home_need_helper_asks, "A helper asks") else t(R.string.home_need_question, "Question")
        }
    }

    /**
     * Who asks and why, in one line under the card's title: the sheet used to show only the title, so a
     * question with a reason read exactly like one without (D5).
     */
    fun contextLine(n: Need): String = listOf(n.askedBy, n.why).filter { it.isNotBlank() }.joinToString(" · ")

    /** The rows of the card's sheet: open it, tick it off (tasks only), put it off, or clear it. */
    fun choices(n: Need, now: ZonedDateTime = ZonedDateTime.now()): List<SheetChoice> = listOfNotNull(
        SheetChoice("open", "Open", when { n.kind == "todo" -> "See it on your list"; n.kind == "inbox" -> "See it in your inbox"; n.kind == "blocked" -> "See the step and what it needs"; else -> "Go to it in the chat" }, Icons.AutoMirrored.Rounded.OpenInNew),
        SheetChoice("project", "Open the project chat", "Where this was asked", Icons.Rounded.Forum).takeIf { projectTarget(n) != null },
        SheetChoice("done", "Done", "Tick it off", Icons.Rounded.CheckCircle).takeIf { n.isTask },
        SheetChoice("hour", "Snooze for 1 hour", "Hide it until then", Icons.Rounded.Snooze),
        SheetChoice("evening", "Snooze until this evening", "Back at 18:00", Icons.Rounded.NightsStay).takeIf { snoozeUntil("evening", now) != null },
        SheetChoice("morning", "Snooze until tomorrow morning", "Back at 08:00", Icons.Rounded.WbSunny),
        SheetChoice("drop", "Not needed", if (n.isTask) "Clear it from Home without ticking it off" else "Clear it from Home without answering", Icons.Rounded.Close),
    )
}

/**
 * What he cleared and snoozed on Home, kept on the phone so it survives a restart and a fresh sync never brings a
 * cleared card back. [load] and [save] are the storage (a preferences string on the phone).
 */
class NeedStore(load: () -> String? = { null }, private val save: (String) -> Unit = {}) {
    val hidden = MutableStateFlow(parse(load()))

    /**
     * A cleared or snoozed card stays that way across a restart, tasks included (D5): a to-do he put off
     * for an hour used to come back on the next launch because only cards and blocks were written.
     */
    fun dismiss(n: Need) = put(hidden.value.copy(dismissed = hidden.value.dismissed + (n.key to n.sig)))
    fun snooze(n: Need, until: Long) = put(hidden.value.copy(snoozed = hidden.value.snoozed + (n.key to until)))

    /** Puts a dismissed card back, for the notice's undo. */
    fun restore(key: String) = put(hidden.value.copy(dismissed = hidden.value.dismissed - key, snoozed = hidden.value.snoozed - key))

    /**
     * Forget what no longer applies: a snooze that ran out, and a cleared card whose row is closed (a task ticked off,
     * a card answered), so the same row shows again if it is opened again. A row that is simply not loaded yet keeps
     * its entry: an empty list at start-up must never bring cleared cards back.
     */
    fun prune(items: List<ChatItem>, tasks: List<TaskRow>, now: Long, inbox: List<InboxItemRow> = emptyList()) {
        val h = hidden.value
        fun closed(key: String): Boolean {
            val id = key.drop(1).toLongOrNull() ?: return true
            return when (key.first()) {
                'q' -> items.firstOrNull { it.id == id }?.let { runCatching { JSONObject(it.meta).has("answer") }.getOrDefault(false) } ?: false
                't' -> tasks.firstOrNull { it.id == id }?.let { it.status == "done" } ?: false
                'b' -> tasks.firstOrNull { it.id == id }?.let { it.status != "blocked" } ?: false
                'i' -> inbox.firstOrNull { it.id == id }?.let { it.state != "new" } ?: false
                else -> true
            }
        }
        val next = NeedHidden(h.dismissed.filterKeys { !closed(it) }, h.snoozed.filter { (k, until) -> until > now && !closed(k) })
        if (next != h) put(next)
    }

    private fun put(h: NeedHidden) {
        hidden.value = h
        save(JSONObject().put("dismissed", JSONObject(h.dismissed as Map<*, *>)).put("snoozed", JSONObject(h.snoozed as Map<*, *>)).toString())
    }

    companion object {
        fun parse(s: String?): NeedHidden = runCatching {
            val o = JSONObject(s ?: "{}")
            val d = o.optJSONObject("dismissed") ?: JSONObject(); val z = o.optJSONObject("snoozed") ?: JSONObject()
            NeedHidden(d.keys().asSequence().associateWith { d.optString(it) },
                z.keys().asSequence().associateWith { z.optLong(it) })
        }.getOrDefault(NeedHidden())

        fun of(context: android.content.Context): NeedStore {
            val p = context.getSharedPreferences("home_needs", android.content.Context.MODE_PRIVATE)
            return NeedStore({ p.getString("hidden", null) }, { p.edit().putString("hidden", it).apply() })
        }
    }
}

/** A tap on Home asks the chat to scroll to one card; the chat takes it once it has drawn. */
object ChatFocus { val id = MutableStateFlow<Long?>(null) }

/** A tap on Home asks the Tasks screen to open one task; the screen takes it when it opens, or collects it while alive. */
object TaskFocus {
    /** Observed by Tasks while it is composed, so a task asked for from Home reaches a screen that is already open. */
    val id = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)
    /** Whether the task belongs on the agent's tab. */
    @Volatile var agentTab: Boolean = false
    fun open(task: NeedTarget.Task) { agentTab = task.agentTab; id.value = task.taskId }
    fun consume(taskId: Long) { if (id.value == taskId) id.value = null }
    /** A goal asked for from Home: the agent tab opens scoped to it. */
    val goal = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)
    fun openGoal(goalId: Long) { agentTab = true; goal.value = goalId }
    fun consumeGoal(goalId: Long) { if (goal.value == goalId) goal.value = null }
    fun takeGoal(): Long? = goal.value?.also { goal.value = null }
    fun take(): NeedTarget.Task? = id.value?.let { taskId -> id.value = null; NeedTarget.Task(taskId, agentTab) }
}

/** One proactive "Precisa de você" item from the daily audit: view, snooze or resolve it in place. */
@Composable
fun NeedsYouAuditCard(row: com.past9.phoneaos.data.NeedsYouRow, onOpen: () -> Unit, onSnooze: () -> Unit, onResolve: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    androidx.compose.material3.Surface(
        shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().testTag("needs-you-${row.key}"),
    ) {
        Column(Modifier.padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 6.dp)) {
            androidx.compose.material3.Text(row.title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (row.why.isNotBlank()) androidx.compose.material3.Text(row.why, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.TextButton(onClick = onOpen, modifier = Modifier.heightIn(min = 48.dp)) { androidx.compose.material3.Text(stringResource(R.string.ui_open)) }
                androidx.compose.material3.TextButton(onClick = onSnooze, modifier = Modifier.heightIn(min = 48.dp)) { androidx.compose.material3.Text(stringResource(R.string.inbox_snooze)) }
                androidx.compose.material3.TextButton(onClick = onResolve, modifier = Modifier.heightIn(min = 48.dp)) { androidx.compose.material3.Text(stringResource(R.string.tasks_done)) }
            }
        }
    }
}

/** A Home card that swipes one way, with what the swipe will do named behind it. */
@Composable
fun NeedSwipe(label: String, actionLabel: String, icon: ImageVector, onSwiped: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    // The row and what the swipe does, in the action's own words: the old prefix said "swipe to clear" on every card,
    // which contradicted a to-do whose swipe completes it ("Done") instead of clearing it.
    val swipeCd = label + ". " + actionLabel
    val cs = MaterialTheme.colorScheme
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var dx by androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var width by androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    val progress = (-dx / width).coerceIn(0f, 1f)
    Box(
        modifier
            .semantics { contentDescription = swipeCd }
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            // Only a drag that starts leftwards is claimed. SwipeToDismissBox installed a detector on the disabled
            // axis too, so a rightward drag near the card did nothing and the drawer opened everywhere else (#51).
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var claimed = false
                    var released = false
                    while (!released) {
                        val e = awaitPointerEvent()
                        val c = e.changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) { released = true; break }
                        val delta = c.position.x - down.position.x
                        if (!claimed) {
                            if (kotlin.math.abs(delta) > viewConfiguration.touchSlop) {
                                if (delta < 0) claimed = true else break // a right drag belongs to the page
                            }
                        }
                        if (claimed) {
                            dx = delta.coerceAtMost(0f)
                            c.consume()
                        }
                    }
                    if (claimed) {
                        if (-dx >= width * 0.4f) { dx = 0f; onSwiped() }
                        else scope.launch {
                            androidx.compose.animation.core.animate(dx, 0f) { value, _ -> dx = value }
                        }
                    }
                }
            },
    ) {
        if (progress > 0f) Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                Text(actionLabel, style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Icon(icon, null, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
            }
        }
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(dx.toInt(), 0) }) { content() }
    }
}

/** In place of a card whose target is gone: what happened, and a way to clear it. Never an empty screen. */
@Composable
fun GoneNeedCard(title: String, line: String, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.TaskAlt, null, Modifier.size(22.dp), tint = cs.onSurfaceVariant)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(when (line) { Needs.HANDLED -> stringResource(R.string.home_need_handled); Needs.MISSING -> stringResource(R.string.home_need_missing); else -> line }, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                if (title.isNotBlank()) Text(title, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.camera_dismiss)) }
        }
    }
}

/** The agent's step that waits on him, with a way to the card's sheet. */
@Composable
fun BlockedNeedCard(t: TaskRow, onMore: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = cs.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.home_blocked_eyebrow), style = Eyebrow, color = cs.onTertiaryContainer)
                Text(t.title, style = MaterialTheme.typography.titleSmall, color = cs.onTertiaryContainer, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.home_needs, t.blocker), style = MaterialTheme.typography.bodyMedium, color = cs.onTertiaryContainer, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onMore) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_more_label), tint = cs.onTertiaryContainer) }
        }
    }
}

/** One quiet line when nothing waits for him. */
@Composable
fun NothingNeedsYou(modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.CheckCircle, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.home_need_nothing), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
    }
}

/** The slide-up sheet of one Home card: open it, tick it off, snooze it, or clear it. */
@Composable
fun NeedSheet(n: Need, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    ChoiceSheet(if (n.isTask) Icons.Rounded.TaskAlt else Icons.Rounded.NotificationsActive, Needs.kindLabel(n, androidx.compose.ui.platform.LocalContext.current), n.title.let { if (it.length > 60) it.take(57).trimEnd() + "..." else it },
        Needs.choices(n).map { localChoice(it, n) }, onPick = { onPick(it.id) }, onDismiss = onDismiss,
        // Who asks and why, beside the actions: the sheet used to repeat only the card's title (D5).
        line = Needs.contextLine(n).takeIf { it.isNotBlank() })
}

/** [Needs.choices] in the phone's language: its ids and English stay as they are for the logic and its tests. */
@Composable
private fun localChoice(c: SheetChoice, n: Need): SheetChoice = when (c.id) {
    "open" -> c.copy(title = stringResource(R.string.ui_open), line = stringResource(when { n.kind == "todo" -> R.string.home_need_open_todo; n.kind == "blocked" -> R.string.home_need_open_blocked; n.kind == "approval" -> R.string.approvals_title; else -> R.string.home_need_open_chat }))
    "project" -> c.copy(title = stringResource(R.string.home_need_project), line = stringResource(R.string.home_need_project_line))
    "done" -> c.copy(title = stringResource(R.string.tasks_done), line = stringResource(R.string.home_need_tick))
    "hour" -> c.copy(title = stringResource(R.string.home_need_snooze_hour), line = Needs.snoozeUntil("hour")?.let { stringResource(R.string.home_need_back_at, com.past9.phoneaos.ui.clockAt(androidx.compose.ui.platform.LocalContext.current, it)) } ?: stringResource(R.string.home_need_snooze_hour_line))
    "evening" -> c.copy(title = stringResource(R.string.home_need_snooze_evening), line = stringResource(R.string.home_need_back_at, "18:00"))
    "morning" -> c.copy(title = stringResource(R.string.home_need_snooze_morning), line = stringResource(R.string.home_need_back_at, "08:00"))
    "drop" -> c.copy(title = stringResource(R.string.home_need_drop), line = stringResource(if (n.isTask) R.string.home_need_drop_task else R.string.home_need_drop_question))
    else -> c
}
