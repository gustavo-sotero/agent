package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.FocusSessionRow
import com.past9.phoneaos.focus.FocusPlan
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.ChoiceChips
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetField
import com.past9.phoneaos.ui.SubScreen
import androidx.compose.ui.res.stringResource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.StrokeCap
import kotlinx.coroutines.flow.MutableStateFlow

/** A notification tap asks the activity for the focus screen; Root consumes it once. */
object FocusNav {
    val open = MutableStateFlow(false)
}

data class FocusUi(val current: FocusSessionRow?, val today: List<FocusSessionRow>)

data class FocusActionsUi(
    val onBack: () -> Unit,
    val onStart: (String, Int) -> Unit,
    val onPause: () -> Unit,
    val onResume: () -> Unit,
    val onExtend: () -> Unit,
    val onStop: (String?, String) -> Unit,
)

/** The focus timer: one ring, the state that comes from the row, and the day's finished blocks. */
@Composable
fun FocusScreen(s: FocusUi, actions: FocusActionsUi, bottomPadding: Dp = 120.dp) {
    val cs = MaterialTheme.colorScheme
    var now by remember(s.current?.id) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.current?.id) {
        if (s.current != null) while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    var label by rememberSaveable { mutableStateOf("") }
    var preset by rememberSaveable { mutableStateOf(25) }
    var stopping by remember { mutableStateOf(false) }
    SubScreen(stringResource(R.string.focus_title), stringResource(R.string.focus_subtitle), actions.onBack) { pad ->
        LazyColumn(
            Modifier.padding(pad),
            contentPadding = PaddingValues(start = com.past9.phoneaos.ui.sidePad(16.dp), end = com.past9.phoneaos.ui.sidePad(16.dp), top = 8.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val current = s.current
            if (current == null) {
                item {
                    AppCard {
                        Text(stringResource(R.string.focus_label), style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(10.dp))
                        AppTextField(label, { label = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(14.dp))
                        ChoiceChips(
                            listOf(
                                Triple("25", "25", null),
                                Triple("50", "50", null),
                            ),
                            selected = preset.toString(),
                            onSelect = { preset = it.toIntOrNull() ?: 25 },
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(onClick = { actions.onStart(label.trim(), preset) }, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.focus_start))
                        }
                    }
                }
            } else {
                item {
                    val state = FocusPlan.state(current, now)
                    val fraction = if (current.plannedMin <= 0) 0f else (state.elapsedMin.toFloat() / current.plannedMin).coerceIn(0f, 1f)
                    AppCard {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(
                                    progress = { fraction },
                                    modifier = Modifier.fillMaxSize(),
                                    strokeWidth = 10.dp,
                                    strokeCap = StrokeCap.Round,
                                    trackColor = cs.surfaceContainerHighest,
                                )
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(clock(state.remainingMs), style = MaterialTheme.typography.displaySmall)
                                    Text(stringResource(R.string.focus_of, state.elapsedMin, current.plannedMin), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                                }
                            }
                            Spacer(Modifier.height(18.dp))
                            Text(current.label, style = MaterialTheme.typography.titleLarge)
                            if (current.state == "paused") {
                                Spacer(Modifier.height(4.dp))
                                Text(stringResource(R.string.focus_paused), style = MaterialTheme.typography.labelLarge, color = cs.primary)
                            }
                            Spacer(Modifier.height(18.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { if (current.state == "paused") actions.onResume() else actions.onPause() },
                                    modifier = Modifier.weight(1f),
                                    shapes = ButtonDefaults.shapes(),
                                ) { Text(stringResource(if (current.state == "paused") R.string.focus_resume else R.string.focus_pause)) }
                                TextButton(onClick = actions.onExtend, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.focus_extend)) }
                                TextButton(onClick = { stopping = true }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.focus_stop), color = cs.error) }
                            }
                        }
                    }
                }
            }
            item {
                SectionHeader(stringResource(R.string.tasks_today), null, Modifier.padding(start = 4.dp, top = 6.dp))
            }
            if (s.today.isEmpty() && s.current == null) {
                item {
                    Text(stringResource(R.string.focus_empty), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
                }
            }
            items(s.today.filter { it.id != s.current?.id }, key = { it.id }) { row ->
                AppCard(padding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Timer, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(row.label, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                            Text(
                                if (row.state == "abandoned") stringResource(R.string.focus_abandoned)
                                else stringResource(R.string.focus_of, row.completedMin, row.plannedMin),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Text(timeOf(row.startedAt), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (stopping) StopFocusSheet(
        onDismiss = { stopping = false },
        onStop = { outcome, note -> stopping = false; actions.onStop(outcome, note) },
    )
}

@Composable
private fun StopFocusSheet(onDismiss: () -> Unit, onStop: (String?, String) -> Unit) {
    var outcome by rememberSaveable { mutableStateOf("advanced") }
    var note by rememberSaveable { mutableStateOf("") }
    AppSheet(
        Icons.Rounded.Timer, stringResource(R.string.focus_title), stringResource(R.string.focus_outcome), onDismiss,
        primary = stringResource(R.string.focus_stop),
        primaryEnabled = true,
        onPrimary = { onStop(outcome, note.trim()) },
        secondary = {
            TextButton(onClick = { onStop(null, "") }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text(stringResource(R.string.focus_end_without))
            }
        },
    ) {
        ChoiceChips(
            listOf(
                Triple("advanced", stringResource(R.string.focus_advanced), null),
                Triple("stuck", stringResource(R.string.focus_stuck), null),
                Triple("partial", stringResource(R.string.focus_partial), null),
            ),
            selected = outcome,
            onSelect = { outcome = it },
        )
        Spacer(Modifier.height(16.dp))
        SheetField(note, { note = it }, stringResource(R.string.tasks_notes), "", minLines = 2)
    }
}

private fun clock(ms: Long): String {
    val total = (ms / 1_000L).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

private fun timeOf(at: Long): String =
    DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
