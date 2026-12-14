package com.past9.phoneaos.ui.screens

import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.past9.phoneaos.R
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.App
import com.past9.phoneaos.share.recordingShareIntent
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.AppNotice
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.ComposerBoxes
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.ErrorState
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.RecordingPlayer
import com.past9.phoneaos.ui.SheetHead
import com.past9.phoneaos.voice.DictationFolder
import com.past9.phoneaos.voice.Dictations
import com.past9.phoneaos.voice.PieceTranscriber
import com.past9.phoneaos.voice.RecordingCleanupPlan
import com.past9.phoneaos.voice.RecordingStorageBlock
import com.past9.phoneaos.voice.RecordingStorageDecision
import com.past9.phoneaos.voice.RecordingUsage
import com.past9.phoneaos.voice.SavedDictation
import com.past9.phoneaos.voice.TakeQueueUsage
import com.past9.phoneaos.voice.Takes
import com.past9.phoneaos.voice.Words
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A write-down from the saved audio that is running, by recording: it goes on when he leaves the screen. */
private object Again { val running = mutableStateMapOf<String, String>() }

@Composable
private fun whenLine(d: SavedDictation): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return com.past9.phoneaos.system.DateText.weekdayShort(context, d.startedAt) + " " +
        com.past9.phoneaos.system.DateText.shortDate(context, d.startedAt) + ", " +
        com.past9.phoneaos.system.DateText.time(context, d.startedAt)
}

/** A recording's length in the reader's language: minutes and seconds, or seconds alone. */
@Composable
fun humanDuration(ms: Long): String {
    val s = (ms + 500) / 1000
    return if (s >= 60) stringResource(R.string.rec_len_min_sec, s / 60, s % 60) else stringResource(R.string.rec_len_sec, s)
}

/** A file size in the phone's own short form (KB, MB, GB), as the system writes it. */
@Composable
fun humanFileSize(bytes: Long): String = android.text.format.Formatter.formatShortFileSize(LocalContext.current, bytes)

/** Everything the screen reads at once, off the main thread. */
private data class RecordingsData(
    val rows: List<SavedDictation>,
    val usage: RecordingUsage,
    val queue: TakeQueueUsage,
    val queueProblems: List<String>,
)

/** Plain words for how it ended. Empty: nothing to say. */
@Composable
private fun stateLine(d: SavedDictation): String = when {
    d.state == "recording" -> stringResource(R.string.rec_recording_now)
    d.state == "interrupted" -> stringResource(R.string.rec_cut_off)
    d.state == "kept" -> stringResource(R.string.rec_partly)
    d.state == "cancelled" -> stringResource(R.string.rec_cancelled_kept)
    d.state == "storage_full" -> stringResource(R.string.rec_storage_full_state)
    d.text.isBlank() && d.audio != null -> stringResource(R.string.rec_no_words)
    d.audio == null -> stringResource(R.string.rec_audio_gone)
    else -> ""
}

/**
 * Every dictation kept on this phone, newest first, with its words and audio: play, rename, share, delete one scope or
 * the other, read the storage caps and the queue, and clean up only what is confirmed. Insert goes into [boxKey]'s box.
 */
