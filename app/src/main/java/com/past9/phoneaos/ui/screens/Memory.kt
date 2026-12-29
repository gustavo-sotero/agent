package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.MemoryCursor
import com.past9.phoneaos.data.MemoryDeleteResult
import com.past9.phoneaos.data.MemoryFailure
import com.past9.phoneaos.data.MemoryFilter
import com.past9.phoneaos.data.MemoryLimits
import com.past9.phoneaos.data.MemoryQueryStore
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.MemorySaveResult
import com.past9.phoneaos.tools.linksIn
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.Markdown
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.relativeTimeL
import com.past9.phoneaos.ui.theme.Eyebrow
import android.content.Context

/** What the route is asking for: the filter, the search words and how many rows to show. */
data class MemoryQueryState(
    val query: String = "",
    val kind: String? = null,
    val unsortedOnly: Boolean = false,
    val limit: Int = MemoryLimits.PAGE,
)

/** One immutable read of the Memory route: rows, exact totals, and whether a search hit its disclosed ceiling. */
data class MemoryListState(
    val rows: List<MemoryRow> = emptyList(),
    val total: Int = 0,
    val next: MemoryCursor? = null,
    val matchCount: Int? = null,
    val scannedCount: Int = 0,
    val capped: Boolean = false,
    val hasMore: Boolean = false,
    val searching: Boolean = false,
)

/** One read of either a list page or a ranked search. Runs off the main thread; the caller shows the last value meanwhile. */
suspend fun loadMemoryList(store: MemoryQueryStore, query: MemoryQueryState): MemoryListState {
    val filter = MemoryFilter(query.kind, query.unsortedOnly, query.query)
    return if (query.query.isBlank()) {
        val page = store.page(filter, null, query.limit)
        MemoryListState(rows = page.rows, total = page.total, next = page.next, hasMore = page.next != null)
    } else {
        val found = store.search(filter, 0, query.limit)
        MemoryListState(rows = found.rows, total = found.totalCount, matchCount = found.matchCount, scannedCount = found.scannedCount,
            capped = found.capped, hasMore = found.hasMore, searching = true)
    }
}

/** Loads a page/search whenever the query changes, keeping the previous rows on screen until the new read lands. */
@Composable
fun rememberMemoryList(store: MemoryQueryStore, query: MemoryQueryState): MemoryListState? {
    var state by remember(store) { mutableStateOf<MemoryListState?>(null) }
    LaunchedEffect(store, query) {
        val next = kotlinx.coroutines.withContext(Loads.io) { loadMemoryList(store, query) }
        state = next
    }
    return state
}

data class MemoryActions(
    val onBack: () -> Unit = {},
    val onOpen: (MemoryRow) -> Unit = {},
    /** Save (allowDuplicate=false asks first), and answer exactly once with what happened. */
    val onSave: (MemoryRow, Boolean, (MemorySaveResult) -> Unit) -> Unit = { _, _, done -> done(MemorySaveResult.Saved(MemoryRow(title = "", body = ""))) },
    /** Delete these exact rows (the caller decides local undo vs linked confirmation) and answer exactly once. */
    val onDelete: (List<MemoryRow>, (MemoryDeleteResult) -> Unit) -> Unit = { _, done -> done(MemoryDeleteResult.Permanent(0)) },
    /** Write every page into this zip (the file the user just named). Calls back with what happened. */
    val onExport: (android.net.Uri, (TransferNote) -> Unit) -> Unit = { _, _ -> },
    /** Read pages from the zip, JSON or markdown file the user picked. Calls back with what happened. */
    val onImport: (android.net.Uri, (TransferNote) -> Unit) -> Unit = { _, _ -> },
)

/** What an import or export did, shown as a card in the Memory list (never a pop-up). */
data class TransferNote(val headline: String, val sub: String, val rows: List<Pair<String, Int>> = emptyList(), val unsorted: Int = 0, val footnote: String? = null, val ok: Boolean = true) { companion object }

// Built outside composition (MainActivity, tests): with a Context the text follows the app language, without one it stays English.
private fun Context?.memStr(id: Int, en: String, vararg a: Any): String = this?.getString(id, *a) ?: en
private fun Context?.memQty(id: Int, n: Int, en: String, vararg a: Any): String = this?.resources?.getQuantityString(id, n, *a) ?: en

