package com.past9.phoneaos.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.ErrorState
import com.past9.phoneaos.ui.Markdown
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.launch
import java.io.File

/** What reading a report found: success, a missing file, or a file that could not be read for a stated reason. */
sealed interface ReportLoadResult {
    data class Ready(val file: File, val text: String) : ReportLoadResult
    data class Missing(val file: File) : ReportLoadResult
    data class Unreadable(val file: File, val reason: String) : ReportLoadResult
}

enum class ReportOperation { SAVE, SHARE }

/** Typed feedback: success and failure never share a colour or a container, and a failure can repeat its own operation. */
sealed interface ReportFeedback {
    data class Success(val operation: ReportOperation) : ReportFeedback
    data class Error(val operation: ReportOperation, val message: String, val detail: String? = null) : ReportFeedback
}

/** A report, full screen inside the app: read it, jump to a heading, share it, save it, or ask for a new one. */
@Composable
fun ReportScreen(path: String, onBack: () -> Unit, onRegenerate: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    var retryTick by remember { mutableStateOf(0) }
    // Reading the report is disk work: it lands off-main, and null means the first read is still on its way.
    val loaded = rememberLoaded(path, retryTick) {
        val f = File(path)
        when {
            !f.isFile -> ReportLoadResult.Missing(f)
            else -> runCatching { f.readText() }.fold({ ReportLoadResult.Ready(f, it) }, { ReportLoadResult.Unreadable(f, it.message.orEmpty()) })
        }
    }
    val fallbackTitle = stringResource(R.string.report_title)
    var feedback by remember(path) { mutableStateOf<ReportFeedback?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val ready = loaded as? ReportLoadResult.Ready
    val present = ready != null && ready.text.isNotBlank()
    val doc = remember(ready?.text, fallbackTitle) { ready?.let { ReportDocument.parse(it.text, fallbackTitle) } }

    fun share() {
        val r = ready ?: return
        val title = doc?.title ?: fallbackTitle
        feedback = runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", r.file)
            val send = Intent(Intent.ACTION_SEND).setType("text/markdown").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, r.text)
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ReportFeedback.Success(ReportOperation.SHARE)
        }.getOrElse { ReportFeedback.Error(ReportOperation.SHARE, ctx.getString(R.string.report_share_failed, it.message.orEmpty()), it.message) }
    }

    fun save() {
        val r = ready ?: return
        val title = doc?.title ?: fallbackTitle
        feedback = runCatching {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, reportDownloadName(title))
                put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/markdown")
            }
            val uri = ctx.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("no Downloads folder")
            ctx.contentResolver.openOutputStream(uri)!!.use { it.write(r.text.toByteArray()) }
            ReportFeedback.Success(ReportOperation.SAVE)
        }.getOrElse { ReportFeedback.Error(ReportOperation.SAVE, ctx.getString(R.string.report_save_failed, it.message.orEmpty()), it.message) }
    }

    fun retry(op: ReportOperation) = if (op == ReportOperation.SAVE) save() else share()

    SubScreen(doc?.title ?: stringResource(R.string.report_title), stringResource(R.string.report_min_read, ((doc?.wordCount ?: 0) / 220).coerceAtLeast(1)), onBack, actions = {
        IconButton(onClick = { share() }, enabled = present) { Icon(Icons.Rounded.Share, stringResource(R.string.report_share)) }
        IconButton(onClick = { save() }, enabled = present) { Icon(Icons.Rounded.Download, stringResource(R.string.report_save)) }
    }) { pad ->
        when (loaded) {
            null -> Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(28.dp)) }
            is ReportLoadResult.Missing -> ErrorState(
                title = stringResource(R.string.report_missing_title),
                line = stringResource(R.string.report_missing_line),
                detail = (loaded as ReportLoadResult.Missing).file.path,
                onRetry = { retryTick++ },
                modifier = Modifier.padding(pad),
            )
            is ReportLoadResult.Unreadable -> ErrorState(
                title = stringResource(R.string.report_unreadable_title),
                line = stringResource(R.string.report_unreadable_line),
                detail = (loaded as ReportLoadResult.Unreadable).reason,
                onRetry = { retryTick++ },
                modifier = Modifier.padding(pad),
            )
            is ReportLoadResult.Ready -> {
                val d = doc ?: return@SubScreen
                if (!present) EmptyState(
                    title = stringResource(R.string.report_empty_title),
                    line = stringResource(R.string.report_empty_line),
                    modifier = Modifier.padding(pad),
                    action = { Button(onClick = { retryTick++ }) { Text(stringResource(R.string.ui_retry)) } },
                ) else {
                    // Title and index are always items; the feedback card and the intro only sometimes, so the
                    // section offset is computed from the same conditions this list renders instead of a fixed 4.
                    fun sectionItem(index: Int) = 2 + (if (feedback != null) 1 else 0) + (if (d.intro.isNotBlank()) 1 else 0) + index
                    LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(pad),
                    contentPadding = PaddingValues(horizontal = com.past9.phoneaos.ui.sidePad(20.dp), vertical = 8.dp),
                ) {
                    item(key = "title") {
                        Column(Modifier.fillMaxWidth()) {
                            Text(d.title, style = MaterialTheme.typography.headlineSmall)
                            Spacer(Modifier.height(4.dp))
                            Text(d.period ?: stringResource(R.string.report_period_none), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { onRegenerate(d.title) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.chat_regenerate))
                            }
                        }
                    }
                    feedback?.let { f ->
                        item(key = "feedback") {
                            when (f) {
                                is ReportFeedback.Success -> Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                                ) {
                                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.width(10.dp))
                                        Text(stringResource(if (f.operation == ReportOperation.SAVE) R.string.report_saved else R.string.report_shared), style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                                is ReportFeedback.Error -> ErrorState(
                                    title = stringResource(if (f.operation == ReportOperation.SAVE) R.string.report_save_failed_title else R.string.report_share_failed_title),
                                    line = f.message,
                                    detail = f.detail,
                                    onRetry = { retry(f.operation) },
                                    onDismiss = { feedback = null },
                                )
                            }
                        }
                    }
                    if (d.sections.isNotEmpty()) {
                        item(key = "index") {
                            Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp)) {
                                Text(stringResource(R.string.report_index).uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.height(6.dp))
                                androidx.compose.foundation.layout.FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    d.sections.forEachIndexed { i, s ->
                                        com.past9.phoneaos.ui.AppFilterChip(
                                            selected = false,
                                            onClick = { scope.launch { listState.animateScrollToItem(sectionItem(i)) } },
                                            label = { Text(s.heading, maxLines = 1) },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (d.intro.isNotBlank()) item(key = "intro") {
                        Markdown(d.intro, Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                    items(d.sections, key = { it.id }) { s ->
                        Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                            Text(s.heading, style = if (s.level == 2) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium)
                            Markdown(s.markdown.substringAfter("\n", ""), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                }
            }
        }
    }
}