@Composable
fun RecordingsScreen(boxKey: String, onBack: () -> Unit, onOpenComposer: () -> Unit = {}) {
    val ctx = LocalContext.current
    val folder = remember { Dictations.of(ctx) }
    val scope = rememberCoroutineScope()
    // null = the first read has not landed yet; the screen shows a spinner instead of a false "nothing here".
    var data by remember { mutableStateOf<RecordingsData?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var retryTick by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<SavedDictation?>(null) }
    var pendingDelete by remember { mutableStateOf<Pair<SavedDictation, Boolean>?>(null) } // true: the whole recording
    var cleanupPlan by remember { mutableStateOf<RecordingCleanupPlan?>(null) }
    var cleaning by remember { mutableStateOf(false) }

    suspend fun readAll(): RecordingsData = withContext(Loads.io) {
        val takes = runCatching { Takes.of(ctx) }.getOrNull()
        RecordingsData(folder.list(), folder.usage(), takes?.usage() ?: TakeQueueUsage(0, 0, 0), takes?.tidyProblems?.value.orEmpty())
    }

    // A running one shows its words as they come. Only while this screen is in front.
    val life = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(life, retryTick) {
        life.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) {
                try {
                    data = readAll(); failure = null
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (e: Exception) { failure = e.message.orEmpty().ifBlank { "read failed" } }
                delay(1_500)
            }
        }
    }
    fun refresh() { retryTick++ }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.ui_back)) }
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.rec_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.rec_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
    ) { pad ->
        val shown = data
        when {
            failure != null -> ErrorState(
                title = stringResource(R.string.rec_load_failed),
                line = stringResource(R.string.rec_load_failed_line),
                detail = failure,
                onRetry = { retryTick++ },
                modifier = Modifier.padding(pad),
            )
            shown == null -> Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(28.dp)) }
            shown.rows.isEmpty() -> EmptyState(
                title = stringResource(R.string.rec_empty),
                line = stringResource(R.string.rec_empty_body),
                modifier = Modifier.fillMaxSize().padding(pad),
                action = { Button(onClick = onOpenComposer, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.rec_open_composer)) } },
            )
            else -> LazyColumn(Modifier.fillMaxSize().padding(pad), verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp)) {
                item(key = "usage") {
                    UsageCard(
                        usage = shown.usage,
                        onCleanup = {
                            scope.launch {
                                val d = withContext(Loads.io) { folder.preflight() }
                                when (d) {
                                    RecordingStorageDecision.Ready -> AppNotice.say(ctx.getString(R.string.rec_cleanup_none))
                                    is RecordingStorageDecision.NeedsCleanup -> cleanupPlan = d.plan
                                    is RecordingStorageDecision.Blocked -> AppNotice.say(ctx.getString(when (d.reason) {
                                        RecordingStorageBlock.PROTECTED_AUDIO -> R.string.rec_blocked_protected
                                        RecordingStorageBlock.NOTE_COUNT -> R.string.rec_blocked_notes
                                        RecordingStorageBlock.AUDIO_BYTES -> R.string.rec_blocked_bytes
                                        RecordingStorageBlock.AUDIO_COUNT -> R.string.rec_blocked_audio
                                    }))
                                }
                            }
                        },
                    )
                }
                if (shown.queue.pendingCount > 0 || shown.queueProblems.isNotEmpty()) item(key = "queue") {
                    TakeQueueStatus(shown.queue, shown.queueProblems) {
                        scope.launch {
                            withContext(Loads.io) { runCatching { Takes.of(ctx).resume() } }
                            refresh()
                        }
                    }
                }
                items(shown.rows, key = { it.id }) { d -> RecordingRow(d) { open = d.id } }
            }
        }
    }

    // One player per open sheet: it is created with the sheet and released when the sheet leaves.
    open?.let { id ->
        data?.rows?.firstOrNull { it.id == id }?.let { d ->
            val scopeOwner = scope
            RecordingSheet(
                d = d, boxKey = boxKey,
                onDone = { open = null; onBack() },
                onDismiss = { open = null },
                onRename = { renaming = d },
                onShare = {
                    runCatching { ctx.startActivity(android.content.Intent.createChooser(recordingShareIntent(ctx, d), ctx.getString(R.string.rec_share_title)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { AppNotice.say(ctx.getString(R.string.rec_share_failed, it.message.orEmpty())) }
                },
                onDeleteAudio = { pendingDelete = d to false },
                onDeleteRecording = { pendingDelete = d to true },
                onRefresh = { refresh() },
                onTranscribe = { refresh() },
                scopeOwner = scopeOwner,
            )
        }
    }

    // Rename: 1..80 code points, no slashes or controls, saved in the sidecar, with a real 10-second undo.
    renaming?.let { d ->
        RenameRecordingSheet(
            initial = d.name,
            onDismiss = { renaming = null },
            onRename = { name ->
                val old = d.name
                renaming = null
                scope.launch {
                    val saved = runCatching { withContext(Loads.io) { folder.rename(d.id, name) } }
                    if (saved.isFailure) { AppNotice.say(ctx.getString(R.string.rec_rename_failed)); return@launch }
                    refresh()
                    AppNotice.say(ctx.getString(R.string.rec_renamed), ctx.getString(R.string.ui_undo), 10_000) {
                        scope.launch {
                            val current = withContext(Loads.io) { runCatching { folder.get(d.id)?.name } .getOrNull() }
                            if (current == name) withContext(Loads.io) { if (old.isBlank()) folder.clearName(d.id) else runCatching { folder.rename(d.id, old) } }
                            refresh()
                        }
                    }
                }
            },
        )
    }

    // Two different destructive scopes, two different confirmations, never an undo for a deleted file.
    pendingDelete?.let { (d, whole) ->
        ConfirmSheet(
            Icons.Rounded.Delete,
            stringResource(R.string.rec_delete_eyebrow),
            stringResource(if (whole) R.string.rec_delete_recording_title else R.string.rec_delete_audio_title),
            stringResource(if (whole) R.string.rec_delete_recording_line else R.string.rec_delete_audio_line),
            confirm = stringResource(if (whole) R.string.rec_delete_recording_confirm else R.string.rec_delete_audio_confirm),
            destructive = true,
            onConfirm = {
                pendingDelete = null
                scope.launch {
                    val ok = withContext(Loads.io) { if (whole) folder.forget(d.id) else folder.deleteAudio(d.id) }
                    if (whole && ok) open = null
                    if (!ok) AppNotice.say(ctx.getString(R.string.rec_delete_failed))
                    refresh()
                }
            },
            onDismiss = { pendingDelete = null },
        )
    }

    cleanupPlan?.let { plan ->
        ConfirmSheet(
            Icons.Rounded.Delete,
            stringResource(R.string.rec_cleanup_eyebrow),
            stringResource(R.string.rec_cleanup_title),
            stringResource(R.string.rec_cleanup_line, plan.audioOnlyCount, plan.recordingCount),
            confirm = stringResource(R.string.rec_cleanup_confirm),
            destructive = true,
            onConfirm = {
                val target = cleanupPlan ?: return@ConfirmSheet
                cleanupPlan = null
                cleaning = true
                scope.launch {
                    val done = runCatching { withContext(Loads.io) { folder.applyCleanup(target) } }
                    cleaning = false
                    if (done.isFailure) AppNotice.say(ctx.getString(R.string.rec_cleanup_failed)) else AppNotice.say(ctx.getString(R.string.rec_cleanup_done, target.audioOnlyCount + target.recordingCount))
                    refresh()
                }
            },
            onDismiss = { cleanupPlan = null },
        )
    }
    if (cleaning) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
}

/** The exact caps, the warning at 80%, and the only route to a confirmed cleanup. */
@Composable
fun UsageCard(usage: RecordingUsage, onCleanup: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val warn = usage.audioCount >= DictationFolder.WARN_AUDIO || usage.noteCount >= DictationFolder.WARN_NOTES || usage.audioBytes >= DictationFolder.WARN_AUDIO_BYTES
    Surface(shape = MaterialTheme.shapes.large, color = if (warn) cs.tertiaryContainer else cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text(stringResource(R.string.rec_usage, usage.audioCount, DictationFolder.KEEP_AUDIO, usage.noteCount, DictationFolder.KEEP_NOTES, humanFileSize(usage.audioBytes), humanFileSize(DictationFolder.MAX_AUDIO_BYTES)), style = MaterialTheme.typography.bodySmall, color = if (warn) cs.onTertiaryContainer else cs.onSurfaceVariant)
            if (warn) {
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.rec_usage_warn), style = MaterialTheme.typography.bodySmall, color = cs.onTertiaryContainer)
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = onCleanup, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.rec_cleanup_open)) }
            } else {
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = onCleanup, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.rec_cleanup_open)) }
            }
        }
    }
}