fun TransferNote.Companion.imported(s: com.past9.phoneaos.data.MemoryTransfer.Summary, ctx: Context? = null): TransferNote {
    val r = s.result
    if (s.pages == 0) return TransferNote(ctx.memStr(R.string.memory_import_nothing, "Nothing to import"), ctx.memStr(R.string.memory_import_nothing_body, "No memory pages were found in that file.") + if (s.ignored > 0) " " + ctx.memQty(R.plurals.memory_import_ignored, s.ignored, "${s.ignored} file${if (s.ignored == 1) "" else "s"} couldn't be read.", s.ignored) else "", ok = false)
    val unsortedLine = if (r.unsorted > 0) " " + ctx.memQty(R.plurals.memory_import_unsorted, r.unsorted, "${r.unsorted} came in unsorted: tap Show unsorted to classify them.", r.unsorted) else ""
    val headline = if (r.added == s.pages) ctx.memQty(R.plurals.memory_import_added, s.pages, "${s.pages} page${if (s.pages == 1) "" else "s"} added", s.pages)
        else ctx.memQty(R.plurals.memory_import_imported, s.pages, "${s.pages} page${if (s.pages == 1) "" else "s"} imported", s.pages)
    return TransferNote(headline, ctx.memStr(R.string.memory_import_sub, "Your agent can search them now.") + unsortedLine,
        listOf(ctx.memStr(R.string.memory_row_new, "New") to r.added, ctx.memStr(R.string.memory_row_updated, "Updated") to r.updated, ctx.memStr(R.string.memory_row_skipped, "Already there") to r.skipped,
            ctx.memStr(R.string.memory_row_unsorted, "Unsorted") to r.unsorted, ctx.memStr(R.string.memory_row_not_pinned, "Not pinned") to r.pinnedDropped,
            ctx.memStr(R.string.memory_row_shortened_titles, "Titles shortened") to r.truncatedTitles, ctx.memStr(R.string.memory_row_shortened_pages, "Pages shortened") to r.truncatedBodies,
            ctx.memStr(R.string.memory_row_left_out, "Left out") to r.limitDropped).filterIndexed { i, (_, n) -> n > 0 || i == 0 }, r.unsorted,
        if (r.pinnedDropped > 0) ctx.memStr(R.string.memory_import_pinned_dropped, "Only ${com.past9.phoneaos.data.MemoryTransfer.MAX_PINNED} pages can be pinned, so ${r.pinnedDropped} came in unpinned.", com.past9.phoneaos.data.MemoryTransfer.MAX_PINNED, r.pinnedDropped) else null)
}
fun TransferNote.Companion.exported(n: Int, ctx: Context? = null) = TransferNote(ctx.memQty(R.plurals.memory_exported, n, "$n page${if (n == 1) "" else "s"} saved", n), ctx.memStr(R.string.memory_exported_sub, "One zip file. Import memories brings every page back."))
fun TransferNote.Companion.failed(what: String, why: String?, ctx: Context? = null) = TransferNote(ctx.memStr(R.string.memory_failed, "That didn't work"), "$what${why?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}", ok = false)

fun pageIcon(kind: String): ImageVector = when (kind) {
    "person" -> Icons.Rounded.Person; "company" -> Icons.Rounded.Business; "place" -> Icons.Rounded.Place; "project" -> Icons.Rounded.Flag
    "preference" -> Icons.Rounded.Favorite; "event" -> Icons.Rounded.Event; "how-to" -> Icons.Rounded.Lightbulb; else -> Icons.Rounded.Psychology
}

/** Display name of a page kind; unknown kinds are shown as written. */
@Composable
private fun kindLabel(k: String): String = when (k) {
    "person" -> stringResource(R.string.memory_kind_person); "place" -> stringResource(R.string.memory_kind_place); "company" -> stringResource(R.string.memory_kind_company)
    "project" -> stringResource(R.string.memory_kind_project); "preference" -> stringResource(R.string.memory_kind_preference); "event" -> stringResource(R.string.memory_kind_event)
    "how-to" -> stringResource(R.string.memory_kind_howto); "fact" -> stringResource(R.string.memory_kind_fact)
    else -> k.replaceFirstChar { it.uppercase() }
}

/** Where a page came from. An unknown value is said as Unknown, never guessed into one of the four. */
@Composable
fun memorySourceLabel(source: String): String = when (source.trim().lowercase()) {
    "user" -> stringResource(R.string.memory_source_you)
    "agent" -> stringResource(R.string.memory_source_agent)
    "import", "imported" -> stringResource(R.string.memory_source_imported)
    else -> stringResource(R.string.memory_source_unknown)
}

/** Why a page could not be saved or deleted, in the reader's language. */
@Composable
private fun memoryFailureLine(reason: MemoryFailure): String = when (reason) {
    MemoryFailure.LOCAL_WRITE -> stringResource(R.string.memory_error_local)
    MemoryFailure.REMOTE_WRITE -> stringResource(R.string.memory_error_remote)
    MemoryFailure.NO_REMOTE_ID -> stringResource(R.string.memory_error_no_id)
    MemoryFailure.CONFLICT -> stringResource(R.string.memory_error_conflict)
}

/** First readable line of a page, without markdown or link brackets. */
fun summaryOf(body: String) = body.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }.orEmpty()
    .replace(Regex("""\[\[([^\]|]+)(?:\|([^\]]*))?]]""")) { it.groupValues[2].ifBlank { it.groupValues[1] } }.replace(Regex("[*_`]"), "").removePrefix("- ")

