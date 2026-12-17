package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.past9.phoneaos.ui.AppTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.AgentProfile
import com.past9.phoneaos.data.PinnedAgent
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.DrawerMenuButton
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SheetHead
import com.past9.phoneaos.ui.theme.Eyebrow

/** User-side actions on the visible named agent team. Agents themselves never call any of these. */
data class AgentTeamActions(
    val onAdd: (AgentProfile) -> Unit = {},
    val onSave: (AgentProfile) -> Unit = {},
    val onDelete: (String) -> Unit = {},
    val onToggle: (AgentProfile, Boolean) -> Unit = { _, _ -> },
    val onTogglePinned: (PinnedAgent, Boolean) -> Unit = { _, _ -> },
    val onDropPinned: (PinnedAgent) -> Unit = {},
    val onBack: (() -> Unit)? = null,
)

/**
 * Agents: the visible named team. Each profile/pinned helper is one agent with a role, standing instructions,
 * memory scope, model, avatar and an on/off switch; only the person edits, turns off or drops them.
 */
@Composable
fun AgentsScreen(
    agents: List<AgentProfile>,
    pinned: List<PinnedAgent> = emptyList(),
    actions: AgentTeamActions = AgentTeamActions(),
    bottomPadding: Dp = 24.dp,
) {
    val cs = MaterialTheme.colorScheme
    val named = agents.filter { !it.name.equals(AgentProfile.GENERAL, true) }
    var editing by remember { mutableStateOf<AgentProfile?>(null) }
    var creating by remember { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (actions.onBack != null) IconButton(onClick = actions.onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null) }
                else DrawerMenuButton()
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(stringResource(R.string.agents_title), style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(R.string.agents_sub), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                TextButton(
                    onClick = { creating = true }, modifier = Modifier.heightIn(min = MinTarget).testTag("agents-add"),
                ) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.agents_new))
                }
            }
        }
        if (named.isEmpty() && pinned.isEmpty()) {
            item {
                Text(stringResource(R.string.profiles_first), modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
            }
        }
        items(named, key = { it.id }) { p ->
            AgentCard(p, onEdit = { editing = p }, onToggle = { on -> actions.onToggle(p, on) })
        }
        if (pinned.isNotEmpty()) {
            item {
                Text(stringResource(R.string.helpers_kept_eyebrow), style = Eyebrow, color = cs.primary, modifier = Modifier.padding(start = 4.dp, top = 10.dp))
            }
            items(pinned, key = { "pin-${it.id}" }) { a ->
                PinnedAgentCard(a, onToggle = { on -> actions.onTogglePinned(a, on) }, onDrop = { actions.onDropPinned(a) })
            }
        }
    }
    if (creating) {
        AgentEditorSheet(
            initial = null, onDismiss = { creating = false },
            onSave = { p -> actions.onAdd(p); creating = false },
            onDelete = null,
        )
    }
    editing?.let { current ->
        AgentEditorSheet(
            initial = current, onDismiss = { editing = null },
            onSave = { p -> actions.onSave(p); editing = null },
            onDelete = { actions.onDelete(current.id); editing = null },
        )
    }
}

@Composable
private fun AgentCard(a: AgentProfile, onEdit: () -> Unit, onToggle: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val tones = profileTones(a.color)
    Surface(
        onClick = onEdit, shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().testTag("agent-row-${a.id}"),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            AgentAvatar(a, tones)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(a.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(a.role.ifBlank { stringResource(R.string.agents_role) }, stringResource(R.string.settings_model) + ": " + a.model.ifBlank { stringResource(R.string.main_model_default) }).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (a.instructions.isNotBlank()) Text(a.instructions, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.agents_memory_scope) + ": " + a.memoryScope, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Switch(checked = a.enabled, onCheckedChange = onToggle, modifier = Modifier.testTag("agent-toggle-${a.id}"))
            }
        }
    }
}

@Composable
private fun AgentAvatar(a: AgentProfile, tones: Pair<androidx.compose.ui.graphics.Color, androidx.compose.ui.graphics.Color>) {
    androidx.compose.foundation.layout.Box(
        Modifier.size(44.dp).clip(CircleShape).background(tones.first),
        contentAlignment = Alignment.Center,
    ) {
        Text(a.avatar.ifBlank { a.name.take(1).uppercase() }, style = MaterialTheme.typography.titleMedium, color = tones.second)
    }
}

