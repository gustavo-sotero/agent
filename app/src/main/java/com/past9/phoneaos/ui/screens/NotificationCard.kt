package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.notify.CardAction
import com.past9.phoneaos.notify.CardActions
import com.past9.phoneaos.notify.CardMeta
import com.past9.phoneaos.ui.AgentAvatar
import kotlinx.coroutines.launch
import org.json.JSONObject

private fun routeLabel(ctx: android.content.Context, route: String): String = when {
    route.startsWith("habits") -> ctx.getString(R.string.habits_title)
    route.startsWith("person:") -> ctx.getString(R.string.people_title)
    route == "places" || route.startsWith("places?") -> ctx.getString(R.string.places_title)
    route == "inbox" || route.startsWith("inbox?") -> ctx.getString(R.string.inbox_title)
    route == "tasks" || route.startsWith("tasks?") -> ctx.getString(R.string.tasks_title)
    route == "people" || route.startsWith("people?") -> ctx.getString(R.string.people_title)
    else -> route
}

/** An agent notification card in chat: short first-person text, up to three actions, state, Undo and idea chips. */
@Composable
fun NotificationCardView(
    item: ChatItem,
    meta: JSONObject,
    onSend: (String) -> Unit = {},
    onOpenRoute: ((String) -> Unit)? = null,
    agentName: String = "",
    onAction: ((String) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val actions = remember(item.meta) { CardMeta.actions(meta) }
    val ideas = remember(item.meta) {
        meta.optJSONArray("ideas")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty()
    }
    val state = meta.optString("state", "open")
    val stateLabel = meta.optString("stateLabel")
    val route = meta.optString("route").takeIf { it.isNotBlank() && it != "null" }
    val canUndo = meta.optJSONObject("undo") != null
    val mascot = remember { runCatching { App.graph(ctx).settings.state.value.mascot }.getOrNull() }
    fun perform(actionId: String) {
        if (onAction != null) onAction(actionId) else scope.launch { CardActions.perform(ctx, item.id, actionId) }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().testTag("notification-card-${item.id}"),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AgentAvatar(working = false, size = 24.dp, mascot = mascot)
                Text(agentName.ifBlank { ctx.getString(R.string.chat_your_agent) }, style = MaterialTheme.typography.labelLarge)
            }
            Text(meta.optString("text").ifBlank { item.text }, style = MaterialTheme.typography.bodyLarge)
            if (stateLabel.isNotBlank() && stateLabel != meta.optString("text")) {
                Text(stateLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val primary = actions.filter { !it.secondary }.take(3)
            val secondary = actions.filter { it.secondary }.take(2)
            val shown = if (state == "open") primary + secondary else primary
            if (shown.isNotEmpty()) {
                shown.forEach { action: CardAction ->
                    TextButton(onClick = { perform(action.id) }, enabled = state == "open" || action.kind == "seen") {
                        Text(action.label)
                    }
                }
            }
            if (canUndo) {
                TextButton(onClick = { perform("undo") }) { Text(ctx.getString(R.string.notification_undo)) }
            }
            if (ideas.isNotEmpty() && state == "open") {
                ideas.take(3).forEach { idea ->
                    TextButton(onClick = { onSend(idea) }) { Text(idea) }
                }
            }
            if (route != null && onOpenRoute != null) {
                TextButton(onClick = { onOpenRoute(route) }) { Text(routeLabel(ctx, route)) }
            }
            Spacer(Modifier.height(1.dp))
        }
    }
}