/** The Memory list from a route-held read model. The count line is exact, and a search past its ceiling says so. */
@Composable
fun MemoryScreen(
    state: MemoryListState,
    query: MemoryQueryState,
    onQuery: (MemoryQueryState) -> Unit,
    actions: MemoryActions,
    bottomPadding: Dp = 120.dp,
    initialNote: TransferNote? = null,
    /** A linked computer's memory: import and bulk changes are off, and single deletes confirm. */
    linked: Boolean = false,
    /** Still reading the first page: say so instead of "nothing in memory". */
    loading: Boolean = false,
) {
    var note by remember { mutableStateOf(initialNote) }
    var busy by remember { mutableStateOf<String?>(null) }
    // C.12: a rotation used to close the new-page sheet; the sheet itself now keeps what was typed.
    var adding by rememberSaveable { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<String?>(null) }
    var pendingPermanent by remember { mutableStateOf<List<MemoryRow>?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val failureText = mapOf(
        MemoryFailure.LOCAL_WRITE to stringResource(R.string.memory_error_local),
        MemoryFailure.REMOTE_WRITE to stringResource(R.string.memory_error_remote),
        MemoryFailure.NO_REMOTE_ID to stringResource(R.string.memory_error_no_id),
        MemoryFailure.CONFLICT to stringResource(R.string.memory_error_conflict),
    )
    val linkedBulkText = stringResource(R.string.memory_linked_bulk)
    val selected = rememberSaveable(saver = listSaver(save = { it.toList() }, restore = { mutableStateListOf<Long>().apply { addAll(it) } })) { mutableStateListOf<Long>() }
    // A selection may only name rows the current filter has loaded: changing the filter clears it.
    LaunchedEffect(state.rows, query.query, query.kind, query.unsortedOnly) {
        val loaded = state.rows.map { it.id }.toSet()
        selected.retainAll { it in loaded }
    }
    val kinds = remember(state.rows, query.kind) { (state.rows.map { it.kind } + listOfNotNull(query.kind)).distinct().sorted() }
    val unsorted = remember(state.rows) { state.rows.count { isUnsorted(it) } }
    val (pinned, rest) = remember(state.rows, query.query) { state.rows.partition { it.pinned } }
    // Back up or bring back memory as one zip: the system file picker chooses where it goes and what comes in.
    val savingLabel = stringResource(R.string.memory_busy_saving); val importingLabel = stringResource(R.string.memory_busy_importing)
    val exportTo = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip")) { uri -> if (uri != null) { busy = savingLabel; note = null; actions.onExport(uri) { busy = null; note = it } } }
    val importFrom = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { busy = importingLabel; note = null; actions.onImport(uri) { busy = null; note = it } } }
    val pickFile = { importFrom.launch(arrayOf("application/zip", "application/json", "text/*", "application/octet-stream", "application/x-zip-compressed")) }
    val saveFile = { exportTo.launch("agent-memories-${java.time.LocalDate.now()}.zip") }
    val shownCount = countLine(state, query)
    fun deleteRows(rows: List<MemoryRow>) {
        if (rows.isEmpty()) return
        deleteError = null
        actions.onDelete(rows) { result ->
            when (result) {
                is MemoryDeleteResult.Deleted, is MemoryDeleteResult.Permanent -> { selected.clear(); selecting = false }
                is MemoryDeleteResult.StaleSelection -> {
                    selected.retainAll { id -> id in state.rows.map { it.id } }
                    deleteError = ctx.getString(R.string.memory_stale_selection, rows.size, result.actual)
                }
                is MemoryDeleteResult.UnsupportedLinked -> deleteError = linkedBulkText
                is MemoryDeleteResult.Failed -> deleteError = failureText[result.reason].orEmpty()
            }
        }
    }
    SubScreen(stringResource(R.string.memory_title), shownCount ?: pluralStringResource(R.plurals.memory_sub, state.total, state.total), actions.onBack, topLevel = true,
        actions = {
            if (selecting) TextButton(onClick = { selecting = false; selected.clear() }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_cancel)) }
            else IconButton(onClick = { selecting = true }, enabled = state.rows.isNotEmpty(), modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.Checklist, stringResource(R.string.memory_select)) }
        },
        fab = {
            ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Rounded.Add, null) }, text = { Text(stringResource(R.string.memory_new_page)) }, modifier = Modifier.padding(bottom = (bottomPadding - 40.dp).coerceAtLeast(0.dp)))
        }) { pad ->
        LazyColumn(Modifier.padding(pad).testTag("memory-list"), contentPadding = PaddingValues(start = com.past9.phoneaos.ui.sidePad(16.dp), end = com.past9.phoneaos.ui.sidePad(16.dp), bottom = bottomPadding + 60.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (selecting) item(key = "select-bar") { SelectionBar(selected.size, linked) { if (selected.size <= MemoryLimits.UNDO_MAX) deleteRows(state.rows.filter { it.id in selected }) else pendingPermanent = state.rows.filter { it.id in selected } } }
            if (linked) item(key = "linked-note") { Text(stringResource(R.string.memory_linked_import), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item {
                com.past9.phoneaos.ui.AppTextField(query.query, { onQuery(query.copy(query = it, limit = MemoryLimits.PAGE)) }, placeholder = { Text(stringResource(R.string.memory_search)) }, leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge)
            }
            // What an import or export just did, or that it is working: a card in the list, never a pop-up.
            busy?.let { b -> item(key = "transfer-busy") { TransferBusy(b) } }
            note?.let { n -> item(key = "transfer-note") { TransferCard(n) { pick -> if (pick == "unsorted") onQuery(query.copy(unsortedOnly = true, limit = MemoryLimits.PAGE)); note = null } } }
            deleteError?.let { e -> item(key = "delete-error") { LocalErrorCard(e) { deleteError = null } } }
            // With nothing in memory yet (a fresh install, or after a wipe) bringing it back is the first thing to offer.
            if (!loading && state.total == 0 && busy == null && note == null && query.query.isBlank()) item(key = "transfer-first") { TransferSection(pickFile, saveFile, canExport = false, canImport = !linked, modifier = Modifier.padding(top = 12.dp)) }
            if (kinds.size > 1 || unsorted > 0) item {
                // One filter control for the whole app (step 28): a single choice between All, the unsorted pile and
                // one page kind, instead of chips that could combine into a state no screen explains.
                val options = buildList {
                    add(Triple("all", stringResource(R.string.memory_all), null))
                    if (unsorted > 0) add(Triple("unsorted", stringResource(R.string.memory_unsorted_chip, unsorted), Icons.Rounded.Inbox))
                    kinds.forEach { add(Triple("k:$it", kindLabel(it), pageIcon(it))) }
                }
                val chosen = when {
                    query.unsortedOnly -> "unsorted"
                    query.kind != null -> "k:${query.kind}"
                    else -> "all"
                }
                com.past9.phoneaos.ui.ChoiceChips(options, chosen, onSelect = { id ->
                    onQuery(
                        when {
                            id == "all" -> query.copy(kind = null, unsortedOnly = false, limit = MemoryLimits.PAGE)
                            id == "unsorted" -> query.copy(kind = null, unsortedOnly = true, limit = MemoryLimits.PAGE)
                            else -> query.copy(kind = id.removePrefix("k:"), unsortedOnly = false, limit = MemoryLimits.PAGE)
                        },
                    )
                })
            }
            if (loading && state.total == 0) item(key = "memory-loading") { com.past9.phoneaos.ui.LoadingState() }
            else if (state.total == 0 && query.query.isBlank()) item { EmptyState(stringResource(R.string.memory_empty), stringResource(R.string.memory_empty_body)) }
            else if (state.rows.isEmpty()) item { EmptyState(stringResource(R.string.memory_no_match), stringResource(R.string.memory_no_match_body, query.query)) }
            if (pinned.isNotEmpty() && query.query.isBlank() && !query.unsortedOnly && query.kind == null && !selecting) {
                item { SectionHeader(stringResource(R.string.memory_pinned), stringResource(R.string.memory_pinned_sub), Modifier.padding(start = 4.dp, top = 6.dp)) }
                items(pinned, key = { "p${it.id}" }) { m -> PageRow(m, selecting, m.id in selected, { actions.onOpen(m) }, { toggle(selected, m.id) }) }
                item { SectionHeader(stringResource(R.string.memory_rest), stringResource(R.string.memory_rest_sub), Modifier.padding(start = 4.dp, top = 10.dp)) }
                items(rest, key = { it.id }) { m -> PageRow(m, selecting, m.id in selected, { actions.onOpen(m) }, { toggle(selected, m.id) }) }
            } else items(state.rows, key = { it.id }) { m -> PageRow(m, selecting, m.id in selected, { actions.onOpen(m) }, { toggle(selected, m.id) }) }
            if (state.hasMore) item(key = "load-more") {
                FilledTonalButton(onClick = { onQuery(query.copy(limit = query.limit + MemoryLimits.PAGE)) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.memory_load_more)) }
            }
            if (state.total > 0 && busy == null && !selecting) item(key = "transfer-last") { TransferSection(pickFile, saveFile, canExport = true, canImport = !linked, modifier = Modifier.padding(top = 18.dp)) }
        }
    }
    if (adding) PageEditor(MemoryRow(id = 0, title = "", body = "", source = "user"), actions.onOpen, { adding = false }, onSave = actions.onSave)
    pendingPermanent?.let { rows ->
        com.past9.phoneaos.ui.ConfirmSheet(Icons.Rounded.Delete, stringResource(R.string.memory_title), stringResource(R.string.memory_delete_many_title, rows.size),
            stringResource(R.string.memory_delete_many_line, rows.size, MemoryLimits.UNDO_MAX), stringResource(R.string.memory_delete_many_confirm, rows.size),
            onConfirm = { pendingPermanent = null; deleteRows(rows) }, onDismiss = { pendingPermanent = null }, cancel = stringResource(R.string.ui_cancel), destructive = true)
    }
}

@Composable
private fun reasonLine(reason: MemoryFailure): String = memoryFailureLine(reason)

private fun toggle(selected: MutableList<Long>, id: Long) { if (id in selected) selected.remove(id) else selected.add(id) }

@Composable
private fun countLine(state: MemoryListState, query: MemoryQueryState): String? = when {
    query.query.isBlank() -> if (state.total > state.rows.size) stringResource(R.string.memory_showing_of, state.rows.size, state.total) else null
    state.capped -> stringResource(R.string.memory_search_scope, state.scannedCount, state.total)
    state.matchCount != null && state.matchCount > state.rows.size -> stringResource(R.string.memory_showing_matches, state.rows.size, state.matchCount)
    else -> null
}

@Composable
private fun SelectionBar(count: Int, linked: Boolean, onDelete: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(pluralStringResource(R.plurals.memory_selected, count, count), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onDelete, enabled = count > 0 && !linked, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.memory_delete_selected, count), color = if (linked) cs.onSurfaceVariant else cs.error)
            }
        }
        if (linked) Text(stringResource(R.string.memory_linked_bulk), Modifier.padding(horizontal = 16.dp, vertical = 0.dp).padding(bottom = 10.dp), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    }
}

