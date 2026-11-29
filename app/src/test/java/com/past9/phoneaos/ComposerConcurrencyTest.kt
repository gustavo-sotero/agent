package com.past9.phoneaos

import androidx.compose.runtime.mutableStateOf
import com.past9.phoneaos.ui.ComposerBox
import com.past9.phoneaos.ui.composerActionsFor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the message box keeps while a message is on its way (part B5 of the UI/UX remediation, the confirmed silent
 * data loss): accepting one send removes only what that send carried, the same exact message goes once even across a
 * recomposition, and a different document set or a voice reply is a different message.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposerConcurrencyTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    private fun box(words: String = "") = ComposerBox(mutableStateOf(words))

    @Test fun acceptedKeepsNewAttachmentsAndDedupeIncludesDocsAndVoice() {
        val box = box("plan the trip")
        box.addPhoto("a.jpg")
        box.addDoc("notes.txt", "notes" to emptyList(), "/tmp/notes.txt")
        val gate = CompletableDeferred<Unit>()
        val sent = mutableListOf<Triple<String, List<String>, List<String>>>()
        val acts = composerActionsFor(box, null, false, scope, send = { t, p, f -> gate.await(); sent += Triple(t, p, f) })

        acts.onSend("plan the trip")
        assertTrue(box.sending)
        // He keeps working while it is on its way: a photo and a document picked now must not be swept away.
        box.addPhoto("b.jpg")
        box.addDoc("later.txt", "later" to emptyList(), "/tmp/later.txt")

        gate.complete(Unit)
        assertEquals(1, sent.size)
        assertEquals(listOf("b.jpg"), box.attachments.toList())
        assertEquals(listOf("later.txt"), box.docs.keys.toList())
        assertEquals("/tmp/later.txt", box.docPaths["later.txt"])
        assertEquals("", box.draft)
        assertFalse(box.sending)
    }

    @Test fun sameWordsWithDifferentDocsOrVoiceSendTwice() {
        val box = box("hello")
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val acts = composerActionsFor(
            box, null, false, scope,
            send = { _, _, _ -> gate.await(); calls++ },
            sendVoice = { _, _, _ -> gate.await(); calls += 100 },
        )
        acts.onSend("hello")
        assertTrue(box.sending)
        box.addDoc("d.txt", "d" to emptyList(), null)
        // Same words, different documents: a different message.
        acts.onSend("hello")
        // Same words and documents, but a voice reply: also a different message.
        acts.onSendVoice?.invoke("hello")
        gate.complete(Unit)
        assertEquals(102, calls)
    }

    @Test fun exactDuplicateInFlightSendsOnceEvenAcrossRecomposition() {
        val box = box("hello")
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        composerActionsFor(box, null, false, scope, send = { _, _, _ -> gate.await(); calls++ }).onSend("hello")
        // A recomposition builds a fresh set of actions over the same box: what is flying is remembered on the box.
        composerActionsFor(box, null, false, scope, send = { _, _, _ -> gate.await(); calls++ }).onSend("hello")
        gate.complete(Unit)
        assertEquals(1, calls)
    }

    @Test fun attachmentRemovalUndoIsRevisionSafe() {
        val box = box("x")
        box.addPhoto("a.jpg"); box.addPhoto("b.jpg"); box.addPhoto("c.jpg")
        val removed = box.removePhoto("b.jpg")
        assertNotNull(removed)
        assertEquals(listOf("a.jpg", "c.jpg"), box.attachments.toList())
        assertTrue(box.restorePhoto(removed!!))
        assertEquals(listOf("a.jpg", "b.jpg", "c.jpg"), box.attachments.toList())

        // After a later structural change the old undo is refused instead of overwriting it.
        val stale = box.removePhoto("a.jpg")!!
        box.addPhoto("d.jpg")
        assertFalse(box.restorePhoto(stale))
        assertFalse(box.attachments.contains("a.jpg"))
        assertEquals(listOf("b.jpg", "c.jpg", "d.jpg"), box.attachments.toList())
    }

    @Test fun documentRemovalUndoRestoresItsPlaceAndPath() {
        val box = box()
        box.addDoc("a.txt", "a" to emptyList(), "/a")
        box.addDoc("b.txt", "b" to emptyList(), "/b")
        box.addDoc("c.txt", "c" to emptyList(), "/c")
        val gone = box.removeDoc("b.txt")!!
        assertTrue(box.restoreDoc(gone))
        assertEquals(listOf("a.txt", "b.txt", "c.txt"), box.docs.keys.toList())
        assertEquals("/b", box.docPaths["b.txt"])

        val stale = box.removeDoc("a.txt")!!
        box.addDoc("z.txt", "z" to emptyList(), null)
        assertFalse(box.restoreDoc(stale))
        assertFalse(box.docs.containsKey("a.txt"))
    }

    @Test fun failedSendKeepsWordsPhotosDocsAndRetrySnapshot() {
        val box = box("hello")
        box.addPhoto("a.jpg")
        box.addDoc("d.txt", "d" to emptyList(), "/d")
        var attempts = 0
        val acts = composerActionsFor(box, null, false, scope, send = { _, _, _ -> attempts++; throw java.io.IOException("offline") })
        acts.onSend("hello")
        assertEquals(1, attempts)
        assertEquals("hello", box.draft)
        assertEquals(listOf("a.jpg"), box.attachments.toList())
        assertEquals(listOf("d.txt"), box.docs.keys.toList())
        assertNotNull(box.failed)
        assertNotNull(box.retry)
        // Retry sends the same snapshot again, and is not swallowed as a duplicate of the failure.
        box.retry!!.invoke()
        assertEquals(2, attempts)
    }

    @Test fun aDocumentReplacedWithTheSameNameIsNotTakenByTheEarlierSend() {
        val box = box("look")
        box.addDoc("report.pdf", "old" to emptyList(), "/old")
        val gate = CompletableDeferred<Unit>()
        val sent = mutableListOf<List<String>>()
        val acts = composerActionsFor(box, null, false, scope, send = { _, _, f -> gate.await(); sent += f })
        acts.onSend("look")
        // The same name, a different file, picked while the first was flying.
        box.addDoc("report.pdf", "new" to emptyList(), "/new")
        gate.complete(Unit)
        assertEquals(1, sent.size)
        assertEquals(listOf("report.pdf"), box.docs.keys.toList())
        assertEquals("new", box.docs["report.pdf"]?.first)
        assertEquals("/new", box.docPaths["report.pdf"])
    }

    @Test fun removingAnAttachmentOffersUndoThatPutsItBack() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        com.past9.phoneaos.ui.AppNotice.current.value = null
        val box = box("hi")
        box.addPhoto("a.jpg"); box.addDoc("d.txt", "d" to emptyList(), "/d")
        val acts = composerActionsFor(box, null, false, scope, send = { _, _, _ -> }, context = app)

        acts.onRemoveAttachment("a.jpg")
        assertEquals(emptyList<String>(), box.attachments.toList())
        val photoNotice = com.past9.phoneaos.ui.AppNotice.current.value
        assertEquals(app.getString(com.past9.phoneaos.R.string.chat_photo_removed), photoNotice?.text)
        assertEquals(app.getString(com.past9.phoneaos.R.string.ui_undo), photoNotice?.action)
        assertEquals(10_000L, photoNotice?.durationMs)
        com.past9.phoneaos.ui.AppNotice.dismiss(photoNotice!!.id)
        photoNotice.onAction?.invoke()
        assertEquals(listOf("a.jpg"), box.attachments.toList())

        acts.onRemoveDoc("d.txt")
        assertEquals(emptyList<String>(), box.docs.keys.toList())
        val docNotice = com.past9.phoneaos.ui.AppNotice.current.value
        assertEquals(app.getString(com.past9.phoneaos.R.string.chat_document_removed), docNotice?.text)
        com.past9.phoneaos.ui.AppNotice.dismiss(docNotice!!.id)
        docNotice.onAction?.invoke()
        assertEquals(listOf("d.txt"), box.docs.keys.toList())
        assertEquals("/d", box.docPaths["d.txt"])
    }

    @Test fun aStaleAttachmentUndoExplainsItselfInsteadOfOverwritingNewerWork() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        com.past9.phoneaos.ui.AppNotice.current.value = null
        val box = box("hi")
        box.addPhoto("a.jpg"); box.addPhoto("b.jpg")
        val acts = composerActionsFor(box, null, false, scope, send = { _, _, _ -> }, context = app)
        acts.onRemoveAttachment("a.jpg")
        val notice = com.past9.phoneaos.ui.AppNotice.current.value!!
        // He changed the box again: the old undo must refuse rather than silently reorder his work.
        box.addPhoto("c.jpg")
        com.past9.phoneaos.ui.AppNotice.dismiss(notice.id)
        notice.onAction?.invoke()
        assertEquals(listOf("b.jpg", "c.jpg"), box.attachments.toList())
        assertEquals(app.getString(com.past9.phoneaos.R.string.ui_undo_conflict), com.past9.phoneaos.ui.AppNotice.current.value?.text)
    }
}
