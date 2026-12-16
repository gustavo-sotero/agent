package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.people.Person
import com.past9.phoneaos.people.PersonWriteResult
import com.past9.phoneaos.people.QUIET_DAYS
import com.past9.phoneaos.people.daysQuiet
import com.past9.phoneaos.people.nextDate
import com.past9.phoneaos.people.spokeLine
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetField
import com.past9.phoneaos.ui.StatusPill
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.theme.Eyebrow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How the list is ordered. The quiet/rest split stays; the chosen order applies inside each part. */
enum class PeopleSort { NAME, RECENT, QUIET }

/** Everything the People list draws, derived once per query/sort/filter/clock off the composing thread. */
data class PeopleViewState(
    val days: Map<Long, Long> = emptyMap(),
    val quiet: List<Person> = emptyList(),
    val rest: List<Person> = emptyList(),
    val matches: Int = 0,
    val total: Int = 0,
    val capped: Boolean = false,
)

/** How many people one page shows; Load more adds the same. */
const val PEOPLE_PAGE = 50

/**
 * Names-only search (contacts never match), favorites filter, and the delivered quiet/rest split, each part ordered by
 * the chosen sort. A favorite filter that matches nobody says so through [matches].
 */
fun peopleView(people: List<Person>, query: String, sort: PeopleSort, favoritesOnly: Boolean, now: Long, total: Int = people.size, capped: Boolean = false): PeopleViewState {
    val q = query.trim()
    val matching = people.filter { (q.isEmpty() || it.name.contains(q, true)) && (!favoritesOnly || it.favorite) }
    val days = matching.associate { it.id to daysQuiet(it.lastLogAt, now) }
    fun ordered(list: List<Person>) = when (sort) {
        PeopleSort.NAME -> list.sortedBy { it.name.lowercase() }
        PeopleSort.RECENT -> list.sortedWith(compareByDescending<Person> { it.lastLogAt ?: Long.MIN_VALUE }.thenBy { it.name.lowercase() })
        PeopleSort.QUIET -> list.sortedWith(compareByDescending<Person> { days[it.id] ?: 0L }.thenBy { it.name.lowercase() })
    }
    val quiet = ordered(matching.filter { (days[it.id] ?: 0L) >= QUIET_DAYS })
    val rest = ordered(matching.filter { (days[it.id] ?: 0L) < QUIET_DAYS })
    return PeopleViewState(days, quiet, rest, matching.size, total, capped)
}

data class PeopleActions(
    val onBack: () -> Unit = {},
    val onOpen: (Person) -> Unit = {},
    /** name, note; the answer is what the repository did, so a duplicate keeps the sheet open. */
    val onAdd: (String, String, (PersonWriteResult) -> Unit) -> Unit = { _, _, done -> done(PersonWriteResult.Invalid) },
    val onFavorite: (Person) -> Unit = {},
    /** One more page of 50. */
    val onLoadMore: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    /** Import the phone's contacts. The caller asks for the permission at this moment, never before. */
    val onImport: () -> Unit = {},
    val onAsk: (String) -> Unit = {},
    /** Delete exactly these unreadable ids, after the user confirmed the count. */
    val onDeleteCorrupt: (List<Long>, () -> Unit) -> Unit = { _, _ -> },
)

/** The buckets the screen draws: per-person days, the quiet ones (most quiet first) and the rest (alphabetical). */
fun peopleBuckets(people: List<Person>, now: Long): Triple<Map<Long, Long>, List<Person>, List<Person>> {
    val days = people.associate { it.id to daysQuiet(it.lastLogAt, now) }
    return Triple(
        days,
        people.filter { (days[it.id] ?: 0) >= QUIET_DAYS }.sortedByDescending { days[it.id] ?: 0 },
        people.filter { (days[it.id] ?: 0) < QUIET_DAYS }.sortedBy { it.name.lowercase() },
    )
}

