package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddTask
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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

@Composable
fun InboxScreen(
    items: List<InboxItemRow>,
    actions: InboxActions,
    bottomPadding: Dp = 120.dp,
    startFilter: String = "new",
) {
    var filter by rememberSaveable { mutableStateOf(startFilter) }
    val shown = when (filter) {
        "snoozed" -> items.filter(::snoozed)
        "done" -> items.filter(::done)
        else -> items.filter(::waiting)
    }
    SubScreen(stringResource(R.string.inbox_title), stringResource(R.string.inbox_sub), actions.onBack) { pad ->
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
            item {
                Text(
                    stringResource(R.string.inbox_count, shown.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
            if (shown.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.inbox_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                    )
                }
            }
            items(shown, key = { it.id }) { item -> InboxCard(item, actions) }
        }
    }
}

@Composable
private fun InboxCard(item: InboxItemRow, actions: InboxActions) {
    AppCard(padding = PaddingValues(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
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
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Action(item, R.string.inbox_to_task, Icons.Rounded.AddTask) { actions.onToTask(item) }
            Action(item, R.string.inbox_snooze, Icons.Rounded.Schedule) { actions.onSnooze(item, 60) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Action(item, R.string.inbox_archive, Icons.Rounded.Archive) { actions.onArchive(item) }
            Action(item, R.string.inbox_mute, Icons.Rounded.NotificationsOff) { actions.onMute(item) }
        }
    }
}

@Composable
private fun Action(item: InboxItemRow, label: Int, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(icon, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(label))
    }
}
