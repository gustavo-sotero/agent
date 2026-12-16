package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddTask
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.ChoiceChips
import com.past9.phoneaos.ui.ChoiceSheet
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.LoadingState
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SheetChoice
import com.past9.phoneaos.ui.SnoozeSheet
import com.past9.phoneaos.ui.StatusPill
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.sidePad

/** What the screen can ask of one item; the actual writes live in [com.past9.phoneaos.inbox.InboxActions]. */
data class InboxActions(
    val onBack: () -> Unit = {},
    val onToTask: (InboxItemRow) -> Unit = {},
    val onSnooze: (InboxItemRow, Int) -> Unit = { _, _ -> },
    val onArchive: (InboxItemRow) -> Unit = {},
    val onMute: (InboxItemRow) -> Unit = {},
)

private fun waiting(item: InboxItemRow): Boolean = item.state == "new"

private fun snoozed(item: InboxItemRow): Boolean = item.state == "snoozed"

private fun done(item: InboxItemRow): Boolean =
    item.state == "seen" || item.state == "actioned" || item.state == "dismissed"

/** The card's own state word, so a card never needs the filter row to be understood. */
@Composable
private fun stateLabel(state: String): String = stringResource(
    when (state) {
        "new" -> R.string.inbox_filter_new
        "snoozed" -> R.string.inbox_filter_snoozed
        else -> R.string.inbox_filter_done
    },
)

