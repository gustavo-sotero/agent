package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import com.past9.phoneaos.ui.AppFilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class RoomRowView(
    val id: String, val title: String, val objective: String, val status: String,
    val agentCount: Int, val maxAgents: Int, val budgetCents: Int, val spentCents: Int,
    val turnsUsed: Int, val maxTurns: Int, val createdAt: String,
)
data class RoomAgentRow(val id: String, val name: String, val role: String, val status: String, val model: String, val memoryScope: String, val costCents: Int, val turns: Int)
data class RoomTaskRow(val id: String, val title: String, val owner: String, val status: String, val instructions: String)
data class RoomMessageRow(val id: String, val sender: String, val text: String, val createdAt: String)
data class RoomFileRow(val name: String, val sizeBytes: Long, val owner: String)
data class RoomDetailView(
    val room: RoomRowView,
    val agents: List<RoomAgentRow>,
    val tasks: List<RoomTaskRow>,
    val messages: List<RoomMessageRow>,
    val files: List<RoomFileRow>,
)
data class RoomsState(
    val configured: Boolean = false,
    val loading: Boolean = true,
    val rooms: List<RoomRowView> = emptyList(),
    val selected: RoomDetailView? = null,
    val busy: Boolean = false,
    val error: String? = null,
)
data class RoomsActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onOpen: (String) -> Unit = {},
    val onClose: () -> Unit = {},
    val onPause: (String) -> Unit = {},
    val onResume: (String) -> Unit = {},
    val onCancel: (String) -> Unit = {},
    val onCreate: (String, String, Int) -> Unit = { _, _, _ -> },
    val onSendMessage: (String, String) -> Unit = { _, _ -> },
    val onAddAgent: (String, String, String) -> Unit = { _, _, _ -> },
)

private fun money(cents: Int): String = String.format(java.util.Locale.US, "%.2f", cents / 100.0)

