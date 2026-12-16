package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.past9.phoneaos.R
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.CardReplyResult
import com.past9.phoneaos.remote.Mentions
import com.past9.phoneaos.remote.PictureFetch
import com.past9.phoneaos.remote.RemoteHub
import com.past9.phoneaos.remote.RemoteRows
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.ui.ComposerFailure
import com.past9.phoneaos.ui.ErrorState
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.Markdown
import com.past9.phoneaos.ui.ProjectIconTile
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.json.JSONObject

/** One page of a project chat: the rows the phone keeps, and the raw page facts the older cursor needs. */
data class ProjectPage(val rows: List<JSONObject>, val fetched: Int, val oldest: Long, val hasMore: Boolean)

/** A project row in the phone's own shape, so the existing cards can render and answer it. */
data class ProjectChatMessage(val raw: JSONObject, val item: ChatItem)

/** What can go wrong in a project window, each with its own recovery. */
enum class ProjectChatProblemKind { READ, OLDER, STOP, SEND, PHOTOS, CARD_REPLY, NEW_CHAT }

data class ProjectChatProblem(
    val kind: ProjectChatProblemKind,
    val detail: String? = null,
    val rowId: String? = null,
    val retry: (() -> Unit)? = null,
    @androidx.annotation.StringRes val summaryRes: Int? = null,
)

/** The whole keyed window, so a test can assert the states without composing the screen. */
data class ProjectChatUiState(
    val rows: List<ProjectChatMessage> = emptyList(),
    val loading: Boolean = true,
    val loadingOlder: Boolean = false,
    val hasOlder: Boolean = false,
    val working: Boolean = false,
    val sessionLinked: Boolean = false,
    val problem: ProjectChatProblem? = null,
    val search: String = "",
    val replyingId: String? = null,
)

/** Search only the rows already loaded here; a blank query matches everything. */
fun projectSearchMatches(message: ProjectChatMessage, query: String): Boolean {
    val q = query.trim()
    if (q.isEmpty()) return true
    val meta = runCatching { JSONObject(message.item.meta) }.getOrDefault(JSONObject())
    val options = meta.optJSONArray("options")?.let { a -> (0 until a.length()).joinToString(" ") { a.optString(it) } }.orEmpty()
    return listOf(message.item.text, meta.optString("summary"), meta.optString("details"), meta.optString("why"), meta.optString("by"), options)
        .any { it.contains(q, ignoreCase = true) }
}

/** A composer failure becomes the project's SEND problem, with the same retry closure the box keeps. */
fun projectComposerProblem(failure: ComposerFailure, retry: (() -> Unit)?): ProjectChatProblem =
    ProjectChatProblem(ProjectChatProblemKind.SEND, failure.detail, retry = retry, summaryRes = failure.summaryRes)

/** A send failure is drawn beside the composer; the list must not say it again. */
internal fun showsListProblem(problem: ProjectChatProblem?): Boolean =
    problem != null && problem.kind != ProjectChatProblemKind.SEND

/**
 * One of the computer's project chats, opened from a "Sent to ..." line. It reads that chat's newest messages by index
 * (data.where), follows it live from the events the link already carries, and sends what he types into it. Nothing is
 * kept on the phone: it is a window. Questions and approvals are typed cards and are answered on the computer itself.
 */
