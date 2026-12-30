package com.past9.phoneaos.ui.screens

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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.meetings.LocalTranscribeOutcome
import com.past9.phoneaos.meetings.MeetingLocalTranscribe
import com.past9.phoneaos.meetings.MeetingNotesUpload
import com.past9.phoneaos.meetings.MeetingShare
import com.past9.phoneaos.meetings.MeetingSharedDraft
import com.past9.phoneaos.meetings.MeetingTransfers
import com.past9.phoneaos.meetings.RuntimeWhisperEngine
import com.past9.phoneaos.policy.PolicyEnforcer
import com.past9.phoneaos.policy.PolicyGuardedTool
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.MemorySaveTool
import com.past9.phoneaos.tools.TaskAddTool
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class MeetingCitationView(val source: String, val kind: String, val title: String, val url: String)
data class MeetingBriefItemView(val section: String, val title: String, val text: String, val status: String, val citation: MeetingCitationView?)
data class MeetingSuggestionView(val id: String, val kind: String, val title: String, val body: String, val status: String)
data class MeetingRowView(val id: String, val title: String, val startsAt: String, val status: String, val attendees: Int, val transcriptStatus: String, val hasBrief: Boolean)
data class MeetingAudioSource(val uri: String? = null, val path: String? = null, val name: String = "", val mime: String = "")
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
    val localTranscript: String? = null,
    val sharedDraft: MeetingSharedDraft? = null,
    val pickedAudio: MeetingAudioSource? = null,
    val recording: Boolean = false,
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
    val onUploadNotes: (String, String, Boolean) -> Unit = { _, _, _ -> },
    val onUploadAudio: (String, MeetingAudioSource, Boolean) -> Unit = { _, _, _ -> },
    val onTranscribeLocal: (String, MeetingAudioSource, Boolean) -> Unit = { _, _, _ -> },
    val onPickAudio: (String) -> Unit = {},
    val onStartRecording: (String) -> Unit = {},
    val onStopRecording: (String) -> Unit = {},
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
    var minutesQuery by remember(m.id) { mutableStateOf("") }
    val q = minutesQuery.trim()
    val summaryText = if (q.isEmpty() || m.summaryText.contains(q, ignoreCase = true)) m.summaryText else ""
    val decisions = if (q.isEmpty()) m.decisions else m.decisions.filter { it.contains(q, ignoreCase = true) }
    val commitments = if (q.isEmpty()) m.commitments else m.commitments.filter { it.contains(q, ignoreCase = true) }
    val questions = if (q.isEmpty()) m.questions else m.questions.filter { it.contains(q, ignoreCase = true) }
    val transcript = if (q.isEmpty()) m.transcript else m.transcript.lines().filter { it.contains(q, ignoreCase = true) }.joinToString("\n")
    val noMatches = q.isNotEmpty() && summaryText.isBlank() && decisions.isEmpty() && commitments.isEmpty() && questions.isEmpty() && transcript.isBlank()
    SectionHeader(stringResource(R.string.meetings_minutes_title), stringResource(R.string.meetings_minutes_sub), Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("meeting-minutes")) {
        AppTextField(minutesQuery, { minutesQuery = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("meeting-minutes-search"),
            label = { Text(stringResource(R.string.meetings_search_hint)) }, singleLine = true)
        if (summaryText.isNotBlank()) Text(summaryText, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        listOf(R.string.meetings_decisions to decisions, R.string.meetings_commitments to commitments, R.string.meetings_questions to questions).forEach { (label, list) ->
            if (list.isNotEmpty()) {
                Text(stringResource(label), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
                list.forEach { line -> Text("• $line", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)) }
            }
        }
        if (transcript.isNotBlank()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 6.dp))
            Text(stringResource(R.string.meetings_transcript_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 16.dp))
            Text(transcript, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        } else if (noMatches) {
            Text(stringResource(R.string.library_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        } else if (q.isEmpty() && summaryText.isBlank() && decisions.isEmpty() && commitments.isEmpty() && questions.isEmpty()) {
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
                    val confirmed = s.id in state.confirmed || s.status != "pending"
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
    NotesUpload(m.id, !state.busy, state.busy, actions, state.sharedDraft, state.localTranscript, state.pickedAudio, state.recording)
}

@Composable
private fun NotesUpload(
    meetingId: String,
    enabled: Boolean,
    busy: Boolean,
    actions: MeetingActions,
    shared: MeetingSharedDraft?,
    localTranscript: String?,
    pickedAudio: MeetingAudioSource?,
    recording: Boolean,
) {
    var text by remember(meetingId, shared) { mutableStateOf(shared?.text.orEmpty()) }
    var consent by remember(meetingId) { mutableStateOf(false) }
    LaunchedEffect(localTranscript) { if (!localTranscript.isNullOrBlank()) text = localTranscript }
    val sharedAudio = shared?.let { s ->
        s.audioPath?.takeIf { it.isNotBlank() }?.let { MeetingAudioSource(path = it, name = s.audioName, mime = s.audioMime) }
    }
    val source = pickedAudio ?: sharedAudio
    val hasAudio = source != null
    val pickedName = source?.name.orEmpty()
    SectionHeader(stringResource(R.string.meetings_notes_title), stringResource(R.string.meetings_notes_sub), Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(modifier = Modifier.testTag("meeting-notes")) {
        AppTextField(text, { text = it }, Modifier.fillMaxWidth().testTag("meeting-notes-text"), label = { Text(stringResource(R.string.meetings_notes_label)) })
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { actions.onPickAudio(meetingId) }, enabled = enabled && !busy && !recording,
                modifier = Modifier.heightIn(min = MinTarget).testTag("meeting-notes-pick-audio")) {
                Text(stringResource(R.string.meetings_pick_audio))
            }
            OutlinedButton(onClick = { if (recording) actions.onStopRecording(meetingId) else actions.onStartRecording(meetingId) },
                enabled = enabled && !busy,
                modifier = Modifier.heightIn(min = MinTarget).padding(start = 8.dp).testTag("meeting-notes-record-audio")) {
                Text(stringResource(if (recording) R.string.chat_stop else R.string.rec_recording_now))
            }
            if (pickedName.isNotBlank()) Text(stringResource(R.string.meetings_audio_selected, pickedName), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = consent, onCheckedChange = { consent = it }, enabled = enabled && !busy, modifier = Modifier.testTag("meeting-notes-consent"))
            Text(stringResource(R.string.meetings_notes_consent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        }
        Text(stringResource(R.string.meetings_notes_consent_required), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { actions.onUploadNotes(meetingId, text.trim(), consent) }, enabled = enabled && !busy && consent && text.isNotBlank(),
            modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 6.dp).testTag("meeting-notes-upload")) { Text(stringResource(R.string.meetings_notes_upload)) }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { source?.let { actions.onUploadAudio(meetingId, it, consent) } }, enabled = enabled && !busy && consent && hasAudio,
                modifier = Modifier.heightIn(min = MinTarget).testTag("meeting-audio-upload")) { Text(stringResource(R.string.meetings_notes_upload)) }
            TextButton(onClick = { source?.let { actions.onTranscribeLocal(meetingId, it, consent) } }, enabled = enabled && !busy && consent && hasAudio,
                modifier = Modifier.heightIn(min = MinTarget).testTag("meeting-local-transcribe")) { Text(stringResource(R.string.meetings_transcribe_local)) }
        }
        if (busy) Text(stringResource(R.string.meetings_notes_uploading), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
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
                    "memory" -> { title = payload.optString("text").ifBlank { payload.optString("content") }; body = payload.optString("kind") }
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

/**
 * Confirms a meeting suggestion through the same tool + policy gate path as the agent: TaskAddTool/MemorySaveTool
 * wrapped in PolicyGuardedTool with the caller's ToolContext. Nothing is written to the DAOs before the policy
 * decision allows it (ask/deny/background runs leave the database untouched).
 */
object MeetingSuggestionRunner {
    internal fun taskInput(s: MeetingSuggestionView): JSONObject? {
        val title = s.title.ifBlank { s.body }.trim().take(200)
        if (title.isBlank()) return null
        return JSONObject().put("title", title).put("notes", s.body.take(4000)).put("owner", "user")
            .put("source", "meeting").put("source_ref", s.id)
    }

    internal fun memoryInput(s: MeetingSuggestionView): JSONObject? {
        val body = s.body.ifBlank { s.title }.trim()
        val title = s.title.ifBlank { body }.trim().take(80)
        if (body.isBlank() || title.isBlank()) return null
        return JSONObject().put("title", title).put("body", body).put("kind", "fact").put("tags", "meeting")
    }

    suspend fun confirmTask(db: AppDb, settings: SettingsStore, suggestion: MeetingSuggestionView, ctx: ToolContext): String {
        val input = taskInput(suggestion) ?: return "invalid_suggestion"
        return PolicyGuardedTool(TaskAddTool(db.tasks()), PolicyEnforcer(settings)).run(input, ctx)
    }

    suspend fun confirmMemory(db: AppDb, settings: SettingsStore, suggestion: MeetingSuggestionView, ctx: ToolContext): String {
        val input = memoryInput(suggestion) ?: return "invalid_suggestion"
        return PolicyGuardedTool(MemorySaveTool(db.memory()), PolicyEnforcer(settings)).run(input, ctx)
    }
}

private data class MeetingApprovalRequest(val question: String, val options: List<String>)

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
    var localTranscript by remember { mutableStateOf<String?>(null) }
    var sharedDraft by remember { mutableStateOf<MeetingSharedDraft?>(null) }
    var pendingApproval by remember { mutableStateOf<MeetingApprovalRequest?>(null) }
    var approvalAnswer by remember { mutableStateOf<CompletableDeferred<String?>?>(null) }
    val pendingShare by MeetingShare.pending.collectAsState()
    LaunchedEffect(pendingShare) {
        val shared = pendingShare
        if (shared != null) {
            sharedDraft = shared
            shared.meetingId?.takeIf { it.isNotBlank() }?.let { selectedId = it; bump++ }
            MeetingShare.pending.value = null
        }
    }
    val suggestionCtx = remember {
        object : ToolContext {
            override val agentLabel = "main"
            override suspend fun activity(text: String, meta: JSONObject): Long = 0
            override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
            override suspend fun ask(question: String, options: List<String>): String? {
                val deferred = CompletableDeferred<String?>()
                withContext(Dispatchers.Main) {
                    approvalAnswer?.complete(null)
                    approvalAnswer = deferred
                    pendingApproval = MeetingApprovalRequest(question, options)
                }
                return deferred.await()
            }
            override suspend fun notify(title: String, body: String) {}
        }
    }
    var pickedAudio by remember { mutableStateOf<MeetingAudioSource?>(null) }
    var recording by remember { mutableStateOf<MeetingNotesUpload.Recording?>(null) }
    var pendingRecordMeeting by remember { mutableStateOf<String?>(null) }
    val startRecord: (String) -> Unit = { id ->
        runCatching { MeetingNotesUpload.startRecording(ctx, id) }
            .onSuccess { recording = it; error = null }
            .onFailure { error = it.message ?: it.javaClass.simpleName }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val id = pendingRecordMeeting
        pendingRecordMeeting = null
        if (granted && id != null) startRecord(id)
        else if (!granted) error = "microphone_permission_required"
    }
    fun deleteRecordingTemp(src: MeetingAudioSource?) {
        val path = src?.path?.takeIf { it.isNotBlank() } ?: return
        val dir = runCatching { File(ctx.cacheDir, "meeting-recordings").canonicalFile }.getOrNull() ?: return
        val f = runCatching { File(path).canonicalFile }.getOrNull() ?: return
        if (f.path.startsWith(dir.path + File.separator)) runCatching { f.delete() }
    }
    DisposableEffect(Unit) { onDispose { runCatching { recording?.cancel() }; deleteRecordingTemp(pickedAudio) } }
    var pickMeetingId by remember { mutableStateOf<String?>(null) }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = pickMeetingId
        pickMeetingId = null
        if (uri != null && id != null) {
            val name = runCatching {
                ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "audio"
            val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull().orEmpty()
            deleteRecordingTemp(pickedAudio)
            pickedAudio = MeetingAudioSource(uri = uri.toString(), name = name, mime = mime)
        }
    }
    val uploaded = stringResource(R.string.meetings_notes_uploaded)
    val queued = stringResource(R.string.meetings_notes_queued)
    val uploading = stringResource(R.string.meetings_notes_uploading)
    val localReady = stringResource(R.string.meetings_local_transcript_ready)
    val briefReady = stringResource(R.string.meetings_brief_ready)
    val taskAdded = stringResource(R.string.meetings_task_added)
    val memorySaved = stringResource(R.string.meetings_memory_saved)
    val loaded = rememberLoaded(bump) {
        val link = ServerLink(App.graph(ctx).settings)
        if (!link.configured) return@rememberLoaded MeetingState(configured = false, loading = false)
        val client = ServerClient(); val base = link.url!!; val token = link.token!!
        try {
            val list = MeetingParse.rows(link.meetings())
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
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error, notice = notice ?: loaded.notice, confirmed = confirmed,
        localTranscript = localTranscript, sharedDraft = sharedDraft, pickedAudio = pickedAudio, recording = recording != null)
        ?: MeetingState(configured = true, loading = true)
    fun op(okNotice: String? = null, block: suspend (ServerClient, String, String) -> String?) {
        scope.launch {
            busy = true; error = null; notice = null
            val failure = withContext(Dispatchers.IO) {
                try {
                    val link = ServerLink(App.graph(ctx).settings)
                    val failure = block(ServerClient(), link.url!!, link.token!!)
                    if (failure == null) link.invalidateCache(com.past9.phoneaos.server.ServerCacheKeys.MEETINGS, com.past9.phoneaos.server.ServerCacheKeys.DASHBOARD)
                    failure
                } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            }
            busy = false
            if (failure != null) error = failure else if (okNotice != null) notice = okNotice
            bump++
        }
    }
    fun uploadMeeting(id: String, text: String?, source: MeetingAudioSource?, consent: Boolean) {
        if (!consent) { error = "consent_required"; notice = null; return }
        scope.launch {
            busy = true; error = null; notice = uploading
            var success: String? = null
            var wasRecording = false
            val failure = withContext(Dispatchers.IO) {
                var temp: File? = null
                try {
                    val link = ServerLink(App.graph(ctx).settings)
                    val base = link.url!!; val token = link.token!!
                    val client = ServerClient()
                    val nowIso = MeetingTransfers.isoNow()
                    val raw = if (text != null) {
                        val dir = File(ctx.cacheDir, "meeting-outbox").apply { mkdirs() }
                        val f = File(dir, "notes-${System.nanoTime()}.txt")
                        f.writeText(text, Charsets.UTF_8)
                        temp = f
                        MeetingTransfers.uploadFile(client, base, token, id, f, "text/plain", nowIso, consent = consent,
                            idempotencyKey = MeetingTransfers.idempotencyKey(id, "notes:" + text))
                    } else {
                        val src = source
                        if (src == null) return@withContext "invalid_input: no audio selected"
                        wasRecording = !src.path.isNullOrBlank() &&
                            runCatching { File(src.path!!).canonicalFile.path.startsWith(File(ctx.cacheDir, "meeting-recordings").canonicalFile.path + File.separator) }.getOrDefault(false)
                        // Own the temp recording before any network call so a failed upload still cleans it in finally.
                        if (wasRecording) temp = File(src.path!!)
                        MeetingNotesUpload.uploadSource(
                            context = ctx, client = client, base = base, token = token, meetingId = id,
                            source = MeetingNotesUpload.MeetingAudioSourceValue(uri = src.uri, path = src.path, name = src.name, mime = src.mime),
                            consent = consent,
                            idempotencyKey = MeetingTransfers.idempotencyKey(id, "audio:${src.name}:${src.mime}:${src.path ?: src.uri}"),
                        )
                    }
                    link.invalidateCache(com.past9.phoneaos.server.ServerCacheKeys.MEETINGS, com.past9.phoneaos.server.ServerCacheKeys.DASHBOARD)
                    val media = raw.optJSONObject("media")
                    success = if (media?.optString("status") == "ready" || raw.has("processed")) uploaded else queued
                    null
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    e.message ?: e.javaClass.simpleName
                } finally { temp?.delete() }
            }
            busy = false
            if (failure != null) {
                error = failure; notice = null
                if (wasRecording) { deleteRecordingTemp(pickedAudio); pickedAudio = null }
            } else { notice = success; error = null; sharedDraft = null; pickedAudio = null }
            bump++
        }
    }
    fun transcribeLocal(source: MeetingAudioSource, consent: Boolean) {
        scope.launch {
            busy = true; error = null; notice = null
            var okText: String? = null
            var failure: String? = null
            withContext(Dispatchers.IO) {
                var temp: File? = null
                try {
                    val file: File = if (!source.path.isNullOrBlank()) File(source.path) else {
                        val uri = Uri.parse(source.uri ?: error("invalid_input: no audio selected"))
                        val picked = MeetingTransfers.copyUri(ctx, uri).getOrThrow()
                        temp = picked.file; picked.file
                    }
                    val engine = if (RuntimeWhisperEngine.available(ctx)) RuntimeWhisperEngine(ctx) else null
                    val duration = MeetingLocalTranscribe.durationMs(file)
                    when (val out = MeetingLocalTranscribe.transcribe(file, consent = consent, engine = engine, durationMs = duration)) {
                        is LocalTranscribeOutcome.Ok -> okText = out.text
                        is LocalTranscribeOutcome.Failed -> failure = out.code
                    }
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    failure = e.message ?: e.javaClass.simpleName
                } finally { temp?.delete() }
            }
            busy = false
            if (okText != null) { localTranscript = okText; notice = localReady; error = null }
            else error = failure ?: MeetingTransfers.CODE_LOCAL_UNAVAILABLE
            bump++
        }
    }
    MeetingScreen(state, MeetingActions(
        onBack = onBack,
        onRefresh = { bump++ },
        onOpen = { selectedId = it; runCatching { recording?.cancel() }; recording = null; deleteRecordingTemp(pickedAudio); pickedAudio = null; bump++ },
        onClose = { selectedId = null; runCatching { recording?.cancel() }; recording = null; deleteRecordingTemp(pickedAudio); pickedAudio = null; bump++ },
        onPrepare = { id -> op(briefReady) { c, base, token -> c.request(base, token, "POST", "/meetings/${java.net.URLEncoder.encode(id, "UTF-8")}/brief/prepare"); null } },
        onConfirmTask = { s ->
            scope.launch {
                busy = true; error = null; notice = null
                val out = withContext(Dispatchers.IO) {
                    runCatching { MeetingSuggestionRunner.confirmTask(App.graph(ctx).db, App.graph(ctx).settings, s, suggestionCtx) }
                        .getOrElse { it.message ?: it.javaClass.simpleName }
                }
                busy = false
                if (out.startsWith("Task #")) { confirmed = confirmed + s.id; notice = taskAdded } else error = refusalText(out)
            }
        },
        onConfirmMemory = { s ->
            scope.launch {
                busy = true; error = null; notice = null
                val out = withContext(Dispatchers.IO) {
                    runCatching { MeetingSuggestionRunner.confirmMemory(App.graph(ctx).db, App.graph(ctx).settings, s, suggestionCtx) }
                        .getOrElse { it.message ?: it.javaClass.simpleName }
                }
                busy = false
                if (out.startsWith("Saved page #") || out.startsWith("Updated page #")) { confirmed = confirmed + s.id; notice = memorySaved } else error = refusalText(out)
            }
        },
        onDeleteTranscript = { id ->
            op { c, base, token ->
                val path = "/meetings/${java.net.URLEncoder.encode(id, "UTF-8")}/transcript"
                var response = c.request(base, token, "DELETE", path)
                var tries = 0
                while (response.optBoolean("pendingDelete", false) && tries < 2) {
                    tries++
                    kotlinx.coroutines.delay(500)
                    response = c.request(base, token, "DELETE", path)
                }
                if (response.optBoolean("pendingDelete", false)) "pending_delete" else null
            }
        },
        onUploadNotes = { id, text, consent -> uploadMeeting(id, text, null, consent) },
        onUploadAudio = { id, source, consent -> uploadMeeting(id, null, source, consent) },
        onTranscribeLocal = { _, source, consent -> transcribeLocal(source, consent) },
        onPickAudio = { id -> pickMeetingId = id; runCatching { audioPicker.launch(arrayOf("audio/*")) } },
        onStartRecording = { id ->
            if (recording != null) {
                error = "recording_already_active"
            } else if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                startRecord(id)
            } else {
                pendingRecordMeeting = id
                runCatching { permissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO) }
                    .onFailure { pendingRecordMeeting = null; error = it.message ?: it.javaClass.simpleName }
            }
        },
        onStopRecording = {
            val rec = recording
            recording = null
            if (rec != null) {
                runCatching { rec.stop() }.onSuccess { file ->
                    if (file != null) {
                        deleteRecordingTemp(pickedAudio)
                        pickedAudio = MeetingAudioSource(path = file.absolutePath, name = file.name, mime = "audio/mp4")
                    } else error = "recording_empty"
                }.onFailure { error = it.message ?: it.javaClass.simpleName }
            }
        },
    ), onOpenServer = onOpenServer)
    pendingApproval?.let { req ->
        val body = req.question.removePrefix("APPROVAL|")
        val summary = body.substringBefore('|').ifBlank { stringResource(R.string.meetings_title) }
        val detail = body.substringAfter('|', "")
        ConfirmSheet(
            Icons.Rounded.Event, stringResource(R.string.meetings_title), summary, detail,
            confirm = req.options.firstOrNull() ?: stringResource(R.string.chat_approve),
            cancel = req.options.getOrNull(1) ?: stringResource(R.string.chat_decline),
            onConfirm = {
                val deferred = approvalAnswer
                approvalAnswer = null; pendingApproval = null
                deferred?.complete("Approve")
            },
            onDismiss = {
                val deferred = approvalAnswer
                approvalAnswer = null; pendingApproval = null
                deferred?.complete("Decline")
            },
        )
    }
}

private fun refusalText(out: String): String {
    val o = runCatching { JSONObject(out) }.getOrNull() ?: return out
    return o.optJSONObject("error")?.optString("message").orEmpty().ifBlank { out }
}
