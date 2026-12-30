package com.past9.phoneaos.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.library.LibraryApi
import com.past9.phoneaos.library.LibraryUploadQueue
import com.past9.phoneaos.library.LibraryUploads
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class LibraryHitView(val itemId: String, val title: String, val excerpt: String, val origin: String)

data class LibraryQueueView(
    val id: String,
    val title: String,
    val origin: String,
    val mime: String,
    val attempts: Int,
    val failed: Boolean,
    val lastError: String,
    val kind: String = "file",
)

data class LibraryOriginUsageView(val origin: String, val items: Int, val bytes: Long)

data class LibraryUsageView(
    val items: Int,
    val bytes: Long,
    val quotaBytes: Long,
    val origins: List<LibraryOriginUsageView>,
    val shareLinkTtlSeconds: Int? = null,
    val purgeByOrigin: Boolean = true,
)

data class LibraryShareView(
    val id: String,
    val itemId: String,
    val expiresAt: String,
    val revokedAt: String,
    val views: Int,
) {
    val revoked: Boolean get() = revokedAt.isNotBlank()
}

data class LibraryState(
    val configured: Boolean = false,
    val loading: Boolean = true,
    val query: String = "",
    val searched: Boolean = false,
    val hits: List<LibraryHitView> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val shareUrl: String? = null,
    val shareTtlHours: String = "24",
    val queue: List<LibraryQueueView> = emptyList(),
    val usage: LibraryUsageView? = null,
    val usageError: String? = null,
    val shares: List<LibraryShareView> = emptyList(),
)

data class LibraryActions(
    val onBack: () -> Unit = {},
    val onSearch: (String) -> Unit = {},
    val onShare: (String, Int) -> Unit = { _, _ -> },
    val onDelete: (String) -> Unit = {},
    val onDismissShare: () -> Unit = {},
    val onPickFile: () -> Unit = {},
    val onTakePhoto: () -> Unit = {},
    val onRefreshQueue: () -> Unit = {},
    val onRetryQueue: () -> Unit = {},
    val onRemoveQueue: (String) -> Unit = {},
    val onClearFailed: () -> Unit = {},
    val onRevokeShare: (String) -> Unit = {},
    val onPurgeOrigin: (String) -> Unit = {},
)

/** Parses GET /library/usage (and optionally GET /library/retention's retention block). */
fun parseLibraryUsage(usageRoot: JSONObject, retentionRoot: JSONObject? = null): LibraryUsageView {
    val usage = usageRoot.optJSONObject("usage") ?: usageRoot
    val byOrigin = usage.optJSONObject("byOrigin")
    val origins = byOrigin?.keys()?.asSequence()?.mapNotNull { key ->
        val o = byOrigin.optJSONObject(key) ?: return@mapNotNull null
        LibraryOriginUsageView(key, o.optInt("items"), o.optLong("bytes"))
    }?.sortedByDescending { it.bytes }?.toList().orEmpty()
    val retention = retentionRoot?.optJSONObject("retention") ?: usage.optJSONObject("retention")
    val ttl = retention?.takeIf { it.has("shareLinkTtlSeconds") }?.optInt("shareLinkTtlSeconds")?.takeIf { it > 0 }
    val purge = retention?.let { if (it.has("purgeByOrigin")) it.optBoolean("purgeByOrigin", true) else true } ?: true
    return LibraryUsageView(
        items = usage.optInt("items"),
        bytes = usage.optLong("bytes"),
        quotaBytes = usage.optLong("quotaBytes"),
        origins = origins,
        shareLinkTtlSeconds = ttl,
        purgeByOrigin = purge,
    )
}

/** Parses GET /library/shares; never carries share tokens (they are stored hashed server-side). */
fun parseLibraryShares(root: JSONObject): List<LibraryShareView> {
    val arr = root.optJSONArray("shares") ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
        arr.optJSONObject(i)?.let { o ->
            LibraryShareView(
                id = o.optString("id"),
                itemId = o.optString("itemId"),
                expiresAt = if (o.isNull("expiresAt")) "" else o.optString("expiresAt"),
                revokedAt = if (o.isNull("revokedAt")) "" else o.optString("revokedAt"),
                views = o.optInt("views"),
            )
        }
    }
}

@Composable
private fun librarySize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> stringResource(R.string.ui_size_gb, bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> stringResource(R.string.ui_size_mb, bytes / (1024.0 * 1024))
    else -> stringResource(R.string.ui_size_kb, (bytes / 1024).coerceAtLeast(0).toInt())
}