@Composable
fun InboxScreen(
    items: List<InboxItemRow>,
    actions: InboxActions,
    bottomPadding: Dp = 120.dp,
    startFilter: String = "new",
    hasMore: Boolean = false,
    onMore: () -> Unit = {},
    /** Still reading the first page: say so instead of "nothing waiting". */
    loading: Boolean = false,
    error: String? = null,
    onRetry: () -> Unit = {},
) {
    var filter by rememberSaveable { mutableStateOf(startFilter) }
    // The card's sheets live at screen level, outside the list: a sheet inside a lazy item would be
    // measured with the item's infinite height (and every preview of it would break).
    var sheetFor by rememberSaveable { mutableStateOf<Long?>(null) }
    var snoozing by rememberSaveable { mutableStateOf<Long?>(null) }
    var muteAsk by rememberSaveable { mutableStateOf<Long?>(null) }
    val shown = when (filter) {
        "snoozed" -> items.filter(::snoozed)
        "done" -> items.filter(::done)
        else -> items.filter(::waiting)
    }
    SubScreen(stringResource(R.string.inbox_title), stringResource(R.string.inbox_sub), actions.onBack, topLevel = true) { pad ->
        LazyColumn(
            Modifier.padding(pad),
            contentPadding = PaddingValues(
                start = sidePad(16.dp),
                end = sidePad(16.dp),
                top = 4.dp,
                bottom = bottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                ChoiceChips(
                    listOf(
                        Triple("new", stringResource(R.string.inbox_filter_new), null),
                        Triple("snoozed", stringResource(R.string.inbox_filter_snoozed), null),
                        Triple("done", stringResource(R.string.inbox_filter_done), null),
                    ),
                    filter,
                    { filter = it },
                )
            }
            if (!loading && error == null) {
                // A count drawn over a read that has not returned, or over a failure, is a guess; "0 items" above
                // the error state was not the screen's answer.
                item {
                    Text(
                        stringResource(R.string.inbox_count, shown.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
            if (error != null) {
                item {
                    com.past9.phoneaos.ui.ErrorState(
                        title = stringResource(R.string.inbox_title),
                        line = stringResource(R.string.ui_action_failed),
                        detail = error.ifBlank { null },
                        onRetry = onRetry,
                    )
                }
            } else if (loading) {
                // Nothing has been read yet, so "nothing waiting" would be a guess.
                item { LoadingState() }
            } else if (shown.isEmpty()) {
                item { EmptyState(stringResource(R.string.inbox_empty), stringResource(R.string.inbox_sub)) }
            }
            if (error == null) {
                items(shown, key = { it.id }) { item -> InboxCard(item, actions) { sheetFor = item.id } }
                // Composed only when the reader reaches the end, which is when more rows are due.
                if (hasMore) {
                    item(key = "more") { LaunchedEffect(shown.size) { onMore() } }
                }
            }
        }
    }
    val chosen = items.firstOrNull { it.id == sheetFor }
    if (chosen != null) ChoiceSheet(
        Icons.Rounded.MoreHoriz,
        stringResource(R.string.inbox_title),
        chosen.title,
        listOf(
            SheetChoice("snooze", stringResource(R.string.inbox_snooze), stringResource(R.string.inbox_snooze_line), Icons.Rounded.Schedule),
            SheetChoice("archive", stringResource(R.string.inbox_archive), stringResource(R.string.inbox_archive_line), Icons.Rounded.Archive),
            SheetChoice("mute", stringResource(R.string.inbox_mute), stringResource(R.string.inbox_mute_line), Icons.Rounded.NotificationsOff),
        ),
        onPick = { c ->
            sheetFor = null
            when (c.id) {
                "snooze" -> snoozing = chosen.id
                "archive" -> actions.onArchive(chosen)
                "mute" -> muteAsk = chosen.id
            }
        },
        onDismiss = { sheetFor = null },
    )
    val toSnooze = items.firstOrNull { it.id == snoozing }
    if (toSnooze != null) SnoozeSheet(
        title = toSnooze.title,
        onDismiss = { snoozing = null },
        onPick = { minutes -> snoozing = null; actions.onSnooze(toSnooze, minutes) },
    )
    val toMute = items.firstOrNull { it.id == muteAsk }
    if (toMute != null) ConfirmSheet(
        icon = Icons.Rounded.NotificationsOff,
        eyebrow = stringResource(R.string.inbox_title),
        title = stringResource(R.string.inbox_mute_confirm),
        line = stringResource(R.string.inbox_mute_confirm_line, toMute.app.ifBlank { stringResource(R.string.inbox_title) }),
        confirm = stringResource(R.string.inbox_mute),
        destructive = true,
        onConfirm = { muteAsk = null; actions.onMute(toMute) },
        onDismiss = { muteAsk = null },
    )
}

@Composable
private fun InboxCard(item: InboxItemRow, actions: InboxActions, onMore: () -> Unit) {
    AppCard(padding = PaddingValues(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The state is on the card, not only behind a filter: "what is still waiting" must be readable at a glance.
            StatusPill(
                stateLabel(item.state),
                when (item.state) {
                    "new" -> MaterialTheme.colorScheme.primaryContainer
                    "snoozed" -> MaterialTheme.colorScheme.tertiaryContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerHighest
                },
                when (item.state) {
                    "new" -> MaterialTheme.colorScheme.onPrimaryContainer
                    "snoozed" -> MaterialTheme.colorScheme.onTertiaryContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                // The visible word is the state; the description says that it is the state, not the item's title.
                description = stringResource(R.string.inbox_state_is, stateLabel(item.state)),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                item.app.ifBlank { stringResource(R.string.inbox_title) },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (item.priority == "high") {
                StatusPill(
                    stringResource(R.string.inbox_high),
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(item.title, style = MaterialTheme.typography.titleMedium)
        if (item.body.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                item.body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
            )
        }
        if (item.why.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                item.why,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (item.state == "snoozed" && item.snoozedUntil != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.inbox_snoozed_until, dueLabel(item.snoozedUntil)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        // One primary action, then the rest behind More: four equal buttons hid the only thing most items need (D7).
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { actions.onToTask(item) }, modifier = Modifier.heightIn(min = MinTarget), shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.AddTask, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.inbox_to_task))
            }
            Spacer(Modifier.width(4.dp))
            TextButton(onClick = onMore, modifier = Modifier.heightIn(min = MinTarget)) {
                Text(stringResource(R.string.home_more_label))
            }
        }
    }
}
