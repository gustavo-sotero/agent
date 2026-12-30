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
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.MarkEmailRead
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.App
import com.past9.phoneaos.R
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
import org.json.JSONArray
import org.json.JSONObject

data class MailIdentityView(
    val address: String = "",
    val aliases: String = "",
    val context: String = "",
    val owners: String = "",
    val dailyLimit: String = "50",
    val enabled: Boolean = true,
    val assistantDisclosure: Boolean = true,
)

data class MailAttachmentView(
    val filename: String,
    val contentType: String = "",
    val sizeBytes: Long? = null,
    val libraryItemId: String? = null,
    val fileId: String? = null,
    val error: String? = null,
    val raw: JSONObject = JSONObject(),
)

data class MailMessageView(
    val from: String,
    val subject: String,
    val body: String,
    val owner: Boolean,
    val id: String = "",
    val attachments: List<MailAttachmentView> = emptyList(),
)

data class MailThreadView(
    val id: String,
    val subject: String,
    val label: String,
    val ownerOnly: Boolean,
    val messageCount: Int,
    val lastMessageAt: String?,
    val messages: List<MailMessageView> = emptyList(),
)

data class MailState(
    val configured: Boolean = false,
    val loading: Boolean = true,
    val identity: MailIdentityView? = null,
    val threads: List<MailThreadView> = emptyList(),
    val selected: MailThreadView? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

data class MailActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onSaveIdentity: (MailIdentityView) -> Unit = {},
    val onOpenThread: (String) -> Unit = {},
    val onCloseThread: () -> Unit = {},
    /** Called only after the user confirms the attachment->library sheet. */
    val onSaveAttachment: (threadId: String, messageId: String, attachment: MailAttachmentView) -> Unit = { _, _, _ -> },
)

