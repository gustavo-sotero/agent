package com.past9.phoneaos.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.agent.AnswerOutcome
import com.past9.phoneaos.agent.AskAnswers
import com.past9.phoneaos.agent.AskOptions
import com.past9.phoneaos.agent.AskQuestion
import com.past9.phoneaos.agent.QuestionAnswer
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.theme.Eyebrow
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * The native, stateful question card. Single choice (no custom) answers on first tap; multi-choice and custom
 * "Other" show Send and require a valid selection. Sending locks every control; a failure restores them with the
 * selection intact and Retry; an accepted or persisted answer stays expanded in history, marked and locked.
 */
@Composable
fun AskUserCard(
    question: ChatItem,
    title: String = stringResource(R.string.chat_needs_you_title),
    why: String? = null,
    onBrowser: (() -> Unit)? = null,
    onSubmit: (suspend (QuestionAnswer) -> AnswerOutcome)? = null,
    onFallbackAnswer: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val meta = remember(question.meta) { runCatching { JSONObject(question.meta) }.getOrDefault(JSONObject()) }
    val q = remember(question.meta) { AskQuestion.from(meta) }
    val otherLabel = stringResource(R.string.person_date_other)
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()

    var selected by remember(question.id) { mutableStateOf(setOf<String>()) }
    var custom by remember(question.id) { mutableStateOf("") }
    var sending by remember(question.id) { mutableStateOf(false) }
    var failure by remember(question.id) { mutableStateOf<String?>(null) }
    var accepted by remember(question.id) { mutableStateOf<String?>(null) }

    val locked = accepted != null || q.answered
    val lockedSelection = if (accepted != null) selected else AskAnswers.displaySelection(q)
    val lockedCustom = if (accepted != null) custom.trim() else q.custom.orEmpty()
    val single = !q.multiple
    val showSend = q.multiple || q.allowCustom
    val candidateCustom = if (q.allowCustom) custom.trim().takeIf { it.isNotEmpty() } else null
    val candidate = QuestionAnswer(q.options.filter { it in selected }, candidateCustom)
    val invalid = AskAnswers.validate(q, candidate)
    val canSend = !locked && !sending && invalid == null

    fun submit(answer: QuestionAnswer = candidate) {
        if (locked || sending) return
        if (AskAnswers.validate(q, answer) != null) return
        sending = true
        failure = null
        scope.launch {
            val outcome: AnswerOutcome = if (onSubmit != null) {
                runCatching { onSubmit(answer) }.getOrElse { AnswerOutcome.WriteFailed(it.message ?: context.getString(R.string.ui_action_failed)) }
            } else {
                val fallback = if (q.options.isNotEmpty() && !q.multiple && !q.allowCustom) answer.selected.firstOrNull().orEmpty()
                else AskAnswers.format(q, answer, otherLabel)
                onFallbackAnswer(fallback)
                AnswerOutcome.Accepted(fallback)
            }
            when (outcome) {
                is AnswerOutcome.Accepted -> accepted = outcome.model
                is AnswerOutcome.Invalid -> failure = outcome.message
                is AnswerOutcome.WriteFailed -> failure = outcome.message.ifBlank { context.getString(R.string.chat_answer_failed) }
                AnswerOutcome.Conflict -> failure = context.getString(R.string.question_no_longer_waiting)
            }
            sending = false
        }
    }

    fun optionTap(option: String) {
        if (locked || sending) return
        if (option == "Open browser" && onBrowser != null) { onBrowser(); return }
        if (q.multiple) {
            if (AskOptions.refuses(option)) {
                selected = if (selected == setOf(option)) emptySet() else setOf(option)
                custom = ""
            } else {
                val base = selected.filterNot { AskOptions.refuses(it) }.toSet()
                selected = if (option in base) base - option else base + option
            }
        } else {
            if (q.allowCustom) {
                selected = if (selected == setOf(option)) emptySet() else setOf(option)
                custom = ""
            } else {
                selected = setOf(option)
                submit(QuestionAnswer(selected = listOf(option)))
            }
        }
    }

    AppCard(modifier.testTag("ask-card"), container = if (locked) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surface) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (locked) stringResource(R.string.chat_you_answered) else title,
                style = Eyebrow,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (sending) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        if (why != null && why.isNotBlank() && !locked) {
            Spacer(Modifier.height(4.dp))
            Text(why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(6.dp))
        Text(question.text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(10.dp))

        val displayOptions = q.options.filter { it != "Open browser" || !single || onBrowser == null }.let {
            if (q.options.any { it == "Open browser" } && onBrowser != null) listOf("Open browser") + it.filterNot { o -> o == "Open browser" } else it
        }
        displayOptions.forEach { option ->
            val checked = if (locked) option in lockedSelection else option in selected
            val enabled = !locked && !sending
            val rowModifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MinTarget)
                .testTag("ask-option-$option")
                .let { base ->
                    if (q.multiple) base.toggleable(value = checked, enabled = enabled, role = Role.Checkbox) { optionTap(option) }
                    else base.selectable(selected = checked, enabled = enabled, role = Role.RadioButton) { optionTap(option) }
                }
            Row(rowModifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (q.multiple) Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
                else RadioButton(selected = checked, onClick = null, enabled = enabled)
                Spacer(Modifier.size(8.dp))
                Text(option, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            }
        }

        if (locked && lockedSelection.isEmpty() && q.answer != null) {
            // Legacy or free-form answer that is not one of the options: keep it visible instead of losing it.
            Text(q.answer, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }

        if (q.allowCustom) {
            Spacer(Modifier.height(8.dp))
            if (locked) {
                if (lockedCustom.isNotEmpty()) {
                    Text("$otherLabel: $lockedCustom", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                }
            } else {
                OutlinedTextField(
                    value = custom,
                    onValueChange = { text ->
                        custom = text
                        if (!q.multiple && text.isNotBlank()) selected = emptySet()
                    },
                    enabled = !sending && !locked,
                    singleLine = false,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("ask-custom"),
                    label = { Text(otherLabel) },
                )
            }
        }

        if (failure != null && !locked) {
            Spacer(Modifier.height(8.dp))
            Text(failure.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("ask-error"))
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = { submit() }, enabled = !sending, modifier = Modifier.heightIn(min = MinTarget).testTag("ask-retry")) {
                Text(stringResource(R.string.ui_retry))
            }
        }

        if (showSend && !locked) {
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { submit() },
                enabled = canSend,
                modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).testTag("ask-send"),
            ) {
                if (sending) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.chat_sending))
                } else {
                    Text(stringResource(R.string.camera_send))
                }
            }
        }
        if (locked && q.answers.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(q.answer.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
