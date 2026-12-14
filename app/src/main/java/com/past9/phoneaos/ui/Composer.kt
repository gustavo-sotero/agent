package com.past9.phoneaos.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import com.past9.phoneaos.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What one document looked like when it was sent. Acceptance removes only the documents that still match, so a file
 * added while the message was on its way — even one with the same name, replaced — stays in the box.
 */
data class DocSnapshot(val name: String, val text: Pair<String, List<String>>, val filePath: String?)

/**
 * A send that did not get through: a localized summary, and a technical detail when the failure has one. The box keeps
 * the words, photos and documents either way, so this is read as "try again", never as "it is gone".
 */
data class ComposerFailure(@androidx.annotation.StringRes val summary: Int, val detail: String? = null) {
    /** The same resource under the name project states use. */
    val summaryRes: Int get() = summary
    /** The summary in the reader's language, then the detail on its own line when there is one. */
    fun text(context: android.content.Context): String =
        context.getString(summary) + (detail?.takeIf { it.isNotBlank() }?.let { "\n$it" } ?: "")
}

/** A photo that was taken out of the box, with what is needed to put it back where it was. */
data class PhotoRemoval(val path: String, val index: Int, val revision: Long)

/** A document that was taken out of the box, with what is needed to put it back where it was. */
data class DocRemoval(val snapshot: DocSnapshot, val index: Int, val revision: Long)

/**
 * What one message box holds before it is sent: the words, the photos and the documents. The main chat has one, and
 * every project or helper chat opened on the phone has its own, so a photo picked in one never lands in another
 * (29 Oct 2026: the project chat had none, and its sends carried no pictures at all).
 */
class ComposerBox(val state: MutableState<String>, val key: String = "") {
    var draft by state
    /** Messages of this box on their way now: the words stay until the computer took them. */
    private var flying by mutableStateOf(0)
    /**
     * A message is on its way. Never a reason to stop him typing or sending: the agent being busy with one message is
     * shown as the agent working, not on the Send button (30 Oct 2026, "the send icon shows loading while the agent works
     * and blocks me from sending").
     */
    val sending: Boolean get() = flying > 0
    /** A send is waiting for the dictation to be written down from the saved audio: the Send button says so. */
    var finishing by mutableStateOf(false)
    /** The last send that did not get through, with its words still in the box, for the Retry line under it. */
    var failed by mutableStateOf<ComposerFailure?>(null)
    var retry: (() -> Unit)? = null
    /**
     * Changes whenever an attachment or a document is added or taken out, and when a send is accepted. Typing does not
     * change it, so an undo captured before a later structural change can be refused instead of overwriting it.
     */
    var revision by mutableStateOf(0L)
        private set

    /** The exact messages on their way right now (words + photos + documents + voice), so none is sent twice. */
    private val inFlight = LinkedHashSet<String>()

    fun beganSending() { flying += 1 }
    fun endedSending() { flying = (flying - 1).coerceAtLeast(0) }
    /** Photos to send: paths on this phone, already scaled to 1568 px JPEG. */
    val attachments = mutableStateListOf<String>()
    /** Documents to send: name -> (text read out of it, pictures of its pages). */
    val docs = mutableStateMapOf<String, Pair<String, List<String>>>()
    /** Where each document was kept on this phone, so the agent can upload the file itself. */
    val docPaths = mutableStateMapOf<String, String>()

    /** The documents as text after the words (what the agent reads). */
    fun docText(): String = docs.entries.joinToString("") { (n, d) ->
        "\n\n[Attached document: $n${docPaths[n]?.let { p -> ", file saved at $p (you can upload it with browser_upload)" }.orEmpty()}]\n${d.first.take(30_000)}"
    }

    /** Every picture that goes with the message: the photos, then up to twelve document pages (a PDF's slices). */
    fun images(): List<String> = attachments.toList() + docs.values.flatMap { it.second }.take(12)

    fun isEmpty() = draft.isBlank() && attachments.isEmpty() && docs.isEmpty()

    /** Send is allowed with words, or with at least one photo or document and no words at all. Never with nothing. */
    val canSend: Boolean get() = !isEmpty()

    /** A photo from the camera or the gallery lands here, beside the words. The words are never touched. */
    fun addPhoto(path: String) {
        if (path.isNotBlank() && path !in attachments) { attachments += path; revision++ }
    }

    /** A document (a PDF, a Word file) lands here with the text read out of it. */
    fun addDoc(name: String, text: Pair<String, List<String>>, filePath: String? = null) {
        docs[name] = text
        if (filePath != null) docPaths[name] = filePath else docPaths.remove(name)
        revision++
    }

