package com.past9.phoneaos.ui.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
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
import com.past9.phoneaos.tools.breakdown.ProposedStep
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.theme.Eyebrow

/**
 * The three answers to a step proposal. The card never writes: a button sends one instruction through the chat, and
 * the agent adds the steps with `task_add`, the same path any other task write takes.
 */
object StepProposal {
    const val ADD_ALL = "add_all"
    const val EDIT = "edit"
    const val FIRST_ONLY = "first_only"

    fun prompt(action: String, title: String, steps: List<ProposedStep>, goalId: Long? = null): String {
        val lines = steps.mapIndexed { i, s -> "${i + 1}. ${line(s)}" }.joinToString("\n")
        val first = steps.firstOrNull()?.let { "1. ${line(it)}" }.orEmpty()
        val goal = goalId?.let { " Keep goal_id $it on every task_add." }.orEmpty()
        return when (action) {
            ADD_ALL -> "Add these ${steps.size} steps to \"$title\" with task_add, in this order, keeping the " +
                "title, estimate_min, difficulty and prereq of each:$goal\n$lines"
            FIRST_ONLY -> "Add only the first step of \"$title\" with task_add, keeping its estimate_min, difficulty " +
                "and prereq, and leave the other proposed steps out:$goal\n$first"
            EDIT -> "Before adding anything, help me edit these proposed steps for \"$title\". Ask me what to change, " +
                "then add the final list with task_add:$goal\n$lines"
            else -> "Help me with the proposed steps for \"$title\":$goal\n$lines"
        }
    }

    private fun line(s: ProposedStep): String = buildString {
        append(s.title)
        append(" · ").append(s.estimateMin).append(" min · ").append(s.difficulty)
        if (s.prereq.isNotBlank()) append(" · after: ").append(s.prereq)
    }
}

/**
 * A proposal from `task_breakdown`: the steps in order, each with its estimate and difficulty, and one tap for all,
 * for editing, or for the first step alone.
 */
@Composable
fun StepProposalCard(title: String, steps: List<ProposedStep>, onAction: (String) -> Unit, modifier: Modifier = Modifier, goalId: Long? = null) {
    val send: (String) -> Unit = { action -> onAction(StepProposal.prompt(action, title, steps, goalId)) }
    AppCard(modifier = modifier, padding = PaddingValues(18.dp)) {
        Text(stringResource(R.string.ui_steps), style = Eyebrow, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        steps.forEachIndexed { i, step ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Text("${i + 1}.", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(24.dp))
                Column(Modifier.weight(1f)) {
                    Text(step.title, style = MaterialTheme.typography.bodyLarge)
                    val sub = listOfNotNull(
                        stringResource(R.string.ui_span_min, step.estimateMin),
                        difficultyLabel(step.difficulty),
                        step.prereq.takeIf { it.isNotBlank() }?.let { "→ $it" },
                    ).joinToString(" · ")
                    Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (i < steps.lastIndex) Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(16.dp))
        Button(onClick = { send(StepProposal.ADD_ALL) }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.breakdown_add_all))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { send(StepProposal.EDIT) }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.tasks_edit)) }
            TextButton(onClick = { send(StepProposal.FIRST_ONLY) }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.breakdown_first_only)) }
        }
    }
}

@Composable
private fun difficultyLabel(difficulty: String): String = when (difficulty.lowercase()) {
    "easy" -> stringResource(R.string.tasks_easy)
    "hard" -> stringResource(R.string.tasks_hard)
    else -> stringResource(R.string.tasks_medium)
}