/** The instant-send queue, only when it has something to say: waiting work, or files that could not be tidied. */
@Composable
fun TakeQueueStatus(usage: TakeQueueUsage, problems: List<String>, onRetry: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    if (problems.isNotEmpty()) {
        ErrorState(
            title = stringResource(R.string.rec_queue_problem),
            line = stringResource(R.string.rec_queue_problem_line),
            detail = problems.joinToString("\n"),
            onRetry = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
        return
    }
    Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text(stringResource(R.string.rec_queue_title), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(2.dp))
            Text(stringResource(R.string.rec_queue_line, usage.pendingCount, humanFileSize(usage.pendingBytes)), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            if (usage.oldestPendingAgeMs > 0) Text(stringResource(R.string.rec_queue_oldest, humanDuration(usage.oldestPendingAgeMs)), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_retry)) }
        }
    }
}

@Composable
private fun RecordingRow(d: SavedDictation, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = MaterialTheme.shapes.large, color = c.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Mic, null, tint = c.primary)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(d.name.ifBlank { whenLine(d) }, style = MaterialTheme.typography.labelLarge)
                    if (d.name.isNotBlank()) Text(whenLine(d), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                }
                Text(humanDuration(d.durationMs), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            }
            val again = Again.running[d.id]
            val state = again ?: stateLine(d)
            if (state.isNotEmpty()) { Spacer(Modifier.height(4.dp)); Text(state, style = MaterialTheme.typography.bodySmall, color = c.tertiary) }
            if (d.text.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(d.text, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun RecordingSheet(
    d: SavedDictation, boxKey: String, onDone: () -> Unit, onDismiss: () -> Unit,
    onRename: () -> Unit, onShare: () -> Unit, onDeleteAudio: () -> Unit, onDeleteRecording: () -> Unit,
    onRefresh: () -> Unit, onTranscribe: () -> Unit,
    scopeOwner: kotlinx.coroutines.CoroutineScope,
) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val again = Again.running[d.id]
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            SheetHead(Icons.Rounded.Mic, humanDuration(d.durationMs), d.name.ifBlank { whenLine(d) }, stateLine(d).ifEmpty { null })
            Spacer(Modifier.height(16.dp))
            if (d.text.isNotBlank()) SelectionContainer { Text(d.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.heightIn(min = 48.dp)) }
            else Text(stringResource(R.string.rec_no_words_yet), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            // The player is created here and disposed with the sheet; it never starts by itself.
            d.audio?.takeIf { d.state != "recording" }?.let { audio ->
                RecordingPlayer(audio, d.name.ifBlank { whenLine(d) }, onRetry = onRefresh)
                Spacer(Modifier.height(12.dp))
            }
            if (d.text.isNotBlank()) {
                FilledTonalButton(onClick = {
                    val box = ComposerBoxes.box(boxKey)
                    box.draft = Words.join(box.draft, d.text)
                    onDone()
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.rec_insert)) }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { clip.setText(AnnotatedString(d.text)); AppNotice.say(ctx.getString(R.string.machines_copied)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.rec_copy)) }
                Spacer(Modifier.height(8.dp))
            }
            val audio = d.audio
            if (audio != null && d.state != "recording") {
                OutlinedButton(enabled = again == null, onClick = {
                    Again.running[d.id] = ctx.getString(R.string.rec_writing)
                    val g = App.graph(ctx)
                    scopeOwner.launch {
                        try {
                            Dictations.of(ctx).transcribeAgain(d.id, { pcm -> PieceTranscriber.transcribe(ctx, pcm) }) { i, n -> Again.running[d.id] = ctx.getString(R.string.rec_writing_part, minOf(i + 1, n), n) }
                            com.past9.phoneaos.remote.RemoteHub.session.value?.pushDictations()
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e
                        } catch (e: Exception) { AppNotice.say(ctx.getString(R.string.rec_failed, e.message)) }
                        finally { Again.running.remove(d.id); onTranscribe() }
                    }
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(again ?: stringResource(R.string.rec_transcribe_again)) }
                Spacer(Modifier.height(8.dp))
            }
            // Names and files: rename is reversible; the two deletions are not, and each confirms its own scope.
            OutlinedButton(onClick = onRename, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.DriveFileRenameOutline, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.rec_rename))
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onShare, enabled = audio != null, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.Share, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.rec_share))
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onDeleteAudio, enabled = audio != null, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.rec_delete_audio)) }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onDeleteRecording, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(stringResource(R.string.rec_delete_recording)) }
        }
    }
}

/** A name for a recording: 1..80 code points, no slashes or control characters, never silently cut. */
@Composable
private fun RenameRecordingSheet(initial: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var name by remember(initial) { mutableStateOf(initial) }
    val trimmed = name.trim()
    val codePoints = trimmed.codePointCount(0, trimmed.length)
    val bad = codePoints !in 1..DictationFolder.MAX_NAME_CODE_POINTS || trimmed.any { it == '/' || it == '\\' || Character.isISOControl(it) }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            SheetHead(Icons.Rounded.DriveFileRenameOutline, stringResource(R.string.rec_rename_eyebrow), stringResource(R.string.rec_rename_title))
            Spacer(Modifier.height(16.dp))
            AppTextField(name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                isError = bad,
                supportingText = { Text(if (bad) stringResource(R.string.rec_rename_hint, DictationFolder.MAX_NAME_CODE_POINTS) else stringResource(R.string.helpers_tag_count, codePoints, DictationFolder.MAX_NAME_CODE_POINTS)) })
            Spacer(Modifier.height(16.dp))
            Button(onClick = { onRename(trimmed) }, enabled = !bad, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.rec_rename_save)) }
        }
    }
}
