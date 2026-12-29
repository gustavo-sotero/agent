package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.browser.BrowserErrorCode
import com.past9.phoneaos.browser.BrowserHandoffTarget
import com.past9.phoneaos.browser.BrowserNoticeCode
import com.past9.phoneaos.browser.BrowserUiState
import com.past9.phoneaos.browser.BrowserUrl
import com.past9.phoneaos.browser.BrowserUrlError
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.ErrorState
import com.past9.phoneaos.ui.MinTarget

/** What the Browser screen can ask the route to do. Screen back and web back are different actions on purpose. */
data class BrowserActions(
    val onClose: () -> Unit = {},
    val onHandBack: (BrowserHandoffTarget?, String?) -> Unit = { _, _ -> },
    /** Open (or switch to) the main agent's browser in this profile. */
    val onProfile: (String) -> Unit = {},
    val onAddProfile: (String) -> Unit = {},
    val onWebBack: (String) -> Unit = {},
    val onWebForward: (String) -> Unit = {},
    val onReload: (String) -> Unit = {},
    /** A URL the screen already parsed as http(s): engine key, normalized address. */
    val onOpenUrl: (String, String) -> Unit = { _, _ -> },
    val onDismissError: (String) -> Unit = {},
    val onDismissNotice: (String) -> Unit = {},
    /** Element notes: user-initiated entry/exit, dismiss a captured element, or add the note to the composer. */
    val onNoteToggle: (String, Boolean) -> Unit = { _, _ -> },
    val onNoteDismiss: (String) -> Unit = {},
    val onElementNote: (String, String) -> Unit = { _, _ -> },
    /** Teach-me browser recording: starts only after the consent sheet; stop posts the draft for approval. */
    val onTeachStart: (String) -> Unit = {},
    val onTeachStop: (String) -> Unit = {},
    /** Open the Remote browser route; null when no server/remote-browser flag is ready, so no dead link is shown. */
    val onRemoteBrowser: (() -> Unit)? = null,
)

@Composable
internal fun browserErrorLine(code: BrowserErrorCode, status: Int?): String = stringResource(
    when (code) {
        BrowserErrorCode.HOST_LOOKUP -> R.string.browser_error_host_lookup
        BrowserErrorCode.CONNECTION -> R.string.browser_error_connection
        BrowserErrorCode.TIMEOUT -> R.string.browser_error_timeout
        BrowserErrorCode.SSL -> R.string.browser_error_ssl
        BrowserErrorCode.HTTP -> R.string.browser_error_http
        BrowserErrorCode.UNKNOWN -> R.string.browser_error_unknown
    },
    status ?: 0,
)

@Composable
internal fun browserNoticeLine(code: BrowserNoticeCode): String = stringResource(
    when (code) {
        BrowserNoticeCode.DOWNLOAD_STARTED -> R.string.browser_notice_download
        BrowserNoticeCode.EXTERNAL_LINK -> R.string.browser_notice_external
        BrowserNoticeCode.GOOGLE_SIGN_IN_REFUSED -> R.string.browser_notice_google
    },
)

@Composable
internal fun browserUrlLine(reason: BrowserUrlError, detail: String? = null): String = stringResource(
    when (reason) {
        BrowserUrlError.EMPTY -> R.string.browser_url_empty
        BrowserUrlError.TOO_LONG -> R.string.browser_url_too_long
        BrowserUrlError.SCHEME -> R.string.browser_url_scheme
        BrowserUrlError.USER_INFO -> R.string.browser_url_user_info
        BrowserUrlError.HOST -> R.string.browser_url_host
        BrowserUrlError.PORT -> R.string.browser_url_port
        BrowserUrlError.WHITESPACE -> R.string.browser_url_whitespace
    },
)

/**
 * The testable Browser scaffold: header, profiles, web controls, recovery states and the notice overlay, without
 * owning a WebView. [content] is only composed for a usable page; blank and error states replace it.
 */