/** Everyone on the list, the ones going quiet first, a page at a time. */
@Composable
fun PeopleScreen(
    people: List<Person>, actions: PeopleActions, bottomPadding: Dp = 120.dp, now: Long = System.currentTimeMillis(),
    corruptIds: List<Long> = emptyList(), totalCount: Int = people.size, scanCapped: Boolean = false,
    importDenied: Boolean = false, errorLine: String? = null,
    /** Still reading the sealed rows: say so instead of claiming the list is empty. */
    loading: Boolean = false,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(PeopleSort.NAME.name) }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var visible by rememberSaveable { mutableIntStateOf(PEOPLE_PAGE) }
    var adding by remember { mutableStateOf(false) }
    var confirmingCorrupt by remember { mutableStateOf(false) }
    // The quiet threshold is in days; a minute-bucketed key is enough, and the previous list stays while a new one derives.
    val minute = now / 60_000
    var view by remember { mutableStateOf<PeopleViewState?>(null) }
    LaunchedEffect(people, query, sort, favoritesOnly, minute, totalCount, scanCapped) {
        val q = query; val s = PeopleSort.entries.firstOrNull { it.name == sort } ?: PeopleSort.NAME
        view = withContext(Dispatchers.Default) { peopleView(people, q, s, favoritesOnly, now, totalCount, scanCapped) }
    }
    val shown = view
    val matched = shown?.let { it.quiet + it.rest }.orEmpty()
    val pageQuiet = matched.filter { (shown?.days?.get(it.id) ?: 0L) >= QUIET_DAYS }.take(visible)
    val restRoom = (visible - pageQuiet.size).coerceAtLeast(0)
    val pageRest = matched.filter { (shown?.days?.get(it.id) ?: 0L) < QUIET_DAYS }.take(restRoom)
    val subtitle = when {
        people.isEmpty() -> stringResource(R.string.people_sub_empty)
        shown == null -> stringResource(R.string.people_sub_all, totalCount)
        favoritesOnly && matched.isEmpty() -> stringResource(R.string.people_no_favorites)
        query.isNotBlank() && matched.isEmpty() -> stringResource(R.string.people_no_match, query)
        (shown.days.count { it.value >= QUIET_DAYS }) == 0 -> stringResource(R.string.people_sub_all, shown.matches)
        else -> stringResource(R.string.people_sub_quiet, shown.matches, shown.days.count { it.value >= QUIET_DAYS })
    }
    SubScreen(stringResource(R.string.people_title), subtitle, actions.onBack, topLevel = true,
        actions = {
            IconButton(onClick = actions.onImport) { Icon(Icons.Rounded.Contacts, stringResource(R.string.people_import)) }
        },
        fab = {
            ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Rounded.PersonAdd, null) },
                text = { Text(stringResource(R.string.people_add)) }, modifier = Modifier.padding(bottom = (bottomPadding - 40.dp).coerceAtLeast(0.dp)))
        }) { pad ->
        if (loading && people.isEmpty() && corruptIds.isEmpty() && !importDenied && errorLine == null) {
            Box(Modifier.padding(pad)) { com.past9.phoneaos.ui.LoadingState() }
            return@SubScreen
        }
        if (people.isEmpty() && corruptIds.isEmpty() && !importDenied && errorLine == null) {
            Column(Modifier.padding(pad).fillMaxWidth()) {
                EmptyState(stringResource(R.string.people_empty_title), stringResource(R.string.people_empty_line))
                TextButton(onClick = actions.onImport, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.people_import)) }
            }
            return@SubScreen
        }
        LazyColumn(Modifier.padding(pad).testTag("people-list"), contentPadding = PaddingValues(start = com.past9.phoneaos.ui.sidePad(16.dp), end = com.past9.phoneaos.ui.sidePad(16.dp), top = 8.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "people-search") {
                AppTextField(query, { query = it; visible = PEOPLE_PAGE }, placeholder = { Text(stringResource(R.string.people_search)) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("people-search"), shape = MaterialTheme.shapes.extraLarge)
            }
            if (scanCapped) item(key = "people-capped") {
                AppCard(container = MaterialTheme.colorScheme.tertiaryContainer) { Text(stringResource(R.string.people_scan_capped, people.size, totalCount), style = MaterialTheme.typography.bodySmall) }
            }
            if (corruptIds.isNotEmpty()) item(key = "people-corrupt") {
                AppCard(container = MaterialTheme.colorScheme.errorContainer) {
                    Text(pluralStringResource(R.plurals.people_corrupt_count, corruptIds.size, corruptIds.size), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.people_corrupt_line), style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { confirmingCorrupt = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.people_corrupt_delete), color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
            if (importDenied) item(key = "people-denied") {
                AppCard(container = MaterialTheme.colorScheme.tertiaryContainer) {
                    Text(stringResource(R.string.people_denied), style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = actions.onOpenSettings, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.people_open_settings)) }
                    }
                }
            }
            errorLine?.let { e -> item(key = "people-error") { AppCard(container = MaterialTheme.colorScheme.errorContainer) { Text(e, style = MaterialTheme.typography.bodyMedium) } } }
            item(key = "people-controls") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        com.past9.phoneaos.ui.AppFilterChip(selected = !favoritesOnly, onClick = { favoritesOnly = false; visible = PEOPLE_PAGE }, label = { Text(stringResource(R.string.people_all_chip)) },
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(50), modifier = Modifier.heightIn(min = 48.dp))
                    }
                    item {
                        com.past9.phoneaos.ui.AppFilterChip(selected = favoritesOnly, onClick = { favoritesOnly = true; visible = PEOPLE_PAGE }, label = { Text(stringResource(R.string.people_favorites_chip)) },
                            leadingIcon = { Icon(Icons.Rounded.Star, null, Modifier.size(16.dp)) }, shape = androidx.compose.foundation.shape.RoundedCornerShape(50), modifier = Modifier.heightIn(min = 48.dp))
                    }
                    items(listOf(PeopleSort.NAME, PeopleSort.RECENT, PeopleSort.QUIET), key = { "s${it.name}" }) { s ->
                        com.past9.phoneaos.ui.AppFilterChip(selected = sort == s.name, onClick = { sort = s.name; visible = PEOPLE_PAGE }, shape = androidx.compose.foundation.shape.RoundedCornerShape(50), modifier = Modifier.heightIn(min = 48.dp),
                            label = {
                                Text(when (s) {
                                    PeopleSort.NAME -> stringResource(R.string.people_sort_name)
                                    PeopleSort.RECENT -> stringResource(R.string.people_sort_recent)
                                    PeopleSort.QUIET -> stringResource(R.string.people_sort_quiet)
                                })
                            })
                    }
                }
            }
            if (pageQuiet.isNotEmpty()) {
                item(key = "quiet-header") { SectionHeader(stringResource(R.string.people_quiet_section), stringResource(R.string.people_quiet_sub), Modifier.padding(start = 4.dp)) }
                items(pageQuiet, key = { "quiet-${it.id}" }) { p -> PersonLine(p, now, actions) }
            }
            if (pageRest.isNotEmpty()) {
                item(key = "rest-header") { SectionHeader(stringResource(R.string.people_all_section), stringResource(R.string.people_all_sub, matched.size), Modifier.padding(start = 4.dp, top = 6.dp)) }
                items(pageRest, key = { "rest-${it.id}" }) { p -> PersonLine(p, now, actions) }
            }
            if (matched.size > pageQuiet.size + pageRest.size) item(key = "people-more") {
                FilledTonalButton(onClick = { visible += PEOPLE_PAGE; actions.onLoadMore() }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Text(stringResource(R.string.people_load_more, matched.size - pageQuiet.size - pageRest.size))
                }
            }
        }
    }
    if (adding) AddPersonSheet(actions, onDismiss = { adding = false }, onImport = { adding = false; actions.onImport() })
    if (confirmingCorrupt) com.past9.phoneaos.ui.ConfirmSheet(Icons.Rounded.PersonRemove, stringResource(R.string.people_title),
        stringResource(R.string.people_corrupt_title, corruptIds.size), stringResource(R.string.people_corrupt_line),
        stringResource(R.string.people_corrupt_confirm, corruptIds.size), onConfirm = { confirmingCorrupt = false; actions.onDeleteCorrupt(corruptIds) {} },
        onDismiss = { confirmingCorrupt = false }, cancel = stringResource(R.string.ui_cancel), destructive = true)
}

