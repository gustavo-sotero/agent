package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.past9.phoneaos.R
import com.past9.phoneaos.data.ListItemRow
import com.past9.phoneaos.data.ListRow
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.sidePad

/** The write paths a list screen needs; every one of them is a Room call made by the caller. */
data class ListsActions(
    val onBack: () -> Unit = {},
    val onOpen: (ListRow) -> Unit = {},
    val onCreate: (String) -> Unit = {},
    val onDeleteList: (ListRow) -> Unit = {},
    val onRenameList: (ListRow, String) -> Unit = { _, _ -> },
    val onAddItem: (ListRow, String) -> Unit = { _, _ -> },
    val onToggle: (ListItemRow) -> Unit = {},
    val onMove: (ListItemRow, Boolean) -> Unit = { _, _ -> },
    val onDeleteItem: (ListItemRow) -> Unit = {},
    val onEditItem: (ListItemRow, String) -> Unit = { _, _ -> },
)

/** Every list the user keeps, newest first, with how much is in each. */
@Composable
fun ListsScreen(
    lists: List<ListRow>,
    counts: Map<Long, Int>,
    actions: ListsActions,
    bottomPadding: Dp = 120.dp,
) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var menuList by rememberSaveable { mutableStateOf<Long?>(null) }
    var renamingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var renameError by rememberSaveable { mutableStateOf<String?>(null) }
    SubScreen(
        stringResource(R.string.lists_title),
        stringResource(R.string.lists_sub),
        actions.onBack,
        topLevel = true,
        // Step 28: adding lives in the same place on every list screen — the FAB — not in the header.
        fab = { ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Rounded.Add, null) }, text = { Text(stringResource(R.string.lists_new)) }, modifier = Modifier.padding(bottom = (bottomPadding - 40.dp).coerceAtLeast(0.dp)).testTag("lists-add")) },
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad),
            contentPadding = PaddingValues(start = sidePad(16.dp), end = sidePad(16.dp), top = 4.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (lists.isEmpty() && !adding) {
                item {
                    // One place to add on this screen: the FAB (Step 28). The empty state explains, it does not
                    // repeat the add affordance with a second control carrying the same label.
                    EmptyState(
                        title = stringResource(R.string.lists_empty),
                        line = stringResource(R.string.lists_empty_line),
                    )
                }
            }
            items(lists, key = { it.id }) { row ->
                AppCard(onClick = { actions.onOpen(row) }) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.PlaylistAdd, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(row.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                stringResource(R.string.lists_items_count, counts[row.id] ?: 0),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { menuList = row.id }) {
                            Icon(Icons.Rounded.MoreVert, stringResource(R.string.ui_more))
                        }
                    }
                }
            }
        }
    }
    lists.firstOrNull { it.id == menuList }?.let { row ->
        AppSheet(
            icon = Icons.Rounded.MoreVert,
            eyebrow = stringResource(R.string.lists_title),
            title = row.title,
            onDismiss = { menuList = null },
            primary = stringResource(R.string.ui_close),
            primaryEnabled = true,
            onPrimary = { menuList = null },
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(
                    onClick = { menuList = null; renameError = null; renamingId = row.id },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.lists_rename)) }
                TextButton(
                    onClick = { menuList = null; actions.onDeleteList(row) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.routines_delete), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    if (adding) {
        TextSheet(
            eyebrow = stringResource(R.string.lists_title),
            title = stringResource(R.string.lists_new),
            field = stringResource(R.string.lists_name),
            confirm = stringResource(R.string.conn_add),
            onDone = { text -> adding = false; actions.onCreate(text) },
            onDismiss = { adding = false },
        )
    }
    renamingId?.let { id -> lists.firstOrNull { it.id == id } }?.let { row ->
        val taken = stringResource(R.string.lists_name_taken)
        TextSheet(
            eyebrow = stringResource(R.string.lists_title),
            title = stringResource(R.string.lists_rename),
            field = stringResource(R.string.lists_name),
            confirm = stringResource(R.string.machines_save),
            initial = row.title,
            error = renameError,
            onDone = { text ->
                if (lists.any { it.id != row.id && it.title.trim().equals(text, ignoreCase = true) }) {
                    renameError = taken
                } else {
                    renameError = null
                    renamingId = null
                    actions.onRenameList(row, text)
                }
            },
            onDismiss = { renamingId = null; renameError = null },
        )
    }
}

