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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.policy.ApprovalStore
import com.past9.phoneaos.policy.PolicyDocument
import com.past9.phoneaos.policy.PolicyModel
import com.past9.phoneaos.policy.PolicyRule
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.ChoiceChips
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetHead
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AutonomyState(
    val policy: PolicyDocument = PolicyDocument(),
    val paused: Boolean = false,
    val approvals: List<ApprovalStore.Approval> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

data class AutonomyActions(
    val onBack: () -> Unit = {},
    val onSetPaused: (Boolean) -> Unit = {},
    val onRespond: (String, String) -> Unit = { _, _ -> },
    val onAddRule: (PolicyRule) -> Unit = {},
    val onDeleteRule: (String) -> Unit = {},
)

@Composable
fun AutonomyScreen(state: AutonomyState, actions: AutonomyActions) {
    var adding by remember { mutableStateOf(false) }
    SubScreen(stringResource(R.string.autonomy_title), stringResource(R.string.autonomy_sub), actions.onBack) { pad ->
        DetailColumn(pad) {
            if (state.loading) {
                com.past9.phoneaos.ui.LoadingState(Modifier.testTag("autonomy-loading"))
                return@DetailColumn
            }
            ServerLine(state.error, isError = true)
            ServerLine(state.notice)
            AppCard(modifier = Modifier.testTag("autonomy-kill")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (state.paused) Icons.Rounded.PauseCircle else Icons.Rounded.PlayCircle, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.autonomy_kill_title), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.autonomy_kill_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = state.paused, onCheckedChange = actions.onSetPaused,
                        modifier = Modifier.testTag("autonomy-pause-switch"),
                    )
                }
                Spacer(Modifier.height(6.dp))
                LocalOnlyTag()
            }
            SectionHeader(stringResource(R.string.autonomy_policy_title), stringResource(R.string.autonomy_policy_line, state.policy.version, state.policy.rules.size), Modifier.padding(start = 4.dp, top = 6.dp))
            if (state.policy.rules.isEmpty()) {
                AppCard(modifier = Modifier.testTag("autonomy-no-rules")) {
                    Text(stringResource(R.string.autonomy_no_rules), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("autonomy-rules")) {
                    state.policy.rules.forEachIndexed { index, rule ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        RuleRow(rule, onDelete = { actions.onDeleteRule(rule.id) })
                    }
                }
            }
            OutlinedButton(onClick = { adding = true }, modifier = Modifier.heightIn(min = MinTarget).testTag("autonomy-add-rule")) {
                Icon(Icons.Rounded.Add, null, Modifier.width(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.autonomy_add_rule))
            }
            SectionHeader(stringResource(R.string.autonomy_approvals_title), null, Modifier.padding(start = 4.dp, top = 6.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("autonomy-approvals")) {
                if (state.approvals.isEmpty()) {
                    Text(stringResource(R.string.autonomy_approvals_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.approvals.forEachIndexed { index, approval ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("approval-row-${approval.id}")) {
                            Text("${approval.tool} · ${approval.id}", style = MaterialTheme.typography.titleSmall)
                            Text(approval.action, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.autonomy_approval_state, approval.state), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (approval.state == "pending") {
                                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { actions.onRespond(approval.id, "approve") }, modifier = Modifier.heightIn(min = MinTarget).testTag("approval-approve-${approval.id}")) {
                                        Text(stringResource(R.string.autonomy_approve))
                                    }
                                    TextButton(onClick = { actions.onRespond(approval.id, "deny") }, modifier = Modifier.heightIn(min = MinTarget).testTag("approval-deny-${approval.id}")) {
                                        Text(stringResource(R.string.autonomy_deny))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (adding) {
        AddRuleSheet(
            existing = state.policy.rules.map { it.id }.toSet(),
            onDismiss = { adding = false },
            onAdd = { rule -> actions.onAddRule(rule); adding = false },
        )
    }
}

@Composable
private fun RuleRow(rule: PolicyRule, onDelete: () -> Unit) {
    val caps = rule.limits?.let { l ->
        listOfNotNull(
            l.moneyCents?.let { "money $it" }, l.tokens?.let { "tokens $it" },
            l.messages?.let { "messages $it" }, l.jobsPerDay?.let { "jobs/day $it" },
        ).joinToString(", ").takeIf { it.isNotBlank() }
    }
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp).testTag("rule-row-${rule.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${rule.id} · ${rule.decision.uppercase()}", style = MaterialTheme.typography.titleSmall)
                val scope = listOfNotNull(rule.scope, rule.target, rule.tool, rule.action?.takeIf { it.isNotBlank() }).joinToString(" / ")
                Text(scope, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.autonomy_rule_ttl_line, rule.approvalTtlS, rule.onTimeout), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (caps != null) Text(stringResource(R.string.autonomy_rule_caps, caps), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                rule.quietHours?.let { q ->
                    Text(stringResource(R.string.autonomy_rule_quiet, q.start, q.end, q.timezone), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            IconButton(onClick = onDelete, modifier = Modifier.testTag("rule-delete-${rule.id}")) {
                Icon(Icons.Rounded.Close, stringResource(R.string.autonomy_rule_delete))
            }
        }
    }
}

@Composable
private fun AddRuleSheet(existing: Set<String>, onDismiss: () -> Unit, onAdd: (PolicyRule) -> Unit) {
    var id by remember { mutableStateOf("") }
    var scope by remember { mutableStateOf("tool") }
    var target by remember { mutableStateOf("") }
    var tool by remember { mutableStateOf("") }
    var action by remember { mutableStateOf("") }
    var decision by remember { mutableStateOf("ask") }
    var ttl by remember { mutableStateOf("900") }
    var invalid by remember { mutableStateOf<String?>(null) }
    val invalidTemplate = stringResource(R.string.autonomy_rule_invalid)
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("autonomy-rule-dismiss")) { Icon(Icons.Rounded.Close, stringResource(R.string.ui_cancel)) }
                Spacer(Modifier.width(6.dp))
                SheetHead(Icons.Rounded.Shield, stringResource(R.string.autonomy_policy_title), stringResource(R.string.autonomy_add_rule))
            }
            AppTextField(id, { id = it }, Modifier.fillMaxWidth().testTag("rule-id"), label = { Text(stringResource(R.string.autonomy_rule_id)) }, singleLine = true)
            Text(stringResource(R.string.autonomy_rule_scope), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
            ChoiceChips(listOf("global", "agent", "routine", "tool").map { Triple(it, it, null) }, scope, { scope = it })
            AppTextField(target, { target = it }, Modifier.fillMaxWidth().testTag("rule-target"), label = { Text(stringResource(R.string.autonomy_rule_target)) }, singleLine = true)
            AppTextField(tool, { tool = it }, Modifier.fillMaxWidth().testTag("rule-tool"), label = { Text(stringResource(R.string.autonomy_rule_tool)) }, singleLine = true)
            AppTextField(action, { action = it }, Modifier.fillMaxWidth().testTag("rule-action"), label = { Text(stringResource(R.string.autonomy_rule_action)) }, singleLine = true)
            Text(stringResource(R.string.autonomy_rule_decision), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
            ChoiceChips(listOf("allow", "ask", "deny").map { Triple(it, it, null) }, decision, { decision = it })
            AppTextField(ttl, { ttl = it }, Modifier.fillMaxWidth().testTag("rule-ttl"), label = { Text(stringResource(R.string.autonomy_rule_ttl)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                supportingText = invalid?.let { { Text(it) } })
            Button(
                onClick = {
                    val cleanId = id.trim()
                    val cleanTarget = target.trim().takeIf { it.isNotBlank() }
                    val cleanTool = tool.trim().takeIf { it.isNotBlank() }
                    val cleanAction = action.trim().takeIf { it.isNotBlank() }
                    val ttlValue = ttl.trim().toIntOrNull()
                    val problem = when {
                        cleanId.isBlank() || cleanId in existing -> "rule id is required and unique"
                        scope in setOf("agent", "routine") && cleanTarget == null -> "scope $scope needs a target"
                        scope == "tool" && cleanTool == null && cleanTarget == null -> "tool scope needs tool or target"
                        ttlValue == null || ttlValue !in 60..86400 -> "TTL must be 60 to 86400 seconds"
                        else -> null
                    }
                    if (problem != null) {
                        invalid = invalidTemplate.format(problem)
                    } else {
                        onAdd(PolicyRule(cleanId, scope, if (scope == "global") null else cleanTarget, cleanTool, cleanAction, decision, approvalTtlS = ttlValue!!))
                    }
                },
                enabled = id.isNotBlank(),
                modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 8.dp).testTag("rule-save"),
            ) { Text(stringResource(R.string.autonomy_save_rule)) }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun AutonomyRoute(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bump by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val loaded = rememberLoaded(bump) {
        val settings = App.graph(ctx).settings
        val store = PolicyStore(settings)
        AutonomyState(store.document(), store.paused("global"), ApprovalStore(settings).list())
    }
    val state = loaded?.copy(error = error) ?: AutonomyState(loading = true)
    AutonomyScreen(state, AutonomyActions(
        onBack = onBack,
        onSetPaused = { on ->
            scope.launch {
                error = null
                withContext(Dispatchers.IO) {
                    val store = PolicyStore(App.graph(ctx).settings)
                    if (on) store.pause("global") else store.resume("global")
                }
                bump++
            }
        },
        onRespond = { id, decision ->
            scope.launch {
                error = null
                val failure = withContext(Dispatchers.IO) {
                    try { ApprovalStore(App.graph(ctx).settings).respond(id, decision).exceptionOrNull()?.message }
                    catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                if (failure != null) error = failure
                bump++
            }
        },
        onAddRule = { rule ->
            scope.launch {
                error = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        val store = PolicyStore(App.graph(ctx).settings)
                        val doc = store.document()
                        store.saveVersioned(doc.rules + rule)
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                if (failure != null) error = failure
                bump++
            }
        },
        onDeleteRule = { id ->
            scope.launch {
                error = null
                withContext(Dispatchers.IO) {
                    val store = PolicyStore(App.graph(ctx).settings)
                    val doc = store.document()
                    store.saveVersioned(doc.rules.filterNot { it.id == id })
                }
                bump++
            }
        },
    ))
}
