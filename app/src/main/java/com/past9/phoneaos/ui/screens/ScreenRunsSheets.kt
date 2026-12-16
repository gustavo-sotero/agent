package com.past9.phoneaos.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.past9.phoneaos.R
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.connections.LearnedApp
import com.past9.phoneaos.screen.InstalledApps
import com.past9.phoneaos.screen.RunInfo
import com.past9.phoneaos.screen.RunStep
import com.past9.phoneaos.screen.ScreenLearned
import com.past9.phoneaos.screen.ScreenUi
import com.past9.phoneaos.screen.Screens
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.ChoiceSheet
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SheetChoice
import com.past9.phoneaos.ui.SheetField
import com.past9.phoneaos.ui.SheetHead
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@androidx.compose.runtime.Composable
private fun size(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> stringResource(R.string.ui_size_gb, bytes / 1_000_000_000.0)
    bytes >= 1_000_000 -> stringResource(R.string.ui_size_mb, bytes / 1_000_000.0)
    else -> stringResource(R.string.ui_size_kb, (bytes / 1000).coerceAtLeast(1))
}
@androidx.compose.runtime.Composable
private fun whenText(at: Long) =
    com.past9.phoneaos.system.DateText.dateTime(androidx.compose.ui.platform.LocalContext.current, at)

@Composable
fun ScreenRecordSheet(apps: List<com.past9.phoneaos.screen.AppRef>, loading: Boolean, usage: com.past9.phoneaos.screen.RunUsage?, initialQuality: String, initialMinutes: Int,
                      onStart: (com.past9.phoneaos.screen.AppRef, String, Int) -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<com.past9.phoneaos.screen.AppRef?>(null) }
    var quality by remember { mutableStateOf(com.past9.phoneaos.screen.ScreenRecording.quality(initialQuality)) }
    var minutes by remember { mutableIntStateOf(com.past9.phoneaos.screen.ScreenRecording.minutes(initialMinutes.toString())) }
    val problem = com.past9.phoneaos.screen.ScreenRecording.problem(usage, freeBytes = 0)
    val shown = apps.filter { query.isBlank() || it.label.contains(query.trim(), true) || it.pkg.contains(query.trim(), true) }
    com.past9.phoneaos.ui.AppSheet(Icons.Rounded.FiberManualRecord, stringResource(R.string.screen_bg), stringResource(R.string.screen_record_title),
        onDismiss = onDismiss, primary = stringResource(R.string.screen_record_start),
        primaryEnabled = picked != null && problem == null,
        onPrimary = { picked?.let { onStart(it, quality, minutes) } }) {
        Text(stringResource(R.string.screen_record_body), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        if (loading) Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(24.dp)) }
        else {
            com.past9.phoneaos.ui.AppTextField(query, { query = it }, modifier = Modifier.fillMaxWidth().testTag("record-app-search"), singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null, Modifier.size(20.dp)) },
                placeholder = { Text(stringResource(R.string.screen_app_search_hint)) })
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                shown.forEach { app ->
                    Surface(onClick = { picked = app }, shape = MaterialTheme.shapes.medium, color = if (picked?.pkg == app.pkg) cs.primaryContainer else cs.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("record-app-${app.pkg}")) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(app.label, style = MaterialTheme.typography.titleSmall)
                                Text(app.pkg, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = cs.onSurfaceVariant, maxLines = 1)
                            }
                            if (picked?.pkg == app.pkg) Icon(Icons.Rounded.Check, stringResource(R.string.ui_chosen), tint = cs.primary)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.screen_record_quality).uppercase(java.util.Locale.getDefault()), style = com.past9.phoneaos.ui.theme.Eyebrow, color = cs.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        com.past9.phoneaos.ui.ChoiceChips(listOf(
            Triple(com.past9.phoneaos.screen.ScreenRecording.SMALL, stringResource(R.string.screen_record_small), null as androidx.compose.ui.graphics.vector.ImageVector?),
            Triple(com.past9.phoneaos.screen.ScreenRecording.BALANCED, stringResource(R.string.screen_record_balanced), null),
            Triple(com.past9.phoneaos.screen.ScreenRecording.SHARP, stringResource(R.string.screen_record_sharp), null)), quality, { quality = it })
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.screen_record_duration).uppercase(java.util.Locale.getDefault()), style = com.past9.phoneaos.ui.theme.Eyebrow, color = cs.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        com.past9.phoneaos.ui.ChoiceChips(com.past9.phoneaos.screen.ScreenRecording.DURATIONS.map { Triple(it.toString(), stringResource(R.string.screen_record_minutes, it), null) }, minutes.toString(), { minutes = it.toInt() })
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.screen_record_caps_note, com.past9.phoneaos.screen.ScreenRuns.MAX_RUNS, com.past9.phoneaos.screen.ScreenRuns.MAX_BYTES / 1_000_000),
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        if (problem != null) Text(when (problem) {
            com.past9.phoneaos.screen.ScreenRecording.Why.NO_SPACE -> stringResource(R.string.screen_record_no_space)
            com.past9.phoneaos.screen.ScreenRecording.Why.FULL -> stringResource(R.string.screen_record_full, com.past9.phoneaos.screen.ScreenRuns.MAX_RUNS)
            else -> ""
        }, style = MaterialTheme.typography.bodySmall, color = cs.error, modifier = Modifier.padding(top = 6.dp))
    }
}