@Composable
fun MailScreen(state: MailState, actions: MailActions, onOpenServer: (() -> Unit)? = null) {
    if (!state.loading && !state.configured) {
        ServerDisabledScreen(stringResource(R.string.mail_title), actions.onBack, onOpenServer)
        return
    }
    SubScreen(stringResource(R.string.mail_title), stringResource(R.string.mail_sub), actions.onBack) { pad ->
        DetailColumn(pad) {
            if (state.loading) {
                com.past9.phoneaos.ui.LoadingState(Modifier.testTag("mail-loading"))
                return@DetailColumn
            }
            ServerLine(state.error, isError = true)
            ServerLine(state.notice)
            val selected = state.selected
            if (selected != null) {
                ThreadDetail(selected, actions.onCloseThread, actions.onSaveAttachment)
                return@DetailColumn
            }
            IdentityForm(state.identity, state.busy, actions.onSaveIdentity)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SectionHeader(stringResource(R.string.mail_threads_title), null, Modifier.weight(1f).padding(start = 4.dp, top = 6.dp))
                TextButton(onClick = actions.onRefresh, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("mail-refresh")) {
                    Text(stringResource(R.string.mail_refresh))
                }
            }
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("mail-threads")) {
                if (state.threads.isEmpty()) {
                    Text(stringResource(R.string.mail_threads_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.threads.forEachIndexed { index, thread ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
                                .testTag("mail-thread-${thread.id}")
                                .then(Modifier),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.Icon(
                                    if (thread.ownerOnly) Icons.Rounded.MarkEmailRead else Icons.Rounded.Email, null,
                                    tint = if (thread.ownerOnly) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(thread.subject.ifBlank { thread.id }, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        if (thread.ownerOnly) stringResource(R.string.mail_thread_owner) else stringResource(R.string.mail_thread_external),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (thread.ownerOnly) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    )
                                    Text(
                                        stringResource(R.string.mail_thread_messages, thread.messageCount) +
                                            (thread.lastMessageAt?.let { " · " + stringResource(R.string.mail_thread_last, shortStamp(it)) } ?: ""),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(onClick = { actions.onOpenThread(thread.id) }, modifier = Modifier.heightIn(min = MinTarget).testTag("mail-open-${thread.id}")) {
                                    Text(stringResource(R.string.mail_open))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IdentityForm(identity: MailIdentityView?, busy: Boolean, onSave: (MailIdentityView) -> Unit) {
    var address by remember(identity) { mutableStateOf(identity?.address.orEmpty()) }
    var aliases by remember(identity) { mutableStateOf(identity?.aliases.orEmpty()) }
    var context by remember(identity) { mutableStateOf(identity?.context.orEmpty()) }
    var owners by remember(identity) { mutableStateOf(identity?.owners.orEmpty()) }
    var limit by remember(identity) { mutableStateOf(identity?.dailyLimit ?: "50") }
    var enabled by remember(identity) { mutableStateOf(identity?.enabled ?: true) }
    var disclosure by remember(identity) { mutableStateOf(identity?.assistantDisclosure ?: true) }
    SectionHeader(stringResource(R.string.mail_identity_title), stringResource(R.string.mail_form_hint), Modifier.padding(start = 4.dp, top = 6.dp))
    AppCard(modifier = Modifier.testTag("mail-identity")) {
        if (identity == null) {
            Text(stringResource(R.string.mail_no_identity), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
        }
        AppTextField(address, { address = it }, Modifier.fillMaxWidth().testTag("mail-address"), label = { Text(stringResource(R.string.mail_address)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        AppTextField(aliases, { aliases = it }, Modifier.fillMaxWidth().testTag("mail-aliases"), label = { Text(stringResource(R.string.mail_aliases)) }, singleLine = true)
        AppTextField(context, { context = it }, Modifier.fillMaxWidth().testTag("mail-context"), label = { Text(stringResource(R.string.mail_context)) }, singleLine = true)
        AppTextField(owners, { owners = it }, Modifier.fillMaxWidth().testTag("mail-owners"), label = { Text(stringResource(R.string.mail_owners)) }, singleLine = true)
        AppTextField(limit, { limit = it }, Modifier.fillMaxWidth().testTag("mail-daily-limit"), label = { Text(stringResource(R.string.mail_daily_limit)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mail_enabled), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Switch(enabled, { enabled = it }, modifier = Modifier.testTag("mail-enabled"))
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mail_assistant_disclosure), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Switch(disclosure, { disclosure = it }, modifier = Modifier.testTag("mail-assistant-disclosure"))
        }
        Button(
            onClick = {
                onSave(MailIdentityView(address.trim(), aliases.trim(), context.trim(), owners.trim(), limit.trim().ifBlank { "50" }, enabled, disclosure))
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 8.dp).testTag("mail-save"),
        ) { Text(stringResource(R.string.mail_save)) }
    }
}

@Composable
private fun ThreadDetail(thread: MailThreadView, onClose: () -> Unit, onSaveAttachment: (String, String, MailAttachmentView) -> Unit) {
    var pending by remember { mutableStateOf<Triple<String, String, MailAttachmentView>?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onClose, modifier = Modifier.heightIn(min = MinTarget).testTag("mail-thread-back")) { Text(stringResource(R.string.mail_threads_title)) }
    }
    AppCard(modifier = Modifier.testTag("mail-thread-detail")) {
        Text(thread.subject.ifBlank { thread.id }, style = MaterialTheme.typography.titleMedium)
        Text(
            if (thread.ownerOnly) stringResource(R.string.mail_thread_owner) else stringResource(R.string.mail_thread_external),
            style = MaterialTheme.typography.labelMedium,
            color = if (thread.ownerOnly) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(8.dp))
        if (thread.messages.isEmpty()) {
            Text(stringResource(R.string.mail_thread_no_messages), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            thread.messages.forEachIndexed { index, m ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
                Text(m.from.ifBlank { "?" }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(m.subject, style = MaterialTheme.typography.titleSmall)
                Text(m.body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (m.attachments.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.mail_attachments), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    m.attachments.forEachIndexed { ai, att ->
                        Row(
                            Modifier.fillMaxWidth().padding(top = 2.dp).testTag("mail-attachment-$index-$ai"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(att.filename, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            if (att.libraryItemId != null) {
                                Text(
                                    stringResource(R.string.mail_attachment_in_library),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.testTag("mail-attachment-saved-$index-$ai"),
                                )
                            } else if (att.error == null && att.fileId != null) {
                                TextButton(
                                    onClick = { pending = Triple(thread.id, m.id, att) },
                                    enabled = m.id.isNotBlank(),
                                    modifier = Modifier.heightIn(min = MinTarget).testTag("mail-attachment-save-$index-$ai"),
                                ) { Text(stringResource(R.string.mail_attachment_save)) }
                            } else if (att.error != null) {
                                Text(att.error, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
    pending?.let { (threadId, messageId, att) ->
        ConfirmSheet(
            Icons.Rounded.Email, stringResource(R.string.mail_title), stringResource(R.string.mail_save_attachment_title),
            stringResource(R.string.mail_save_attachment_body), confirm = stringResource(R.string.mail_attachment_save),
            onConfirm = { pending = null; onSaveAttachment(threadId, messageId, att) },
            onDismiss = { pending = null }, cancel = stringResource(R.string.ui_cancel),
        )
    }
}

@Composable
fun MailRoute(onBack: () -> Unit, onOpenServer: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bump by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    val savedText = stringResource(R.string.mail_saved)
    val loaded = rememberLoaded(bump) {
        val settings = App.graph(ctx).settings
        val link = ServerLink(settings)
        if (!link.configured) return@rememberLoaded MailState(configured = false, loading = false)
        val client = ServerClient()
        val base = link.url!!; val token = link.token!!
        try {
            val identity = MailParse.identity(client.request(base, token, "GET", "/mail/identity"))
            val threads = MailParse.threads(client.request(base, token, "GET", "/mail/threads"))
            val selected = selectedId?.let { id -> threads.firstOrNull { it.id == id }?.let { t -> MailParse.threadDetail(client.request(base, token, "GET", "/mail/threads/${java.net.URLEncoder.encode(id, "UTF-8")}"), t) } }
            MailState(configured = true, loading = false, identity = identity, threads = threads, selected = selected)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            MailState(configured = true, loading = false, error = e.message ?: e.javaClass.simpleName)
        }
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error, notice = notice ?: loaded.notice)
        ?: MailState(configured = true, loading = true)
    MailScreen(state, MailActions(
        onBack = onBack,
        onRefresh = { bump++ },
        onSaveIdentity = { form ->
            scope.launch {
                busy = true; error = null; notice = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        val body = JSONObject()
                            .put("address", form.address)
                            .put("aliases", JSONArray().also { arr -> form.aliases.split(',').map { it.trim() }.filter { it.isNotBlank() }.forEach { arr.put(JSONObject().put("alias", it)) } })
                            .put("context", form.context)
                            .put("verifiedOwners", JSONArray().also { arr -> form.owners.split(',').map { it.trim() }.filter { it.isNotBlank() }.forEach { arr.put(it) } })
                            .put("dailyLimit", form.dailyLimit.toIntOrNull() ?: 50)
                            .put("enabled", form.enabled)
                            .put("assistantDisclosure", form.assistantDisclosure)
                        ServerClient().request(link.url!!, link.token!!, "PUT", "/mail/identity", body)
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false
                if (failure == null) notice = savedText else error = failure
                bump++
            }
        },
        onOpenThread = { selectedId = it; bump++ },
        onCloseThread = { selectedId = null; bump++ },
        onSaveAttachment = { threadId, messageId, att ->
            scope.launch {
                busy = true; error = null; notice = null
                val raw = if (att.raw.length() > 0) att.raw else JSONObject()
                    .put("filename", att.filename).put("contentType", att.contentType)
                    .apply { att.fileId?.let { put("fileId", it) }; att.libraryItemId?.let { put("libraryItemId", it) } }
                val outcome = withContext(Dispatchers.IO) {
                    try {
                        val settings = App.graph(ctx).settings
                        val link = ServerLink(settings)
                        val saved = com.past9.phoneaos.tools.MailAttachmentFlow.save(
                            com.past9.phoneaos.tools.ServerRoute(link),
                            com.past9.phoneaos.library.LibraryUploadQueue(settings),
                            raw, threadId, messageId, confirmed = true,
                            scheduleUpload = { com.past9.phoneaos.library.LibraryUploads.schedule(ctx) },
                        )
                        val parsed = runCatching { JSONObject(saved) }.getOrNull()
                        if (parsed != null && (parsed.has("queued") || parsed.has("uploaded") || parsed.has("alreadyInLibrary"))) null
                        else saved
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false
                if (outcome == null) notice = ctx.getString(R.string.mail_attachment_saved) else error = outcome
                bump++
            }
        },
    ), onOpenServer = onOpenServer)
}

object MailParse {
    fun identity(root: JSONObject): MailIdentityView {
        val o = root.optJSONObject("identity") ?: root
        val aliases = o.optJSONArray("aliases")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                when (val v = arr.opt(i)) {
                    is String -> v
                    is JSONObject -> v.optString("alias").takeIf { it.isNotBlank() }
                    else -> null
                }
            }.joinToString(", ")
        }.orEmpty()
        val owners = o.optJSONArray("verifiedOwners")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }.joinToString(", ")
        }.orEmpty()
        return MailIdentityView(
            address = o.optString("address"),
            aliases = aliases,
            context = o.optString("context"),
            owners = owners,
            dailyLimit = o.optInt("dailyLimit", 50).toString(),
            enabled = o.optBoolean("enabled", true),
            assistantDisclosure = o.optBoolean("assistantDisclosure", true),
        )
    }

    fun threads(root: JSONObject): List<MailThreadView> {
        val arr = root.optJSONArray("threads") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                MailThreadView(
                    id = o.optString("id"),
                    subject = o.optString("subject"),
                    label = o.optString("label"),
                    ownerOnly = o.optBoolean("ownerOnly"),
                    messageCount = o.optInt("messageCount"),
                    lastMessageAt = o.optString("lastMessageAt").takeIf { it.isNotBlank() && it != "null" },
                )
            }
        }
    }

    fun threadDetail(root: JSONObject, base: MailThreadView): MailThreadView {
        val o = root.optJSONObject("thread") ?: return base
        val messages = o.optJSONArray("messages")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { m ->
                    MailMessageView(
                        from = m.optString("from"),
                        subject = m.optString("subject"),
                        body = m.optString("body").take(4000),
                        owner = m.optBoolean("ownerFlag"),
                        id = m.optString("id"),
                        attachments = attachments(m),
                    )
                }
            }
        }.orEmpty()
        return base.copy(subject = o.optString("subject", base.subject), messageCount = o.optInt("messageCount", base.messageCount), messages = messages)
    }

    fun attachments(message: JSONObject): List<MailAttachmentView> {
        val arr = message.optJSONArray("attachments") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val a = arr.optJSONObject(i) ?: return@mapNotNull null
            val filename = listOf("filename", "name").map { a.optString(it).trim() }.firstOrNull { it.isNotBlank() } ?: "attachment"
            MailAttachmentView(
                filename = filename,
                contentType = listOf("contentType", "content_type", "mime").map { a.optString(it).trim() }.firstOrNull { it.isNotBlank() }.orEmpty(),
                sizeBytes = if (a.has("sizeBytes") && !a.isNull("sizeBytes")) a.optLong("sizeBytes") else null,
                libraryItemId = a.optString("libraryItemId").takeIf { it.isNotBlank() && !a.isNull("libraryItemId") },
                fileId = a.optString("fileId").takeIf { it.isNotBlank() && !a.isNull("fileId") },
                error = a.optString("error").takeIf { it.isNotBlank() && !a.isNull("error") },
                raw = JSONObject(a.toString()),
            )
        }
    }
}
