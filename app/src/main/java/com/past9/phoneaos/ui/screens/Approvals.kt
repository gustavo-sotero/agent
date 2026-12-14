package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.sidePad
import org.json.JSONObject

/** What an approval would touch, as a badge. It is a label, not a permission check. */
enum class ApprovalRisk { Command, SpendsMoney, Sends, Deletes }

data class ApprovalView(
    val item: ChatItem,
    val approval: Approval,
    val live: Boolean,
    val expired: Boolean,
    val risks: List<ApprovalRisk>,
)

/**
 * The queue over the rows the chat already keeps. A local row is decidable while its waiting turn is alive;
 * a row whose turn died is shown as expired and can only be cleared, because answering it would run nothing.
 */
object Approvals {
    fun views(
        items: List<ChatItem>,
        liveIds: Set<Long>,
        context: android.content.Context? = null,
    ): List<ApprovalView> = items
        .filter { Approval.isApproval(it) }
        .mapNotNull { item ->
            val approval = Approval.of(item, context)
            if (!approval.pending) return@mapNotNull null
            val meta = meta(item)
            val linked = meta.has("rid")
            val live = item.id in liveIds || linked
            ApprovalView(item, approval, live, expired = !live, risks = risks(meta, approval.details))
        }

    fun risks(meta: JSONObject, details: String): List<ApprovalRisk> {
        val named = meta.optString("risk")
        if (named.isNotBlank()) {
            return named.split(',', ' ').mapNotNull { name ->
                when (name.trim().lowercase()) {
                    "command" -> ApprovalRisk.Command
                    "spends", "spendsmoney", "money" -> ApprovalRisk.SpendsMoney
                    "sends", "send" -> ApprovalRisk.Sends
                    "deletes", "delete" -> ApprovalRisk.Deletes
                    else -> null
                }
            }.distinct()
        }
        val text = details.lowercase()
        return buildList {
            if (details.startsWith("$ ")) add(ApprovalRisk.Command)
            if (listOf("pay", "price", "cost", "charge", "buy", "€", "$").any { text.contains(it) && it != "$" }) add(ApprovalRisk.SpendsMoney)
            if (listOf("send ", "email", "message", "post ", "publish", "share").any { text.contains(it) }) add(ApprovalRisk.Sends)
            if (listOf("delete", "remove", "erase", "wipe").any { text.contains(it) }) add(ApprovalRisk.Deletes)
        }
    }

    /** Malformed meta reads as no risk and no flags; rendering never throws. */
    fun meta(item: ChatItem): JSONObject = runCatching { JSONObject(item.meta) }.getOrDefault(JSONObject())
}

data class ApprovalsActions(
    val onBack: () -> Unit = {},
    val onAnswer: (Long, String) -> Unit = { _, _ -> },
    val onClear: (Long) -> Unit = {},
)

/** Everything waiting, with the ones a turn is still waiting on first and the stale ones under a divider. */
@Composable
fun ApprovalsScreen(
    views: List<ApprovalView>,
    actions: ApprovalsActions,
    agentName: String = "Your agent",
    bottomPadding: Dp = 120.dp,
) {
    val live = views.filter { !it.expired }
    val stale = views.filter { it.expired }
    // A tapped card opens the full details sheet; the decision still goes through the same queue callback.
    var detailFor by rememberSaveable { mutableStateOf<Long?>(null) }
    SubScreen(
        title = stringResource(R.string.approvals_title),
        subtitle = stringResource(R.string.approvals_waiting, live.size),
        onBack = actions.onBack,
        topLevel = true,
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(
                start = sidePad(16.dp),
                end = sidePad(16.dp),
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + bottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (views.isEmpty()) {
                item { EmptyState(stringResource(R.string.approvals_empty), stringResource(R.string.approvals_empty_line)) }
            }
            items(live, key = { it.item.id }) { view ->
                PendingApproval(view, agentName, actions.onAnswer, onOpen = { detailFor = view.item.id })
            }
            if (stale.isNotEmpty()) {
                item {
                    Column(Modifier.padding(top = 14.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Spacer(Modifier.height(10.dp))
                        Text(stringResource(R.string.approvals_expired), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(R.string.approvals_expired_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(stale, key = { it.item.id }) { view ->
                    ExpiredApproval(view, actions.onClear)
                }
            }
        }
    }
    views.firstOrNull { it.item.id == detailFor }?.let { view ->
        ApprovalSheet(view.approval, onDecide = { actions.onAnswer(view.item.id, it) }, onDismiss = { detailFor = null })
    }
}

@Composable
private fun PendingApproval(view: ApprovalView, agentName: String, onAnswer: (Long, String) -> Unit, onOpen: () -> Unit) {
    val a = view.approval
    AppCard(onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(a.summary, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            riskBadges(view.risks)
        }
        if (a.details.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            ApprovalBody(a.details, full = false)
        }
        Spacer(Modifier.height(12.dp))
        ApprovalDecisionButtons(onDecide = { onAnswer(view.item.id, it) }, enabled = view.live)
    }
}

@Composable
private fun ExpiredApproval(view: ApprovalView, onClear: (Long) -> Unit) {
    AppCard(container = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(view.approval.summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            riskBadges(view.risks)
        }
        TextButton(onClick = { onClear(view.item.id) }, modifier = Modifier.padding(top = 4.dp)) {
            Text(stringResource(R.string.approvals_clear))
        }
    }
}

@Composable
private fun riskBadges(risks: List<ApprovalRisk>) {
    if (risks.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        risks.forEach { risk ->
            val label = when (risk) {
                ApprovalRisk.Command -> R.string.approvals_risk_command
                ApprovalRisk.SpendsMoney -> R.string.approvals_risk_spends
                ApprovalRisk.Sends -> R.string.approvals_risk_sends
                ApprovalRisk.Deletes -> R.string.approvals_risk_deletes
            }
            // Likely, not certain: the copy says so and nothing is granted or blocked by the badge.
            Text(
                stringResource(label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}
