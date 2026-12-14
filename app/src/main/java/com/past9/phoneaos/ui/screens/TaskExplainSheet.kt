package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.tasks.ExplainFact
import com.past9.phoneaos.tasks.RepeatRule
import com.past9.phoneaos.tasks.explain
import com.past9.phoneaos.ui.AppSheet
import androidx.compose.ui.platform.LocalContext
import com.past9.phoneaos.ui.dueLabel
import java.time.ZoneId

/**
 * What the task itself says, in sentences: state, date, reminder, repeat, blocker and origin. Read-only — the sheet
 * has only Close — so opening it can never change a row (D10).
 */
@Composable
internal fun TaskExplainSheet(task: TaskRow, onDismiss: () -> Unit) {
    val zone = ZoneId.systemDefault()
    // One reading per open: the sheet describes this row as it is, not a paragraph that would go stale.
    val facts = remember(task.id, task.updatedAt) { explain(task, System.currentTimeMillis(), zone) }
    AppSheet(
        Icons.Rounded.Info,
        stringResource(R.string.tasks_explain),
        task.title,
        onDismiss,
        primary = stringResource(R.string.ui_close),
        primaryEnabled = true,
        onPrimary = onDismiss,
    ) {
        val cs = MaterialTheme.colorScheme
        facts.forEach { fact ->
            Text(
                factLine(fact),
                style = MaterialTheme.typography.bodyLarge,
                color = cs.onSurface,
                modifier = Modifier.padding(bottom = 10.dp),
            )
        }
    }
}

@Composable
private fun factLine(fact: ExplainFact): String = when (fact) {
    is ExplainFact.State -> stringResource(R.string.tasks_explain_state, statusLabel(fact.status))
    is ExplainFact.Due -> if (fact.late) stringResource(R.string.tasks_explain_late, dueLabel(LocalContext.current, fact.dueAt))
        else stringResource(R.string.tasks_explain_due, dueLabel(LocalContext.current, fact.dueAt))
    is ExplainFact.Reminder -> {
        val mode = stringResource(R.string.tasks_explain_reminder, reminderModeLabel(fact.mode))
        if (fact.repeatMin > 0) mode + " · " + stringResource(R.string.tasks_explain_reminder_gap, fact.repeatMin) else mode
    }
    is ExplainFact.Repeat -> stringResource(R.string.tasks_explain_repeat, repeatLabel(fact.rule))
    is ExplainFact.Blocked -> stringResource(R.string.tasks_explain_blocked, fact.reason)
    is ExplainFact.Origin -> stringResource(R.string.tasks_explain_origin, sourceLabel(fact.source))
    ExplainFact.OriginUnknown -> stringResource(R.string.tasks_explain_origin_unknown)
}

/** The reminder intensity in the user's words; the task sheet's own labels are the same ones the channel names use. */
@Composable
private fun reminderModeLabel(mode: String): String = when (mode) {
    "gentle" -> stringResource(R.string.svc_reminder_intensity_gentle)
    "insistent" -> stringResource(R.string.svc_reminder_intensity_insistent)
    else -> stringResource(R.string.svc_reminder_intensity_normal)
}

@Composable
internal fun statusLabel(status: String): String = when (status) {
    "doing" -> stringResource(R.string.tasks_state_doing)
    "done" -> stringResource(R.string.tasks_state_done)
    "blocked" -> stringResource(R.string.tasks_state_blocked)
    else -> stringResource(R.string.tasks_state_todo)
}

@Composable
internal fun sourceLabel(source: String): String = when (source) {
    "agent" -> stringResource(R.string.tasks_explain_source_agent)
    "routine" -> stringResource(R.string.tasks_explain_source_routine)
    "capture" -> stringResource(R.string.tasks_explain_source_capture)
    "geofence" -> stringResource(R.string.tasks_explain_source_geofence)
    "inbox" -> stringResource(R.string.tasks_explain_source_inbox)
    else -> stringResource(R.string.tasks_explain_source_you)
}

/** The repeat rule in the user's words; the editor's chips and the Explain sheet read the same labels. */
@Composable
internal fun repeatLabel(rule: RepeatRule): String = when (rule) {
    RepeatRule.None -> stringResource(R.string.tasks_repeat_none)
    RepeatRule.Daily -> stringResource(R.string.tasks_repeat_daily)
    RepeatRule.Weekdays -> stringResource(R.string.tasks_repeat_weekdays)
    is RepeatRule.Every -> stringResource(R.string.tasks_repeat_every, rule.days)
    is RepeatRule.Monthly -> stringResource(R.string.tasks_repeat_monthly, rule.day)
}