/** One list: tick what is done, add to the end, move or remove a row. */
@Composable
fun ListDetailScreen(
    list: ListRow?,
    items: List<ListItemRow>,
    actions: ListsActions,
    bottomPadding: Dp = 120.dp,
) {
    var text by rememberSaveable(list?.id) { mutableStateOf("") }
    var menuFor by rememberSaveable { mutableStateOf<Long?>(null) }
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var editError by rememberSaveable { mutableStateOf<String?>(null) }
    val open = menuFor?.let { id -> items.firstOrNull { it.id == id } }
    val editing = editingId?.let { id -> items.firstOrNull { it.id == id } }
    SubScreen(
        list?.title ?: stringResource(R.string.lists_title),
        stringResource(R.string.lists_items_count, items.size),
        actions.onBack,
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad),
            contentPadding = PaddingValues(start = sidePad(16.dp), end = sidePad(16.dp), top = 4.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    AppTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text(stringResource(R.string.lists_add_item)) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { send(list, text)?.let { (l, t) -> actions.onAddItem(l, t); text = "" } }),
                    )
                    IconButton(
                        onClick = { send(list, text)?.let { (l, t) -> actions.onAddItem(l, t); text = "" } },
                        enabled = text.isNotBlank(),
                        modifier = Modifier.heightIn(min = MinTarget),
                    ) { Icon(Icons.Rounded.Add, stringResource(R.string.conn_add)) }
                }
                Spacer(Modifier.height(6.dp))
            }
            if (items.isEmpty()) {
                item { EmptyState(stringResource(R.string.lists_empty), stringResource(R.string.lists_add_item)) }
            }
            items(items, key = { it.id }) { item ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(item.checked, onCheckedChange = { actions.onToggle(item) }, modifier = Modifier.heightIn(min = MinTarget))
                    Text(
                        item.text,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                        textDecoration = if (item.checked) TextDecoration.LineThrough else null,
                        color = if (item.checked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    )
                    IconButton(onClick = { menuFor = item.id }) {
                        Icon(Icons.Rounded.MoreVert, stringResource(R.string.ui_more))
                    }
                }
            }
        }
    }
    open?.let { item ->
        AppSheet(
            icon = Icons.Rounded.MoreVert,
            eyebrow = list?.title ?: stringResource(R.string.lists_title),
            title = item.text,
            onDismiss = { menuFor = null },
            primary = stringResource(R.string.ui_close),
            primaryEnabled = true,
            onPrimary = { menuFor = null },
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(
                    onClick = { menuFor = null; editError = null; editingId = item.id },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.lists_edit_item)) }
                TextButton(
                    onClick = { menuFor = null; actions.onMove(item, true) },
                    enabled = items.firstOrNull()?.id != item.id,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.lists_move_up)) }
                TextButton(
                    onClick = { menuFor = null; actions.onMove(item, false) },
                    enabled = items.lastOrNull()?.id != item.id,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.lists_move_down)) }
                TextButton(
                    onClick = { menuFor = null; actions.onDeleteItem(item) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.routines_delete), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    editing?.let { item ->
        val taken = stringResource(R.string.lists_item_taken)
        TextSheet(
            eyebrow = list?.title ?: stringResource(R.string.lists_title),
            title = stringResource(R.string.lists_edit_item),
            field = stringResource(R.string.lists_edit_item),
            confirm = stringResource(R.string.machines_save),
            initial = item.text,
            error = editError,
            onDone = { newText ->
                if (items.any { it.id != item.id && it.text.trim().equals(newText, ignoreCase = true) }) {
                    editError = taken
                } else {
                    editError = null
                    editingId = null
                    actions.onEditItem(item, newText)
                }
            },
            onDismiss = { editingId = null; editError = null },
        )
    }
}

/** The list and its trimmed text, or null when there is nothing to add. */
private fun send(list: ListRow?, text: String): Pair<ListRow, String>? =
    list?.let { l -> text.trim().takeIf { it.isNotBlank() }?.let { l to it } }

/** A one-field sheet: the list's name, an item, and anything else with the same shape. */
@Composable
private fun TextSheet(
    eyebrow: String,
    title: String,
    field: String,
    confirm: String,
    onDone: (String) -> Unit,
    onDismiss: () -> Unit,
    initial: String = "",
    error: String? = null,
) {
    var text by rememberSaveable(initial) { mutableStateOf(initial) }
    AppSheet(
        icon = Icons.Rounded.Add,
        eyebrow = eyebrow,
        title = title,
        onDismiss = onDismiss,
        primary = confirm,
        primaryEnabled = text.isNotBlank(),
        onPrimary = { onDone(text.trim()) },
    ) {
        Column(Modifier.fillMaxSize()) {
            AppTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(field) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) onDone(text.trim()) }),
            )
            if (error != null) {
                Text(
                    error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}