/**
 * The same line as [com.past9.phoneaos.people.spokeLine], in the reader's language. The English helper stays for the
 * model's own tools, whose text is English on purpose.
 */
@Composable
fun spokeLineL(lastLogAt: Long?, now: Long = System.currentTimeMillis(), zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    if (lastLogAt == null) return stringResource(R.string.people_no_entry)
    val days = java.time.temporal.ChronoUnit.DAYS.between(
        java.time.Instant.ofEpochMilli(lastLogAt).atZone(zone).toLocalDate(),
        java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
    return when {
        days <= 0L -> stringResource(R.string.people_spoke_today)
        days == 1L -> stringResource(R.string.people_spoke_yesterday)
        days < 7 -> stringResource(R.string.people_spoke_days, days.toInt())
        days < 14 -> stringResource(R.string.people_spoke_last_week)
        days < 60 -> stringResource(R.string.people_spoke_weeks, (days / 7).toInt())
        days < 730 -> stringResource(R.string.people_spoke_months, (days / 30).toInt())
        else -> stringResource(R.string.people_spoke_years, (days / 365).toInt())
    }
}

@Composable
fun PersonLine(p: Person, now: Long, actions: PeopleActions) {
    val cs = MaterialTheme.colorScheme
    val quiet = daysQuiet(p.lastLogAt, now) >= QUIET_DAYS
    Surface(onClick = { actions.onOpen(p) }, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth().testTag("person-row")) {
        Row(Modifier.heightIn(min = 64.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(cs.secondaryContainer), contentAlignment = Alignment.Center) {
                Text(p.name.take(1).uppercase(java.util.Locale.getDefault()), style = MaterialTheme.typography.titleMedium, color = cs.onSecondaryContainer)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val next = nextDate(p, java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()))
                // A quiet row keeps the pill rather than a date that would push it off the line; their page has the date.
                val line = buildList {
                    add(spokeLineL(p.lastLogAt, now))
                    if (!quiet && next != null && next.inDays <= 60) add(if (next.inDays <= 14) stringResource(R.string.people_in_days, next.date.label, next.inDays) else "${next.date.label} ${next.date.short()}")
                }.joinToString(" · ")
                Text(line, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (quiet) StatusPill(stringResource(R.string.people_quiet_pill), cs.tertiaryContainer, cs.onTertiaryContainer)
            IconToggleButton(checked = p.favorite, onCheckedChange = { actions.onFavorite(p) }, modifier = Modifier.size(48.dp)) {
                Icon(if (p.favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder, stringResource(if (p.favorite) R.string.people_unfavorite else R.string.people_favorite),
                    tint = if (p.favorite) cs.primary else cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun AddPersonSheet(actions: PeopleActions, onDismiss: () -> Unit, onImport: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<PersonWriteResult?>(null) }
    var saving by remember { mutableStateOf(false) }
    val duplicate = result as? PersonWriteResult.Duplicate
    val primary = if (duplicate != null) stringResource(R.string.people_edit_name) else stringResource(R.string.people_add_confirm)
    AppSheet(Icons.Rounded.PersonAdd, stringResource(R.string.people_title), stringResource(R.string.people_add), onDismiss,
        primary = primary, primaryEnabled = name.isNotBlank() && !saving, onPrimary = {
            if (duplicate != null) {
                result = null
            } else {
                saving = true; result = null
                actions.onAdd(name.trim(), note.trim()) { r -> saving = false; result = r; if (r is PersonWriteResult.Added) onDismiss() }
            }
        },
        shape = MaterialShapes.Cookie7Sided,
        secondary = {
            TextButton(onClick = onImport, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Rounded.Contacts, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.people_import))
            }
        }) {
        SheetField(name, { name = it; result = null }, stringResource(R.string.people_name_label), stringResource(R.string.people_name_hint), singleLine = true,
            keyboard = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Words))
        Spacer(Modifier.height(20.dp))
        SheetField(note, { note = it }, stringResource(R.string.people_note_label), stringResource(R.string.people_note_hint), big = false, minLines = 2)
        duplicate?.let { d ->
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.people_duplicate_kept, d.existing.name), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { onDismiss(); actions.onOpen(d.existing) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.people_open_existing)) }
        }
        if (result == PersonWriteResult.Invalid) {
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.people_add_invalid), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(14.dp))
        Text(stringResource(R.string.people_import_line), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