    /** The box as it is now, one snapshot per document: what a send carries and what its acceptance may remove. */
    fun snapshotDocs(): List<DocSnapshot> = docs.entries.map { (name, text) -> DocSnapshot(name, text, docPaths[name]) }

    fun clear() { attachments.clear(); docs.clear(); docPaths.clear(); revision++ }

    /** One message, one beginning: a second tap on the exact same message while it is on its way goes nowhere. */
    fun tryBeginSend(key: String): Boolean = inFlight.add(key)
    fun finishSend(key: String) { inFlight.remove(key) }
    fun isInFlight(key: String): Boolean = key in inFlight

    /** Takes a photo out of the box and says where it was, so Undo can put it back. */
    fun removePhoto(path: String): PhotoRemoval? {
        val i = attachments.indexOf(path)
        if (i < 0) return null
        attachments.removeAt(i); revision++
        return PhotoRemoval(path, i, revision)
    }

    /** Puts a photo back at its old place, only while nothing else has changed the box since it was taken out. */
    fun restorePhoto(snapshot: PhotoRemoval): Boolean {
        if (snapshot.revision != revision || snapshot.path in attachments) return false
        attachments.add(snapshot.index.coerceIn(0, attachments.size), snapshot.path); revision++
        return true
    }

    /** Takes a document out of the box and says where it was, so Undo can put it back. */
    fun removeDoc(name: String): DocRemoval? {
        val text = docs[name] ?: return null
        val index = docs.keys.toList().indexOf(name)
        val snapshot = DocSnapshot(name, text, docPaths[name])
        docs.remove(name); docPaths.remove(name); revision++
        return DocRemoval(snapshot, index, revision)
    }

    /** Puts a document back at its old place, only while nothing else has changed the box since it was taken out. */
    fun restoreDoc(snapshot: DocRemoval): Boolean {
        if (snapshot.revision != revision || snapshot.snapshot.name in docs) return false
        val kept = docs.entries.toList()
        docs.clear()
        val at = snapshot.index.coerceIn(0, kept.size)
        kept.forEachIndexed { i, e ->
            if (i == at) docs[snapshot.snapshot.name] = snapshot.snapshot.text
            docs[e.key] = e.value
        }
        if (at >= kept.size) docs[snapshot.snapshot.name] = snapshot.snapshot.text
        snapshot.snapshot.filePath?.let { docPaths[snapshot.snapshot.name] = it }
        revision++
        return true
    }

    /**
     * The send of [words], [pics] and [docs] was accepted: only those leave the box. Words that came since stay, a
     * photo added while the message was on its way stays, and so does a document that was added or replaced since.
     */
    fun accepted(words: String, pics: List<String>, docs: List<DocSnapshot> = emptyList()) {
        val d = draft
        draft = when {
            d.trim() == words.trim() -> ""
            d.startsWith(words) -> d.substring(words.length).trimStart()
            // Whitespace-normalised compare: a dictation may have tidied the words in between.
            d.trim().replace(Regex("\\s+"), " ") == words.trim().replace(Regex("\\s+"), " ") -> ""
            else -> d
        }
        attachments.removeAll(pics.toSet())
        docs.forEach { sent ->
            // Only the exact document that travelled; one added or replaced with the same name stays.
            if (this.docs[sent.name] == sent.text && docPaths[sent.name] == sent.filePath) {
                this.docs.remove(sent.name); docPaths.remove(sent.name)
            }
        }
        failed = null; retry = null
        revision++
    }
}

/**
 * The composer's IME rule, kept pure so the JVM test can pin it (Robolectric never reports a visible IME): a focused
 * box loses focus exactly when the keyboard goes from visible to hidden.
 */
fun shouldClearFocus(wasIme: Boolean, ime: Boolean, focused: Boolean): Boolean = wasIme && !ime && focused

/**
 * The message boxes, for the whole app: one per chat ("main", "chat:<id>", "reply:<card>"), outside every screen, their
 * words on disk (data/DraftStore). A reload, a reconnect, a rotation or a dictation still running all see the same box.
 */
object ComposerBoxes {
    private val boxes = HashMap<String, ComposerBox>()
    fun box(key: String): ComposerBox = synchronized(boxes) { boxes.getOrPut(key) { ComposerBox(com.past9.phoneaos.data.DraftStore.cell(key), key) } }
    /** Emptied for good: the words sent, the card gone. */
    fun forget(key: String) { synchronized(boxes) { boxes.remove(key) }; com.past9.phoneaos.data.DraftStore.cell(key).value = "" }
    internal fun dropForTest() = synchronized(boxes) { boxes.clear() }
}