@Composable
private fun LocalErrorCard(line: String, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = cs.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(line, style = MaterialTheme.typography.bodyMedium, color = cs.onErrorContainer, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_close), color = cs.onErrorContainer) }
        }
    }
}

/** Back up or bring back memory: one zip out, one zip (or JSON or markdown from another tool) in. */
@Composable
private fun TransferSection(onImport: () -> Unit, onExport: () -> Unit, canExport: Boolean, canImport: Boolean = true, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.memory_transfer_title), if (canExport) stringResource(R.string.memory_transfer_sub_export) else stringResource(R.string.memory_transfer_sub_import), Modifier.padding(start = 4.dp, bottom = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalButton(onClick = onImport, enabled = canImport, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Icon(Icons.Rounded.FileUpload, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.memory_import)) }
            if (canExport) FilledTonalButton(onClick = onExport, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Icon(Icons.Rounded.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.memory_export)) }
        }
        if (!canImport) Text(stringResource(R.string.memory_linked_import), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
    }
}

@Composable
private fun TransferBusy(what: String) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg), color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularWavyProgressIndicator(modifier = Modifier.size(40.dp))
            Spacer(Modifier.width(16.dp))
            Column { Text(what, style = MaterialTheme.typography.titleMedium); Text(stringResource(R.string.memory_busy_body), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant) }
        }
    }
}

