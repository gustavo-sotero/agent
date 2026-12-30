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
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Visibility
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
import com.past9.phoneaos.R
import com.past9.phoneaos.server.ServerCache
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.ui.AppCard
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

data class SentinelTopicView(
    val id: String,
    val name: String,
    val objective: String,
    val sources: List<String>,
    val schedule: String,
    val budgetCents: Int,
    val maxPerDay: Int,
    val paused: Boolean,
    val lastStatus: String,
    val quietHours: String = "",
)

data class SentinelCitationView(val source: String, val url: String, val time: String, val sha256: String, val digest: String)

data class SentinelEvidenceView(
    val id: String,
    val sourceUrl: String,
    val changed: Boolean,
    val relevant: Boolean,
    val summary: String,
    val citations: List<SentinelCitationView>,
    val capturedAt: String,
    val diff: String = "",
)

data class SentinelState(
    val configured: Boolean = false,
    val loading: Boolean = true,
    val topics: List<SentinelTopicView> = emptyList(),
    val selected: SentinelTopicView? = null,
    val evidence: List<SentinelEvidenceView> = emptyList(),
    val evidenceLoading: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    /** True when topics/evidence came from the persisted on-disk cache after the server was unreachable. */
    val offline: Boolean = false,
)

data class SentinelActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onOpen: (String) -> Unit = {},
    val onClose: () -> Unit = {},
    val onPause: (String, Boolean) -> Unit = { _, _ -> },
    val onDelete: (String) -> Unit = {},
)

