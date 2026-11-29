package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.past9.phoneaos.R
import com.past9.phoneaos.remote.ProjectChatRef
import com.past9.phoneaos.remote.ProjectRow
import com.past9.phoneaos.remote.ProjectsApi
import com.past9.phoneaos.remote.RemoteHub
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.ui.ChoiceSheet
import com.past9.phoneaos.ui.NewProjectSheet
import com.past9.phoneaos.ui.ProjectIconTile
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetChoice
import com.past9.phoneaos.ui.theme.accentOf
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Why the project list or a new chat could not be read, mapped to its own localized sentence. */
enum class ProfileProjectErrorKind { TIMEOUT, RPC, NO_ANSWER, NOT_LINKED }

data class ProfileProjectError(val kind: ProfileProjectErrorKind, val detail: String = "")

data class ProfileProjects(
    val api: ProjectsApi? = null,
    val rows: List<ProjectRow> = emptyList(),
    val loaded: Boolean = false,
    /** A read is in flight: distinct from "nothing there". */
    val loading: Boolean = false,
    val error: ProfileProjectError? = null,
    val reload: () -> Unit = {},
) {
    val linked get() = api != null
}

/** What starting a chat in a project did: the chat to open, or a typed failure that keeps the sheet open. */
sealed interface ProjectOpenResult {
    data class Opened(val ref: ProjectChatRef) : ProjectOpenResult
    data class Failed(val error: ProfileProjectError) : ProjectOpenResult
}

/** How many projects the profile lists before "Show all". */
private const val PROJECTS_SHOWN = 5

/** The linked computer's projects, read once and again whenever the computer says a project changed (data event). */
@Composable
fun rememberProfileProjects(): ProfileProjects {
    val session = RemoteHub.session.collectAsStateWithLifecycle().value
    val api = remember(session) { session?.let { s -> ProjectsApi { method, args -> s.call(method, args) } } }
    var rows by remember(session) { mutableStateOf<List<ProjectRow>>(emptyList()) }
    var loaded by remember(session) { mutableStateOf(false) }
    var loading by remember(session) { mutableStateOf(false) }
    var error by remember(session) { mutableStateOf<ProfileProjectError?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(api, tick) {
        if (api == null) return@LaunchedEffect
        loading = true
        try {
            val next = api.list()
            rows = next; loaded = true; error = null
        } catch (e: kotlinx.coroutines.CancellationException) {
            // A cancelled read is not a failure; let the caller's key change start the next one.
            throw e
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            // Prior rows stay on screen; the section offers Retry and Details instead of saying Reading forever.
            error = ProfileProjectError(ProfileProjectErrorKind.TIMEOUT, e.message.orEmpty())
        } catch (e: com.past9.phoneaos.remote.ProjectsNoAnswer) {
            // The link is fine but the answer was not a project list; the section says so and offers Retry.
            error = ProfileProjectError(ProfileProjectErrorKind.NO_ANSWER, e.message.orEmpty())
        } catch (e: com.past9.phoneaos.remote.RpcException) {
            error = ProfileProjectError(ProfileProjectErrorKind.RPC, e.message.orEmpty())
        } catch (e: Exception) {
            error = ProfileProjectError(ProfileProjectErrorKind.RPC, e.message.orEmpty())
        } finally {
            loading = false
        }
    }
    LaunchedEffect(session) {
        session?.events?.collect { (event, payload) -> if (event == RemoteSession.EVT_DATA && (payload as? JSONObject)?.let { it.optString("entity") == "project" || it.optBoolean("reset") } == true) tick++ }
    }
    return ProfileProjects(api, rows, loaded, loading, error, reload = { tick++ })
}

/** The typed failure line for a project read or start-chat; the technical detail is opt-in and bounded. */
@Composable
private fun ProjectErrorRow(error: ProfileProjectError, onRetry: () -> Unit) {
    var details by remember(error) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(profileProjectErrorLine(error), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_retry)) }
            if (error.detail.isNotBlank()) TextButton(onClick = { details = !details }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.proj_details)) }
        }
        if (details && error.detail.isNotBlank()) Text(error.detail.take(1_000), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The typed failure line for a project read or start-chat; the technical detail is opt-in and bounded. */
@Composable
fun profileProjectErrorLine(error: ProfileProjectError): String = when (error.kind) {
    ProfileProjectErrorKind.TIMEOUT -> stringResource(R.string.proj_error_timeout)
    ProfileProjectErrorKind.RPC -> stringResource(R.string.proj_error_rpc)
    ProfileProjectErrorKind.NO_ANSWER -> stringResource(R.string.proj_error_no_answer)
    ProfileProjectErrorKind.NOT_LINKED -> stringResource(R.string.proj_not_linked_now)
}

/** Open a new chat in [project] (an empty one is reused), or say why not. */
private suspend fun openNewChat(projects: ProfileProjects, project: ProjectRow, actions: ProfileActions): ProjectOpenResult {
    val api = projects.api ?: return ProjectOpenResult.Failed(ProfileProjectError(ProfileProjectErrorKind.NOT_LINKED))
    return try {
        val ref = api.startChat(project)
        projects.reload()
        actions.onProjectChat(ref.chat, project.name)
        ProjectOpenResult.Opened(ref)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        ProjectOpenResult.Failed(ProfileProjectError(ProfileProjectErrorKind.TIMEOUT, e.message.orEmpty()))
    } catch (e: com.past9.phoneaos.remote.RpcException) {
        ProjectOpenResult.Failed(ProfileProjectError(ProfileProjectErrorKind.RPC, e.message.orEmpty()))
    } catch (e: Exception) {
        ProjectOpenResult.Failed(ProfileProjectError(ProfileProjectErrorKind.NO_ANSWER, e.message.orEmpty()))
    }
}

/** The profile's Projects section: each project with its icon, name and last activity; a tap opens its latest chat. */
@Composable
fun ProjectsSection(projects: ProfileProjects, actions: ProfileActions, now: Long = System.currentTimeMillis()) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var all by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<ProfileProjectError?>(null) }
    if (adding) NewProjectSheet(onDismiss = { adding = false }, onCreated = { id ->
        adding = false; projects.reload()
        // A new project opens on its first chat, ready to type in.
        scope.launch { projects.api?.let { api -> runCatching { api.list().firstOrNull { it.id == id } }.getOrNull()?.let { p -> openNewChat(projects, p, actions).let { r -> if (r is ProjectOpenResult.Failed) problem = r.error } } } }
    }, api = projects.api)
    val rows = projects.rows
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.proj_projects), when {
            !projects.linked -> stringResource(R.string.proj_live_on_computer)
            projects.loading && !projects.loaded -> stringResource(R.string.proj_reading)
            else -> when {
                rows.isEmpty() -> stringResource(R.string.proj_none_section)
                else -> stringResource(R.string.proj_on_computer_count, rows.size)
            }
        }, Modifier.padding(horizontal = 20.dp)) {
            TextButton(onClick = { adding = true }, modifier = Modifier.heightIn(min = 48.dp)) { Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.proj_new)) }
        }
        problem?.let { e -> ProjectErrorRow(e, onRetry = { problem = null; projects.reload() }) }
        // The read's own failure keeps the rows it had and offers Retry; the section never sits on "Reading" forever.
        projects.error?.let { e -> ProjectErrorRow(e, onRetry = { projects.reload() }) }
        val openProject: (ProjectRow) -> Unit = { p ->
            problem = null
            if (p.latestChat.isNotBlank()) actions.onProjectChat(p.latestChat, p.name) else scope.launch { openNewChat(projects, p, actions).let { r -> if (r is ProjectOpenResult.Failed) problem = r.error } }
        }
        // Folded (the default): one row of the first few, side by side, and "All" for the rest. Never a long list by itself.
        if (rows.isNotEmpty() && !all) {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Top) {
                rows.take(PROJECTS_SHOWN).forEach { p ->
                    Surface(onClick = { openProject(p) }, shape = MaterialTheme.shapes.large, color = androidx.compose.ui.graphics.Color.Transparent, modifier = Modifier.width(76.dp)) {
                        Column(Modifier.heightIn(min = 48.dp).padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            ProjectIconTile(p.name, p.glyph, p.color, p.image, 44.dp)
                            Spacer(Modifier.height(6.dp))
                            Text(if (p.isArchive) p.name.ifBlank { stringResource(R.string.proj_earlier_chats) } else p.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
                        }
                    }
                }
                if (rows.size > PROJECTS_SHOWN) TextButton(onClick = { all = true }, modifier = Modifier.heightIn(min = 60.dp)) { Text(stringResource(R.string.proj_all_n, rows.size)) }
            }
        }
        if (rows.isNotEmpty() && all) {
            Spacer(Modifier.height(10.dp))
            Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Column(Modifier.padding(vertical = 6.dp)) {
                    rows.forEach { p ->
                        Surface(onClick = { openProject(p) }, color = androidx.compose.ui.graphics.Color.Transparent, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                ProjectIconTile(p.name, p.glyph, p.color, p.image, 40.dp)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(if (p.isArchive) p.name.ifBlank { stringResource(R.string.proj_earlier_chats) } else p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(when { p.chats.isEmpty() -> stringResource(R.string.proj_no_chats_yet); else -> projectAgo(p.activeAt, now).ifBlank { pluralStringResource(R.plurals.proj_chats_count, p.chats.size, p.chats.size) } },
                                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Icon(com.past9.phoneaos.ui.ChevronEnd, null, tint = cs.onSurfaceVariant)
                            }
                        }
                    }
                    TextButton(onClick = { all = false }, modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp)) { Text(stringResource(R.string.proj_show_fewer)) }
                }
            }
        }
    }
}

