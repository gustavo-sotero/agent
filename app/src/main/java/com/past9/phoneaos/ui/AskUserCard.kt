package com.past9.phoneaos.ui

import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.agent.AnswerOutcome
import com.past9.phoneaos.agent.AskAnswers
import com.past9.phoneaos.agent.AskFieldType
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

    // Draft selections, the custom text and a shown error survive rotation; an in-flight send does not.
    var selected by rememberSaveable(question.id) { mutableStateOf(listOf<String>()) }
    var custom by rememberSaveable(question.id) { mutableStateOf("") }
    var sending by remember(question.id) { mutableStateOf(false) }
    var failure by rememberSaveable(question.id) { mutableStateOf<String?>(null) }
    var accepted by rememberSaveable(question.id) { mutableStateOf<String?>(null) }
    var notWaiting by rememberSaveable(question.id) { mutableStateOf(false) }
    // Structured field drafts stay out of saved state; secrets are dropped as soon as the card locks.
    var fieldValues by remember(question.id) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var submittedFields by remember(question.id) { mutableStateOf<Map<String, String>>(emptyMap()) }

    val answered = accepted != null || q.answered
    val locked = answered || notWaiting
    val lockedSelection = if (accepted != null) selected else AskAnswers.displaySelection(q)
    val lockedCustom = if (accepted != null) custom.trim() else q.custom.orEmpty()
    val single = !q.multiple
    val showSend = q.multiple || q.allowCustom || q.fields.isNotEmpty()
    val candidateCustom = if (q.allowCustom) custom.trim().takeIf { it.isNotEmpty() } else null
    val candidate = QuestionAnswer(q.options.filter { it in selected }, candidateCustom, fieldValues)
    val invalid = AskAnswers.validate(q, candidate)
    val canSend = !locked && !sending && invalid == null

    fun submit(answer: QuestionAnswer = candidate) {
        if (locked || sending) return
        if (AskAnswers.validate(q, answer) != null) return
        sending = true
        failure = null
        scope.launch {
            val outcome: AnswerOutcome = if (onSubmit != null) {
                try {
                    onSubmit(answer)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AnswerOutcome.WriteFailed(e.message ?: context.getString(R.string.ui_action_failed))
                }
            } else {
                val fallback = if (q.options.isNotEmpty() && !q.multiple && !q.allowCustom) answer.selected.firstOrNull().orEmpty()
                else AskAnswers.format(q, answer, otherLabel)
                onFallbackAnswer(fallback)
                AnswerOutcome.Accepted(fallback)
            }
            when (outcome) {
                is AnswerOutcome.Accepted -> {
                    accepted = outcome.model
                    if (q.fields.isNotEmpty()) {
                        submittedFields = answer.fieldValues.filterKeys { name -> q.fields.firstOrNull { it.name == name }?.type != AskFieldType.SECRET }
                        fieldValues = emptyMap()
                    }
                }
                is AnswerOutcome.Invalid -> failure = outcome.message
                is AnswerOutcome.WriteFailed -> failure = outcome.message.ifBlank { context.getString(R.string.chat_answer_failed) }
                AnswerOutcome.Conflict -> {
                    // Answered elsewhere or the wait ended: this card must not invite a retry that can never succeed.
                    failure = context.getString(R.string.question_no_longer_waiting)
                    notWaiting = true
                }
            }
            sending = false
        }
    }

    fun optionTap(option: String) {
        if (locked || sending) return
        if (option == "Open browser" && onBrowser != null && !q.multiple && !q.allowCustom) { onBrowser(); return }
        if (q.multiple) {
            if (AskOptions.refuses(option)) {
                selected = if (selected == listOf(option)) emptyList() else listOf(option)
                custom = ""
            } else {
                val base = selected.filterNot { AskOptions.refuses(it) }
                selected = if (option in base) base - option else base + option
            }
        } else {
            if (q.allowCustom) {
                selected = if (selected == listOf(option)) emptyList() else listOf(option)
                custom = ""
            } else {
                // Keep the tap as the card's selection so a failed write leaves it marked and Retry sends it.
                selected = listOf(option)
                submit(QuestionAnswer(selected = listOf(option)))
            }
        }
    }

    AppCard(modifier.testTag("ask-card"), container = if (locked) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surface) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (answered) stringResource(R.string.chat_you_answered) else title,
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

        if (locked && lockedSelection.isEmpty() && q.answer != null && lockedCustom.isEmpty()) {
            // Legacy or free-form answer that is not one of the options: keep it visible instead of losing it.
            Text(q.answer, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }

        if (q.fields.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Column(modifier = Modifier.fillMaxWidth()) {
                q.fields.forEach { field ->
                    val tag = field.name
                    if (locked) {
                        val persisted = if (accepted != null) submittedFields else q.fieldValues
                        val shown = if (field.type == AskFieldType.SECRET) stringResource(R.string.ask_secret_hidden)
                            else persisted[tag].orEmpty().ifBlank { "—" }
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag("ask-field-locked-$tag")) {
                            Text(field.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                            Text(shown, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                        }
                    } else {
                        val value = fieldValues[tag].orEmpty()
                        AppTextField(
                            value = value,
                            onValueChange = { text -> fieldValues = fieldValues + (tag to text) },
                            enabled = !sending && !locked,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("ask-field-$tag"),
                            label = { Text(field.label) },
                            placeholder = if (field.type == AskFieldType.DATE) ({ Text(stringResource(R.string.ask_date_hint)) }) else null,
                            visualTransformation = if (field.type == AskFieldType.SECRET) PasswordVisualTransformation() else VisualTransformation.None,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                }
                if (!locked && invalid != null && fieldValues.values.any { it.isNotBlank() }) {
                    Text(invalid, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("ask-field-error"))
                }
            }
        }

        if (q.allowCustom) {
            Spacer(Modifier.height(8.dp))
            if (locked) {
                if (lockedCustom.isNotEmpty()) {
                    Text("$otherLabel: $lockedCustom", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                }
            } else {
                AppTextField(
                    value = custom,
                    onValueChange = { text ->
                        custom = text
                        // A typed custom answer is a pick; it clears No (exclusive) and, in single mode, any option.
                        if (text.isNotBlank()) {
                            selected = if (!q.multiple) emptyList() else selected.filterNot { AskOptions.refuses(it) }
                        }
                    },
                    enabled = !sending && !locked,
                    singleLine = false,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("ask-custom"),
                    label = { Text(otherLabel) },
                )
            }
        }

        if (failure != null && !answered) {
            Spacer(Modifier.height(8.dp))
            Text(failure.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("ask-error"))
            if (!notWaiting) {
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { submit() }, enabled = !sending, modifier = Modifier.heightIn(min = MinTarget).testTag("ask-retry")) {
                    Text(stringResource(R.string.ui_retry))
                }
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