@Composable
fun SentinelScreen(state: SentinelState, actions: SentinelActions, onOpenServer: (() -> Unit)? = null) {
    if (!state.loading && !state.configured) {
        ServerDisabledScreen(stringResource(R.string.sentinel_title), actions.onBack, onOpenServer)
        return
    }
    var deleting by remember { mutableStateOf<SentinelTopicView?>(null) }
    SubScreen(stringResource(R.string.sentinel_title), stringResource(R.string.sentinel_sub), actions.onBack) { pad ->
        DetailColumn(pad) {
            if (state.loading) {
                com.past9.phoneaos.ui.LoadingState(Modifier.testTag("sentinel-loading"))
                return@DetailColumn
            }
            ServerLine(state.error, isError = true)
            if (state.offline) ServerLine(stringResource(R.string.sentinel_offline))
            val selected = state.selected
            if (selected != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = actions.onClose, modifier = Modifier.heightIn(min = MinTarget).testTag("sentinel-back")) { Text(stringResource(R.string.sentinel_back_list)) }
                }
                AppCard(modifier = Modifier.testTag("sentinel-detail")) {
                    Text(selected.name, style = MaterialTheme.typography.titleMedium)
                    if (selected.objective.isNotBlank()) Text(selected.objective, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.sentinel_sources, selected.sources.joinToString(", ")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.sentinel_schedule, if (selected.quietHours.isBlank()) selected.schedule else "${selected.schedule} - ${selected.quietHours}"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.sentinel_budget, formatCents(selected.budgetCents), selected.maxPerDay), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SectionHeader(stringResource(R.string.sentinel_evidence), null, Modifier.padding(start = 4.dp, top = 6.dp))
                if (state.evidenceLoading) {
                    com.past9.phoneaos.ui.LoadingState(Modifier.testTag("sentinel-evidence-loading"))
                } else {
                    AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("sentinel-evidence")) {
                        val valid = state.evidence.filter { it.citations.isNotEmpty() }
                        if (valid.isEmpty()) {
                            Text(stringResource(R.string.sentinel_evidence_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                        } else {
                            valid.forEachIndexed { index, e ->
                                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("sentinel-evidence-${e.id}")) {
                                    if (e.summary.isNotBlank()) Text(e.summary, style = MaterialTheme.typography.bodySmall)
                                    if (e.diff.isNotBlank()) Text(e.diff, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("sentinel-diff-${e.id}"))
                                    Text(stringResource(R.string.sentinel_evidence_source, shortStamp(e.capturedAt)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    e.citations.forEach { c ->
                                        Text(stringResource(R.string.sentinel_citation, c.source, c.url), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                        Text("${c.time} · ${c.sha256.take(12)} · ${c.digest.take(24)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
                return@DetailColumn
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.sentinel_count, state.topics.size), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(start = 4.dp))
                TextButton(onClick = actions.onRefresh, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("sentinel-refresh")) { Text(stringResource(R.string.mail_refresh)) }
            }
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("sentinel-list")) {
                if (state.topics.isEmpty()) {
                    Text(stringResource(R.string.sentinel_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.topics.forEachIndexed { index, topic ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("sentinel-row-${topic.id}")) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(topic.name, style = MaterialTheme.typography.titleSmall)
                                    Text(if (topic.paused) stringResource(R.string.sentinel_paused) else stringResource(R.string.sentinel_active), style = MaterialTheme.typography.labelSmall,
                                        color = if (topic.paused) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                                    Text(stringResource(R.string.sentinel_sources, topic.sources.joinToString(", ")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(stringResource(R.string.sentinel_budget, formatCents(topic.budgetCents), topic.maxPerDay), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { actions.onPause(topic.id, !topic.paused) }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("sentinel-pause-${topic.id}")) {
                                    Icon(if (topic.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null, Modifier.padding(end = 4.dp))
                                    Text(stringResource(if (topic.paused) R.string.sentinel_resume else R.string.sentinel_pause))
                                }
                                TextButton(onClick = { actions.onOpen(topic.id) }, modifier = Modifier.heightIn(min = MinTarget).testTag("sentinel-open-${topic.id}")) {
                                    Icon(Icons.Rounded.Visibility, null, Modifier.padding(end = 4.dp)); Text(stringResource(R.string.sentinel_evidence))
                                }
                                TextButton(onClick = { deleting = topic }, modifier = Modifier.heightIn(min = MinTarget).testTag("sentinel-delete-${topic.id}")) {
                                    Icon(Icons.Rounded.Delete, null, Modifier.padding(end = 4.dp)); Text(stringResource(R.string.sentinel_forget))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    deleting?.let { topic ->
        ConfirmSheet(
            Icons.Rounded.Delete, stringResource(R.string.sentinel_title), stringResource(R.string.sentinel_forget_title),
            stringResource(R.string.sentinel_forget_body), confirm = stringResource(R.string.sentinel_forget),
            onConfirm = { deleting = null; actions.onDelete(topic.id) }, onDismiss = { deleting = null },
            cancel = stringResource(R.string.ui_cancel), destructive = true,
        )
    }
}

private fun formatCents(cents: Int): String = if (cents <= 0) "0" else "%.2f".format(cents / 100.0)

object SentinelParse {
    fun topics(root: JSONObject): List<SentinelTopicView> {
        val arr = root.optJSONArray("topics") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                val sources = o.optJSONArray("sources")?.let { s ->
                    (0 until s.length()).mapNotNull { j -> s.optString(j).takeIf { it.isNotBlank() } ?: s.optJSONObject(j)?.optString("url")?.takeIf { it.isNotBlank() } }
                }.orEmpty()
                SentinelTopicView(
                    id = o.optString("id"), name = o.optString("name"), objective = o.optString("objective"),
                    sources = sources, schedule = o.optString("schedule"), budgetCents = o.optInt("budgetCents"),
                    maxPerDay = o.optInt("maxPerDay", 24), paused = o.optBoolean("paused"), lastStatus = o.optString("lastStatus"),
                    quietHours = o.optJSONObject("quietHours")?.let { q ->
                        val s = q.optString("start"); val e = q.optString("end"); val tz = q.optString("timezone")
                        if (s.isNotBlank() && e.isNotBlank()) ("$s-$e" + (if (tz.isNotBlank()) " $tz" else "")) else ""
                    }.orEmpty(),
                )
            }
        }
    }

    fun topic(root: JSONObject): SentinelTopicView? = root.optJSONObject("topic")?.let { topics(JSONObject().put("topics", org.json.JSONArray().put(it))).firstOrNull() }

    /** Evidence is only displayed with a complete citation (source, url, time, sha256, digest); incomplete rows are dropped. */
    fun evidence(root: JSONObject): List<SentinelEvidenceView> {
        val arr = root.optJSONArray("evidence") ?: root.optJSONArray("timeline") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val citations = o.optJSONArray("citations")?.let { c ->
                (0 until c.length()).mapNotNull { j ->
                    val co = c.optJSONObject(j) ?: return@mapNotNull null
                    val source = co.optString("source"); val url = co.optString("url"); val time = co.optString("time")
                    val sha = co.optString("sha256"); val digest = co.optString("digest")
                    if (source.isBlank() || url.isBlank() || time.isBlank() || sha.isBlank() || digest.isBlank()) null
                    else SentinelCitationView(source, url, time, sha, digest)
                }
            }.orEmpty()
            if (citations.isEmpty()) null else SentinelEvidenceView(
                id = o.optString("id"), sourceUrl = o.optString("sourceUrl"), changed = o.optBoolean("changed"),
                relevant = o.optBoolean("relevant"), summary = o.optString("summary"), citations = citations, capturedAt = o.optString("capturedAt"),
                diff = o.optString("diff"),
            )
        }
    }
}

/** Persisted read-only sentinel summaries so topics/evidence stay visible offline after a successful sync. */
object SentinelCache {
    const val TOPICS_KEY = "watch_topics"
    const val EVIDENCE_PREFIX = "watch_topics_evidence"
    const val TTL_MS = 7L * 24 * 60 * 60 * 1000
    fun evidenceKey(topicId: String) = "$EVIDENCE_PREFIX:$topicId"

    fun storeTopics(cache: ServerCache, raw: JSONObject) { cache.put(TOPICS_KEY, raw, TTL_MS) }
    fun cachedTopics(cache: ServerCache): JSONObject? = cache.get(TOPICS_KEY)
    fun storeEvidence(cache: ServerCache, topicId: String, raw: JSONObject) { cache.put(evidenceKey(topicId), raw, TTL_MS) }
    fun cachedEvidence(cache: ServerCache, topicId: String): JSONObject? = cache.get(evidenceKey(topicId))
    fun invalidate(cache: ServerCache, topicId: String? = null) {
        cache.invalidate(TOPICS_KEY)
        if (topicId != null) cache.invalidate(evidenceKey(topicId)) else cache.invalidatePrefix(EVIDENCE_PREFIX)
    }
}

@Composable
fun SentinelRoute(onBack: () -> Unit, onOpenServer: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bump by remember { mutableIntStateOf(0) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val loaded = rememberLoaded(bump) {
        val link = ServerLink(App.graph(ctx).settings)
        if (!link.configured) return@rememberLoaded SentinelState(configured = false, loading = false)
        val client = ServerClient(); val base = link.url!!; val token = link.token!!
        val cache = link.cache
        try {
            val rawTopics = client.request(base, token, "GET", "/watch-topics")
            SentinelCache.storeTopics(cache, rawTopics)
            val topics = SentinelParse.topics(rawTopics)
            val selected = selectedId?.let { id -> topics.firstOrNull { it.id == id } }
            var offlineEvidence = false
            val evidence = selected?.let { t ->
                val key = java.net.URLEncoder.encode(t.id, "UTF-8")
                try {
                    val raw = client.request(base, token, "GET", "/watch-topics/$key/evidence")
                    SentinelCache.storeEvidence(cache, t.id, raw)
                    SentinelParse.evidence(raw)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    offlineEvidence = true
                    SentinelCache.cachedEvidence(cache, t.id)?.let { SentinelParse.evidence(it) }.orEmpty()
                }
            }.orEmpty()
            SentinelState(configured = true, loading = false, topics = topics, selected = selected, evidence = evidence, offline = offlineEvidence)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            val cached = SentinelCache.cachedTopics(cache)
            if (cached != null) {
                val topics = SentinelParse.topics(cached)
                val selected = selectedId?.let { id -> topics.firstOrNull { it.id == id } }
                val evidence = selected?.let { t -> SentinelCache.cachedEvidence(cache, t.id)?.let { SentinelParse.evidence(it) } }.orEmpty()
                SentinelState(configured = true, loading = false, topics = topics, selected = selected, evidence = evidence, offline = true)
            } else {
                SentinelState(configured = true, loading = false, error = e.message ?: e.javaClass.simpleName)
            }
        }
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error) ?: SentinelState(configured = true, loading = true)
    SentinelScreen(state, SentinelActions(
        onBack = onBack,
        onRefresh = { bump++ },
        onOpen = { selectedId = it; bump++ },
        onClose = { selectedId = null; bump++ },
        onPause = { id, paused ->
            scope.launch {
                busy = true; error = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        ServerClient().request(link.url!!, link.token!!, "POST", "/watch-topics/${java.net.URLEncoder.encode(id, "UTF-8")}/${if (paused) "pause" else "resume"}")
                        SentinelCache.invalidate(link.cache, id)
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false
                if (failure != null) error = failure
                bump++
            }
        },
        onDelete = { id ->
            scope.launch {
                busy = true; error = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        val client = ServerClient(); val base = link.url!!; val token = link.token!!
                        val path = "/watch-topics/${java.net.URLEncoder.encode(id, "UTF-8")}"
                        var res = client.request(base, token, "DELETE", path, JSONObject())
                        if (res.optBoolean("approvalRequired", false)) {
                            val approvalId = res.optString("approvalId"); val actionHash = res.optString("actionHash")
                            if (approvalId.isNotBlank() && actionHash.isNotBlank()) {
                                client.respondApproval(base, token, approvalId, "approve", "approved on the phone")
                                res = client.request(base, token, "DELETE", path, JSONObject().put("grantId", approvalId).put("approvedActionHash", actionHash))
                            }
                        }
                        if (res.has("error")) throw IllegalStateException(res.optJSONObject("error")?.optString("message") ?: "delete_failed")
                        SentinelCache.invalidate(link.cache, id)
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false
                if (failure != null) error = failure
                if (selectedId == id) selectedId = null
                bump++
            }
        },
    ), onOpenServer = onOpenServer)
}