/**
 * Settings > Background screen > Recordings and learned apps: every run on the hidden screen, newest first, to watch
 * or delete; where the learned phone apps are; and the way to show the agent a job by hand. A slide-up sheet.
 *
 * The caps (150 MB, 40 runs, 400 pictures, 600 steps) stay as they are (W1) and are shown with what is used now; past
 * four fifths of one, the line warns that the oldest runs will be pruned. Nothing is discarded silently: a recording
 * that could not be written says so here, with a Retry while it is still in hand.
 */
@Composable
fun ScreenRunsSheet(runs: List<RunInfo>, learned: List<LearnedApp>, recordOn: Boolean, onOpen: (String) -> Unit, onDeleteAll: () -> Unit, onRecord: (Boolean) -> Unit,
                    onShow: () -> Unit, onLearned: () -> Unit, loading: Boolean = false,
                    usage: com.past9.phoneaos.screen.RunUsage? = null, storageProblem: String? = null,
                    saveProblem: String = "", onRetrySave: () -> Unit = {}, onDelete: (Set<String>) -> Unit = {}, onRecordApp: () -> Unit = {}, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    // Named once: the keep-recordings heading and the switch that toggles it share one label.
    val keepName = stringResource(R.string.screen_keep_recordings)
    var confirmAll by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    val picked = remember { mutableStateMapOf<String, Boolean>() }
    val chosen = picked.filterValues { it }.keys
    var confirmPicked by remember { mutableStateOf(false) }
    // Recursive file deletion: the sheet is replaced by the confirmation, never stacked on top of itself.
    if (confirmAll) {
        ConfirmSheet(Icons.Rounded.DeleteForever, stringResource(R.string.screen_bg), stringResource(R.string.screen_delete_all_confirm_title),
            stringResource(R.string.screen_delete_all_confirm_line), confirm = stringResource(R.string.screen_delete_all),
            onConfirm = { confirmAll = false; onDeleteAll() }, onDismiss = { confirmAll = false }, destructive = true)
        return
    }
    if (confirmPicked) {
        ConfirmSheet(Icons.Rounded.Delete, stringResource(R.string.screen_bg), stringResource(R.string.screen_delete_picked_confirm_title, chosen.size),
            stringResource(R.string.screen_delete_recording_confirm_line), confirm = stringResource(R.string.screen_delete_picked, chosen.size),
            onConfirm = { val ids = chosen.toSet(); confirmPicked = false; selecting = false; picked.clear(); onDelete(ids) },
            onDismiss = { confirmPicked = false }, destructive = true)
        return
    }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            SheetHead(Icons.Rounded.Movie, stringResource(R.string.screen_bg), stringResource(R.string.screen_runs_title),
                stringResource(R.string.screen_runs_body))
            Spacer(Modifier.height(20.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp)) {
                Surface(onClick = onLearned, color = androidx.compose.ui.graphics.Color.Transparent) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Hub, null, tint = cs.primary); Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.screen_learned_phone_apps), style = MaterialTheme.typography.titleSmall)
                            Text(if (learned.isEmpty()) stringResource(R.string.screen_learned_none)
                                else stringResource(R.string.screen_learned_list, learned.joinToString(", ") { "${it.name} (${it.tools.size})" }), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                        Icon(com.past9.phoneaos.ui.ChevronEnd, stringResource(R.string.ui_open), tint = cs.onSurfaceVariant)
                    }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.TouchApp, null, tint = cs.primary); Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.screen_show_job_yourself), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.screen_show_job_sub), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = onShow, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.screen_show), style = MaterialTheme.typography.labelLarge) }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.FiberManualRecord, null, tint = cs.primary); Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.screen_keep_recordings), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.screen_keep_recordings_sub), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                    // Record a job of your own: one tap, then the app, the sharpness and the length are chosen before it
                    // starts (W2). An icon keeps this row one line, so the list below stays in reach.
                    IconButton(onClick = onRecordApp, modifier = Modifier.size(MinTarget).testTag("screen-record-app")) {
                        Icon(Icons.Rounded.Videocam, stringResource(R.string.screen_record_title), tint = cs.primary)
                    }
                    // The switch carries its own name: the heading above it is a sibling, so TalkBack would
                    // otherwise announce "switch, off" with nothing saying what it switches (B rules: one
                    // accessible name per control).
                    Switch(recordOn, onRecord, modifier = Modifier.semantics { contentDescription = keepName })
                }
            }
            Spacer(Modifier.height(16.dp))
            // The caps, and what is used now: the effect of the next write is visible before it happens.
            if (usage != null) {
                AppCard(padding = PaddingValues(vertical = 4.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("screen-recording-usage")) {
                        Text(stringResource(R.string.screen_recording_caps), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.screen_recording_usage, usage.runs, com.past9.phoneaos.screen.ScreenRuns.MAX_RUNS, usage.bytes / 1_000_000, com.past9.phoneaos.screen.ScreenRuns.MAX_BYTES / 1_000_000),
                            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        Text(stringResource(R.string.screen_recording_usage_detail, usage.frames, com.past9.phoneaos.screen.ScreenRuns.MAX_FRAMES, usage.steps, com.past9.phoneaos.screen.ScreenRuns.MAX_STEPS),
                            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        if (usage.warn) Text(stringResource(R.string.screen_recording_warn), style = MaterialTheme.typography.bodySmall, color = cs.tertiary,
                            modifier = Modifier.padding(top = 6.dp).testTag("screen-recording-warn"))
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            if (storageProblem != null) {
                Text(storageProblem, style = MaterialTheme.typography.bodySmall, color = cs.error, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
            }
            if (saveProblem.isNotBlank()) {
                Surface(color = cs.errorContainer, contentColor = cs.onErrorContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.screen_recording_not_saved, saveProblem.take(120)), style = MaterialTheme.typography.bodySmall,
                            color = cs.onErrorContainer, modifier = Modifier.weight(1f))
                        TextButton(onClick = onRetrySave, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.screen_recording_retry_save), color = cs.error) }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.screen_recordings_eyebrow), style = com.past9.phoneaos.ui.theme.Eyebrow, color = cs.primary, modifier = Modifier.weight(1f).padding(start = 4.dp))
                if (runs.isNotEmpty()) TextButton(onClick = { selecting = !selecting; if (!selecting) picked.clear() }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (selecting) R.string.ui_cancel else R.string.screen_select))
                }
            }
            if (loading) Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                LoadingIndicator(Modifier.size(28.dp))
            }
            else if (runs.isEmpty()) Text(stringResource(R.string.screen_recordings_empty), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp))
            else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    runs.forEach { r ->
                        Surface(onClick = { if (selecting) picked[r.id] = picked[r.id] != true else onOpen(r.id) }, shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (selecting) {
                                    Checkbox(checked = picked[r.id] == true, onCheckedChange = { picked[r.id] = it }, modifier = Modifier.heightIn(min = 48.dp).testTag("screen-run-pick-${r.id}"))
                                    Spacer(Modifier.width(8.dp))
                                } else { Icon(Icons.Rounded.PlayCircle, null, tint = cs.primary); Spacer(Modifier.width(16.dp)) }
                                Column(Modifier.weight(1f)) {
                                    Text(r.app.ifBlank { r.pkg }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(whenText(r.startedAt) + " · " + pluralStringResource(R.plurals.screen_steps, r.steps, r.steps) + " · " + size(r.bytes) + (if (r.owner == "you") " · " + stringResource(R.string.screen_shown_by_you) else ""),
                                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (selecting) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { confirmPicked = true }, enabled = chosen.isNotEmpty(), modifier = Modifier.weight(1f).height(56.dp), shapes = ButtonDefaults.shapes(),
                            colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError)) {
                            Text(stringResource(R.string.screen_delete_picked, chosen.size), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                } else {
                    TextButton(onClick = { confirmAll = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.screen_delete_all_recordings), color = cs.error) }
                }
            }
        }
    }
}