/**
 * The reply boxes under answer cards, kept outside the chat list: a card that scrolls out of view (the keyboard
 * opening moves the list), a trip into the project chat and back, or the photo picker coming back must not throw
 * away what he typed or the photo he picked. One per card; gone once the reply is sent.
 */
object ReplyDrafts {
    private val open = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    private fun key(id: String) = "reply:$id"
    fun box(id: String): ComposerBox = ComposerBoxes.box(key(id))
    /** Open when he opened it, and after a restart when it still holds words. */
    fun isOpen(id: String): Boolean = open[id] ?: com.past9.phoneaos.data.DraftStore.has(key(id))
    fun setOpen(id: String, on: Boolean) { open[id] = on }
    /** After a reply went out: an empty box, closed. */
    fun sent(id: String) { ComposerBoxes.forget(key(id)); open.remove(id) }
}

/** Everything a message box can do besides typing; one set for every chat on the phone (the main chat's). */
data class ComposerActions(
    val onSend: (String) -> Unit,
    /** Swipe up on Send: answer with a voice note. Null: the swipe sends as usual. */
    val onSendVoice: ((String) -> Unit)? = null,
    val onStop: () -> Unit = {},
    val onAttach: () -> Unit = {},
    val onAttachDoc: () -> Unit = {},
    val onCamera: (Rect) -> Unit = {},
    val onMic: () -> Unit = {},
    val onRemoveAttachment: (String) -> Unit = {},
    val onRemoveDoc: (String) -> Unit = {},
    /** The saved dictations, to copy or insert. Null: no such choice. */
    val onRecordings: (() -> Unit)? = null,
    /** A picture from the clipboard, already copied into the app's own file. Null: no paste offered. */
    val onPasteImage: ((Uri) -> Unit)? = null,
)

/**
 * The pickers, the camera and the mic belong to the activity (Android's result launchers live there). A chat hands
 * them its own [ComposerBox] and the result lands in that box. Provided once by MainActivity.
 */
interface ComposerTools {
    fun pickPhotos(box: ComposerBox)
    fun pickDocs(box: ComposerBox)
    /** The in-place camera grows out of [origin]; its shot lands in [box] as a photo to send, and nothing is sent. */
    fun camera(box: ComposerBox, origin: Rect)
    /** Dictation into [box]'s words; a second tap stops it. */
    fun mic(box: ComposerBox)
    fun listening(box: ComposerBox): Boolean
    /** The saved dictations; Insert goes into [box]. */
    fun recordings(box: ComposerBox)
    /** A picture on the clipboard: copied now, never kept as a URI (its grant ends with the clipboard). */
    fun pasteImage(box: ComposerBox, uri: Uri) {}
    /**
     * Called as the words of [box] are sent (instant send, 19 Nov 2026): when a dictation is still writing into it, it
     * stops at once and its whole take is kept on disk for ONE pass in the background; returns the take's recording id
     * (the message goes now, with the live caption, and is replaced in place by the clean text). Null: nothing to hand
     * off, the words go as they are.
     */
    fun instantTake(box: ComposerBox): String? = null
}

val LocalComposerTools = staticCompositionLocalOf<ComposerTools?> { null }

/**
 * A send that failed while the user was somewhere else in the app. Inside the chat the box already says so beside the
 * words and offers Retry, so nothing is posted there; everywhere else the failure would be invisible (audit C.6).
 *
 * [chatShowing] is read when the failure happens, not when the send started: the send outlives the screen, so a route
 * captured at the call site would still say "chat" minutes after the user left it.
 */
fun notifySendFailure(context: android.content.Context, chatShowing: Boolean, chatName: String? = null, notify: (String, String) -> Unit) {
    if (chatShowing) return
    // C.6: the failure lands in the shade while the user is elsewhere, so the notice has to say which chat it was.
    val body = chatName?.takeIf { it.isNotBlank() }
        ?.let { context.getString(R.string.chat_send_failed_named, it) }
        ?: context.getString(R.string.chat_send_failed_body)
    notify(context.getString(R.string.chat_send_failed_title), body)
}

/** A message that has not gone through in this long is FAILED, with its words still in the box and Retry beside them. */
const val BOX_GIVE_UP_MS = 660_000L

/**
 * The full set of actions for [box], sending with [send] (words with the documents' text, and every picture).
 * [send] returns once the message was accepted and throws when it was not: only then does the box empty, and on a
 * failure everything stays for another try. [scope] outlives the screen (a send goes on after he leaves the chat).
 */