@Composable
internal fun BrowserUi(
    state: BrowserUiState,
    selectedKey: String?,
    profiles: List<String>,
    handoff: BrowserHandoffTarget?,
    actions: BrowserActions,
    onSelect: (String) -> Unit,
    onAddProfile: () -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var opening by rememberSaveable { mutableStateOf(false) }
    var typed by rememberSaveable { mutableStateOf("") }
    var urlError by remember { mutableStateOf<BrowserUrlError?>(null) }
    var adding by remember { mutableStateOf(false) }
    var teachConfirm by remember { mutableStateOf(false) }
    var noteText by remember { mutableStateOf("") }
    val noteKey = state.note?.selector
    LaunchedEffect(noteKey, state.noteMode) { if (state.note == null) noteText = "" }
    val secureDesc = stringResource(if (state.secure) R.string.browser_secure else R.string.browser_not_secure)
    val backDesc = stringResource(R.string.ui_back)
    val webBackDesc = stringResource(R.string.browser_web_back)
    val webForwardDesc = stringResource(R.string.browser_web_forward)
    val reloadDesc = stringResource(R.string.browser_reload)
    val openUrlDesc = stringResource(R.string.browser_open_url)

    Scaffold(
        containerColor = cs.surface,
        topBar = {
            Surface(color = cs.surfaceContainer) {
                Column(Modifier.statusBarsPadding()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        // One way out: the browser is a page over the chat. It never navigates web history.
                        IconButton(onClick = actions.onClose, modifier = Modifier.size(MinTarget).testTag("browser-screen-back")) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, backDesc)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(state.page.title.ifBlank { stringResource(R.string.browser_title_default) }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                state.page.url.removePrefix("https://").removePrefix("http://").ifBlank { stringResource(R.string.browser_nothing_open) },
                                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        // The lock is informational, named, and a full 48dp target.
                        Box(Modifier.size(MinTarget).semantics { contentDescription = secureDesc }.testTag("browser-lock"), contentAlignment = Alignment.Center) {
                            Icon(if (state.secure) Icons.Rounded.Lock else Icons.Rounded.LockOpen, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                        }
                        Button(onClick = { if (handoff != null) actions.onHandBack(handoff, selectedKey) }, enabled = handoff != null, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.browser_hand_back))
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { selectedKey?.let(actions.onWebBack) }, enabled = state.canGoBack && selectedKey != null, modifier = Modifier.size(MinTarget)) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, webBackDesc)
                        }
                        IconButton(onClick = { selectedKey?.let(actions.onWebForward) }, enabled = state.canGoForward && selectedKey != null, modifier = Modifier.size(MinTarget)) {
                            Icon(Icons.Rounded.ArrowForward, webForwardDesc)
                        }
                        IconButton(onClick = { selectedKey?.let(actions.onReload) }, enabled = selectedKey != null, modifier = Modifier.size(MinTarget)) {
                            Icon(Icons.Rounded.Refresh, reloadDesc)
                        }
                        TextButton(onClick = { opening = !opening; urlError = null }, modifier = Modifier.heightIn(min = MinTarget)) { Text(openUrlDesc) }
                        actions.onRemoteBrowser?.let { openRemote ->
                            IconButton(onClick = openRemote, modifier = Modifier.size(MinTarget).testTag("browser-remote-open")) {
                                Icon(Icons.Rounded.Computer, stringResource(R.string.settings_server_remote_browser_title))
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        profiles.forEach { p ->
                            val key = "main/$p"
                            com.past9.phoneaos.ui.AppFilterChip(selectedKey == key, { if (selectedKey == key) Unit else onSelect(key) }, label = { Text(p) },
                                leadingIcon = { Icon(Icons.Rounded.Person, null, Modifier.size(18.dp)) }, shape = RoundedCornerShape(50), modifier = Modifier.heightIn(min = MinTarget))
                        }
                        // A helper's browser keeps its full owner name; never a raw substring as the label.
                        listOfNotNull(selectedKey).filter { !it.startsWith("main/") }.forEach { k ->
                            com.past9.phoneaos.ui.AppFilterChip(true, {}, label = { Text(stringResource(R.string.browser_helper, k.substringBefore('/'))) }, shape = RoundedCornerShape(50), modifier = Modifier.heightIn(min = MinTarget))
                        }
                        AssistChip({ onAddProfile(); adding = true }, label = { Text(stringResource(R.string.browser_profile)) }, leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)) }, shape = RoundedCornerShape(50), modifier = Modifier.heightIn(min = MinTarget))
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        AssistChip({ selectedKey?.let { actions.onNoteToggle(it, !state.noteMode) } }, enabled = selectedKey != null,
                            label = { Text(stringResource(R.string.browser_note_toggle)) },
                            leadingIcon = { Icon(Icons.Rounded.Edit, null, Modifier.size(18.dp)) }, shape = RoundedCornerShape(50),
                            modifier = Modifier.heightIn(min = MinTarget).testTag("browser-note-toggle"))
                        AssistChip({ if (state.teach.active) selectedKey?.let { actions.onTeachStop(it) } else if (selectedKey != null) teachConfirm = true }, enabled = selectedKey != null,
                            label = { Text(stringResource(if (state.teach.active) R.string.chat_stop else R.string.browser_teach_start)) },
                            leadingIcon = { Icon(if (state.teach.active) Icons.Rounded.Stop else Icons.Rounded.School, null, Modifier.size(18.dp)) }, shape = RoundedCornerShape(50),
                            modifier = Modifier.heightIn(min = MinTarget).testTag("browser-teach-toggle"))
                    }
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                state.error != null -> ErrorState(
                    title = stringResource(R.string.browser_error_title),
                    line = browserErrorLine(state.error.code, state.error.httpStatus),
                    onRetry = { selectedKey?.let(actions.onReload) },
                    onDismiss = { selectedKey?.let(actions.onDismissError) },
                    retryTag = "browser-retry",
                )
                state.blank -> EmptyState(stringResource(R.string.browser_blank_title), stringResource(R.string.browser_blank_body)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { selectedKey?.let(actions.onReload) }, enabled = selectedKey != null, modifier = Modifier.heightIn(min = MinTarget)) { Text(stringResource(R.string.browser_reload)) }
                        OutlinedButton(onClick = { opening = true }, modifier = Modifier.heightIn(min = MinTarget)) { Text(openUrlDesc) }
                    }
                }
                else -> content(PaddingValues(0.dp))
            }
            if (opening) {
                Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHigh, shadowElevation = 6.dp,
                    modifier = Modifier.align(Alignment.TopCenter).padding(12.dp).fillMaxWidth().testTag("browser-open-url")) {
                    Column(Modifier.padding(12.dp)) {
                        com.past9.phoneaos.ui.SheetField(typed, { typed = it; urlError = null }, openUrlDesc, "https://example.com", singleLine = true, mono = true,
                            isError = urlError != null, supportingText = urlError?.let { browserUrlLine(it) })
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton({ opening = false }, modifier = Modifier.heightIn(min = MinTarget)) { Text(stringResource(R.string.machines_cancel)) }
                            Button(onClick = {
                                when (val parsed = BrowserUrl.parse(typed)) {
                                    is BrowserUrl.Ok -> { opening = false; typed = ""; urlError = null; selectedKey?.let { actions.onOpenUrl(it, parsed.url) } }
                                    is BrowserUrl.Bad -> urlError = parsed.reason
                                }
                            }, enabled = typed.isNotBlank() && selectedKey != null, modifier = Modifier.heightIn(min = MinTarget).testTag("browser-open-go")) {
                                Text(stringResource(R.string.browser_open))
                            }
                        }
                    }
                }
            }
            if (state.teach.active || state.teach.indicator) {
                Surface(shape = MaterialTheme.shapes.medium, color = cs.tertiaryContainer, contentColor = cs.onTertiaryContainer,
                    modifier = Modifier.align(Alignment.TopCenter).padding(12.dp).fillMaxWidth().testTag("browser-teach-indicator")) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.FiberManualRecord, null, tint = cs.error, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.browser_teach_recording, state.teach.steps), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton({ selectedKey?.let(actions.onTeachStop) }, modifier = Modifier.heightIn(min = MinTarget).testTag("browser-teach-stop")) {
                            Text(stringResource(R.string.chat_stop))
                        }
                    }
                }
            }
            if (state.noteMode || state.noteRefused) {
                Surface(shape = MaterialTheme.shapes.medium, color = cs.primaryContainer, contentColor = cs.onPrimaryContainer,
                    modifier = Modifier.align(Alignment.TopCenter).padding(12.dp).fillMaxWidth().testTag("browser-note-hint")) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        if (state.noteRefused) Text(stringResource(R.string.browser_note_secret), style = MaterialTheme.typography.bodyMedium)
                        if (state.noteMode) Text(stringResource(R.string.browser_note_hint), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            state.note?.let { captured ->
                Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHigh, shadowElevation = 6.dp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp).fillMaxWidth().testTag("browser-note-editor")) {
                    Column(Modifier.padding(16.dp)) {
                        Text(captured.selector, style = MaterialTheme.typography.labelMedium.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), color = cs.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (captured.text.isNotBlank()) Text(captured.text, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(8.dp))
                        com.past9.phoneaos.ui.SheetField(noteText, { noteText = it }, stringResource(R.string.browser_note_field), stringResource(R.string.browser_note_field), singleLine = false, maxLines = 3, modifier = Modifier.testTag("browser-note-field"))
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ selectedKey?.let(actions.onNoteDismiss) }, modifier = Modifier.heightIn(min = MinTarget)) { Text(stringResource(R.string.machines_cancel)) }
                            Button(onClick = {
                                if (selectedKey != null) {
                                    actions.onElementNote(selectedKey, NoteMessage.of(captured, noteText))
                                    actions.onNoteDismiss(selectedKey)
                                }
                            }, enabled = selectedKey != null && noteText.isNotBlank(), modifier = Modifier.heightIn(min = MinTarget).testTag("browser-note-add")) {
                                Text(stringResource(R.string.browser_note_add_chat))
                            }
                        }
                    }
                }
            }
            state.notice?.let { notice ->
                Surface(shape = MaterialTheme.shapes.medium, color = cs.inverseSurface, contentColor = cs.inverseOnSurface,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp).fillMaxWidth().testTag("browser-notice")) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(browserNoticeLine(notice.code), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton({ selectedKey?.let(actions.onDismissNotice) }, modifier = Modifier.heightIn(min = MinTarget)) {
                            Text(stringResource(R.string.browser_dismiss), color = cs.inversePrimary)
                        }
                    }
                }
            }
        }
    }
    if (adding) {
        var name by remember { mutableStateOf("") }
        com.past9.phoneaos.ui.AppSheet(Icons.Rounded.Language, stringResource(R.string.ui_nav_browser), stringResource(R.string.browser_new_profile), { adding = false },
            primary = stringResource(R.string.browser_add_profile), primaryEnabled = name.isNotBlank(), onPrimary = { actions.onAddProfile(name.trim()); adding = false }) {
            Text(stringResource(R.string.browser_new_profile_body), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            com.past9.phoneaos.ui.SheetField(name, { name = it }, stringResource(R.string.browser_name), stringResource(R.string.browser_name_hint), singleLine = true)
        }
    }
    if (teachConfirm) {
        com.past9.phoneaos.ui.ConfirmSheet(Icons.Rounded.School, stringResource(R.string.browser_teach_start),
            stringResource(R.string.browser_teach_start), stringResource(R.string.browser_teach_body),
            confirm = stringResource(R.string.browser_teach_confirm),
            onConfirm = { teachConfirm = false; selectedKey?.let(actions.onTeachStart) },
            onDismiss = { teachConfirm = false })
    }
}

/** The element-note message placed in the composer; a small indirection so the UI and tests share one contract. */
internal object NoteMessage {
    fun of(capture: com.past9.phoneaos.browser.ElementNote.Capture, note: String): String =
        com.past9.phoneaos.browser.ElementNote.message(capture, note)
}