/** Watch one run again: its pictures in order, with what was done written under each. */
@Composable
fun ScreenRunPlayerSheet(info: RunInfo, steps: List<RunStep>, picture: @Composable (Int) -> ImageBitmap?, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val shown = remember(steps) { steps.filter { it.frame >= 0 } }
    var at by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1f) }
    // Its pictures and steps are deleted from this phone for good: ask before removing anything.
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) {
        ConfirmSheet(Icons.Rounded.Delete, stringResource(R.string.screen_recording), stringResource(R.string.screen_delete_recording_confirm_title),
            stringResource(R.string.screen_delete_recording_confirm_line), confirm = stringResource(R.string.screen_delete_recording),
            onConfirm = { confirmDelete = false; onDelete() }, onDismiss = { confirmDelete = false }, destructive = true)
        return
    }
    LaunchedEffect(playing, shown.size, speed) {
        while (playing && shown.isNotEmpty()) { delay((1100 / speed).toLong()); if (at < shown.size - 1) at++ else playing = false }
    }
    val step = shown.getOrNull(at)
    val img = step?.let { picture(it.frame) }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 20.dp).navigationBarsPadding()) {
            SheetHead(Icons.Rounded.PlayCircle, stringResource(R.string.screen_recording), info.app.ifBlank { info.pkg }, whenText(info.startedAt) + " · " + stringResource(R.string.screen_kept_on_phone))
            Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth().weight(1f, fill = false), contentAlignment = Alignment.Center) {
                Box(Modifier.heightIn(max = 420.dp).aspectRatio(0.45f).clip(MaterialTheme.shapes.large).background(cs.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                    if (img != null) Image(img, stringResource(R.string.screen_run_picture_cd), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    else Text(if (shown.isEmpty()) stringResource(R.string.screen_run_no_pictures) else stringResource(R.string.screen_picture_not_kept), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(12.dp))
            Surface(color = cs.surfaceContainerHigh, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(if (shown.isEmpty()) stringResource(R.string.screen_no_steps) else stringResource(R.string.screen_step_of, at + 1, shown.size) + if (step?.by == "you") " · " + stringResource(R.string.screen_by_you) else "", style = com.past9.phoneaos.ui.theme.Eyebrow, color = cs.primary)
                    Text(step?.say ?: steps.lastOrNull()?.say.orEmpty(), style = MaterialTheme.typography.bodyLarge, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (shown.size > 1) Slider(at.toFloat(), { at = it.toInt().coerceIn(0, shown.size - 1); playing = false }, valueRange = 0f..(shown.size - 1).toFloat(), steps = (shown.size - 2).coerceAtLeast(0))
            // Playback speed: the recording is steps, so half speed is twice as long on each one.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.screen_speed), style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                listOf(0.5f to "0.5×", 1f to "1×", 2f to "2×").forEach { (v, label) ->
                    com.past9.phoneaos.ui.AppFilterChip(selected = speed == v, onClick = { speed = v }, label = { Text(label, style = MaterialTheme.typography.labelLarge) },
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(50), modifier = Modifier.heightIn(min = 48.dp).testTag("screen-speed-$label"))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { playing = false; if (at > 0) at-- }, enabled = at > 0, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) { Icon(Icons.Rounded.SkipPrevious, stringResource(R.string.screen_step_back)) }
                Button(onClick = { if (at >= shown.size - 1) at = 0; playing = !playing }, enabled = shown.size > 1, modifier = Modifier.weight(1.4f).height(56.dp), shapes = ButtonDefaults.shapes()) {
                    Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text(if (playing) stringResource(R.string.share_pause) else stringResource(R.string.share_play), style = MaterialTheme.typography.titleMedium)
                }
                OutlinedButton(onClick = { playing = false; if (at < shown.size - 1) at++ }, enabled = at < shown.size - 1, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) { Icon(Icons.Rounded.SkipNext, stringResource(R.string.screen_step_on)) }
            }
            TextButton(onClick = { confirmDelete = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.screen_delete_recording), color = cs.error) }
        }
    }
}

