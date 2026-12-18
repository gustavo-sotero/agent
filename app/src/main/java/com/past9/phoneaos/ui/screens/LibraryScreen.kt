package com.past9.phoneaos.ui.screens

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
import com.past9.phoneaos.App
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.past9.phoneaos.R
import com.past9.phoneaos.library.LibraryUploads
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class LibraryHitView(val itemId: String, val title: String, val excerpt: String, val origin: String)

data class LibraryState(
    val configured: Boolean = false,
    val loading: Boolean = true,
    val query: String = "",
    val searched: Boolean = false,
    val hits: List<LibraryHitView> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    val shareUrl: String? = null,
    val shareTtlHours: String = "24",
)

data class LibraryActions(
    val onBack: () -> Unit = {},
    val onSearch: (String) -> Unit = {},
    val onShare: (String, Int) -> Unit = { _, _ -> },
    val onDelete: (String) -> Unit = {},
    val onDismissShare: () -> Unit = {},
    val onPickFile: () -> Unit = {},
)

@Composable
fun LibraryScreen(state: LibraryState, actions: LibraryActions, onOpenServer: (() -> Unit)? = null) {
    if (!state.loading && !state.configured) {
        ServerDisabledScreen(stringResource(R.string.library_title), actions.onBack, onOpenServer)
        return
    }
    var query by remember(state.query) { mutableStateOf(state.query) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var sharing by remember { mutableStateOf<LibraryHitView?>(null) }
    var ttl by remember { mutableStateOf("24") }
    SubScreen(stringResource(R.string.library_title), stringResource(R.string.library_sub), actions.onBack) { pad ->
        DetailColumn(pad) {
            if (state.loading) {
                com.past9.phoneaos.ui.LoadingState(Modifier.testTag("library-loading"))
                return@DetailColumn
            }
            ServerLine(state.error, isError = true)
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
                TextButton(
                    onClick = actions.onPickFile, enabled = !state.busy,
                    modifier = Modifier.heightIn(min = MinTarget).testTag("library-pick-file"),
                ) { Text(stringResource(R.string.settings_save)) }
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
    var shareUrl by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true; error = null
            val res = withContext(Dispatchers.IO) {
                runCatching { LibraryUploads.enqueueUri(ctx, uri, "upload").getOrThrow() }
            }
            busy = false
            res.fold(
                { error = "queued: ${it.title}" },
                { error = it.message ?: "upload queue error" },
            )
        }
    }
    val loaded = rememberLoaded(bump) {
        val link = ServerLink(App.graph(ctx).settings)
        if (!link.configured) return@rememberLoaded LibraryState(configured = false, loading = false)
        if (!searched) return@rememberLoaded LibraryState(configured = true, loading = false)
        try {
            val root = ServerClient().request(link.url!!, link.token!!, "GET",
                "/library/search?q=${java.net.URLEncoder.encode(query, "UTF-8")}&limit=10")
            val arr = root.optJSONArray("results")
            val hits = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
                arr?.optJSONObject(i)?.let { o ->
                    val src = o.optJSONObject("source")
                    LibraryHitView(o.optString("itemId"), src?.optString("title").orEmpty(), o.optString("excerpt"), src?.optString("origin").orEmpty())
                }
            }
            LibraryState(configured = true, loading = false, query = query, searched = true, hits = hits)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            LibraryState(configured = true, loading = false, query = query, searched = true, error = e.message ?: e.javaClass.simpleName)
        }
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error, shareUrl = shareUrl)
        ?: LibraryState(configured = true, loading = true, query = query, searched = searched)
    LibraryScreen(state, LibraryActions(
        onBack = onBack,
        onSearch = { q -> query = q; searched = true; error = null; shareUrl = null; bump++ },
        onShare = { id, ttl ->
            scope.launch {
                busy = true; error = null
                val outcome = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        val res = ServerClient().request(link.url!!, link.token!!, "POST",
                            "/library/items/${java.net.URLEncoder.encode(id, "UTF-8")}/share", JSONObject().put("ttlSeconds", ttl * 3600))
                        res.optString("url").takeIf { it.isNotBlank() }?.let { it to null } ?: (null to "invalid_response")
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { null to (e.message ?: e.javaClass.simpleName) }
                }
                busy = false
                shareUrl = outcome.first
                error = outcome.second
            }
        },
        onDelete = { id ->
            scope.launch {
                busy = true; error = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        ServerClient().request(link.url!!, link.token!!, "DELETE", "/library/items/${java.net.URLEncoder.encode(id, "UTF-8")}")
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false
                if (failure == null) bump++ else error = failure
            }
        },
        onDismissShare = { shareUrl = null },
        onPickFile = { picker.launch(arrayOf("image/*", "application/pdf", "text/*", "audio/*")) },
    ), onOpenServer = onOpenServer)
}
