package com.past9.phoneaos.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.share.MeetingShare
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetHead
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class MeetingCitationView(val source: String, val kind: String, val title: String, val url: String)
data class MeetingBriefItemView(val section: String, val title: String, val text: String, val status: String, val citation: MeetingCitationView?)
data class MeetingSuggestionView(val id: String, val kind: String, val title: String, val body: String, val status: String)
data class MeetingRowView(val id: String, val title: String, val startsAt: String, val status: String, val attendees: Int, val transcriptStatus: String, val hasBrief: Boolean)
data class MeetingDetailView(
    val id: String, val title: String, val startsAt: String, val status: String,
    val briefItems: List<MeetingBriefItemView>, val briefCitations: Int, val briefEmpty: Boolean, val briefNote: String, val briefPreparedAt: String,
    val retentionDays: Int, val suggestions: List<MeetingSuggestionView>,
    val transcript: String, val transcriptStatus: String, val summaryText: String,
    val decisions: List<String>, val commitments: List<String>, val questions: List<String>,
)

data class MeetingState(
    val configured: Boolean = false,
    val loading: Boolean = true,
    val meetings: List<MeetingRowView> = emptyList(),
    val selected: MeetingDetailView? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val confirmed: Set<String> = emptySet(),
)

data class MeetingActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onOpen: (String) -> Unit = {},
    val onClose: () -> Unit = {},
    val onPrepare: (String) -> Unit = {},
    val onConfirmTask: (MeetingSuggestionView) -> Unit = {},
    val onConfirmMemory: (MeetingSuggestionView) -> Unit = {},
    val onDeleteTranscript: (String) -> Unit = {},
    val onUploadNotes: (String, String) -> Unit = { _, _ -> },
    val onUploadFile: (String, Uri, String, String) -> Unit = { _, _, _, _ -> },
    val onShare: (MeetingDetailView) -> Unit = {},
    val onAddCalendar: (MeetingDetailView) -> Unit = {},
)

@Composable
fun MeetingScreen(state: MeetingState, actions: MeetingActions, onOpenServer: (() -> Unit)? = null) {
    if (!state.loading && !state.configured) {
        ServerDisabledScreen(stringResource(R.string.meetings_title), actions.onBack, onOpenServer)
        return
    }
    var deleting by remember { mutableStateOf(false) }
    SubScreen(stringResource(R.string.meetings_title), stringResource(R.string.meetings_sub), actions.onBack) { pad ->
        DetailColumn(pad) {
            if (state.loading) {
                com.past9.phoneaos.ui.LoadingState(Modifier.testTag("meetings-loading"))
                return@DetailColumn
            }
            ServerLine(state.error, isError = true)
            ServerLine(state.notice)
            Text(stringResource(R.string.meetings_no_bot), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
            val selected = state.selected
            if (selected != null) {
                MeetingDetail(state, selected, actions, onDeleteRequest = { deleting = true })
                return@DetailColumn
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.meetings_count, state.meetings.size), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(start = 4.dp))
                TextButton(onClick = actions.onRefresh, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("meetings-refresh")) { Text(stringResource(R.string.mail_refresh)) }
            }
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("meetings-list")) {
                if (state.meetings.isEmpty()) {
                    Text(stringResource(R.string.meetings_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.meetings.forEachIndexed { index, m ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("meeting-row-${m.id}")) {
                            Text(m.title.ifBlank { m.id }, style = MaterialTheme.typography.titleSmall)
                            if (m.startsAt.isNotBlank()) Text(stringResource(R.string.meetings_starts, shortStamp(m.startsAt)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.meetings_status, m.status, m.transcriptStatus), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { actions.onOpen(m.id) }, modifier = Modifier.heightIn(min = MinTarget).testTag("meeting-open-${m.id}")) { Text(stringResource(R.string.meetings_open)) }
                        }
                    }
                }
            }
        }
    }
    val selected = state.selected
    if (deleting && selected != null) {
        ConfirmSheet(
            Icons.Rounded.Delete, stringResource(R.string.meetings_title), stringResource(R.string.meetings_delete_title),
            stringResource(R.string.meetings_delete_body), confirm = stringResource(R.string.meetings_delete_transcript),
            onConfirm = { deleting = false; actions.onDeleteTranscript(selected.id) }, onDismiss = { deleting = false },
            cancel = stringResource(R.string.ui_cancel), destructive = true,
        )
    }
}