/** Apps the background screen never uses: the built-in money apps on this phone (fixed), and the ones the person added. */
@Composable
fun ScreenBlockedSheet(builtInHere: List<String>, added: List<Pair<String, String>>, onAdd: () -> Unit, onRemove: (String) -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    AppSheet(Icons.Rounded.Shield, stringResource(R.string.screen_bg), stringResource(R.string.screen_blocked_apps), onDismiss, primary = stringResource(R.string.screen_block_another), primaryEnabled = true, onPrimary = onAdd) {
        Text(stringResource(R.string.screen_blocked_body),
            style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.screen_always_blocked), style = com.past9.phoneaos.ui.theme.Eyebrow, color = cs.primary, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        Surface(color = cs.surfaceContainerHigh, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Lock, null, tint = cs.onSurfaceVariant); Spacer(Modifier.width(16.dp))
                Text(if (builtInHere.isEmpty()) stringResource(R.string.screen_no_money_apps) else builtInHere.joinToString(", "),
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.screen_blocked_by_you), style = com.past9.phoneaos.ui.theme.Eyebrow, color = cs.primary, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        if (added.isEmpty()) Text(stringResource(R.string.screen_none_added), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
        else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            added.forEach { (pkg, label) ->
                Surface(color = cs.surfaceContainerHigh, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.heightIn(min = 56.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(label.ifBlank { pkg }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(pkg, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = { onRemove(pkg) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.screen_unblock)) }
                    }
                }
            }
        }
    }
}