/** The result of an import or export: what happened, the numbers as tiles, and the next step. Drawn like the app's other cards. */
@Composable
internal fun TransferCard(n: TransferNote, onPick: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg), color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm)).background(if (n.ok) cs.primaryContainer else cs.errorContainer), contentAlignment = Alignment.Center) {
                    Icon(if (n.ok) Icons.Rounded.Check else Icons.Rounded.ErrorOutline, null, Modifier.size(26.dp), tint = if (n.ok) cs.onPrimaryContainer else cs.onErrorContainer)
                }
                Column(Modifier.weight(1f)) {
                    Text(n.headline, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
                    Text(n.sub, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                }
            }
            if (n.rows.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                n.rows.forEach { (label, count) ->
                    Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.md), color = cs.surfaceContainerHighest) {
                        Column(Modifier.widthIn(min = 92.dp).padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text(count.toString(), style = MaterialTheme.typography.titleLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontFeatureSettings = "tnum"), color = cs.onSurface)
                            Text(label, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, maxLines = 1)
                        }
                    }
                }
            }
            n.footnote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (n.unsorted > 0) Button(onClick = { onPick("unsorted") }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Icon(Icons.Rounded.Inbox, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.memory_show_unsorted)) }
                if (n.unsorted > 0) FilledTonalButton(onClick = { onPick("done") }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Icon(Icons.Rounded.Check, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.memory_done)) }
                else Button(onClick = { onPick("done") }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Icon(Icons.Rounded.Check, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.memory_done)) }
            }
        }
    }
}

/** Came in from a file that didn't say what it is: waiting to be looked at. Saving the page by hand clears it. */
fun isUnsorted(m: MemoryRow) = m.topics.split(',').any { it.trim().equals(com.past9.phoneaos.data.MemoryTransfer.UNSORTED, true) }