@Composable
private fun MeetingDetail(state: MeetingState, m: MeetingDetailView, actions: MeetingActions, onDeleteRequest: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = actions.onClose, modifier = Modifier.heightIn(min = MinTarget).testTag("meeting-back")) { Text(stringResource(R.string.meetings_back_list)) }
    }
    AppCard(modifier = Modifier.testTag("meeting-detail")) {
        Text(m.title.ifBlank { m.id }, style = MaterialTheme.typography.titleMedium)
        if (m.startsAt.isNotBlank()) Text(stringResource(R.string.meetings_starts, shortStamp(m.startsAt)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.meetings_retention, m.retentionDays), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { actions.onPrepare(m.id) }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("meeting-prepare-${m.id}")) {
                Icon(Icons.Rounded.Event, null, Modifier.width(18.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.meetings_prepare_brief))
            }
            TextButton(onClick = onDeleteRequest, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("meeting-delete-transcript")) {
                Text(stringResource(R.string.meetings_delete_transcript), color = MaterialTheme.colorScheme.error)
            }
        }
        Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { actions.onShare(m) }, enabled = !state.busy && m.summaryText.isNotBlank(), modifier = Modifier.heightIn(min = MinTarget).testTag("meeting-share")) {
                Text(stringResource(R.string.meetings_share))
            }
            TextButton(onClick = { actions.onAddCalendar(m) }, enabled = !state.busy && m.startsAt.isNotBlank(), modifier = Modifier.heightIn(min = MinTarget).testTag("meeting-calendar")) {
                Text(stringResource(R.string.meetings_add_calendar))
            }
        }
    }
    SectionHeader(stringResource(R.string.meetings_brief_title), if (m.briefCitations > 0) stringResource(R.string.meetings_citations_count, m.briefCitations) else null, Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("meeting-brief")) {
        if (m.briefItems.isEmpty()) {
            Text(if (m.briefEmpty && m.briefNote.isNotBlank()) m.briefNote else stringResource(R.string.meetings_brief_empty),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        } else {
            m.briefItems.forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("meeting-brief-item-${item.title.take(24)}")) {
                    Text(stringResource(R.string.meetings_section, item.section), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    if (item.title.isNotBlank()) Text(item.title, style = MaterialTheme.typography.titleSmall)
                    if (item.text.isNotBlank()) Text(item.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val c = item.citation
                    if (c != null) {
                        Text(stringResource(R.string.meetings_citation, c.source, c.kind, c.title.ifBlank { c.url }), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (c.url.isNotBlank()) Text(c.url, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
    SectionHeader(stringResource(R.string.meetings_minutes_title), stringResource(R.string.meetings_minutes_sub), Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("meeting-minutes")) {
        if (m.summaryText.isNotBlank()) Text(m.summaryText, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        listOf(R.string.meetings_decisions to m.decisions, R.string.meetings_commitments to m.commitments, R.string.meetings_questions to m.questions).forEach { (label, list) ->
            if (list.isNotEmpty()) {
                Text(stringResource(label), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
                list.forEach { line -> Text("• $line", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)) }
            }
        }
        if (m.transcript.isNotBlank()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 6.dp))
            Text(stringResource(R.string.meetings_transcript_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 16.dp))
            Text(m.transcript, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        } else if (m.summaryText.isBlank() && m.decisions.isEmpty() && m.commitments.isEmpty() && m.questions.isEmpty()) {
            Text(stringResource(R.string.meetings_minutes_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        }
    }
    if (m.suggestions.isNotEmpty()) {
        SectionHeader(stringResource(R.string.meetings_suggestions_title), stringResource(R.string.meetings_suggestions_sub), Modifier.padding(start = 4.dp, top = 6.dp))
        AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("meeting-suggestions")) {
            m.suggestions.forEachIndexed { index, s ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("meeting-suggestion-${s.id}")) {
                    Text(stringResource(R.string.meetings_suggestion_kind, s.kind), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(s.title.ifBlank { s.body }, style = MaterialTheme.typography.titleSmall)
                    if (s.body.isNotBlank() && s.body != s.title) Text(s.body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val confirmed = s.id in state.confirmed || s.status !in setOf("pending", "suggested")
                    when {
                        confirmed -> Text(stringResource(R.string.meetings_suggestion_confirmed), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                        s.kind == "task" -> Button(onClick = { actions.onConfirmTask(s) }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).padding(top = 4.dp).testTag("meeting-confirm-task-${s.id}")) { Text(stringResource(R.string.meetings_confirm_task)) }
                        s.kind == "memory" -> Button(onClick = { actions.onConfirmMemory(s) }, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).padding(top = 4.dp).testTag("meeting-confirm-memory-${s.id}")) { Text(stringResource(R.string.meetings_confirm_memory)) }
                        else -> Text(stringResource(R.string.meetings_followup_not_sent), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
    }
    NotesUpload(m.id, !state.busy, actions.onUploadNotes, actions.onUploadFile)
}

private data class PickedMeetingFile(val uri: Uri, val name: String, val mime: String)

private fun pickedDisplayName(ctx: Context, uri: Uri): String {
    var name = uri.lastPathSegment?.substringAfterLast('/') ?: "attachment"
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() }?.let { name = it }
        }
    }
    return name.replace(Regex("[\\\\/\\r\\n]"), "_").take(120).ifBlank { "attachment" }
}

@Composable
private fun NotesUpload(meetingId: String, enabled: Boolean, onUpload: (String, String) -> Unit, onUploadFile: (String, Uri, String, String) -> Unit) {
    val ctx = LocalContext.current
    var text by remember(meetingId) { mutableStateOf("") }
    var consent by remember(meetingId) { mutableStateOf(false) }
    var picked by remember(meetingId) { mutableStateOf<PickedMeetingFile?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
            picked = PickedMeetingFile(uri, pickedDisplayName(ctx, uri), mime.replace(Regex("[^A-Za-z0-9/+.\\-]"), "_"))
        }
    }
    SectionHeader(stringResource(R.string.meetings_notes_title), stringResource(R.string.meetings_notes_sub), Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(modifier = Modifier.testTag("meeting-notes")) {
        AppTextField(text, { text = it }, Modifier.fillMaxWidth().testTag("meeting-notes-text"), label = { Text(stringResource(R.string.meetings_notes_label)) })
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = consent, onCheckedChange = { consent = it }, enabled = enabled, modifier = Modifier.testTag("meeting-notes-consent"))
            Text(stringResource(R.string.meetings_notes_consent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        }
        Text(stringResource(R.string.meetings_notes_consent_required), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { picker.launch(arrayOf("audio/*", "text/plain", "application/pdf", "image/*")) }, enabled = enabled,
                modifier = Modifier.heightIn(min = MinTarget).testTag("meeting-notes-attach")) {
                Text(stringResource(R.string.meetings_attach_file))
            }
            picked?.let { p ->
                Text(stringResource(R.string.meetings_file_selected, p.name), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).testTag("meeting-notes-file-name"))
                TextButton(onClick = { picked = null }, enabled = enabled, modifier = Modifier.heightIn(min = MinTarget).testTag("meeting-notes-file-clear")) {
                    Text(stringResource(R.string.ui_cancel))
                }
            }
        }
        Button(
            onClick = {
                val file = picked
                if (file != null) onUploadFile(meetingId, file.uri, file.name, file.mime) else onUpload(meetingId, text.trim())
            },
            enabled = enabled && consent && (picked != null || text.isNotBlank()),
            modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 6.dp).testTag("meeting-notes-upload"),
        ) { Text(stringResource(if (picked != null) R.string.meetings_file_upload else R.string.meetings_notes_upload)) }
    }
}

object MeetingParse {
    private fun strings(o: JSONObject, key: String): List<String> =
        o.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } } }.orEmpty()

    fun rows(root: JSONObject): List<MeetingRowView> {
        val arr = root.optJSONArray("meetings") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                MeetingRowView(
                    id = o.optString("id"), title = o.optString("title"),
                    startsAt = o.optString("startsAt").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
                    status = o.optString("status"), attendees = o.optJSONArray("attendees")?.length() ?: 0,
                    transcriptStatus = o.optString("transcriptStatus").ifBlank { "none" },
                    hasBrief = o.optJSONObject("brief") != null && o.optJSONObject("brief")?.optBoolean("empty", false) == false,
                )
            }
        }
    }

    fun citation(o: JSONObject?): MeetingCitationView? {
        if (o == null) return null
        val source = o.optString("source").ifBlank { o.optString("kind") }
        val title = o.optString("title")
        if (source.isBlank() && title.isBlank()) return null
        return MeetingCitationView(source, o.optString("kind"), title, o.optString("url"))
    }

    /** Only items with a real citation are kept: a brief quote without source evidence is never shown as cited. */
    fun briefItems(brief: JSONObject?): List<MeetingBriefItemView> {
        val sections = brief?.optJSONObject("sections") ?: return emptyList()
        val out = mutableListOf<MeetingBriefItemView>()
        for (name in listOf("people", "threads", "docs", "tasks", "sentinel")) {
            val arr = sections.optJSONArray(name) ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val c = citation(o.optJSONObject("citation")) ?: continue
                out += MeetingBriefItemView(name, o.optString("title"), o.optString("text"), o.optString("status"), c)
            }
        }
        return out
    }

    fun suggestions(root: JSONObject?): List<MeetingSuggestionView> {
        val arr = root?.optJSONArray("suggestions") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                val payload = o.optJSONObject("payload") ?: JSONObject()
                val kind = o.optString("kind")
                val title: String; val body: String
                when (kind) {
                    "task" -> { title = payload.optString("title").ifBlank { payload.optString("text") }; body = payload.optString("notes") }
                    "memory" -> { title = payload.optString("text").ifBlank { payload.optString("content") }; body = payload.optString("body") }
                    else -> { title = payload.optString("subject").ifBlank { payload.optString("title") }; body = payload.optString("body").ifBlank { payload.optString("text") } }
                }
                if (title.isBlank() && body.isBlank()) null
                else MeetingSuggestionView(o.optString("id").ifBlank { "$kind-$i" }, kind, title, body, o.optString("status").ifBlank { "pending" })
            }
        }
    }

    fun detail(meetingRoot: JSONObject, summaryRoot: JSONObject?, transcriptRoot: JSONObject?): MeetingDetailView {
        val m = meetingRoot.optJSONObject("meeting") ?: meetingRoot
        val brief = m.optJSONObject("brief")
        val summary = summaryRoot?.optJSONObject("summary")
        val extraction = summaryRoot?.optJSONObject("extraction") ?: m.optJSONObject("extraction")
        val items = briefItems(brief)
        return MeetingDetailView(
            id = m.optString("id"), title = m.optString("title"),
            startsAt = m.optString("startsAt").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
            status = m.optString("status"), briefItems = items,
            briefCitations = brief?.optInt("citationsCount") ?: items.size,
            briefEmpty = brief?.optBoolean("empty") == true,
            briefNote = brief?.optString("note").orEmpty(),
            briefPreparedAt = (brief?.optString("preparedAt") ?: "").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
            retentionDays = m.optInt("retentionDays", 30),
            suggestions = suggestions(summaryRoot),
            transcript = transcriptRoot?.optString("transcript").orEmpty().take(8000),
            transcriptStatus = transcriptRoot?.optString("transcriptStatus") ?: m.optString("transcriptStatus").ifBlank { "none" },
            summaryText = summary?.optString("summary").orEmpty(),
            decisions = strings(extraction ?: JSONObject(), "decisions"),
            commitments = strings(extraction ?: JSONObject(), "commitments"),
            questions = strings(extraction ?: JSONObject(), "questions"),
        )
    }
}