/** Save what was just done (by the agent, or by hand) as a learned app tool: a name, what it does, and which typed words change each time. */
@Composable
fun ScreenSaveSkillSheet(app: String, steps: List<String>, typed: List<String>, error: String, onSave: (name: String, description: String, inputs: Map<String, String>) -> Unit,
                         suggestedName: String = "", onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var name by remember(suggestedName) { mutableStateOf(suggestedName.replace('_', ' ')) }
    var what by remember { mutableStateOf("") }
    val on = remember { mutableStateMapOf<Int, Boolean>().apply { typed.indices.forEach { put(it, true) } } }
    val slug = LearnedApp.slug(name)
    // The limit is checked here, at the point of acting, not after a long sheet's Save has already failed.
    val tooMany = steps.size > ScreenLearned.MAX_STEPS
    AppSheet(Icons.Rounded.AutoAwesome, stringResource(R.string.screen_learned_app), stringResource(R.string.screen_save_for, app), onDismiss, primary = stringResource(R.string.machines_save),
        primaryEnabled = slug.length >= 2 && what.isNotBlank() && !tooMany,
        onPrimary = { onSave(slug, what.trim(), typed.withIndex().filter { on[it.index] == true }.associate { (i, t) -> (if (typed.size == 1) "text" else "text${i + 1}") to t }) }) {
        Text(pluralStringResource(R.plurals.screen_save_body, steps.size, steps.size),
            style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.screen_steps_of_limit, steps.size, ScreenLearned.MAX_STEPS),
            style = MaterialTheme.typography.bodySmall, color = if (tooMany) cs.error else cs.onSurfaceVariant)
        if (tooMany) Text(stringResource(R.string.screen_save_too_many, steps.size, ScreenLearned.MAX_STEPS), style = MaterialTheme.typography.bodyMedium, color = cs.error)
        Spacer(Modifier.height(16.dp))
        SheetField(name, { name = it }, stringResource(R.string.screen_call_it), stringResource(R.string.screen_call_it_hint), singleLine = true, keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.None))
        Spacer(Modifier.height(12.dp))
        SheetField(what, { what = it }, stringResource(R.string.screen_what_it_does), stringResource(R.string.screen_what_it_does_hint), minLines = 2, keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        if (typed.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.screen_changes_eyebrow), style = com.past9.phoneaos.ui.theme.Eyebrow, color = cs.primary, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp)) {
                typed.forEachIndexed { i, t ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("“" + t.take(60) + "”", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (on[i] == true) stringResource(R.string.screen_fills_in) else stringResource(R.string.screen_exact_words), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                        Switch(on[i] == true, { on[i] = it })
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.screen_the_steps), style = com.past9.phoneaos.ui.theme.Eyebrow, color = cs.primary, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        Text(steps.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
        if (error.isNotBlank()) Text(error, style = MaterialTheme.typography.bodyMedium, color = cs.error, modifier = Modifier.padding(top = 12.dp))
    }
}

/** Type into the hidden screen while you have taken it over. */
@Composable
fun ScreenTypeSheet(onType: (String, Boolean) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf(false) }
    AppSheet(Icons.Rounded.Keyboard, stringResource(R.string.screen_bg), stringResource(R.string.screen_type_into), onDismiss, primary = stringResource(R.string.screen_type_it), primaryEnabled = text.isNotEmpty(), onPrimary = { onType(text, secret) }) {
        SheetField(text, { text = it }, stringResource(R.string.screen_type_field), "", minLines = 2, keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.screen_private), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.screen_private_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(secret, { secret = it })
        }
    }
}