fun composerActionsFor(box: ComposerBox, tools: ComposerTools?, working: Boolean, scope: CoroutineScope, send: suspend (String, List<String>, List<String>) -> Unit,
                       stop: () -> Unit = {}, sendVoice: (suspend (String, List<String>, List<String>) -> Unit)? = null, onFailed: (ComposerFailure) -> Unit = {},
                       context: android.content.Context? = null): ComposerActions {
    /**
     * Sends [words] through [via]. The same exact message (words, photos, documents, voice) tapped twice while it is on
     * its way goes once; the record lives on the box, so recomposing the chat does not forget what is already flying.
     */
    fun go(words: String, voice: Boolean, via: suspend (String, List<String>, List<String>) -> Unit, again: String? = null) {
        // His words as they are. With photos or documents and no words, the text stays empty: nothing is written for him.
        val text = words + box.docText(); val pics = box.images()
        // The documents travel as files of their own, so the computer can open the PDF or the Word file itself.
        val docs = box.docPaths.values.toList()
        if (text.isBlank() && pics.isEmpty() && docs.isEmpty()) return
        // What actually travelled, so acceptance leaves everything that arrived meanwhile.
        val sentPics = box.attachments.toList()
        val sentDocs = box.snapshotDocs()
        // Only the same message twice is ignored: a new message goes while the agent is still answering the last one.
        val docKey = sentDocs.sortedBy { it.name }
            .joinToString("|") { "${it.name}\u0001${it.filePath}\u0001${it.text.first.hashCode()}" }
        val key = listOf(words.trim(), pics.sorted().joinToString("|"), docKey, voice.toString()).joinToString("\u0000")
        if (!box.tryBeginSend(key)) return
        val kept = if (words.isBlank()) R.string.chat_failed_timeout_files else R.string.chat_failed_timeout
        // Words that are the box's own (not a suggestion chip's) may still be a live caption: the whole take is written down
        // behind the message and replaces it in place. He never waits for it (19 Nov 2026).
        val fromBox = words.trim() == box.draft.trim()
        val take = again ?: if (fromBox) tools?.instantTake(box) else null
        box.beganSending()
        scope.launch {
            val said = words
            try {
                // Every send ends SENT or FAILED with Retry within this; the uploads get their own, longer, time inside.
                kotlinx.coroutines.withTimeout(BOX_GIVE_UP_MS) {
                    if (take != null) kotlinx.coroutines.withContext(com.past9.phoneaos.voice.TakeContext(take)) { via(text, pics, docs) } else via(text, pics, docs)
                }
                box.accepted(said, sentPics, sentDocs)
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                box.failed = ComposerFailure(kept)
                box.retry = { go(said, voice, via, take) }
                onFailed(box.failed!!)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                box.failed = ComposerFailure(R.string.chat_failed_unknown, e.message)
                box.retry = { go(said, voice, via, take) }
                onFailed(box.failed!!)
            } finally { box.finishSend(key); box.endedSending() }
        }
    }
    return ComposerActions(
        onSend = { go(it, false, send) }, onSendVoice = sendVoice?.let { v -> { w: String -> go(w, true, v) } }, onStop = stop,
        onAttach = { tools?.pickPhotos(box) }, onAttachDoc = { tools?.pickDocs(box) },
        // The shot lands in this box as a photo to send. Nothing goes out until he presses Send.
        onCamera = { r -> tools?.camera(box, r) },
        onMic = { tools?.mic(box) },
        // Taking a photo or a document out of the box is undone for ten seconds, and the undo is refused — with an
        // explanation — if he changed the box again since, so it can never quietly overwrite newer work.
        onRemoveAttachment = { path ->
            val undone = box.removePhoto(path)
            if (undone != null && context != null) {
                AppNotice.say(context.getString(R.string.chat_photo_removed), context.getString(R.string.ui_undo), 10_000) {
                    if (!box.restorePhoto(undone)) AppNotice.say(context.getString(R.string.ui_undo_conflict))
                }
            }
        },
        onRemoveDoc = { name ->
            val undone = box.removeDoc(name)
            if (undone != null && context != null) {
                AppNotice.say(context.getString(R.string.chat_document_removed), context.getString(R.string.ui_undo), 10_000) {
                    if (!box.restoreDoc(undone)) AppNotice.say(context.getString(R.string.ui_undo_conflict))
                }
            }
        },
        onRecordings = tools?.let { t -> { t.recordings(box) } },
        onPasteImage = tools?.let { t -> { uri -> t.pasteImage(box, uri) } },
    )
}