@Composable
private fun PageRow(m: MemoryRow, selecting: Boolean, checked: Boolean, onClick: () -> Unit, onCheckedChange: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val links = remember(m.body) { linksIn(m.body).size }
    val checkboxLabel = stringResource(R.string.memory_select_page, m.title)
    val rowModifier = if (selecting) Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Checkbox, onValueChange = { onCheckedChange() })
    else Modifier.fillMaxWidth().clickable { onClick() }
    Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerLow, modifier = rowModifier.testTag("memory-row-${m.id}")) {
        Row(Modifier.heightIn(min = 64.dp).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.semantics { contentDescription = checkboxLabel })
                Spacer(Modifier.width(6.dp))
            }
            Box(Modifier.size(44.dp).clip(MaterialTheme.shapes.medium).background(if (m.pinned) cs.primaryContainer else cs.secondaryContainer), contentAlignment = Alignment.Center) {
                Icon(pageIcon(m.kind), null, tint = if (m.pinned) cs.onPrimaryContainer else cs.onSecondaryContainer)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(m.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(summaryOf(m.body), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(kindLabel(m.kind).uppercase(), memorySourceLabel(m.source).uppercase(), if (links > 0) pluralStringResource(R.plurals.memory_links, links, links) else null, relativeTimeL(m.updatedAt).uppercase()).joinToString(" · "),
                    style = Eyebrow, color = cs.outline, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** The plain list (screenshots and older call sites): the same screen with its own in-memory filter. */
@Composable
fun MemoryScreen(memories: List<MemoryRow>, actions: MemoryActions, bottomPadding: Dp = 120.dp, initialNote: TransferNote? = null) {
    var query by remember { mutableStateOf(MemoryQueryState()) }
    val rows = remember(memories, query) {
        memories.filter { (query.kind == null || it.kind == query.kind) && (!query.unsortedOnly || isUnsorted(it)) }
            .filter { query.query.isBlank() || it.title.contains(query.query, true) || it.body.contains(query.query, true) }
    }
    MemoryScreen(MemoryListState(rows = rows, total = memories.size), query, { query = it }, actions, bottomPadding, initialNote)
}

/** A memory page, full screen, like a wiki article. Links open the linked page. */
@Composable
fun WikiPageScreen(page: MemoryRow?, backlinks: List<MemoryRow>, knownTitles: Set<String>, onBack: () -> Unit, onOpenTitle: (String) -> Unit,
                   onSave: (MemoryRow, Boolean, (MemorySaveResult) -> Unit) -> Unit, onDelete: (List<MemoryRow>, (MemoryDeleteResult) -> Unit) -> Unit, onAsk: (String) -> Unit,
                   linked: Boolean = false, loading: Boolean = false, failed: Boolean = false, onRetry: (() -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    var editing by rememberSaveable { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }
    // A read that has not answered yet is not a missing page: the title stays neutral until the row lands, because
    // "Not found" over a spinner is a claim the screen cannot make (C.11).
    if (page == null && loading) { SubScreen(stringResource(R.string.memory_title), null, onBack) { pad -> Box(Modifier.padding(pad)) { com.past9.phoneaos.ui.LoadingState() } }; return }
    if (page == null && failed) { SubScreen(stringResource(R.string.memory_title), null, onBack) { pad -> Box(Modifier.padding(pad)) { com.past9.phoneaos.ui.ErrorState(stringResource(R.string.memory_title), stringResource(R.string.ui_action_failed), onRetry = onRetry) } }; return }
    if (page == null) { SubScreen(stringResource(R.string.memory_not_found), null, onBack) { pad -> Box(Modifier.padding(pad)) { EmptyState(stringResource(R.string.memory_gone), stringResource(R.string.memory_gone_body)) } }; return }
    SubScreen(page.title, stringResource(R.string.memory_updated, kindLabel(page.kind), relativeTimeL(page.updatedAt)), onBack, actions = {
        IconButton(onClick = { onSave(page.copy(pinned = !page.pinned), true) {} }) { Icon(if (page.pinned) Icons.Rounded.PushPin else Icons.Rounded.PushPin, if (page.pinned) stringResource(R.string.memory_unpin) else stringResource(R.string.memory_pin), tint = if (page.pinned) cs.primary else cs.onSurfaceVariant) }
        IconButton(onClick = { editing = true }) { Icon(Icons.Rounded.Edit, stringResource(R.string.memory_edit_page)) }
    }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = com.past9.phoneaos.ui.sidePad(20.dp)).padding(bottom = 48.dp)) {
            if (page.topics.isNotBlank()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                    page.topics.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { t ->
                        Surface(shape = RoundedCornerShape(50), color = cs.secondaryContainer) { Text("#$t", Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = cs.onSecondaryContainer) }
                    }
                }
            }
            Markdown(page.body, onWikiLink = onOpenTitle, knownPages = knownTitles)
            if (backlinks.isNotEmpty()) {
                Spacer(Modifier.height(28.dp))
                SectionHeader(stringResource(R.string.memory_linked_from), stringResource(R.string.memory_linked_from_sub, page.title))
                Spacer(Modifier.height(8.dp))
                backlinks.forEach { b ->
                    Surface(onClick = { onOpenTitle(b.title) }, shape = MaterialTheme.shapes.large, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(Modifier.heightIn(min = 48.dp).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(pageIcon(b.kind), null, tint = cs.primary); Spacer(Modifier.width(12.dp))
                            Column { Text(b.title, style = MaterialTheme.typography.titleSmall); Text(summaryOf(b.body), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            OutlinedButton(onClick = { onAsk("Tell me what you know about ${page.title}, and fix anything on its memory page that's out of date.") }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.memory_ask))
            }
        }
    }
    if (editing) PageEditor(page, onOpenTitleRow = null, onDismiss = { editing = false }, onSave = { draft, allow, done ->
        onSave(draft, allow) { result -> if (result is MemorySaveResult.Saved) editing = false; done(result) }
    }, onDelete = {
        // Step 9: a page this phone owns is undone from the notice, so it goes now; a linked page belongs to the
        // computer's memory, where forgetting cannot be undone, so it asks first. Neither decision is made during
        // composition: the sheet is drawn from state, the delete from a click.
        if (linked) confirmingDelete = true else { editing = false; onDelete(listOf(page)) {} }
    })
    if (confirmingDelete) com.past9.phoneaos.ui.ConfirmSheet(Icons.Rounded.Delete, stringResource(R.string.memory_title), stringResource(R.string.memory_delete_one_title, page.title),
        stringResource(R.string.memory_linked_delete_line), stringResource(R.string.memory_delete_one_confirm),
        onConfirm = { confirmingDelete = false; editing = false; onDelete(listOf(page)) {} },
        onDismiss = { confirmingDelete = false }, cancel = stringResource(R.string.ui_cancel), destructive = true)
}

/**
 * The page editor. A title another page already holds is a question, never a silent second page: open the existing
 * one, save beside it, or cancel. A failed write keeps the draft and offers the same button again.
 */
@Composable
internal fun PageEditor(
    m: MemoryRow,
    onOpenTitleRow: ((MemoryRow) -> Unit)? = null,
    onDismiss: () -> Unit,
    onSave: (MemoryRow, Boolean, (MemorySaveResult) -> Unit) -> Unit = { _, _, _ -> },
    onDelete: (() -> Unit)? = null,
) {
    // C.12: a rotation used to throw away the page being written; the four fields the user typed are saved.
    var title by rememberSaveable(m.id) { mutableStateOf(m.title) }
    var body by rememberSaveable(m.id) { mutableStateOf(m.body) }
    var tags by rememberSaveable(m.id) { mutableStateOf(m.topics) }
    var kind by rememberSaveable(m.id) { mutableStateOf(m.kind) }
    var userControlled by rememberSaveable(m.id) { mutableStateOf(m.userControlled) }
    var collisions by remember { mutableStateOf<List<MemoryRow>?>(null) }
    var failure by remember { mutableStateOf<MemoryFailure?>(null) }
    var saving by remember { mutableStateOf(false) }
    // Revision and updatedAt are assigned by MemoryMutations.save, the single write choke point.
    val draft = { m.copy(title = title.trim(), body = body.trim(), topics = tags.split(",").map { it.trim() }.filter { it.isNotEmpty() && !it.equals(com.past9.phoneaos.data.MemoryTransfer.UNSORTED, true) }.joinToString(","), kind = kind, userControlled = userControlled) }
    fun save(allowDuplicate: Boolean) {
        if (saving) return
        saving = true; failure = null
        onSave(draft(), allowDuplicate) { result ->
            saving = false
            when (result) {
                is MemorySaveResult.Saved -> onDismiss()
                is MemorySaveResult.Collision -> collisions = result.matches
                is MemorySaveResult.Failed -> failure = result.reason
            }
        }
    }
    com.past9.phoneaos.ui.AppSheet(pageIcon(kind), if (m.id == 0L) stringResource(R.string.memory_agent_memory) else stringResource(R.string.memory_editing), if (m.id == 0L) stringResource(R.string.memory_new_page) else m.title.ifBlank { stringResource(R.string.memory_page) }, onDismiss,
        primary = if (m.id == 0L) stringResource(R.string.memory_save_to) else stringResource(R.string.memory_save_changes), primaryEnabled = title.isNotBlank() && body.isNotBlank() && !saving,
        onPrimary = { save(false) },
        shape = MaterialShapes.Flower,
        secondary = onDelete?.let { del -> { TextButton(onClick = del, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.memory_forget), color = MaterialTheme.colorScheme.error) } } }) {
        com.past9.phoneaos.ui.ChoiceChips(listOf("person", "place", "company", "project", "preference", "event", "how-to", "fact")
            .map { id -> Triple(id, kindLabel(id), pageIcon(id)) }, kind, { kind = it }, label = stringResource(R.string.memory_what_is))
        Spacer(Modifier.height(20.dp))
        com.past9.phoneaos.ui.SheetField(title, { title = it }, stringResource(R.string.memory_title_field), stringResource(R.string.memory_title_hint), big = true, singleLine = true)
        Spacer(Modifier.height(16.dp))
        com.past9.phoneaos.ui.SheetField(body, { body = it }, stringResource(R.string.memory_body), stringResource(R.string.memory_body_hint), minLines = 6)
        Spacer(Modifier.height(16.dp))
        com.past9.phoneaos.ui.SheetField(tags, { tags = it }, stringResource(R.string.memory_tags), stringResource(R.string.memory_tags_hint), singleLine = true)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().testTag("memory-user-controlled-row"), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.memory_user_controlled), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.memory_user_controlled_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = userControlled, onCheckedChange = { userControlled = it }, modifier = Modifier.testTag("memory-user-controlled"))
        }
        failure?.let { f ->
            Spacer(Modifier.height(14.dp))
            Text(memoryFailureLine(f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
    }
    collisions?.let { matches ->
        val choices = buildList {
            matches.take(MemoryLimits.TITLE_MATCHES).forEach { same -> add(com.past9.phoneaos.ui.SheetChoice("open:${same.id}", stringResource(R.string.memory_collision_open), same.title, icon = Icons.Rounded.MenuBook)) }
            add(com.past9.phoneaos.ui.SheetChoice("separate", stringResource(R.string.memory_collision_separate), stringResource(R.string.memory_collision_separate_line), icon = Icons.Rounded.Add))
        }
        com.past9.phoneaos.ui.ChoiceSheet(Icons.Rounded.ContentCopy, stringResource(R.string.memory_title), stringResource(R.string.memory_collision_title, title.trim()),
            choices, onPick = { pick ->
                if (pick.id == "separate") { collisions = null; save(true) }
                else {
                    val id = pick.id.removePrefix("open:").toLongOrNull()
                    val same = matches.firstOrNull { it.id == id }
                    collisions = null
                    if (same != null) onOpenTitleRow?.invoke(same) ?: onDismiss()
                }
            }, onDismiss = { collisions = null }, line = stringResource(R.string.memory_collision_line, matches.size))
    }
}

/**
 * Memory on a landscape tablet: the list on the left, the open page on the right. The page and its backlinks are
 * read by the route, so the list never has to hold the whole table.
 */
@Composable
fun MemoryTwoPane(
    state: MemoryListState, query: MemoryQueryState, onQuery: (MemoryQueryState) -> Unit, openId: Long?, onPick: (Long?) -> Unit,
    page: MemoryRow?, backlinks: List<MemoryRow>, knownTitles: Set<String>, actions: MemoryActions, bottomPadding: Dp,
    onOpenTitle: (String) -> Unit, onAsk: (String) -> Unit,
    loading: Boolean = false,
    // A linked computer's page cannot be restored from this phone, so the pane must ask first, like the full screen.
    linked: Boolean = false,
    // The route reads the selected page off the list's row snapshot; its first frame is a read in flight, not "no page".
    pageLoading: Boolean = false,
    pageFailed: Boolean = false,
) {
    val listWidth = 400.dp
    Row(Modifier.fillMaxSize()) {
        androidx.compose.runtime.CompositionLocalProvider(com.past9.phoneaos.ui.LocalPaneWidth provides listWidth) {
            Box(Modifier.width(listWidth).fillMaxHeight()) {
                MemoryScreen(state, query, onQuery, actions.copy(onOpen = { m -> onPick(m.id) }), bottomPadding, loading = loading)
            }
        }
        androidx.compose.material3.VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        val rest = com.past9.phoneaos.ui.windowWidthDp() - listWidth
        androidx.compose.runtime.CompositionLocalProvider(com.past9.phoneaos.ui.LocalPaneWidth provides rest) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                when {
                    page != null -> WikiPageScreen(page, backlinks, knownTitles, onBack = actions.onBack, onOpenTitle = onOpenTitle, onSave = actions.onSave,
                        onDelete = { rows, done -> actions.onDelete(rows) { r -> done(r); onPick(null) } }, onAsk = onAsk,
                        linked = linked)
                    openId == null -> EmptyState(stringResource(R.string.memory_no_pages), stringResource(R.string.memory_no_pages_body), Modifier.align(Alignment.Center))
                    pageLoading -> com.past9.phoneaos.ui.LoadingState()
                    pageFailed -> com.past9.phoneaos.ui.ErrorState(stringResource(R.string.memory_title), stringResource(R.string.ui_action_failed))
                    else -> EmptyState(stringResource(R.string.memory_gone), stringResource(R.string.memory_gone_body), Modifier.align(Alignment.Center))
                }
            }
        }
    }
}
