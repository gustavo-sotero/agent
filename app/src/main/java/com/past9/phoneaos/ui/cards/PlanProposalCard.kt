package com.past9.phoneaos.ui.cards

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.plan.Block
import com.past9.phoneaos.plan.Proposal
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.theme.Eyebrow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The day the planner proposes, before anything is written: the blocks in order and, for what did
 * not fit, the sentence the engine refuses to build itself.
 */
@Composable
fun PlanProposalCard(
    date: String,
    proposal: Proposal,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val zone = ZoneId.systemDefault()
    val hm = DateTimeFormatter.ofPattern("HH:mm")
    fun time(at: Long) = Instant.ofEpochMilli(at).atZone(zone).format(hm)
    AppCard(modifier, padding = PaddingValues(18.dp)) {
        Text(stringResource(R.string.home_plan_my_day), style = Eyebrow, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(4.dp))
        Text(date, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        proposal.blocks.forEachIndexed { i, b: Block ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Text("${i + 1}.", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(28.dp))
                Column(Modifier.weight(1f)) {
                    Text(b.title, style = MaterialTheme.typography.bodyLarge)
                    Text("${time(b.start)}–${time(b.end)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        proposal.naoCabe.forEach { n ->
            Text(
                stringResource(R.string.plan_not_fit, n.task.title, n.neededMin, n.windowMin),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 3.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = onApply, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.plan_apply))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_close)) }
        }
    }
}