@Composable
fun ProjectChatScreen(chat: String, name: String, onBack: () -> Unit,
                      /** The computer's cards; only this project's show here (the main thread shows them all). */
                      live: com.past9.phoneaos.remote.LiveCardsUi? = null,
                      /** No session: the way to link a computer, instead of a spinner forever. */
                      onLinkDevice: () -> Unit = {}) {
    val session = RemoteHub.session.collectAsStateWithLifecycle().value
    val project = session?.mentions?.collectAsStateWithLifecycle()?.value?.firstOrNull { it.name == name }
    androidx.activity.compose.BackHandler { onBack() }
    val mine = remember(live, chat, project?.id, name) { live?.scoped(chat, project?.id.orEmpty(), name) }
    val fold = com.past9.phoneaos.remote.rememberAgentsFold()
    val agentsFolded = live != null && com.past9.phoneaos.remote.pillGroups(live.cards).isNotEmpty() && fold.folded(maxOf(mine?.cards?.size ?: 0, live.cards.count { it.working }))
    // Everything here is keyed to (chat, session): switching chats never keeps another project's rows, search or errors.
    var rows by remember(chat, session) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loaded by remember(chat, session) { mutableStateOf(false) }
    var problem by remember(chat, session) { mutableStateOf<ProjectChatProblem?>(null) }
    var working by remember(chat, session) { mutableStateOf(false) }
    var hasOlder by remember(chat, session) { mutableStateOf(false) }
    var loadingOlder by remember(chat, session) { mutableStateOf(false) }
    var olderCursor by remember(chat, session) { mutableStateOf(0L) }
    var search by remember(chat, session) { mutableStateOf("") }
    var replyingId by remember(chat, session) { mutableStateOf<String?>(null) }
    val box = remember(chat) { com.past9.phoneaos.ui.ComposerBoxes.box("chat:$chat") }
    val ctx = LocalContext.current
    val appScope = com.past9.phoneaos.App.graph(LocalContext.current).scope
    val tools = com.past9.phoneaos.ui.LocalComposerTools.current
    var askNewChat by remember(chat) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()

    suspend fun page(s: RemoteSession, before: Long?): ProjectPage {
        val a = s.call("data.where", listOf("chat_item", Mentions.pageWhere(chat, PAGE, before)), 30_000) as? org.json.JSONArray ?: throw java.io.IOException("The computer did not answer.")
        val raw = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        val open = RemoteRows.openIn(raw, chat)
        return ProjectPage(open, raw.size, raw.minOfOrNull { it.optLong("createdAt") } ?: 0L, raw.size >= PAGE)
    }
    suspend fun load(s: RemoteSession) {
        runCatching { page(s, null) to s.chatRunning(chat) }
            .onSuccess { (p, w) ->
                if (!loaded) { olderCursor = p.oldest; hasOlder = p.hasMore }
                rows = Mentions.merge(rows, p.rows); working = w; problem = null; loaded = true
            }
            .onFailure { e -> problem = ProjectChatProblem(ProjectChatProblemKind.READ, e.message, summaryRes = R.string.proj_read_failed_title, retry = { scope.launch { load(s) } }); loaded = true }
    }
    suspend fun loadOlder(s: RemoteSession) {
        if (loadingOlder || !hasOlder) return
        loadingOlder = true
        runCatching { page(s, olderCursor.takeIf { it > 0 }) }
            .onSuccess { p ->
                hasOlder = p.hasMore
                if (p.oldest > 0) olderCursor = minOf(olderCursor.takeIf { it > 0 } ?: p.oldest, p.oldest)
                rows = Mentions.merge(rows, p.rows)
                android.util.Log.i("Mentions", "older page: ${p.fetched} rows, ${p.rows.size} open")
            }
            .onFailure { e -> problem = ProjectChatProblem(ProjectChatProblemKind.OLDER, e.message, retry = { scope.launch { loadOlder(s) } }) }
        loadingOlder = false
    }
    fun stopChat(s: RemoteSession) {
        scope.launch {
            runCatching { s.call("chat.stop", listOf(chat), 15_000) }
                .onFailure { e -> problem = ProjectChatProblem(ProjectChatProblemKind.STOP, e.message, summaryRes = R.string.proj_stop_failed_title, retry = { stopChat(s) }) }
        }
    }
    fun answer(message: ProjectChatMessage, option: String) {
        val s = session ?: return
        val meta = runCatching { JSONObject(message.item.meta) }.getOrDefault(JSONObject())
        val rid = meta.optString("rid").ifBlank { "" }
        if (rid.isBlank() || replyingId == rid) return
        val kind = meta.optString("remoteKind").ifBlank { if (Approval.isApproval(message.item)) "approval" else "question" }
        replyingId = rid
        scope.launch {
            when (val r = s.replyToChatCard(rid, kind, option)) {
                CardReplyResult.Sent -> { replyingId = null; load(s) }
                is CardReplyResult.Conflict -> {
                    replyingId = null
                    problem = ProjectChatProblem(ProjectChatProblemKind.CARD_REPLY, r.text, rid, summaryRes = R.string.proj_reply_failed_title, retry = { scope.launch { load(s) } })
                    load(s)
                }
                is CardReplyResult.Failed -> {
                    replyingId = null
                    problem = ProjectChatProblem(ProjectChatProblemKind.CARD_REPLY, r.detail, rid, summaryRes = R.string.proj_reply_failed_title, retry = { answer(message, option) })
                }
            }
        }
    }

    /** Suspend card submit for the native stateful card: the project UI shows the real outcome and can retry. */
    suspend fun submitCardAnswer(message: ProjectChatMessage, answer: com.past9.phoneaos.agent.QuestionAnswer): com.past9.phoneaos.agent.AnswerOutcome {
        val s = session ?: return com.past9.phoneaos.agent.AnswerOutcome.Conflict
        val meta = runCatching { JSONObject(message.item.meta) }.getOrDefault(JSONObject())
        val rid = meta.optString("rid").ifBlank { "" }
        if (rid.isBlank()) return com.past9.phoneaos.agent.AnswerOutcome.Conflict
        val q = com.past9.phoneaos.agent.AskQuestion.from(meta)
        val kind = meta.optString("remoteKind").ifBlank { if (Approval.isApproval(message.item)) "approval" else "question" }
        val model = com.past9.phoneaos.agent.AskAnswers.format(q, answer, ctx.getString(R.string.person_date_other))
        replyingId = rid
        return when (val r = s.replyToChatCard(rid, kind, model)) {
            CardReplyResult.Sent -> { replyingId = null; load(s); com.past9.phoneaos.agent.AnswerOutcome.Accepted(model) }
            is CardReplyResult.Conflict -> {
                replyingId = null
                problem = ProjectChatProblem(ProjectChatProblemKind.CARD_REPLY, r.text, rid, summaryRes = R.string.proj_reply_failed_title, retry = { scope.launch { load(s) } })
                load(s)
                com.past9.phoneaos.agent.AnswerOutcome.Conflict
            }
            is CardReplyResult.Failed -> {
                replyingId = null
                problem = ProjectChatProblem(ProjectChatProblemKind.CARD_REPLY, r.detail, rid, summaryRes = R.string.proj_reply_failed_title, retry = { scope.launch { submitCardAnswer(message, answer) } })
                com.past9.phoneaos.agent.AnswerOutcome.WriteFailed(r.detail ?: ctx.getString(R.string.ui_action_failed))
            }
        }
    }

    val atTop by remember { derivedStateOf { list.firstVisibleItemIndex == 0 && list.layoutInfo.totalItemsCount > 0 } }
    var settled by remember(chat) { mutableStateOf(false) }
    LaunchedEffect(atTop, hasOlder, session, settled) { if (atTop && hasOlder && loaded && settled) session?.let { loadOlder(it) } }
    LaunchedEffect(session, chat) {
        val s = session ?: return@LaunchedEffect
        load(s)
        // Follow it: a row of this chat changed, or its run started or ended. A burst of changes is read once.
        s.events.filter { (event, payload) -> concerns(event, payload, chat) }.collectLatest { delay(if (s.metered) 900 else 400); load(s) }
    }
    val newestKey = rows.lastOrNull()?.let { it.optString("id") + it.optString("text").length }
    val atBottom by remember { derivedStateOf { val li = list.layoutInfo; li.totalItemsCount == 0 || (li.visibleItemsInfo.lastOrNull()?.index ?: -1) >= li.totalItemsCount - 1 } }
    var stick by remember(chat) { mutableStateOf(true) }
    var seenIds by remember(chat) { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(list) { androidx.compose.runtime.snapshotFlow { list.isScrollInProgress }.filter { !it }.collect { if (settled) stick = atBottom } }
    LaunchedEffect(stick, rows) { if (stick) seenIds = rows.mapTo(HashSet()) { it.optString("id") } }
    LaunchedEffect(newestKey) {
        if (rows.isNotEmpty()) {
            if (stick || !settled || rows.last().optString("kind") == "user") { stick = true; list.scrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1) }
            delay(300); settled = true
        }
    }
    val newBelow = remember(rows, seenIds, stick) { if (stick) 0 else com.past9.phoneaos.ui.NewBelow.countNewRows(rows, seenIds) }
    val messages = remember(rows, session) { rows.map { ProjectChatMessage(it, RemoteRows.chat(it, session?.ids ?: com.past9.phoneaos.remote.RemoteIds(), session?.notes)) } }
    val shown = remember(messages, search) { messages.filter { projectSearchMatches(it, search) } }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Column(Modifier.fillMaxWidth().statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.proj_back_to_chat)) }
                    com.past9.phoneaos.ui.SwitcherTitle(chat, { c, n -> if (c == com.past9.phoneaos.remote.RunningList.MAIN) onBack() else live?.openChat?.invoke(c, n) }, Modifier.weight(1f)) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (project != null) ProjectIconTile(project.name, project.glyph, project.color, project.image, 32.dp, working = working)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (working) stringResource(R.string.svc_work_on_it) else stringResource(R.string.proj_chat_on_computer), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    IconButton(onClick = { askNewChat = true }) { Icon(Icons.Rounded.RestartAlt, stringResource(R.string.proj_new_chat_here_cd)) }
                }
            }
        },
        bottomBar = {
            val acts = com.past9.phoneaos.ui.composerActionsFor(box, tools, working, appScope, send = { text, pics, files ->
                val s = session ?: throw java.io.IOException(ctx.getString(R.string.chat_not_linked))
                s.sendTo(chat, text, pics, files)
                scope.launch { load(s) }
            }, stop = { session?.let { stopChat(it) } },
                onFailed = { failure -> problem = projectComposerProblem(failure) { box.retry?.invoke() } })
            Column {
                val pinned = problem
                if (pinned != null && pinned.kind == ProjectChatProblemKind.SEND) {
                    // Pinned beside the box: a list item scrolls away, and a failed send is what the user is acting on.
                    ProjectSendFailureRow(pinned, onRetry = { pinned.retry?.invoke(); problem = null })
                }
                if (live != null && agentsFolded) Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(start = 16.dp, end = 16.dp, top = 6.dp)) {
                    com.past9.phoneaos.remote.AgentsPill(live, onOpen = {
                        fold.set(true)
                        scope.launch { delay(120); list.animateScrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1) }
                    })
                }
                MessageComposer(box.draft, { box.draft = it }, working, acts, box.attachments, box.docs.keys.toList(), tools?.listening(box) == true, placeholder = stringResource(R.string.proj_message_to, name), dictationOwner = box, sending = box.sending, waiting = box.finishing,
                    // A send failure is drawn once: the pinned row right above the box already says it, so the
                    // composer's own banner stays out of the way (B.1: the same failure twice reads like two failures).
                    failed = if (problem?.kind == ProjectChatProblemKind.SEND) null else box.failed, onRetry = box.retry)
            }
        },
    ) { pad ->
        if (session == null) Box(Modifier.fillMaxSize().padding(pad).testTag("project-chat-link")) {
            EmptyState(stringResource(R.string.proj_not_linked_title), stringResource(R.string.chat_not_linked), Modifier.fillMaxWidth()) {
                Button(onClick = onLinkDevice, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.link_link)) }
            }
        }
        else LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "search") {
                com.past9.phoneaos.ui.AppTextField(search, { search = it }, placeholder = { Text(stringResource(R.string.proj_search_hint)) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("project-chat-search"), shape = MaterialTheme.shapes.extraLarge)
            }
            item(key = "page-status") {
                Column(Modifier.fillMaxWidth().testTag("project-chat-page-status")) {
                    Text(stringResource(R.string.proj_page_limit, PAGE) + " \u00b7 " + pluralStringResource(R.plurals.proj_loaded_count, messages.size, messages.size),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (search.isNotBlank()) Text(pluralStringResource(R.plurals.proj_search_results, shown.size, shown.size),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (hasOlder) item(key = "older") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TextButton(onClick = { session?.let { s -> scope.launch { loadOlder(s) } } }, enabled = !loadingOlder, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(if (loadingOlder) stringResource(R.string.chat_loading) else stringResource(R.string.chat_earlier_messages))
                    }
                }
            }
            val p = problem
            // A failed send already has its pinned line beside the composer; drawing it again here would say "not sent" twice.
            if (p != null && showsListProblem(p)) item(key = "problem") {
                Box(Modifier.fillMaxWidth().testTag("project-chat-error")) {
                    ErrorState(
                        title = stringResource(p.summaryRes ?: when (p.kind) {
                            ProjectChatProblemKind.OLDER -> R.string.proj_read_failed_title
                            ProjectChatProblemKind.STOP -> R.string.proj_stop_failed_title
                            ProjectChatProblemKind.SEND -> R.string.chat_send_failed_title
                            ProjectChatProblemKind.PHOTOS -> R.string.proj_photos_failed_title
                            ProjectChatProblemKind.CARD_REPLY -> R.string.proj_reply_failed_title
                            else -> R.string.proj_read_failed_title
                        }),
                        line = when (p.kind) {
                            // The summary carries the reason; the plural placeholder is filled here, never drawn raw.
                            ProjectChatProblemKind.SEND -> p.detail?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.proj_send_failed, it) } ?: stringResource(R.string.chat_send_failed_body)
                            ProjectChatProblemKind.CARD_REPLY -> stringResource(R.string.proj_reply_failed_title)
                            else -> p.detail ?: stringResource(R.string.chat_not_linked)
                        },
                        detail = p.detail,
                        onRetry = p.retry,
                        onDismiss = { problem = null },
                    )
                }
            }
            if (!loaded && p == null) item(key = "loading") { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { LoadingIndicator() } }
            else if (shown.isEmpty() && p == null) item(key = "empty") {
                if (search.isNotBlank()) EmptyState(stringResource(R.string.proj_search_empty, search), stringResource(R.string.proj_search_messages))
                else Text(stringResource(R.string.proj_chat_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(shown, key = { it.item.id }) { r ->
                when (r.item.kind) {
                    "user" -> {
                        val via = runCatching { JSONObject(r.raw.optString("meta").ifBlank { "{}" }).optJSONObject("via") }.getOrNull()
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                            if (via != null) Text(stringResource(R.string.proj_from, via.optString("name").ifBlank { stringResource(R.string.proj_another_chat) }), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (r.item.text.isNotBlank()) Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.md), color = if (via == null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.widthIn(max = 320.dp)) {
                                Text(r.item.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                            }
                            RowPictures(r.raw, session)
                        }
                    }
                    "agent" -> Markdown(r.item.text, Modifier.fillMaxWidth().padding(end = 12.dp))
                    "question" -> when {
                        Approval.isApproval(r.item) -> ApprovalCard(r.item) { _, option -> answer(r, option) }
                        r.item.text.startsWith(com.past9.phoneaos.tools.ConnectRequest.PREFIX) -> ConnectCard(r.item) { _, option -> answer(r, option) }
                        else -> QuestionCard(r.item, { _, option -> answer(r, option) }, onBrowser = {}, onSubmit = { a -> submitCardAnswer(r, a) })
                    }
                    "approval" -> ApprovalCard(r.item) { _, option -> answer(r, option) }
                    "notice" -> Text(r.item.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
                    else -> Text(stringResource(R.string.proj_unsupported_kind, r.item.kind), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
                }
            }
            if (mine != null && mine.cards.isNotEmpty() && !agentsFolded) item(key = "live-cards") { com.past9.phoneaos.remote.LiveCardList(mine, onCollapse = { fold.set(false) }) }
            if (working) item(key = "working") {
                Row(verticalAlignment = Alignment.CenterVertically) { LoadingIndicator(Modifier.size(28.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.proj_working), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        if (session != null) Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.BottomCenter) {
            com.past9.phoneaos.ui.NewBelowPill(settled && !atBottom && rows.isNotEmpty(), newBelow) {
                stick = true; scope.launch { list.animateScrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1) }
            }
        }
    }
    if (askNewChat) com.past9.phoneaos.ui.ConfirmSheet(Icons.Rounded.RestartAlt, name, stringResource(R.string.proj_new_chat_q),
        stringResource(R.string.proj_new_chat_line), stringResource(R.string.proj_new_chat),
        onConfirm = {
            askNewChat = false
            val s = session
            if (s == null) problem = ProjectChatProblem(ProjectChatProblemKind.NEW_CHAT, ctx.getString(R.string.proj_not_linked_now), summaryRes = R.string.proj_not_linked_now)
            else scope.launch {
                when (s.newChat(chat)) {
                    com.past9.phoneaos.remote.NewChatOutcome.STARTED -> { rows = emptyList(); hasOlder = false; loaded = true; load(s) }
                    com.past9.phoneaos.remote.NewChatOutcome.COMPUTER_OLDER -> problem = ProjectChatProblem(ProjectChatProblemKind.NEW_CHAT, ctx.getString(R.string.proj_computer_older), summaryRes = R.string.proj_computer_older)
                    com.past9.phoneaos.remote.NewChatOutcome.UNREACHABLE -> problem = ProjectChatProblem(ProjectChatProblemKind.NEW_CHAT, ctx.getString(R.string.proj_unreachable), summaryRes = R.string.proj_unreachable)
                    com.past9.phoneaos.remote.NewChatOutcome.NOT_LINKED -> problem = ProjectChatProblem(ProjectChatProblemKind.NEW_CHAT, ctx.getString(R.string.proj_not_linked_now), summaryRes = R.string.proj_not_linked_now)
                }
            }
        },
        onDismiss = { askNewChat = false })
}

/** Messages read at a time on the phone (mobile-data rules). */
internal const val PAGE = 20

/** Whether a link event is about this chat: one of its rows, or its run starting or ending. */
internal fun concerns(event: String, payload: Any?, chat: String): Boolean {
    val p = payload as? JSONObject ?: return false
    return when (event) {
        RemoteSession.EVT_CHAT -> p.optString("chat") == chat && p.optString("type") in setOf("run_started", "run_finished", "chat_changed")
        RemoteSession.EVT_DATA -> p.optString("entity") == "chat_item" && (p.optJSONObject("row")?.let { RemoteRows.chatOf(it) == chat } ?: false)
        else -> false
    }
}

/**
 * A project chat message's pictures (its attachments and images on the computer), drawn under the bubble. On Wi-Fi they
 * come at once; on mobile data a tap brings them. A failed fetch is said out loud and can be retried.
 */
@Composable
private fun RowPictures(row: JSONObject, session: RemoteSession?) {
    val meta = remember(row.optString("id"), row.optString("meta")) { runCatching { JSONObject(row.optString("meta").ifBlank { "{}" }) }.getOrNull() ?: JSONObject() }
    val count = remember(meta) { RemoteRows.mediaPaths(meta).size }
    if (count == 0 || session == null) return
    var fetch by remember(meta) { mutableStateOf(PictureFetch(emptyList(), 0, 0)) }
    var asked by remember(meta) { mutableStateOf(false) }
    LaunchedEffect(meta, asked) {
        fetch = runCatching { session.picturesOf(meta, force = asked) }.getOrElse { PictureFetch(emptyList(), count, 0) }
    }
    Spacer(Modifier.height(6.dp))
    val sentAlt = stringResource(R.string.proj_photo_you_sent)
    if (fetch.local.isNotEmpty()) com.past9.phoneaos.ui.ImageStrip(fetch.local.map { com.past9.phoneaos.ui.ChatImage(java.io.File(it).toURI().toString(), sentAlt) }, Modifier.widthIn(max = 320.dp))
    if (fetch.failed > 0) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.proj_photos_failed_title), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { asked = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("project-chat-photo-retry")) { Text(stringResource(R.string.ui_retry)) }
        }
    } else if (fetch.local.isEmpty() && fetch.deferred > 0) Surface(onClick = { asked = true }, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Image, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text(pluralStringResource(R.plurals.proj_photos_tap, count, count), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * The failed send pinned above the composer. Extracted so the row itself can be tested without a live remote session:
 * it says the failure once, offers Retry, and the target meets the 48 dp floor.
 */
@Composable
internal fun ProjectSendFailureRow(problem: ProjectChatProblem, onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp).testTag("project-send-failed"),
        verticalAlignment = Alignment.CenterVertically) {
        val said = problem.detail
        Text(
            if (said.isNullOrBlank()) stringResource(R.string.chat_send_failed_body) else stringResource(R.string.proj_send_failed, said),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_retry)) }
    }
}
