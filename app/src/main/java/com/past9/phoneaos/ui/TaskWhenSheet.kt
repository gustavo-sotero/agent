package com.past9.phoneaos.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.theme.Eyebrow
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/**
 * A3: one date field, one control. The row states the value; the sheet offers the same four shortcuts the chips
 * offered, an exact date and a way back to no date. A stored instant never becomes a preset word.
 */
@Composable
fun WhenRow(
    dueAt: Long?,
    onChange: (Long?) -> Unit,
    openState: MutableState<Boolean> = remember { mutableStateOf(false) },
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val now = remember { ZonedDateTime.now() }
    var exact by rememberSaveable { mutableStateOf(false) }
    Surface(
        onClick = { openState.value = true },
        shape = MaterialTheme.shapes.large,
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).testTag("task-when").semantics { role = Role.Button },
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.tasks_when).uppercase(), style = Eyebrow, color = cs.onSurfaceVariant)
                Text(
                    whenLabel(
                        context = context,
                        dueAt = dueAt,
                        now = now,
                        noDate = stringResource(R.string.tasks_no_date),
                        today = stringResource(R.string.tasks_today),
                        tomorrow = stringResource(R.string.tasks_tomorrow),
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            Icon(ChevronEnd, null, tint = cs.onSurfaceVariant)
        }
    }
    if (openState.value) TaskWhenSheet(
        dueAt = dueAt,
        now = now,
        onDismiss = { openState.value = false },
        onPick = { onChange(it); openState.value = false },
        onExact = { openState.value = false; exact = true },
    )
    // The exact picker replaces the shortcut sheet instead of stacking a second sheet on top of it.
    if (exact) DateTimeSheet(
        title = stringResource(R.string.tasks_when),
        initial = dueAt,
        onDismiss = { exact = false },
        onPick = { onChange(it); exact = false },
    )
}

/** The six choices: four shortcuts, an exact date and no date (only when there is one to clear). */
@Composable
fun TaskWhenSheet(
    dueAt: Long?,
    now: ZonedDateTime,
    onDismiss: () -> Unit,
    onPick: (Long?) -> Unit,
    onExact: () -> Unit,
) {
    val context = LocalContext.current
    val today = chipInstant("today", now)
    val tomorrow = chipInstant("tomorrow", now)
    val weekend = chipInstant("weekend", now)
    val nextWeek = chipInstant("nextweek", now)
    val whenTitle = stringResource(R.string.tasks_when)
    val exactLine = dueAt
        ?.takeIf { it != today && it != tomorrow && it != weekend && it != nextWeek }
        ?.let {
            whenLabel(
                context = context,
                dueAt = it,
                now = now,
                noDate = stringResource(R.string.tasks_no_date),
                today = stringResource(R.string.tasks_today),
                tomorrow = stringResource(R.string.tasks_tomorrow),
            )
        }
        .orEmpty()
    val choices = buildList {
        add(SheetChoice("today", stringResource(R.string.tasks_today), selected = dueAt == today))
        add(SheetChoice("tomorrow", stringResource(R.string.tasks_tomorrow), selected = dueAt == tomorrow))
        add(SheetChoice("weekend", stringResource(R.string.tasks_weekend), selected = dueAt == weekend))
        add(SheetChoice("nextweek", stringResource(R.string.tasks_next_week), selected = dueAt == nextWeek))
        add(SheetChoice("exact", stringResource(R.string.tasks_other_date), line = exactLine))
        if (dueAt != null) add(SheetChoice("none", stringResource(R.string.tasks_no_date)))
    }
    val pick: (SheetChoice) -> Unit = { c ->
        when (c.id) {
            "today", "tomorrow", "weekend", "nextweek" -> onPick(chipInstant(c.id, now))
            "exact" -> onExact()
            "none" -> onPick(null)
        }
    }
    // Six rows fit without scrolling, and in a preview this sheet sits inside another sheet's column: a nested
    // scrollable there would be measured with an infinite height.
    if (LocalSheetPreview.current) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            SheetHead(Icons.Rounded.Event, whenTitle, whenTitle)
            androidx.compose.foundation.layout.Spacer(Modifier.height(20.dp))
            Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                choices.forEach { c -> ChoiceRow(c) { pick(c) } }
            }
        }
    } else {
        AgentSheet(onDismiss) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
                SheetHead(Icons.Rounded.Event, whenTitle, whenTitle)
                androidx.compose.foundation.layout.Spacer(Modifier.height(20.dp))
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    choices.forEach { c -> ChoiceRow(c) { pick(c) } }
                }
            }
        }
    }
}

/** A shortcut writes the exact instant for that day at 09:00; it is an action, not a stored word. */
internal fun chipInstant(id: String, now: ZonedDateTime): Long {
    val day = now.toLocalDate()
    val date = when (id) {
        "today" -> day
        "tomorrow" -> day.plusDays(1)
        "weekend" -> day.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY))
        else -> day.plusWeeks(1)
    }
    return date.atTime(9, 0).atZone(now.zone).toInstant().toEpochMilli()
}
