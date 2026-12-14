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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.agent.ActSource
import com.past9.phoneaos.agent.ChatAct
import com.past9.phoneaos.system.DateText
import com.past9.phoneaos.tools.breakdown.ProposedStep
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.openui.LocalOpenUiTarget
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
 *
 * Each answer sends to the assistant, so it is a card button like any other: inside a chat item (a [LocalOpenUiTarget]
 * above it) the tap is recorded on that item and fires once; the label stays and a short note says what happened.
 * Without an item above it (a preview, a test) it sends through [onAction] as before.
 */
@Composable
fun StepProposalCard(title: String, steps: List<ProposedStep>, onAction: (String) -> Unit, modifier: Modifier = Modifier, goalId: Long? = null) {
    val addAllLabel = stringResource(R.string.breakdown_add_all)
    val editLabel = stringResource(R.string.tasks_edit)
    val firstLabel = stringResource(R.string.breakdown_first_only)
    val addAll = rememberAnswer(StepProposal.ADD_ALL, addAllLabel, onAction)
    val edit = rememberAnswer(StepProposal.EDIT, editLabel, onAction)
    val first = rememberAnswer(StepProposal.FIRST_ONLY, firstLabel, onAction)
    val send: (String) -> String = { action -> StepProposal.prompt(action, title, steps, goalId) }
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
        Button(onClick = { addAll.fire(send(StepProposal.ADD_ALL)) }, enabled = !addAll.latched, modifier = Modifier.fillMaxWidth()) {
            Icon(if (addAll.latched) Icons.Rounded.Check else Icons.AutoMirrored.Rounded.PlaylistAdd, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(addAllLabel)
            answerNote(addAll)?.let { note -> Spacer(Modifier.width(8.dp)); Text(note, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { edit.fire(send(StepProposal.EDIT)) }, enabled = !edit.latched, modifier = Modifier.weight(1f)) {
                AnswerLabel(edit, editLabel)
            }
            TextButton(onClick = { first.fire(send(StepProposal.FIRST_ONLY)) }, enabled = !first.latched, modifier = Modifier.weight(1f)) {
                AnswerLabel(first, firstLabel)
            }
        }
    }
}

/** One answer of the card: what was recorded for it, and the one tap it allows. */
private class ProposalAnswer(val state: String?, val at: Long?, val latched: Boolean, val fire: (String) -> Unit)

/**
 * Reads this answer's recorded state from the chat item above the card and reports the tap once. A tap sets a local
 * latch first, so two taps inside one frame cannot both fire; the durable record is the item's meta.
 */
@Composable
private fun rememberAnswer(action: String, label: String, onAction: (String) -> Unit): ProposalAnswer {
    val target = LocalOpenUiTarget.current
    val path = "proposal/$action"
    val key = remember(path, label) { ChatAct.key(path, label) }
    val recorded = remember(target?.meta, key) { target?.let { ChatAct.state(it.meta, key) } }
    val state = ChatAct.effective(recorded, System.currentTimeMillis())
    val latched = target != null && (state == ChatAct.SENT || state == ChatAct.SENDING)
    var inFlight by remember(key) { mutableStateOf(false) }
    LaunchedEffect(state) { if (state != null) inFlight = false }
    val refusal = com.past9.phoneaos.ui.openui.rememberTapRefusal(target?.id, key)
    LaunchedEffect(refusal) { if (refusal != null) inFlight = false }
    // A write that never lands (no database, a killed process) must not leave the answer dead for good.
    LaunchedEffect(inFlight) { if (inFlight) { kotlinx.coroutines.delay(8_000); inFlight = false } }
    val fire: (String) -> Unit = { prompt ->
        if (!latched && !inFlight) {
            if (target == null) onAction(prompt) else {
                inFlight = true
                target.onTap(ActSource(target.id, key, label, path, prompt))
            }
        }
    }
    return ProposalAnswer(state, recorded?.at, latched, fire)
}

@Composable
private fun answerNote(answer: ProposalAnswer): String? {
    val context = LocalContext.current
    return when (answer.state) {
        ChatAct.SENDING -> stringResource(R.string.openui_sending)
        ChatAct.SENT -> stringResource(R.string.openui_sent_at, DateText.time(context, answer.at ?: 0L))
        ChatAct.FAILED -> stringResource(R.string.openui_sent_failed)
        else -> null
    }
}

@Composable
private fun AnswerLabel(answer: ProposalAnswer, label: String) {
    if (answer.latched) { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)) }
    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    answerNote(answer)?.let { note -> Spacer(Modifier.width(6.dp)); Text(note, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

@Composable
private fun difficultyLabel(difficulty: String): String = when (difficulty.lowercase()) {
    "easy" -> stringResource(R.string.tasks_easy)
    "hard" -> stringResource(R.string.tasks_hard)
    else -> stringResource(R.string.tasks_medium)
}
