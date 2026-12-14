package com.past9.phoneaos

import com.past9.phoneaos.data.DraftFiles
import com.past9.phoneaos.data.DraftStore
import com.past9.phoneaos.data.QuietSaver
import com.past9.phoneaos.ui.ComposerBox
import com.past9.phoneaos.ui.ComposerFailure
import com.past9.phoneaos.ui.ComposerBoxes
import com.past9.phoneaos.ui.ReplyDrafts
import com.past9.phoneaos.ui.composerActionsFor
import com.past9.phoneaos.voice.BoxWriter
import com.past9.phoneaos.voice.DictationFolder
import com.past9.phoneaos.voice.DictationTape
import com.past9.phoneaos.voice.Dictations
import com.past9.phoneaos.voice.Words
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * 30 Oct 2026, the number one rule: what he said or typed is never lost. "My whole thing just disappeared."
 * The box lives on disk per chat, a send only empties it once the computer took it, and a result never leaves less.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DraftSafeTest {
    private val dir: File = Files.createTempDirectory("drafts").toFile()

    // ---- on disk, per chat ----

    @Test fun textSurvivesProcessDeathWithinHalfASecond() {
        val a = DraftFiles(dir)
        a.cell("main").value = "a long dictation about the whole platform"
        Thread.sleep(480)
        // No flush, no goodbye: the process is gone, a new one preloads the folder off the main thread.
        val b = DraftFiles(dir)
        runBlocking { b.preload() }
        assertEquals("a long dictation about the whole platform", b.cell("main").value)
        assertFalse("no half-written file is left", dir.listFiles()!!.any { it.name.endsWith(".tmp") })
    }

    @Test fun everyChatHasItsOwnBox() {
        val a = DraftFiles(dir)
        a.cell("main").value = "for the main chat"
        a.cell("chat:p1").value = "for the project"
        a.cell("reply:42").value = "for the card"
        a.flush()
        val b = DraftFiles(dir)
        runBlocking { b.preload() }
        assertEquals("for the main chat", b.cell("main").value)
        assertEquals("for the project", b.cell("chat:p1").value)
        assertEquals("for the card", b.cell("reply:42").value)
        assertEquals("", b.cell("chat:other").value)
    }

    @Test fun anEmptiedBoxLeavesNoFileBehind() {
        val a = DraftFiles(dir)
        a.cell("main").value = "words"; a.flush()
        a.cell("main").value = ""; a.flush()
        val b = DraftFiles(dir)
        runBlocking { b.preload() }
        assertEquals("", b.cell("main").value)
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun aRecreatedScreenFindsTheSameState() {
        // A rotation, a reload, a reconnect or Android dropping the screen: whoever asks gets the same words, and the
        // dictation still writing into the old one is seen by the new screen.
        DraftStore.openAt(dir)
        val before = ComposerBoxes.box("main")
        before.draft = "still talking"
        val after = DraftStore.cell("main")
        before.draft = "still talking and talking"
        assertEquals("still talking and talking", after.value)
        ComposerBoxes.forget("main")
    }

    @Test fun anAnswerCardsReplyComesBackOpenAfterARestart() {
        DraftStore.openAt(dir)
        ReplyDrafts.box("77").draft = "half a reply"
        DraftStore.flush()
        DraftStore.openAt(dir)
        ComposerBoxes.dropForTest()
        assertEquals("half a reply", ReplyDrafts.box("77").draft)
        assertTrue(ReplyDrafts.isOpen("77"))
        ReplyDrafts.sent("77")
        assertFalse(ReplyDrafts.isOpen("77"))
        DraftStore.flush()
        DraftStore.openAt(dir)
        assertEquals("", DraftStore.cell("reply:77").value)
    }

    // ---- a send empties it only when accepted ----

    private fun box(text: String) = ComposerBox(mutableStateOf(text))

    @Test fun theBoxKeepsItsWordsUntilTheSendIsAccepted() = runTest {
        val b = box("the whole message")
        val gate = CompletableDeferred<Unit>()
        val acts = composerActionsFor(b, null, false, backgroundScope, send = { _, _, _ -> gate.await() })
        acts.onSend(b.draft)
        runCurrent()
        assertEquals("still there while it goes", "the whole message", b.draft)
        assertTrue(b.sending)
        acts.onSend(b.draft)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals("", b.draft)
        assertFalse(b.sending)
    }

    @Test fun aFailedSendKeepsEverything() = runTest {
        val b = box("the whole message"); b.attachments.add("/p.jpg")
        var told: ComposerFailure? = null
        val acts = composerActionsFor(b, null, false, backgroundScope, send = { _, _, _ -> throw java.io.IOException("Not connected") }, onFailed = { told = it })
        acts.onSend(b.draft)
        runCurrent()
        assertEquals("the whole message", b.draft)
        assertEquals(listOf("/p.jpg"), b.attachments.toList())
        assertFalse("he can press Send again", b.sending)
        assertEquals("Not connected", told?.detail)
    }

    @Test fun aSecondTapWhileSendingDoesNotSendTwice() = runTest {
        val b = box("once")
        var sends = 0
        val gate = CompletableDeferred<Unit>()
        val acts = composerActionsFor(b, null, false, backgroundScope, send = { _, _, _ -> sends++; gate.await() })
        acts.onSend(b.draft); runCurrent(); acts.onSend(b.draft); runCurrent()
        assertEquals(1, sends)
    }

    @Test fun wordsThatArriveWhileItIsSendingStay() = runTest {
        val b = box("first part")
        val gate = CompletableDeferred<Unit>()
        val acts = composerActionsFor(b, null, false, backgroundScope, send = { _, _, _ -> gate.await() })
        acts.onSend(b.draft); runCurrent()
        b.draft = "first part and more"
        gate.complete(Unit); runCurrent()
        assertEquals("and more", b.draft)
    }

    // ---- a result only ever adds ----

    @Test fun aShorterResultIsIgnored() {
        val w = BoxWriter("")
        val long = (1..30).joinToString(" ") { "word$it" }
        assertEquals(long, w.next("", long))
        assertNull("the box stays as it is", w.next(long, "word30"))
        assertNull(w.next(long, ""))
        assertEquals(long + " word31", w.next(long, "$long word31"))
    }

    @Test fun theWholeTakeWrittenFromTheAudioReplacesALongerCaption() {
        val w = BoxWriter("")
        val caption = (1..30).joinToString(" ") { "junk" }
        assertEquals(caption, w.next("", caption))
        val truth = "Sawubona my friend. Ngiyaphila, and back to English."
        assertEquals(truth, w.next(caption, truth, final = true))
    }

    @Test fun whatWasInTheBoxBeforeStaysWhateverHappens() {
        val w = BoxWriter("typed first")
        assertEquals("typed first hello", w.next("typed first", "hello"))
        assertNull(w.next("typed first hello", ""))
    }

    @Test fun aSmallCorrectionStillGoesIn() {
        val w = BoxWriter("")
        val a = "their is a sentence here today"
        val b = "there is a sentence here"
        assertEquals(a, w.next("", a))
        assertEquals(b, w.next(a, b))
    }

    @Test fun aMessageAlreadySentNeverComesBack() {
        val w = BoxWriter("")
        val first = "first thing I said"
        w.next("", first)
        // He pressed Send; the box was emptied.
        assertNull(w.next("", first))
        assertEquals("then this", w.next("", "$first then this"))
    }

    @Test fun whatHeTypesDuringADictationStays() {
        val w = BoxWriter("")
        w.next("", "dictated words")
        assertEquals("dictated words typed by hand more", w.next("dictated words typed by hand", "dictated words more"))
    }

    @Test fun aNewUtteranceIsNotACorrection() {
        val long = "one two three four five six seven eight"
        assertTrue(Words.startedOver(long, "next"))
        assertFalse(Words.startedOver(long, "one two three four five six seven"))
        assertFalse("a corrected first word", Words.startedOver("hi there", "hello there"))
    }

    // ---- saved beside the audio ----

    private fun speech(seconds: Int): ByteArray {
        val b = ByteBuffer.allocate(seconds * DictationTape.BYTES_PER_SECOND).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until b.capacity() / 2) b.putShort(if (i % 2 == 0) 3000 else -3000)
        return b.array()
    }

    /** A tape as a killed app leaves it: its header is behind, and no notes. */
    private fun bareTape(id: String, seconds: Int): File {
        val f = File(dir, "$id.wav")
        f.writeBytes(DictationTape.header(0) + speech(seconds))
        return f
    }

    @Test fun theWordsAreSavedBesideTheAudioAsTheyArrive() {
        val f = DictationFolder(dir, QuietSaver(delayMs = 10))
        f.note("20261030-105600", 1000, 2000, "hello", "recording", "main")
        f.note("20261030-105600", 1000, 4000, "hello there", "recording", "main", flush = true)
        val again = DictationFolder(dir)
        assertEquals("hello there", again.get("20261030-105600")!!.text)
        assertEquals(4000, again.get("20261030-105600")!!.durationMs)
    }

    @Test fun theSavedWordsNeverShrink() {
        val f = DictationFolder(dir, QuietSaver(delayMs = 10))
        val long = (1..30).joinToString(" ") { "w$it" }
        f.note("a", 1, 1, long, "recording", "main")
        f.note("a", 1, 2, "w30", "done", "main", flush = true)
        assertEquals(long, DictationFolder(dir).get("a")!!.text)
    }

    @Test fun aTapeFromBeforeWordsWereSavedIsListed() {
        bareTape("20261030-105630", 150)
        val d = DictationFolder(dir).list().single()
        assertEquals("audio", d.state)
        assertEquals(150_000, d.durationMs)
        assertNotNull(d.audio)
        assertTrue("it dates from its name", d.startedAt > 0)
    }

    @Test fun aKilledDictationIsMarkedCutOffAndKeepsItsWords() {
        val f = DictationFolder(dir, QuietSaver(delayMs = 10))
        f.note("k", 1, 1, "words so far", "recording", "main", flush = true)
        val next = DictationFolder(dir)
        assertEquals(listOf("k"), next.closeInterrupted().map { it.id })
        assertEquals("interrupted", next.get("k")!!.state)
        assertEquals("words so far", next.get("k")!!.text)
        assertTrue("the computer gets it", next.get("k")!!.needsSync)
    }

    @Test fun transcribeAgainWritesDownALostTape() = runTest {
        bareTape("20261030-105630", 70)
        val f = DictationFolder(dir, QuietSaver(delayMs = 10))
        var calls = 0
        val text = f.transcribeAgain("20261030-105630", { pcm -> calls++; assertTrue(pcm.size <= 30 * DictationTape.BYTES_PER_SECOND); "part$calls" })
        assertTrue("70 s goes in pieces of at most 30 s", calls >= 3)
        assertTrue(text.startsWith("part1 part2 part3"))
        assertEquals(text, DictationFolder(dir).get("20261030-105630")!!.text)
        assertEquals("done", DictationFolder(dir).get("20261030-105630")!!.state)
    }

    @Test fun transcribeAgainThatHearsLessChangesNothing() = runTest {
        bareTape("t", 5)
        val f = DictationFolder(dir, QuietSaver(delayMs = 10))
        f.note("t", 1, 5000, "the words he saw on the screen", "done", "main", flush = true)
        assertEquals("the words he saw on the screen", f.transcribeAgain("t", { "" }))
        assertEquals("the words he saw on the screen", f.transcribeAgain("t", { "thanks" }))
    }

    @Test fun pruningDropsOldAudioButKeepsTheWords() {
        val f = DictationFolder(dir, QuietSaver(delayMs = 10))
        for (i in 10..15) { bareTape("old$i", 1); f.note("old$i", i.toLong(), 1000, "words $i", "done", "main") }
        bareTape("nowords", 1); File(dir, "nowords.wav").setLastModified(1)
        f.flush()
        // The explicit cleanup replaces the old silent prune: plan it, then apply only what was planned.
        val plan = com.past9.phoneaos.voice.RecordingCleanupPlan(listOf("old10", "old11", "old12", "old13", "old14"), emptyList(), 0)
        f.applyCleanup(plan)
        val after = DictationFolder(dir).list()
        assertTrue("all the words are still here", (10..15).all { i -> after.any { it.text == "words $i" } })
        assertEquals("the newest transcribed audio and the one with no words stay", 2, after.count { it.audio != null })
        assertNotNull(after.first { it.id == "nowords" }.audio)
    }

    @Test fun onlyWhatTheComputerLacksIsSent() = runTest {
        val root = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val f = Dictations.of(root)
        f.list().forEach { f.forget(it.id) }
        f.note("20261030-100000", 1, 1000, "first", "done", "main", flush = true)
        val sent = ArrayList<String>()
        Dictations.push(root) { sent.add(it.getString("id")); assertFalse("never the audio", it.has("audio")) }
        Dictations.push(root) { sent.add("again") }
        assertEquals(listOf("20261030-100000"), sent)
        f.note("20261030-100000", 1, 1000, "first and more", "done", "main", flush = true)
        Dictations.push(root) { sent.add("changed") }
        assertEquals(listOf("20261030-100000", "changed"), sent)
        f.forget("20261030-100000")
    }

    @Test fun aComputerThatCannotTakeItIsTriedAgainLater() = runTest {
        val root = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val f = Dictations.of(root)
        f.list().forEach { f.forget(it.id) }
        f.note("20261030-110000", 1, 1000, "kept", "done", "main", flush = true)
        Dictations.push(root) { throw java.io.IOException("not available") }
        assertTrue(f.get("20261030-110000")!!.needsSync)
        f.forget("20261030-110000")
    }

    // ---- names, deletion scopes, retention and bounded storage (Appendix H) ----

    private fun seeded(id: String, text: String = "words", seconds: Int = 1, state: String = "done"): DictationFolder {
        bareTape(id, seconds)
        val f = DictationFolder(dir, QuietSaver(delayMs = 10))
        f.note(id, id.filter { it.isDigit() }.toLongOrNull() ?: 1L, seconds * 1000L, text, state, "main", flush = true)
        return f
    }

    @Test fun renameSurvivesANewFolderAndChangesOnlyTheName() {
        val f = seeded("r1")
        val named = f.rename("r1", "Reunião de 15 min")
        assertEquals("Reunião de 15 min", named.name)
        val again = DictationFolder(dir).get("r1")!!
        assertEquals("Reunião de 15 min", again.name)
        assertEquals("r1", again.id)
        assertEquals("words", again.text)
        assertNotNull(again.audio)
        assertTrue(again.audio!!.isFile)
        // A later words update never drops the sidecar.
        f.note("r1", 1, 1000, "words and more", "done", "main", flush = true)
        assertEquals("Reunião de 15 min", DictationFolder(dir).get("r1")!!.name)
    }

    @Test fun invalidNamesAreRejectedAndNothingChanges() {
        val f = seeded("r2")
        val bad = listOf("", "   ", "a".repeat(81), "line\nbreak", "a/b", "a\\b")
        bad.forEach { name ->
            val failed = runCatching { f.rename("r2", name) }.isFailure
            assertTrue("rejected: ${name.take(12)}", failed)
        }
        assertEquals("", f.get("r2")!!.name)
        assertEquals("words", f.get("r2")!!.text)
        assertEquals("eighty is allowed", 80, f.rename("r2", "é".repeat(80)).name.codePointCount(0, 80))
    }

    @Test fun deletingAudioKeepsTheWordsTheNameAndTheRow() {
        val f = seeded("d1")
        f.rename("d1", "Keep the words")
        assertTrue(f.deleteAudio("d1"))
        val d = DictationFolder(dir).get("d1")!!
        assertNull(d.audio)
        assertEquals("words", d.text)
        assertEquals("Keep the words", d.name)
        assertTrue(File(dir, "d1.json").isFile)
        assertTrue(File(dir, "d1.name").isFile)
        assertTrue("deleting it twice is still a success", f.deleteAudio("d1"))
    }

    @Test fun forgettingRemovesEverything() {
        val f = seeded("d2")
        f.rename("d2", "Gone")
        assertTrue(f.forget("d2"))
        assertNull(DictationFolder(dir).get("d2"))
        assertFalse(File(dir, "d2.wav").exists())
        assertFalse(File(dir, "d2.json").exists())
        assertFalse(File(dir, "d2.name").exists())
    }

    @Test fun aDeletionThatFailsSaysSo() {
        val f = DictationFolder(dir)
        // A directory where the WAV should be cannot be deleted as a file: the caller must hear "no".
        File(dir, "stuck.wav").mkdirs()
        File(File(dir, "stuck.wav"), "child").writeText("x")
        assertFalse(f.deleteAudio("stuck"))
    }

    @Test fun legacyRowsHaveNoName() {
        seeded("old1")
        assertEquals("", DictationFolder(dir).get("old1")!!.name)
    }

    @Test fun onlyASilentWordlessCancellationIsDiscarded() {
        assertTrue(com.past9.phoneaos.voice.RecordingRetention.discardSilentCancellation("", false))
        assertFalse(com.past9.phoneaos.voice.RecordingRetention.discardSilentCancellation("", true))
        assertFalse(com.past9.phoneaos.voice.RecordingRetention.discardSilentCancellation("words", true))
        assertFalse(com.past9.phoneaos.voice.RecordingRetention.discardSilentCancellation("words", false))
    }

    @Test fun fiftyAudioFilesPlanTheOldestTranscribedAndNeverABlankOne() {
        for (i in 0 until 50) bareTape("a%02d".format(i), 1)
        val f = DictationFolder(dir, QuietSaver(delayMs = 10))
        for (i in 0 until 50) f.note("a%02d".format(i), 10_000L + i, 1000, if (i == 0) "" else "words $i", if (i == 0) "cancelled" else "done", "main")
        f.flush(30_000)
        val decision = f.preflight()
        val plan = (decision as com.past9.phoneaos.voice.RecordingStorageDecision.NeedsCleanup).plan
        assertFalse("the oldest blank audio is protected", "a00" in plan.audioIds)
        assertEquals(listOf("a01"), plan.audioIds)
    }

    @Test fun fiveHundredAndOneNotesPlanAWholeRecording() {
        val f = DictationFolder(dir, QuietSaver(delayMs = 10))
        for (i in 0..500) f.note("n%03d".format(i), 1_000L + i, 1000, "words $i", "done", "main")
        f.flush(30_000)
        val decision = f.preflight()
        val plan = (decision as com.past9.phoneaos.voice.RecordingStorageDecision.NeedsCleanup).plan
        assertTrue(plan.recordingIds.isNotEmpty())
        assertTrue("oldest first", plan.recordingIds.first() == "n000")
    }

    @Test fun theByteCeilingPlansEnoughOldTranscribedAudio() {
        val f = DictationFolder(dir, QuietSaver(delayMs = 10))
        bareTape("big", 1)
        java.io.RandomAccessFile(File(dir, "big.wav"), "rw").use { it.setLength(com.past9.phoneaos.voice.DictationFolder.MAX_AUDIO_BYTES + 1) }
        f.note("big", 1, 1000, "words", "done", "main", flush = true)
        val decision = f.preflight()
        val plan = (decision as com.past9.phoneaos.voice.RecordingStorageDecision.NeedsCleanup).plan
        assertEquals(listOf("big"), plan.audioIds)
    }

    @Test fun atACapItIsNotReadyAndASoleProtectedBlankBlocks() {
        val f = DictationFolder(dir, QuietSaver(delayMs = 10))
        for (i in 0 until 50) { bareTape("p%02d".format(i), 1); f.note("p%02d".format(i), 1_000L + i, 1000, "", "cancelled", "main") }
        f.flush(30_000)
        val blocked = f.preflight()
        assertEquals(com.past9.phoneaos.voice.RecordingStorageDecision.Blocked(com.past9.phoneaos.voice.RecordingStorageBlock.PROTECTED_AUDIO), blocked)
        assertTrue(f.usage().audioCount == 50)
    }

    @Test fun aCleanupThatCannotDeleteThrowsAndNeverClaimsReady() {
        val f = DictationFolder(dir)
        File(dir, "bad.wav").mkdirs()
        File(File(dir, "bad.wav"), "child").writeText("x")
        val plan = com.past9.phoneaos.voice.RecordingCleanupPlan(listOf("bad"), emptyList(), 0)
        val failed = runCatching { f.applyCleanup(plan) }
        assertTrue(failed.isFailure)
    }

    @Test fun theTapeStopsAtItsCeilingWithAValidPartialWav() {
        val f = File(dir, "capped.wav")
        var limits = 0
        val tape = DictationTape(f, maxDataBytes = 100) { limits++ }
        tape.append(ByteArray(150) { 7 })
        assertEquals("exactly the budget", 100L, tape.bytes)
        assertEquals(DictationTape.HEADER + 100, f.length())
        val head = f.readBytes()
        assertEquals("RIFF", String(head, 0, 4))
        assertEquals("WAVE", String(head, 8, 4))
        val sized = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 100, sized.getInt(4))
        assertEquals(100, sized.getInt(40))
        tape.append(ByteArray(10))
        assertEquals(100L, tape.bytes)
        assertEquals("the limit is told once", 1, limits)
        tape.close()
    }
}