/** When a project was last active, in the reader's language (the computer's English "5 min ago" is not shown). */
@Composable
private fun projectAgo(at: Long, now: Long): String = when {
    at <= 0L -> ""
    else -> com.past9.phoneaos.ui.relativeTimeL(at, now)
}

/** "New chat" from the profile: the main chat, or any project, as a slide-up choice. A failure keeps the sheet open. */
@Composable
fun NewChatChoice(projects: ProfileProjects, actions: ProfileActions, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<ProfileProjectError?>(null) }
    val newHere = stringResource(R.string.proj_new_chat_in_project)
    val choices = listOf(SheetChoice("", stringResource(R.string.proj_main_chat), stringResource(R.string.proj_main_chat_line), icon = Icons.Rounded.Forum)) +
        projects.rows.filter { !it.isArchive }.map { p -> SheetChoice(p.id, p.name, newHere, mark = accentOf(p.color).lP) }
    ChoiceSheet(Icons.Rounded.AddComment, stringResource(R.string.proj_new_chat), stringResource(R.string.proj_where_start), choices, onPick = { c ->
        val p = projects.rows.firstOrNull { it.id == c.id && c.id.isNotEmpty() }
        if (p == null) { onDismiss(); actions.onNewMainChat() }
        else scope.launch {
            val result = openNewChat(projects, p, actions)
            if (result is ProjectOpenResult.Failed) problem = result.error else onDismiss()
        }
    }, onDismiss = onDismiss, line = problem?.let { profileProjectErrorLine(it) } ?: if (projects.linked) null else stringResource(R.string.proj_link_to_start))
}
