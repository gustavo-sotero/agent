package com.past9.phoneaos.ui.cards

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import com.past9.phoneaos.plan.PlanPreview
import com.past9.phoneaos.plan.Proposal
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.theme.Eyebrow
import java.time.ZoneId

/**
 * The four things "Plan my day" can be (D2): still working, a day to apply, a failure the person
 * can retry, or a reason planning is not available here (a linked computer owns the day). Nothing
 * is written in any of them.
 */
sealed interface PlanSheetState {
    data object Closed : PlanSheetState
    data object Loading : PlanSheetState
    data class Ready(val preview: PlanPreview) : PlanSheetState
    data class Failed(val message: String) : PlanSheetState
    /** Planning is not available on this phone right now; [linked] names the reason. */
    data class Unavailable(val linked: Boolean) : PlanSheetState
}

/**
 * The day the planner proposes, before anything is written: the blocks in order, the bounds that
 * shape them, what was left out, what an apply would clear, and the sentence the engine refuses to
 * build itself. Apply is off while there is nothing to apply.
 */
@Composable
fun PlanProposalCard(
    date: String,
    proposal: Proposal,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    preview: PlanPreview? = null,
) {
    val zone = ZoneId.systemDefault()
    val context = androidx.compose.ui.platform.LocalContext.current
    fun time(at: Long) = com.past9.phoneaos.system.DateText.time(context, at, zone)
    AppCard(modifier, padding = PaddingValues(18.dp)) {
        Text(stringResource(R.string.home_plan_my_day), style = Eyebrow, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(4.dp))
        Text(date, style = MaterialTheme.typography.titleLarge)
        if (preview != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.plan_count, preview.blocks.size),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val first = preview.firstStart
            val last = preview.lastEnd
            if (first != null && last != null) {
                Text(
                    "${time(first)}–${time(last)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                stringResource(R.string.plan_bounds, com.past9.phoneaos.system.DateText.timeOfDay(context, preview.workStart), com.past9.phoneaos.system.DateText.timeOfDay(context, preview.workEnd), preview.bufferMin),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!preview.calendarRead) {
                Text(
                    stringResource(R.string.plan_calendar_off),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (preview.excluded.isNotEmpty()) {
                Text(
                    stringResource(R.string.plan_excluded, preview.excluded.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            preview.staleClears.forEach { (title, at) ->
                Text(
                    stringResource(R.string.plan_stale_clear, title, time(at)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        if (proposal.blocks.isEmpty()) {
            Text(
                stringResource(R.string.plan_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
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
        Button(
            onClick = onApply,
            enabled = proposal.blocks.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.plan_apply))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(MinTarget)) { Text(stringResource(R.string.ui_close)) }
        }
    }
}

/**
 * The whole "Plan my day" sheet, one state at a time: a failure is never a blank sheet, and a linked
 * computer never gets a local mutation it cannot see.
 */
@Composable
fun PlanSheet(
    state: PlanSheetState,
    onRetry: () -> Unit,
    onWithoutCalendar: () -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (state) {
        is PlanSheetState.Closed -> Unit
        is PlanSheetState.Loading -> AppCard(modifier, padding = PaddingValues(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(14.dp))
                Text(stringResource(R.string.plan_loading), style = MaterialTheme.typography.bodyLarge)
            }
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(MinTarget)) { Text(stringResource(R.string.ui_close)) }
        }
        is PlanSheetState.Failed -> AppCard(modifier, padding = PaddingValues(18.dp)) {
            Text(stringResource(R.string.plan_failed), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(state.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Button(onClick = onRetry, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.plan_retry)) }
            TextButton(onClick = onWithoutCalendar, modifier = Modifier.fillMaxWidth().heightIn(MinTarget)) { Text(stringResource(R.string.plan_without_calendar)) }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(MinTarget)) { Text(stringResource(R.string.ui_close)) }
        }
        is PlanSheetState.Unavailable -> AppCard(modifier, padding = PaddingValues(18.dp)) {
            Text(stringResource(R.string.plan_unavailable), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(if (state.linked) R.string.plan_linked_line else R.string.plan_unavailable_line),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(MinTarget)) { Text(stringResource(R.string.ui_close)) }
        }
        is PlanSheetState.Ready -> PlanProposalCard(
            date = state.preview.date,
            proposal = Proposal(state.preview.blocks, state.preview.notFit),
            onApply = onApply,
            onDismiss = onDismiss,
            modifier = modifier,
            preview = state.preview,
        )
    }
}

/** The sheet host every entry point shares: Home's commitment block and a task's own sheet. */
@Composable
fun PlanSheetHost(
    state: PlanSheetState,
    onRetry: () -> Unit,
    onWithoutCalendar: () -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (state is PlanSheetState.Closed) return
    AgentSheet(onDismiss) {
        PlanSheet(
            state = state,
            onRetry = onRetry,
            onWithoutCalendar = onWithoutCalendar,
            onApply = onApply,
            onDismiss = onDismiss,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
    }
}