@Composable
private fun PinnedAgentCard(a: PinnedAgent, onToggle: (Boolean) -> Unit, onDrop: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth().testTag("pinned-row-${a.id}")) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(a.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOf(a.role.ifBlank { stringResource(R.string.agents_role) }, a.model.ifBlank { stringResource(R.string.main_model_default) }).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                Text(a.summary, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Switch(checked = a.enabled, onCheckedChange = onToggle, modifier = Modifier.testTag("pinned-toggle-${a.id}"))
            IconButton(onClick = onDrop) { Icon(Icons.Rounded.Close, stringResource(R.string.profiles_delete)) }
        }
    }
}

/**
 * Editor for one named agent. Profiles stay the same storage; these fields are additive, so an older profile
 * simply opens with defaults (role blank, memory scope all, enabled true).
 */
@Composable
fun AgentEditorSheet(initial: AgentProfile?, onDismiss: () -> Unit, onSave: (AgentProfile) -> Unit, onDelete: (() -> Unit)?) {
    val cs = MaterialTheme.colorScheme
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var role by remember(initial) { mutableStateOf(initial?.role.orEmpty()) }
    var instructions by remember(initial) { mutableStateOf(initial?.instructions.orEmpty()) }
    var memoryScope by remember(initial) { mutableStateOf(initial?.memoryScope ?: "all") }
    var model by remember(initial) { mutableStateOf(initial?.model.orEmpty()) }
    var avatar by remember(initial) { mutableStateOf(initial?.avatar.orEmpty()) }
    var color by remember(initial) { mutableStateOf(initial?.color ?: "iris") }
    var enabled by remember(initial) { mutableStateOf(initial?.enabled ?: true) }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("agent-editor-dismiss")) { Icon(Icons.Rounded.Close, stringResource(R.string.ui_cancel)) }
                Spacer(Modifier.width(6.dp))
                SheetHead(Icons.Rounded.Groups, stringResource(R.string.agents_title), if (initial == null) stringResource(R.string.agents_new) else name)
            }
            Spacer(Modifier.height(12.dp))
            AppTextField(name, { name = it }, label = { Text(stringResource(R.string.profiles_name)) }, modifier = Modifier.fillMaxWidth().testTag("agent-name"), singleLine = true)
            Spacer(Modifier.height(8.dp))
            AppTextField(role, { role = it }, label = { Text(stringResource(R.string.agents_role)) }, modifier = Modifier.fillMaxWidth().testTag("agent-role"), singleLine = true)
            Spacer(Modifier.height(8.dp))
            AppTextField(instructions, { instructions = it }, label = { Text(stringResource(R.string.agents_instructions)) }, modifier = Modifier.fillMaxWidth().testTag("agent-instructions"), minLines = 3, maxLines = 6)
            Spacer(Modifier.height(8.dp))
            AppTextField(memoryScope, { memoryScope = it }, label = { Text(stringResource(R.string.agents_memory_scope)) }, modifier = Modifier.fillMaxWidth().testTag("agent-memory-scope"), singleLine = true)
            Spacer(Modifier.height(8.dp))
            AppTextField(model, { model = it }, label = { Text(stringResource(R.string.settings_model)) }, modifier = Modifier.fillMaxWidth().testTag("agent-model"), singleLine = true)
            Spacer(Modifier.height(8.dp))
            AppTextField(avatar, { avatar = it }, label = { Text(stringResource(R.string.agents_avatar)) }, modifier = Modifier.fillMaxWidth().testTag("agent-avatar"), singleLine = true)
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.profiles_colour), style = Eyebrow, color = cs.primary)
            Spacer(Modifier.height(6.dp))
            ColorSwatches(color) { color = it }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (enabled) R.string.agents_on else R.string.agents_off), modifier = Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = { enabled = it }, modifier = Modifier.testTag("agent-enabled"))
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    val base = initial ?: AgentProfile(id = "p" + java.util.UUID.randomUUID().toString().take(8), name = name.trim(), color = color)
                    onSave(base.copy(name = name.trim().take(80), role = role.trim().take(80), instructions = instructions.take(4000),
                        memoryScope = memoryScope.trim().ifBlank { "all" }.take(200), model = model.trim().take(120), avatar = avatar.trim().take(32), color = color, enabled = enabled))
                },
                enabled = name.isNotBlank(), shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().height(52.dp).testTag("agent-save"),
            ) { Text(stringResource(R.string.profiles_save)) }
            if (onDelete != null) {
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = onDelete, modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).testTag("agent-delete")) { Text(stringResource(R.string.profiles_delete)) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
