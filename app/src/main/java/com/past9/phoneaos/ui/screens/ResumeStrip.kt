package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.plan.ResumeChip
import com.past9.phoneaos.plan.ResumeStrip

/** Deterministic "retomar" strip: line with relative time/counts and up to four send-on-tap chips. */
@Composable
fun ResumeStripView(strip: ResumeStrip, onChip: (ResumeChip) -> Unit) {
    val ctx = LocalContext.current
    val counts = buildList {
        if (strip.line.taskCount > 0) add(ctx.resources.getQuantityString(R.plurals.resume_counts_tasks, strip.line.taskCount, strip.line.taskCount))
        if (strip.line.habitCount > 0) add(ctx.resources.getQuantityString(R.plurals.resume_counts_habits, strip.line.habitCount, strip.line.habitCount))
    }.joinToString(" · ").ifBlank {
        when (val first = strip.chips.firstOrNull()) {
            is ResumeChip.Idea -> first.text
            is ResumeChip.Plan -> ctx.getString(R.string.resume_phrase_plan)
            ResumeChip.Lists -> ctx.getString(R.string.resume_phrase_lists)
            is ResumeChip.Task -> ctx.getString(R.string.resume_resume_item, first.title)
            is ResumeChip.Habit -> ctx.getString(R.string.resume_resume_item, first.title)
            null -> ctx.getString(R.string.resume_phrase_plan)
        }
    }
    val ago = when {
        strip.line.agoHours >= 24 -> ctx.getString(R.string.resume_ago_days, strip.line.agoHours / 24)
        strip.line.agoHours >= 1 -> ctx.getString(R.string.resume_ago_hours, strip.line.agoHours)
        else -> ctx.getString(R.string.resume_ago_minutes, strip.line.agoMinutes)
    }
    val line = ctx.getString(R.string.resume_line_hours, ago, counts)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("resume-strip"),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            strip.chips.forEachIndexed { i, chip ->
                val label = when (chip) {
                    is ResumeChip.Task -> ctx.getString(R.string.resume_resume_item, chip.title)
                    is ResumeChip.Habit -> ctx.getString(R.string.resume_resume_item, chip.title)
                    is ResumeChip.Idea -> chip.text
                    is ResumeChip.Plan -> ctx.getString(R.string.resume_phrase_plan)
                    ResumeChip.Lists -> ctx.getString(R.string.resume_phrase_lists)
                }
                TextButton(onClick = { onChip(chip) }, modifier = Modifier.testTag("resume-chip-$i")) { Text(label) }
            }
        }
    }
}

/** Exact B-G5 phrase a chip sends; the task uses the domain's wording, not the URL route. */
fun resumeChipPhrase(context: android.content.Context, chip: ResumeChip): String = when (chip) {
    is ResumeChip.Task -> context.getString(R.string.resume_phrase_task, chip.title)
    is ResumeChip.Habit -> context.getString(R.string.resume_phrase_habit, chip.title)
    is ResumeChip.Idea -> chip.text
    is ResumeChip.Plan -> context.getString(R.string.resume_phrase_plan)
    ResumeChip.Lists -> context.getString(R.string.resume_phrase_lists)
}