@Composable
fun MeetingRoute(onBack: () -> Unit, onOpenServer: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bump by remember { mutableIntStateOf(0) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var confirmed by remember { mutableStateOf(emptySet<String>()) }
    val uploaded = stringResource(R.string.meetings_notes_uploaded)
    val briefReady = stringResource(R.string.meetings_brief_ready)
    val taskAdded = stringResource(R.string.meetings_task_added)
    val memorySaved = stringResource(R.string.meetings_memory_saved)
    val loaded = rememberLoaded(bump) {
        val link = ServerLink(App.graph(ctx).settings)
        if (!link.configured) return@rememberLoaded MeetingState(configured = false, loading = false)
        val client = ServerClient(); val base = link.url!!; val token = link.token!!
        try {
            val list = MeetingParse.rows(client.request(base, token, "GET", "/meetings"))
            val selected = selectedId?.let { id ->
                val m = client.request(base, token, "GET", "/meetings/${java.net.URLEncoder.encode(id, "UTF-8")}")
                val summary = runCatching { client.request(base, token, "GET", "/meetings/${java.net.URLEncoder.encode(id, "UTF-8")}/summary") }.getOrNull()
                val transcript = runCatching { client.request(base, token, "GET", "/meetings/${java.net.URLEncoder.encode(id, "UTF-8")}/transcript") }.getOrNull()
                MeetingParse.detail(m, summary, transcript)
            }
            MeetingState(configured = true, loading = false, meetings = list, selected = selected)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            MeetingState(configured = true, loading = false, error = e.message ?: e.javaClass.simpleName)
        }
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error, notice = notice ?: loaded.notice, confirmed = confirmed)
        ?: MeetingState(configured = true, loading = true)
    fun op(okNotice: String? = null, block: suspend (ServerClient, String, String) -> String?) {
        scope.launch {
            busy = true; error = null; notice = null
            val failure = withContext(Dispatchers.IO) {
                try {
                    val link = ServerLink(App.graph(ctx).settings)
                    block(ServerClient(), link.url!!, link.token!!)
                } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            }
            busy = false
            if (failure != null) error = failure else if (okNotice != null) notice = okNotice
            bump++
        }
    }
    MeetingScreen(state, MeetingActions(
        onBack = onBack,
        onRefresh = { bump++ },
        onOpen = { selectedId = it; bump++ },
        onClose = { selectedId = null; bump++ },
        onPrepare = { id -> op(briefReady) { c, base, token -> c.request(base, token, "POST", "/meetings/${java.net.URLEncoder.encode(id, "UTF-8")}/brief/prepare"); null } },
        onConfirmTask = { s ->
            scope.launch {
                busy = true; error = null; notice = null
                val failure = withContext(Dispatchers.IO) {
                    runCatching {
                        val title = s.title.ifBlank { s.body }.take(200)
                        if (title.isBlank()) return@runCatching "invalid_suggestion"
                        App.graph(ctx).db.tasks().insertTask(TaskRow(title = title, notes = s.body, owner = "user", source = "meeting", sourceRef = s.id))
                        null
                    }.getOrElse { it.message ?: it.javaClass.simpleName }
                }
                busy = false
                if (failure == null) { confirmed = confirmed + s.id; notice = taskAdded } else error = failure
            }
        },
        onConfirmMemory = { s ->
            scope.launch {
                busy = true; error = null; notice = null
                val failure = withContext(Dispatchers.IO) {
                    runCatching {
                        val body = s.body.ifBlank { s.title }.trim()
                        val title = s.title.ifBlank { body }.take(80)
                        if (body.isBlank()) return@runCatching "invalid_suggestion"
                        val dao = App.graph(ctx).db.memory()
                        if (dao.byTitle(title) == null) dao.insert(MemoryRow(title = title, body = body, kind = "fact", topics = "meeting", source = "meeting"))
                        null
                    }.getOrElse { it.message ?: it.javaClass.simpleName }
                }
                busy = false
                if (failure == null) { confirmed = confirmed + s.id; notice = memorySaved } else error = failure
            }
        },
        onDeleteTranscript = { id ->
            op { c, base, token -> c.request(base, token, "DELETE", "/meetings/${java.net.URLEncoder.encode(id, "UTF-8")}/transcript"); null }
        },
        onUploadNotes = { id, text ->
            op(uploaded) { c, base, token -> c.request(base, token, "POST", "/meetings/${java.net.URLEncoder.encode(id, "UTF-8")}/notes", JSONObject().put("consent", true).put("consentAt", System.currentTimeMillis()).put("text", text)); null }
        },
        onUploadFile = { id, uri, name, mime ->
            op(uploaded) { c, base, token ->
                val tmp = File(ctx.cacheDir, "meeting-upload-${System.currentTimeMillis()}-${name.replace(Regex("[^A-Za-z0-9._-]"), "_")}")
                try {
                    val input = ctx.contentResolver.openInputStream(uri) ?: error("file_unreadable")
                    input.use { src -> tmp.outputStream().use { dst -> src.copyTo(dst) } }
                    c.uploadMultipart(
                        base, token, "/meetings/${java.net.URLEncoder.encode(id, "UTF-8")}/notes", tmp, mime,
                        mapOf(
                            "consent" to "true",
                            "consentAt" to System.currentTimeMillis().toString(),
                            "fileName" to name,
                            "mime" to mime,
                            "kind" to if (mime.startsWith("audio/")) "audio" else "notes",
                        ),
                    )
                    null
                } finally {
                    runCatching { tmp.delete() }
                }
            }
        },
        onShare = { m ->
            val text = MeetingShare.summaryText(m.title, m.summaryText, m.decisions, m.commitments, m.questions)
            runCatching {
                val chooser = Intent.createChooser(MeetingShare.shareIntent(text), ctx.getString(R.string.meetings_share_chooser))
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(chooser)
            }.onFailure { error = it.message ?: ctx.getString(R.string.meetings_share_chooser) }
        },
        onAddCalendar = { m ->
            val description = MeetingShare.summaryText(m.title, m.summaryText, m.decisions, m.commitments, m.questions)
            val intent = MeetingShare.calendarIntent(m.title, m.startsAt, description)
            if (intent == null) {
                error = ctx.getString(R.string.meetings_calendar_failed)
            } else {
                runCatching { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { error = ctx.getString(R.string.meetings_calendar_failed) }
            }
        },
    ), onOpenServer = onOpenServer)
}