@Composable
fun LibraryScreen(state: LibraryState, actions: LibraryActions, onOpenServer: (() -> Unit)? = null) {
    if (!state.loading && !state.configured) {
        SubScreen(stringResource(R.string.library_title), stringResource(R.string.library_sub), actions.onBack) { pad ->
            DetailColumn(pad) {
                EmptyState(
                    stringResource(R.string.server_disabled_title),
                    stringResource(R.string.server_disabled_body),
                    modifier = Modifier.testTag("server-disabled"),
                    action = onOpenServer?.let {
                        {
                            Button(onClick = it, modifier = Modifier.heightIn(min = MinTarget).testTag("server-disabled-open")) {
                                Text(stringResource(R.string.server_open_settings))
                            }
                        }
                    },
                )
                ServerLine(state.error, isError = true)
                ServerLine(state.notice)
                ServerLine(state.usageError, isError = true)
                LibraryQueueCard(state, actions)
            }
        }
        return
    }
    var query by remember(state.query) { mutableStateOf(state.query) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var sharing by remember { mutableStateOf<LibraryHitView?>(null) }
    var ttl by remember { mutableStateOf("24") }
    var purging by remember { mutableStateOf<String?>(null) }
    var revoking by remember { mutableStateOf<LibraryShareView?>(null) }
    SubScreen(stringResource(R.string.library_title), stringResource(R.string.library_sub), actions.onBack) { pad ->
        DetailColumn(pad) {
            if (state.loading) {
                com.past9.phoneaos.ui.LoadingState(Modifier.testTag("library-loading"))
                return@DetailColumn
            }
            ServerLine(state.error, isError = true)
            ServerLine(state.notice)
            AppTextField(
                query, { query = it }, Modifier.fillMaxWidth().testTag("library-query"),
                label = { Text(stringResource(R.string.library_search_hint)) }, singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { actions.onSearch(query.trim()) }, enabled = query.isNotBlank() && !state.busy,
                    modifier = Modifier.heightIn(min = MinTarget).testTag("library-search"),
                ) { Text(stringResource(R.string.library_search)) }
            }
            state.shareUrl?.let { url ->
                AppCard(modifier = Modifier.testTag("library-share-card")) {
                    Text(stringResource(R.string.library_share_title), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.library_share_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Text(url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    TextButton(onClick = actions.onDismissShare, modifier = Modifier.heightIn(min = MinTarget).testTag("library-share-dismiss")) { Text(stringResource(R.string.ui_cancel)) }
                }
            }
            LibraryUsageCard(state, actions) { purging = it }
            LibraryQueueCard(state, actions)
            if (state.shares.isNotEmpty()) {
                AppCard(modifier = Modifier.testTag("library-shares")) {
                    Text(stringResource(R.string.library_shares_title), style = MaterialTheme.typography.titleSmall)
                    state.shares.forEachIndexed { index, share ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("library-share-row-${share.id}")) {
                            Text(share.itemId.ifBlank { share.id }, style = MaterialTheme.typography.bodyMedium)
                            val expiry = share.expiresAt.take(16).replace('T', ' ')
                            Text(
                                if (share.revoked) stringResource(R.string.server_device_revoked)
                                else stringResource(R.string.library_share_expires, expiry, share.views),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (!share.revoked) {
                                TextButton(
                                    onClick = { revoking = share },
                                    modifier = Modifier.heightIn(min = MinTarget).testTag("library-share-revoke-${share.id}"),
                                ) { Text(stringResource(R.string.server_device_revoke)) }
                            }
                        }
                    }
                }
            }
            if (state.searched) {
                SectionHeader(stringResource(R.string.library_results, state.hits.size), null, Modifier.padding(start = 4.dp, top = 6.dp))
            }
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("library-results")) {
                if (state.hits.isEmpty()) {
                    Text(stringResource(R.string.library_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.hits.forEachIndexed { index, hit ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("library-hit-${hit.itemId}")) {
                            Text(hit.title.ifBlank { hit.itemId }, style = MaterialTheme.typography.titleSmall)
                            if (hit.origin.isNotBlank()) Text(stringResource(R.string.library_item_origin, hit.origin), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(hit.excerpt, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { sharing = hit; ttl = state.shareTtlHours }, modifier = Modifier.heightIn(min = MinTarget).testTag("library-share-${hit.itemId}")) {
                                    Icon(Icons.Rounded.Share, null, Modifier.padding(end = 4.dp)); Text(stringResource(R.string.library_item_share))
                                }
                                TextButton(onClick = { deleting = hit.itemId }, modifier = Modifier.heightIn(min = MinTarget).testTag("library-delete-${hit.itemId}")) {
                                    Icon(Icons.Rounded.Delete, null, Modifier.padding(end = 4.dp)); Text(stringResource(R.string.library_item_delete))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    sharing?.let { hit ->
        com.past9.phoneaos.ui.AgentSheet({ sharing = null }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
                com.past9.phoneaos.ui.SheetHead(Icons.Rounded.Share, stringResource(R.string.library_title), stringResource(R.string.library_share_title))
                AppTextField(ttl, { ttl = it.filter { c -> c.isDigit() } }, Modifier.fillMaxWidth().testTag("library-share-ttl"), label = { Text(stringResource(R.string.library_share_ttl)) }, singleLine = true)
                Button(
                    onClick = { sharing = null; actions.onShare(hit.itemId, (ttl.toIntOrNull() ?: 24).coerceIn(1, 24 * 30)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 8.dp).testTag("library-share-create"),
                ) { Text(stringResource(R.string.library_share_create)) }
            }
        }
    }
    deleting?.let { id ->
        ConfirmSheet(
            Icons.Rounded.Delete, stringResource(R.string.library_title), stringResource(R.string.library_delete_title),
            stringResource(R.string.library_delete_body), confirm = stringResource(R.string.library_delete_confirm),
            onConfirm = { deleting = null; actions.onDelete(id) }, onDismiss = { deleting = null },
            cancel = stringResource(R.string.ui_cancel), destructive = true,
        )
    }
    purging?.let { origin ->
        ConfirmSheet(
            Icons.Rounded.Delete, stringResource(R.string.library_title), stringResource(R.string.library_purge_title),
            stringResource(R.string.library_purge_body, origin), confirm = stringResource(R.string.library_purge_confirm),
            onConfirm = { purging = null; actions.onPurgeOrigin(origin) }, onDismiss = { purging = null },
            cancel = stringResource(R.string.ui_cancel), destructive = true,
        )
    }
    revoking?.let { share ->
        ConfirmSheet(
            Icons.Rounded.Delete, stringResource(R.string.library_title), stringResource(R.string.library_share_revoke_title),
            stringResource(R.string.library_share_revoke_body), confirm = stringResource(R.string.server_revoke_confirm),
            onConfirm = { revoking = null; actions.onRevokeShare(share.id) }, onDismiss = { revoking = null },
            cancel = stringResource(R.string.ui_cancel), destructive = true,
        )
    }
}

@Composable
private fun LibraryQueueCard(state: LibraryState, actions: LibraryActions) {
    val failed = state.queue.count { it.failed }
    val pending = state.queue.size - failed
    AppCard(modifier = Modifier.testTag("library-queue")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.library_queue_title), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.library_queue_counts, pending, failed),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = actions.onRefreshQueue, enabled = !state.busy,
                modifier = Modifier.heightIn(min = MinTarget).testTag("library-queue-refresh"),
            ) {
                Icon(Icons.Rounded.Refresh, null, Modifier.padding(end = 4.dp)); Text(stringResource(R.string.server_refresh))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                onClick = actions.onTakePhoto, enabled = !state.busy,
                modifier = Modifier.heightIn(min = MinTarget).testTag("library-take-photo"),
            ) { Text(stringResource(R.string.camera_take_photo)) }
            TextButton(
                onClick = actions.onPickFile, enabled = !state.busy,
                modifier = Modifier.heightIn(min = MinTarget).testTag("library-pick-file"),
            ) { Text(stringResource(R.string.library_pick_file)) }
            if (state.queue.isNotEmpty()) {
                TextButton(
                    onClick = actions.onRetryQueue, enabled = !state.busy,
                    modifier = Modifier.heightIn(min = MinTarget).testTag("library-queue-retry"),
                ) { Text(stringResource(R.string.ui_retry)) }
            }
            if (failed > 0) {
                TextButton(
                    onClick = actions.onClearFailed, enabled = !state.busy,
                    modifier = Modifier.heightIn(min = MinTarget).testTag("library-queue-clear-failed"),
                ) { Text(stringResource(R.string.library_queue_clear_failed)) }
            }
        }
        if (state.queue.isEmpty()) {
            Text(
                stringResource(R.string.library_queue_empty),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            state.queue.forEachIndexed { index, entry ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("library-queue-item-${entry.id}")) {
                    Text(entry.title.ifBlank { entry.id }, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.library_queue_meta, entry.origin, entry.mime, entry.attempts, LibraryUploadQueue.MAX_ATTEMPTS),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (entry.failed) {
                        Text(
                            stringResource(R.string.library_queue_failed, entry.lastError.ifBlank { stringResource(R.string.conn_status_failed) }),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("library-queue-error-${entry.id}"),
                        )
                    }
                    TextButton(
                        onClick = { actions.onRemoveQueue(entry.id) }, enabled = !state.busy,
                        modifier = Modifier.heightIn(min = MinTarget).testTag("library-queue-remove-${entry.id}"),
                    ) { Text(stringResource(R.string.library_queue_remove)) }
                }
            }
        }
    }
}

@Composable
private fun LibraryUsageCard(state: LibraryState, actions: LibraryActions, onPurge: (String) -> Unit) {
    state.usageError?.takeIf { state.usage == null }?.let {
        ServerLine(state.usageError, isError = true)
    }
    val usage = state.usage ?: return
    AppCard(modifier = Modifier.testTag("library-usage")) {
        Text(stringResource(R.string.library_usage_title), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.library_usage_line, usage.items, librarySize(usage.bytes), librarySize(usage.quotaBytes)),
            style = MaterialTheme.typography.bodyMedium,
        )
        usage.shareLinkTtlSeconds?.let { ttl ->
            Text(
                stringResource(R.string.library_usage_ttl, ttl),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            stringResource(R.string.library_usage_retention),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (usage.origins.isEmpty()) {
            Text(
                stringResource(R.string.library_empty),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            usage.origins.forEach { origin ->
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp).testTag("library-usage-origin-${origin.origin}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.library_usage_origin, origin.origin, origin.items, librarySize(origin.bytes)),
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                    )
                    if (usage.purgeByOrigin) {
                        TextButton(
                            onClick = { onPurge(origin.origin) }, enabled = !state.busy,
                            modifier = Modifier.heightIn(min = MinTarget).testTag("library-purge-${origin.origin}"),
                        ) { Text(stringResource(R.string.library_purge)) }
                    }
                }
            }
        }
    }
}

@Composable
fun LibraryRoute(onBack: () -> Unit, onOpenServer: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bump by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var searched by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var shareUrl by remember { mutableStateOf<String?>(null) }
    var cameraFile by remember { mutableStateOf<File?>(null) }

    fun refresh() { bump++ }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = cameraFile
        cameraFile = null
        if (ok && f != null && f.isFile && f.length() > 0) {
            scope.launch {
                busy = true; error = null; notice = null
                val res = withContext(Dispatchers.IO) { LibraryUploads.enqueueCamera(ctx, f) }
                busy = false
                res.fold(
                    { notice = ctx.getString(R.string.meetings_notes_queued) + " " + it.title; refresh() },
                    { error = it.message ?: "upload queue error" },
                )
            }
        } else {
            f?.delete()
        }
    }
    fun launchCamera() {
        if (!ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            error = ctx.getString(R.string.camera_none)
            return
        }
        val file = LibraryUploads.newCameraTemp(ctx)
        cameraFile = file
        runCatching {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
            camera.launch(uri)
        }.onFailure {
            file.delete(); cameraFile = null
            error = ctx.getString(R.string.camera_wont_start)
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchCamera() else error = ctx.getString(R.string.library_camera_permission)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true; error = null; notice = null
            val res = withContext(Dispatchers.IO) {
                runCatching { LibraryUploads.enqueueUri(ctx, uri, "upload").getOrThrow() }
            }
            busy = false
            res.fold(
                { notice = ctx.getString(R.string.meetings_notes_queued) + " " + it.title; refresh() },
                { error = it.message ?: "upload queue error" },
            )
        }
    }
    val loaded = rememberLoaded(bump) {
        val g = App.graph(ctx)
        val link = ServerLink(g.settings)
        val queue = LibraryUploadQueue(g.settings).list().map { e ->
            LibraryQueueView(e.id, e.title.ifBlank { e.name ?: e.id }, e.origin, e.mime, e.attempts, e.failed, e.lastError.orEmpty(), e.kind.wire)
        }
        if (!link.configured) {
            return@rememberLoaded LibraryState(configured = false, loading = false, query = query, queue = queue)
        }
        val api = LibraryApi()
        var usage: LibraryUsageView? = null
        var usageError: String? = null
        val usageRoot = try { api.usage(link) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            usageError = e.message ?: e.javaClass.simpleName; null
        }
        val retentionRoot = try { api.retention(link) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        if (usageRoot != null) usage = runCatching { parseLibraryUsage(usageRoot, retentionRoot) }.getOrNull()
        else if (retentionRoot != null) usage = runCatching { parseLibraryUsage(retentionRoot, retentionRoot) }.getOrNull()
        val shares = try { parseLibraryShares(api.shares(link)) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        var hits: List<LibraryHitView> = emptyList()
        var searchError: String? = null
        if (searched) {
            try {
                val root = api.search(link, query)
                val arr = root.optJSONArray("results")
                hits = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
                    arr?.optJSONObject(i)?.let { o ->
                        val src = o.optJSONObject("source")
                        LibraryHitView(o.optString("itemId"), src?.optString("title").orEmpty(), o.optString("excerpt"), src?.optString("origin").orEmpty())
                    }
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                searchError = e.message ?: e.javaClass.simpleName
            }
        }
        LibraryState(
            configured = true, loading = false, query = query, searched = searched, hits = hits,
            queue = queue, usage = usage, usageError = usageError, shares = shares, error = searchError,
        )
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error, notice = notice ?: loaded.notice, shareUrl = shareUrl)
        ?: LibraryState(configured = true, loading = true, query = query, searched = searched)
    LibraryScreen(state, LibraryActions(
        onBack = onBack,
        onSearch = { q -> query = q; searched = true; error = null; notice = null; shareUrl = null; refresh() },
        onRefreshQueue = { error = null; notice = null; refresh() },
        onRetryQueue = {
            scope.launch {
                busy = true; error = null; notice = null
                val changed = withContext(Dispatchers.IO) { LibraryUploads.retry(ctx) }
                busy = false
                notice = if (changed > 0) ctx.getString(R.string.meetings_notes_queued) else null
                refresh()
            }
        },
        onClearFailed = {
            scope.launch {
                busy = true; error = null; notice = null
                val removed = withContext(Dispatchers.IO) { LibraryUploads.clearFailed(ctx) }
                busy = false
                notice = if (removed > 0) ctx.getString(R.string.machines_done) else null
                refresh()
            }
        },
        onRemoveQueue = { id ->
            scope.launch {
                busy = true; error = null; notice = null
                withContext(Dispatchers.IO) { LibraryUploads.discard(ctx, id) }
                busy = false
                refresh()
            }
        },
        onTakePhoto = {
            error = null
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) launchCamera()
            else cameraPermission.launch(Manifest.permission.CAMERA)
        },
        onPickFile = { picker.launch(arrayOf("image/*", "application/pdf", "text/*", "audio/*", "video/*")) },
        onShare = { id, ttl ->
            scope.launch {
                busy = true; error = null; notice = null
                val outcome = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        val res = LibraryApi().share(link, id, ttl * 3600)
                        res.optString("url").takeIf { it.isNotBlank() }?.let { it to null } ?: (null to "invalid_response")
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { null to (e.message ?: e.javaClass.simpleName) }
                }
                busy = false
                shareUrl = outcome.first
                error = outcome.second
                if (outcome.first != null) refresh()
            }
        },
        onDelete = { id ->
            scope.launch {
                busy = true; error = null; notice = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        LibraryApi().delete(link, id)
                        // Drop stale app-private outbox/cache files once the item is gone server-side.
                        LibraryUploads.pruneOrphans(ctx)
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false
                if (failure == null) { shareUrl = null; refresh() } else error = failure
            }
        },
        onDismissShare = { shareUrl = null },
        onRevokeShare = { id ->
            scope.launch {
                busy = true; error = null; notice = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        LibraryApi().revokeShare(ServerLink(App.graph(ctx).settings), id)
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false
                if (failure == null) refresh() else error = failure
            }
        },
        onPurgeOrigin = { origin ->
            scope.launch {
                busy = true; error = null; notice = null
                val outcome = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        val res = LibraryApi().purgeByOrigin(link, origin)
                        res.optInt("purged") to null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { null to (e.message ?: e.javaClass.simpleName) }
                }
                busy = false
                if (outcome.second != null) error = outcome.second
                else { notice = ctx.getString(R.string.library_purge_done, outcome.first ?: 0); refresh() }
            }
        },
    ), onOpenServer = onOpenServer)
}