@Composable
fun RoomsScreen(state: RoomsState, actions: RoomsActions, onOpenServer: (() -> Unit)? = null) {
    if (!state.loading && !state.configured) {
        ServerDisabledScreen(stringResource(R.string.rooms_title), actions.onBack, onOpenServer)
        return
    }
    var cancelling by remember { mutableStateOf<RoomRowView?>(null) }
    SubScreen(stringResource(R.string.rooms_title), stringResource(R.string.rooms_sub), actions.onBack) { pad ->
        DetailColumn(pad) {
            if (state.loading) {
                com.past9.phoneaos.ui.LoadingState(Modifier.testTag("rooms-loading"))
                return@DetailColumn
            }
            ServerLine(state.error, isError = true)
            Text(stringResource(R.string.rooms_local_delegation_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
            val selected = state.selected
            if (selected != null) {
                RoomDetail(state, selected, actions, onCancelRequest = { cancelling = selected.room })
                return@DetailColumn
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.rooms_count, state.rooms.size), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(start = 4.dp))
                TextButton(onClick = actions.onRefresh, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("rooms-refresh")) { Text(stringResource(R.string.mail_refresh)) }
            }
            var newTitle by remember { mutableStateOf("") }
            var newObjective by remember { mutableStateOf("") }
            var newMaxAgents by remember { mutableStateOf("4") }
            AppCard(modifier = Modifier.fillMaxWidth().testTag("rooms-create-card")) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.rooms_create), style = MaterialTheme.typography.titleSmall)
                    AppTextField(newTitle, { newTitle = it.take(160) }, Modifier.fillMaxWidth().testTag("rooms-create-title"), singleLine = true, label = { Text(stringResource(R.string.rooms_title_label)) })
                    AppTextField(newObjective, { newObjective = it.take(4000) }, Modifier.fillMaxWidth().testTag("rooms-create-objective"), label = { Text(stringResource(R.string.rooms_objective_label)) })
                    AppTextField(newMaxAgents, { newMaxAgents = it.filter(Char::isDigit).take(1) }, Modifier.fillMaxWidth().testTag("rooms-create-max-agents"), singleLine = true, label = { Text(stringResource(R.string.rooms_max_agents_label)) })
                    Button(
                        onClick = {
                            actions.onCreate(newTitle.trim(), newObjective.trim(), newMaxAgents.toIntOrNull() ?: 4)
                            newTitle = ""; newObjective = ""; newMaxAgents = "4"
                        },
                        enabled = !state.busy && newTitle.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).testTag("rooms-create-submit"),
                    ) { Text(stringResource(R.string.rooms_create_submit)) }
                }
            }
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("rooms-list")) {
                if (state.rooms.isEmpty()) {
                    Text(stringResource(R.string.rooms_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.rooms.forEachIndexed { index, room ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("room-row-${room.id}")) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Groups, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(room.title.ifBlank { room.id }, style = MaterialTheme.typography.titleSmall)
                                    Text(stringResource(R.string.rooms_status, room.status), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (room.objective.isNotBlank()) Text(room.objective, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.rooms_agents_cap, room.agentCount, room.maxAgents), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.rooms_cost_line, money(room.spentCents), money(room.budgetCents), room.turnsUsed, room.maxTurns), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { actions.onOpen(room.id) }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("room-open-${room.id}")) { Text(stringResource(R.string.rooms_open)) }
                                if (room.status != "cancelled" && room.status != "closed") {
                                    if (room.status == "paused") TextButton(onClick = { actions.onResume(room.id) }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("room-resume-${room.id}")) {
                                        Icon(Icons.Rounded.PlayArrow, null, Modifier.width(16.dp)); Text(stringResource(R.string.rooms_resume))
                                    } else TextButton(onClick = { actions.onPause(room.id) }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("room-pause-${room.id}")) {
                                        Icon(Icons.Rounded.Pause, null, Modifier.width(16.dp)); Text(stringResource(R.string.rooms_pause))
                                    }
                                    TextButton(onClick = { cancelling = room }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("room-cancel-${room.id}")) {
                                        Icon(Icons.Rounded.Delete, null, Modifier.width(16.dp)); Text(stringResource(R.string.rooms_cancel))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    cancelling?.let { room ->
        ConfirmSheet(
            Icons.Rounded.Delete, stringResource(R.string.rooms_title), stringResource(R.string.rooms_cancel_title),
            stringResource(R.string.rooms_cancel_body), confirm = stringResource(R.string.rooms_cancel_confirm),
            onConfirm = { cancelling = null; actions.onCancel(room.id) }, onDismiss = { cancelling = null },
            cancel = stringResource(R.string.ui_cancel), destructive = true,
        )
    }
}

@Composable
private fun RoomDetail(state: RoomsState, d: RoomDetailView, actions: RoomsActions, onCancelRequest: () -> Unit) {
    val room = d.room
    TextButton(onClick = actions.onClose, modifier = Modifier.heightIn(min = MinTarget).testTag("room-back")) { Text(stringResource(R.string.rooms_back_list)) }
    AppCard(modifier = Modifier.testTag("room-detail")) {
        Text(room.title.ifBlank { room.id }, style = MaterialTheme.typography.titleMedium)
        if (room.objective.isNotBlank()) Text(room.objective, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.rooms_status, room.status), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.rooms_agents_cap, d.agents.size, room.maxAgents), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.rooms_cost_line, money(room.spentCents), money(room.budgetCents), room.turnsUsed, room.maxTurns), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (room.status == "paused") TextButton(onClick = { actions.onResume(room.id) }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("room-detail-resume")) {
                Icon(Icons.Rounded.PlayArrow, null, Modifier.width(16.dp)); Text(stringResource(R.string.rooms_resume))
            } else if (room.status != "cancelled" && room.status != "closed") TextButton(onClick = { actions.onPause(room.id) }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("room-detail-pause")) {
                Icon(Icons.Rounded.Pause, null, Modifier.width(16.dp)); Text(stringResource(R.string.rooms_pause))
            }
            if (room.status != "cancelled" && room.status != "closed") TextButton(onClick = onCancelRequest, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("room-detail-cancel")) {
                Icon(Icons.Rounded.Delete, null, Modifier.width(16.dp)); Text(stringResource(R.string.rooms_cancel))
            }
        }
    }
    SectionHeader(stringResource(R.string.rooms_agents_title), stringResource(R.string.rooms_agent_cap_note), Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("room-agents")) {
        if (d.agents.isEmpty()) Text(stringResource(R.string.rooms_agents_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        else d.agents.forEachIndexed { index, a ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("room-agent-${a.id}")) {
                Text(a.name.ifBlank { a.id } + " · " + a.role, style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.rooms_agent_line, a.status, a.model.ifBlank { "-" }, a.memoryScope, money(a.costCents), a.turns), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (d.room.status != "closed" && d.room.status != "cancelled") {
            var agentName by remember(d.room.id) { mutableStateOf("") }
            var agentRole by remember(d.room.id) { mutableStateOf("specialist") }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.rooms_add_agent), style = MaterialTheme.typography.titleSmall)
                AppTextField(agentName, { agentName = it.take(120) }, Modifier.fillMaxWidth().testTag("room-agent-name"), singleLine = true, label = { Text(stringResource(R.string.rooms_agent_name)) })
                Text(stringResource(R.string.rooms_agent_role), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("leader", "specialist").forEach { option ->
                        AppFilterChip(
                            selected = agentRole == option,
                            onClick = { agentRole = option },
                            label = { Text(option) },
                            modifier = Modifier.testTag("room-agent-role-$option"),
                        )
                    }
                }
                Button(
                    onClick = { actions.onAddAgent(d.room.id, agentName.trim(), agentRole); agentName = "" },
                    enabled = !state.busy && agentName.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).testTag("room-agent-add"),
                ) { Text(stringResource(R.string.rooms_add_agent)) }
            }
        }
    }
    SectionHeader(stringResource(R.string.rooms_tasks_title), null, Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("room-tasks")) {
        if (d.tasks.isEmpty()) Text(stringResource(R.string.rooms_tasks_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        else d.tasks.forEachIndexed { index, t ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("room-task-${t.id}")) {
                Text(t.title, style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.rooms_task_line, t.status, t.owner.ifBlank { "-" }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (t.instructions.isNotBlank()) Text(t.instructions, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    SectionHeader(stringResource(R.string.rooms_messages_title), stringResource(R.string.rooms_messages_sub), Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("room-messages")) {
        if (d.messages.isEmpty()) Text(stringResource(R.string.rooms_messages_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        else d.messages.forEachIndexed { index, m ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("room-message-${m.id}")) {
                Text("${m.sender.ifBlank { "room" }} · ${shortStamp(m.createdAt)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Text(m.text, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (d.room.status != "closed" && d.room.status != "cancelled") {
            var message by remember(d.room.id) { mutableStateOf("") }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AppTextField(message, { message = it.take(4000) }, Modifier.fillMaxWidth().testTag("room-compose-text"), label = { Text(stringResource(R.string.rooms_compose_label)) })
                Button(
                    onClick = { actions.onSendMessage(d.room.id, message.trim()); message = "" },
                    enabled = !state.busy && message.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).testTag("room-message-send"),
                ) { Text(stringResource(R.string.rooms_send)) }
            }
        }
    }
    SectionHeader(stringResource(R.string.rooms_files_title), null, Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("room-files")) {
        if (d.files.isEmpty()) Text(stringResource(R.string.rooms_files_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        else d.files.forEachIndexed { index, f ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(stringResource(R.string.rooms_file_line, f.name, f.sizeBytes, f.owner.ifBlank { "-" }), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
}

object RoomsParse {
    fun room(o: JSONObject): RoomRowView = RoomRowView(
        id = o.optString("id"), title = o.optString("title"), objective = o.optString("objective"), status = o.optString("status"),
        agentCount = o.optInt("agentCount"), maxAgents = o.optInt("maxAgents", 4),
        budgetCents = o.optInt("budgetCents"), spentCents = o.optInt("spentCents"),
        turnsUsed = o.optInt("turnsUsed"), maxTurns = o.optInt("maxTurns"), createdAt = o.optString("createdAt"),
    )

    fun rooms(root: JSONObject): List<RoomRowView> {
        val arr = root.optJSONArray("rooms") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { room(it) } }
    }

    fun detail(root: JSONObject): RoomDetailView? {
        val roomObj = root.optJSONObject("room") ?: return null
        val agents = mutableListOf<RoomAgentRow>()
        root.optJSONArray("agents")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { o ->
                agents += RoomAgentRow(o.optString("id"), o.optString("name"), o.optString("role"), o.optString("status"),
                    o.optString("model").takeIf { it.isNotBlank() && it != "null" }.orEmpty(), o.optString("memoryScope"), o.optInt("costCents"), o.optInt("turns"))
            }
        }
        val tasks = mutableListOf<RoomTaskRow>()
        root.optJSONArray("tasks")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { o ->
                tasks += RoomTaskRow(o.optString("id"), o.optString("title"), o.optString("ownerId").ifBlank { o.optString("owner") },
                    o.optString("status"), o.optString("instructions").ifBlank { o.optString("notes") })
            }
        }
        val messages = mutableListOf<RoomMessageRow>()
        root.optJSONArray("messages")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { o ->
                messages += RoomMessageRow(o.optString("id"), o.optString("senderAgentId").ifBlank { o.optString("senderType").ifBlank { o.optString("senderId").ifBlank { o.optString("agentId") } } },
                    o.optString("text").ifBlank { o.optString("content") }, o.optString("createdAt"))
            }
        }
        val files = mutableListOf<RoomFileRow>()
        root.optJSONArray("sharedFiles")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { o ->
                files += RoomFileRow(o.optString("name"), o.optLong("sizeBytes"), o.optString("ownerId").ifBlank { o.optString("owner") })
            }
        }
        val base = rooms(JSONObject().put("rooms", org.json.JSONArray().put(roomObj))).firstOrNull() ?: room(roomObj)
        val merged = base.copy(agentCount = if (base.agentCount > 0) base.agentCount else agents.size)
        return RoomDetailView(merged, agents, tasks, messages, files)
    }
}

@Composable
fun RoomsRoute(onBack: () -> Unit, onOpenServer: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bump by remember { mutableIntStateOf(0) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val loaded = rememberLoaded(bump) {
        val link = ServerLink(App.graph(ctx).settings)
        if (!link.configured) return@rememberLoaded RoomsState(configured = false, loading = false)
        val client = ServerClient(); val base = link.url!!; val token = link.token!!
        try {
            val list = RoomsParse.rooms(client.request(base, token, "GET", "/rooms"))
            val selected = selectedId?.let { id ->
                val root = client.request(base, token, "GET", "/rooms/${java.net.URLEncoder.encode(id, "UTF-8")}")
                RoomsParse.detail(root) ?: list.firstOrNull { it.id == id }?.let { RoomDetailView(it, emptyList(), emptyList(), emptyList(), emptyList()) }
            }
            RoomsState(configured = true, loading = false, rooms = list, selected = selected)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            RoomsState(configured = true, loading = false, error = e.message ?: e.javaClass.simpleName)
        }
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error) ?: RoomsState(configured = true, loading = true)
    fun action(id: String, verb: String, body: JSONObject? = null, selectCreated: Boolean = false) {
        scope.launch {
            busy = true; error = null
            withContext(Dispatchers.IO) {
                try {
                    val link = ServerLink(App.graph(ctx).settings)
                    val res = ServerClient().request(link.url!!, link.token!!, "POST", "/rooms/${java.net.URLEncoder.encode(id, "UTF-8")}/$verb", body)
                    if (selectCreated) {
                        val createdId = res.optJSONObject("room")?.optString("id").orEmpty()
                        if (createdId.isNotBlank()) selectedId = createdId
                    }
                    null
                } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            }.also { failure ->
                busy = false
                if (failure != null) error = failure
                bump++
            }
        }
    }
    RoomsScreen(state, RoomsActions(
        onBack = onBack,
        onRefresh = { bump++ },
        onOpen = { selectedId = it; bump++ },
        onClose = { selectedId = null; bump++ },
        onPause = { id -> action(id, "pause") },
        onResume = { id -> action(id, "resume") },
        onCancel = { id -> action(id, "cancel") },
        onCreate = { title, objective, maxAgents ->
            scope.launch {
                busy = true; error = null
                val result = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        val res = ServerClient().request(link.url!!, link.token!!, "POST", "/rooms", JSONObject().put("title", title).put("objective", objective).put("maxAgents", maxAgents.coerceIn(3, 4)))
                        Pair(res.optJSONObject("room")?.optString("id").orEmpty().ifBlank { null }, null)
                    } catch (e: CancellationException) { throw e } catch (e: Exception) {
                        Pair(null, e.message ?: e.javaClass.simpleName)
                    }
                }
                busy = false
                error = result.second
                if (result.first != null) selectedId = result.first
                bump++
            }
        },
        onSendMessage = { id, text -> action(id, "messages", JSONObject().put("content", text)) },
        onAddAgent = { id, name, role ->
            val body = JSONObject().put("name", name)
            if (role.isNotBlank()) body.put("role", role)
            action(id, "agents", body)
        },
    ), onOpenServer = onOpenServer)
}