// ---- wiring to the phone ----

@Composable
internal fun RunsHost(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val g = remember { com.past9.phoneaos.App.graph(context) }
    val runs = remember { Screens.runs(context) }
    val session = remember { Screens.session(context) }
    val scope = rememberCoroutineScope()
    // Nothing here runs on the composition thread: the list, the usage, the steps and each picture are loaded off-main.
    var list by remember { mutableStateOf<List<RunInfo>?>(null) }
    var usage by remember { mutableStateOf<com.past9.phoneaos.screen.RunUsage?>(null) }
    var storage by remember { mutableStateOf<String?>(null) }
    var bump by remember { mutableIntStateOf(0) }
    LaunchedEffect(bump) {
        list = withContext(com.past9.phoneaos.ui.Loads.io) { runs.list() }
        usage = withContext(com.past9.phoneaos.ui.Loads.io) { runs.usage() }
        storage = withContext(com.past9.phoneaos.ui.Loads.io) { runs.storageProblem() }
    }
    var open by remember { mutableStateOf<String?>(null) }
    val recordLoaded = com.past9.phoneaos.ui.rememberLoaded(Unit) { g.settings.extra(Screens.RECORD) != "0" }
    var recordNow by remember { mutableStateOf<Boolean?>(null) }
    val record = recordNow ?: recordLoaded ?: true
    var choose by remember { mutableStateOf(false) }
    var learnedOpen by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    val learned by g.runtime.learned.apps.collectAsState()
    val playing = open?.let { id -> list?.firstOrNull { it.id == id } }
    when {
        learnedOpen -> ScreenLearnedAppsSheet(learned.filter { it.isScreen },
            com.past9.phoneaos.ui.screens.LearnedEdit({ id, name -> g.runtime.learned.rename(id, name) }, { id, tool, with -> g.runtime.learned.replaceTool(id, tool, with) }),
            onDismiss = { learnedOpen = false })
        recording -> {
            val apps = com.past9.phoneaos.ui.rememberLoaded(Unit) {
                val block = Screens.config(context).blocklist
                runCatching { InstalledApps(context).everything().filter { block.blocked(it.pkg, it.label) == null }.sortedBy { it.label.lowercase() } }.getOrDefault(emptyList())
            }
            ScreenRecordSheet(apps.orEmpty(), apps == null, usage,
                initialQuality = com.past9.phoneaos.screen.ScreenRecording.quality(g.settings.extra(Screens.RECORD_QUALITY)),
                initialMinutes = com.past9.phoneaos.screen.ScreenRecording.minutes(g.settings.extra(Screens.RECORD_MINUTES)),
                onStart = { app, quality, minutes ->
                    val (q, m) = com.past9.phoneaos.screen.ScreenRecording.stored(quality, minutes)
                    g.settings.setExtra(Screens.RECORD_QUALITY, q); g.settings.setExtra(Screens.RECORD_MINUTES, m)
                    recording = false
                    scope.launch {
                        val why = session.userShow(app.pkg)
                        if (why == null) ScreenUi.show.value = ScreenUi.PEEK else com.past9.phoneaos.ui.AppNotice.say(why.substringBefore('.').take(90))
                    }
                }, onDismiss = { recording = false })
        }
        playing != null -> {
            val steps = com.past9.phoneaos.ui.rememberLoaded(playing.id) { runs.steps(playing.id) }
            if (steps == null) AgentSheet(onDismiss = { open = null }) {
                Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(28.dp)) }
            } else ScreenRunPlayerSheet(playing, steps,
                picture = { n ->
                    // One decode per (run, frame), and never for two different frames at once.
                    val frame = produceState<ImageBitmap?>(null, playing.id, n) {
                        value = withContext(com.past9.phoneaos.ui.Loads.io) {
                            runCatching { runs.picture(playing.id, n)?.let { BitmapFactory.decodeFile(it.absolutePath)?.asImageBitmap() } }.getOrNull()
                        }
                    }
                    frame.value
                },
                onDelete = { runs.delete(playing.id); list = null; bump++; open = null }, onDismiss = { open = null })
        }
        choose -> {
            val apps = com.past9.phoneaos.ui.rememberLoaded(Unit) {
                val block = Screens.config(context).blocklist
                runCatching { InstalledApps(context).everything().filter { block.blocked(it.pkg, it.label) == null }.sortedBy { it.label.lowercase() } }.getOrDefault(emptyList())
            }
            ScreenAppPickerSheet(apps.orEmpty(), apps == null, stringResource(R.string.screen_show_job), stringResource(R.string.screen_show_job_line), onPick = { c ->
                choose = false
                scope.launch {
                    val why = session.userShow(c.pkg)
                    if (why == null) ScreenUi.show.value = ScreenUi.PEEK else com.past9.phoneaos.ui.AppNotice.say(why.substringBefore('.').take(90))
                }
            }, onDismiss = { choose = false })
        }
        else -> ScreenRunsSheet(list.orEmpty(), learned.filter { it.isScreen }, record, onOpen = { open = it },
            onDeleteAll = { runs.deleteAll(); list = null; bump++ },
            onRecord = { on -> recordNow = on; g.settings.setExtra(Screens.RECORD, if (on) "1" else "0") }, onShow = { choose = true },
            onLearned = { learnedOpen = true }, onDismiss = onDismiss, loading = list == null,
            usage = usage, storageProblem = storage, saveProblem = session.lastRunProblem.stripPrefix(),
            onRetrySave = { scope.launch { session.retryRunSave(); bump++ } },
            onDelete = { ids -> ids.forEach { runs.delete(it) }; list = null; bump++ },
            onRecordApp = { recording = true })
    }
}

/** The save failure's own words, without the "Not saved:" the tools put in front of them. */
private fun String.stripPrefix(): String = removePrefix("Not saved:").trim()

/** All the learned phone apps, each with its tools and the sheets to rename, undo or delete them. */
@Composable
internal fun ScreenLearnedAppsSheet(apps: List<LearnedApp>, edit: LearnedEdit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            SheetHead(Icons.Rounded.Hub, stringResource(R.string.screen_bg), stringResource(R.string.screen_learned_phone_apps), stringResource(R.string.screen_learned_help))
            Spacer(Modifier.height(20.dp))
            if (apps.isEmpty()) Text(stringResource(R.string.screen_learned_none), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                apps.forEach { app ->
                    AppCard(padding = PaddingValues(vertical = 4.dp)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text(app.name, style = MaterialTheme.typography.titleSmall)
                            ScreenLearnedDetails(app, edit)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BlockedHost(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var choose by remember { mutableStateOf(false) }
    // The installed-app scan, the built-in list and the person's additions all come from the system: load them off-main.
    val installed = com.past9.phoneaos.ui.rememberLoaded(Unit) { runCatching { InstalledApps(context).everything() }.getOrDefault(emptyList()) }
    val builtIn = com.past9.phoneaos.ui.rememberLoaded(Unit) { com.past9.phoneaos.screen.ScreenBlocklist(Screens.builtInBlocklist(context)) }
    val added = com.past9.phoneaos.ui.rememberLoaded(tick) { Screens.blockAdded(context).map { it.substringBefore('|').trim() to it.substringAfter('|', "").trim() } }
    if (installed == null || builtIn == null || added == null) {
        AgentSheet(onDismiss) { Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(28.dp)) } }
    } else if (choose) ChoiceSheet(Icons.Rounded.Shield, stringResource(R.string.screen_blocked_apps), stringResource(R.string.screen_block_which),
        installed.filter { a -> builtIn.blocked(a.pkg, a.label) == null && added.none { it.first == a.pkg } }.sortedBy { it.label.lowercase() }.map { SheetChoice(it.pkg, it.label, it.pkg) },
        onPick = { c -> Screens.blockAdd(context, c.id, c.title); tick++; choose = false }, onDismiss = { choose = false }, line = stringResource(R.string.screen_block_line))
    else ScreenBlockedSheet(installed.filter { builtIn.blocked(it.pkg, it.label) != null }.map { it.label }.distinct().sorted(), added, onAdd = { choose = true },
        onRemove = { Screens.blockRemoveAdded(context, it); tick++ }, onDismiss = onDismiss)
}

/** The person saving what is on the run so far. Their own yes is the tap on Save. */
@Composable
internal fun SaveSkillHost(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val g = remember { com.past9.phoneaos.App.graph(context) }
    val session = remember { Screens.session(context) }
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf("") }
    val run = remember { session.runSteps }
    val doing = remember(run) { run.filter { it.kind in com.past9.phoneaos.screen.ScreenSkills.DOING } }
    val typed = remember(doing) { doing.filter { it.kind == "type" && !it.secret && it.text.isNotBlank() }.map { it.text }.distinct() }
    ScreenSaveSkillSheet(session.state.collectAsState().value.app, doing.map { it.say }, typed, error, onSave = { name, what, inputs ->
        scope.launch {
            // Typed: the sheet knows a save landed from the result itself, never from the wording of a message.
            when (val out = ScreenLearned.saveResult(session, g.runtime.learned, InstalledApps(context), Screens.config(context).blocklist, YesContext, name, what, inputs, readOnly = false, by = "you")) {
                is ScreenLearned.SaveResult.Saved -> { com.past9.phoneaos.ui.AppNotice.say(context.getString(R.string.screen_saved_learned)); onDismiss() }
                is ScreenLearned.SaveResult.Failed -> error = out.message
            }
        }
    }, onDismiss = onDismiss, suggestedName = run {
        // A name the person would recognise: the app's own label and what they did, not "text" and "text2".
        val app = session.state.value.app
        val action = doing.firstOrNull()?.say?.take(40).orEmpty()
        com.past9.phoneaos.connections.LearnedApp.slug("$app $action").take(30).trimEnd('_')
    })
}

/** The person is the one tapping: nothing to ask them twice. */
internal object YesContext : com.past9.phoneaos.agent.ToolContext {
    override val agentLabel = "you"
    override suspend fun activity(text: String, meta: org.json.JSONObject): Long = 0
    override suspend fun updateActivity(id: Long, text: String, meta: org.json.JSONObject) {}
    override suspend fun ask(question: String, options: List<String>): String? = "Approve"
    override suspend fun notify(title: String, body: String) {}
}
