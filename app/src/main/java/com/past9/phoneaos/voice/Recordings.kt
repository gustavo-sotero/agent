package com.past9.phoneaos.voice

import android.content.Context
import com.past9.phoneaos.data.QuietSaver
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** One saved dictation: the words beside the audio. The words outlive the audio. */
data class SavedDictation(
    val id: String,
    val startedAt: Long,
    val durationMs: Long,
    val text: String,
    /** recording, done, kept (some words missing), cancelled, interrupted (the app ended while it recorded), audio (a tape from before words were saved). */
    val state: String,
    val chat: String,
    val audio: File?,
    /** How many characters of it the computer has. */
    val syncedChars: Int = -1,
    val syncedState: String = "",
    /** A name the person gave it. Runtime-only: kept in `<id>.name`, never in the database or the sync payload. */
    val name: String = "",
) {
    val needsSync: Boolean get() = state != "recording" && text.isNotBlank() && (syncedChars != text.length || syncedState != state)
}

/** What the saved recordings take on this phone: how many, and how many bytes of audio. */
data class RecordingUsage(val audioCount: Int, val noteCount: Int, val audioBytes: Long)

/** The exact, minimal set of files a cleanup would remove. Built before anything is deleted and shown for confirmation. */
data class RecordingCleanupPlan(val audioIds: List<String>, val recordingIds: List<String>, val reclaimableBytes: Long) {
    val empty: Boolean get() = audioIds.isEmpty() && recordingIds.isEmpty()
    val audioOnlyCount: Int get() = audioIds.size
    val recordingCount: Int get() = recordingIds.size
}

sealed interface RecordingStorageDecision {
    data object Ready : RecordingStorageDecision
    data class NeedsCleanup(val plan: RecordingCleanupPlan) : RecordingStorageDecision
    data class Blocked(val reason: RecordingStorageBlock) : RecordingStorageDecision
}

enum class RecordingStorageBlock { AUDIO_COUNT, NOTE_COUNT, AUDIO_BYTES, PROTECTED_AUDIO }

/** Whether a cancelled take may be thrown away at once: only when it has neither words nor speech. */
object RecordingRetention {
    fun discardSilentCancellation(text: String, hasSpeech: Boolean): Boolean = text.isBlank() && !hasSpeech
}

/**
 * The folder of tapes (voice/DictationTape): `<stamp>.wav` and, beside each, `<stamp>.json` with its words, updated as
 * they arrive. A tape with no JSON (recorded before 0.15.23) is listed too, so its words can still be had.
 */
class DictationFolder(val dir: File, private val saver: QuietSaver = QuietSaver(), private val now: () -> Long = System::currentTimeMillis) {
    private fun noteOf(id: String) = File(dir, "$id.json")
    private fun wavOf(id: String) = File(dir, "$id.wav")
    private fun nameOf(id: String) = File(dir, "$id.name")

    private fun read(id: String): JSONObject? = runCatching { JSONObject(noteOf(id).readText()) }.getOrNull()
    private fun readName(id: String): String {
        val raw = runCatching { nameOf(id).readText() }.getOrDefault("").trim()
        return if (raw.codePointCount(0, raw.length) <= MAX_NAME_CODE_POINTS) raw
        else raw.substring(0, raw.offsetByCodePoints(0, MAX_NAME_CODE_POINTS))
    }

    private fun toJson(d: SavedDictation) = JSONObject().put("id", d.id).put("startedAt", d.startedAt).put("durationMs", d.durationMs)
        .put("text", d.text).put("state", d.state).put("chat", d.chat).put("syncedChars", d.syncedChars).put("syncedState", d.syncedState)

    /** The words so far. Soon on disk, and at once when [now] is set. A later call never leaves less than an earlier one. */
    fun note(id: String, startedAt: Long, durationMs: Long, text: String, state: String, chat: String, flush: Boolean = false, final: Boolean = false) {
        val old = get(id)
        val keep = if (!final && old != null && Words.less(old.text, text)) old.text else text
        val d = SavedDictation(id, startedAt, maxOf(durationMs, old?.durationMs ?: 0), keep, state, chat, null, old?.syncedChars ?: -1, old?.syncedState.orEmpty())
        pendingNotes[id] = d
        saver.save(noteOf(id), toJson(d).toString())
        if (flush) saver.flush()
    }

    /** Newer than the file, while a save is still waiting. */
    private val pendingNotes = java.util.concurrent.ConcurrentHashMap<String, SavedDictation>()

    /** The computer has this much of it. */
    fun synced(d: SavedDictation) {
        val cur = get(d.id) ?: d
        val n = cur.copy(syncedChars = d.text.length, syncedState = d.state)
        pendingNotes[d.id] = n
        saver.save(noteOf(d.id), toJson(n).toString())
    }

    fun flush(waitMs: Long = 250) = saver.flush(waitMs)

    /** Length of a tape, from the file itself: its header can be up to a second behind after a kill. */
    private fun audioMs(f: File) = DictationTape.ms((f.length() - DictationTape.HEADER).coerceAtLeast(0))

    private fun stampTime(id: String, f: File?): Long = runCatching {
        java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).parse(id)?.time
    }.getOrNull() ?: f?.lastModified() ?: 0L

    fun get(id: String): SavedDictation? {
        val name = readName(id)
        pendingNotes[id]?.let { return it.copy(audio = wavOf(id).takeIf { f -> f.isFile }, name = name) }
        val w = wavOf(id).takeIf { it.isFile }
        val o = read(id)
        if (o == null) return w?.let { SavedDictation(id, stampTime(id, it), audioMs(it), "", "audio", "", it, name = name) }
        return SavedDictation(id, o.optLong("startedAt").takeIf { it > 0 } ?: stampTime(id, w), maxOf(o.optLong("durationMs"), w?.let(::audioMs) ?: 0),
            o.optString("text"), o.optString("state"), o.optString("chat"), w, o.optInt("syncedChars", -1), o.optString("syncedState"), name)
    }

    /** A new display name for a saved recording. The audio, words, identity and sync state never change. */
    fun rename(id: String, name: String): SavedDictation {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "A name cannot be blank." }
        require(clean.codePointCount(0, clean.length) <= MAX_NAME_CODE_POINTS) { "A name has at most $MAX_NAME_CODE_POINTS characters." }
        require(clean.none { it == '/' || it == '\\' || Character.isISOControl(it) }) { "A name cannot contain slashes or control characters." }
        val d = get(id) ?: throw java.io.IOException("That recording is gone.")
        val tmp = File(dir, "$id.name.tmp")
        runCatching {
            tmp.writeText(clean)
            runCatching { java.nio.file.Files.move(tmp.toPath(), nameOf(id).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
                .onFailure { nameOf(id).delete(); if (!tmp.renameTo(nameOf(id))) tmp.copyTo(nameOf(id), overwrite = true); tmp.delete() }
        }.onFailure { tmp.delete(); throw it }
        pendingNotes[id] = d.copy(name = clean)
        return d.copy(name = clean)
    }

    /** The undo of a rename that began with no name: the display falls back to its date. */
    fun clearName(id: String): Boolean {
        pendingNotes[id] = (pendingNotes[id] ?: get(id))?.copy(name = "") ?: return true
        val f = nameOf(id)
        return !f.exists() || f.delete() || !f.exists()
    }

    /** Delete only the audio: the words, the name and the row stay. */
    fun deleteAudio(id: String): Boolean {
        val f = wavOf(id)
        if (!f.exists()) return true
        return f.delete() || !f.exists()
    }

    /** Delete the whole recording: audio, words and name. */
    fun forget(id: String): Boolean {
        pendingNotes.remove(id)
        val files = listOf(wavOf(id), noteOf(id), nameOf(id))
        files.forEach { f -> if (f.exists() && !f.delete()) return false }
        return files.none { it.exists() }
    }

    /** What is used now, read from disk: audio files, note records and audio bytes. */
    fun usage(): RecordingUsage {
        val all = list()
        val notes = (dir.listFiles().orEmpty()).count { it.isFile && it.name.endsWith(".json") }
        return RecordingUsage(all.count { it.audio != null }, notes, all.sumOf { it.audio?.length() ?: 0L })
    }

    /**
     * Whether another dictation may start, and if not, the smallest oldest-first cleanup that would make room.
     * Blank audio that still has no words is protected: it is never in the plan, so a library of only blank audio
     * is blocked rather than silently emptied.
     */
    fun preflight(extraAudio: Int = 1, extraNotes: Int = 1): RecordingStorageDecision {
        val all = list().sortedBy { it.startedAt }
        val used = usage()
        val overAudio = used.audioCount + extraAudio > KEEP_AUDIO
        val overNotes = used.noteCount + extraNotes > KEEP_NOTES
        val overBytes = used.audioBytes > MAX_AUDIO_BYTES
        if (!overAudio && !overNotes && !overBytes) return RecordingStorageDecision.Ready

        val audioIds = ArrayList<String>()
        val recordingIds = ArrayList<String>()
        var audio = used.audioCount
        var notes = used.noteCount
        var bytes = used.audioBytes
        fun fits() = audio + extraAudio <= KEEP_AUDIO && notes + extraNotes <= KEEP_NOTES && bytes <= MAX_AUDIO_BYTES

        // Whole recordings first only when note slots are short; otherwise audio alone is the lighter loss.
        for (d in all) {
            if (fits()) break
            if (d.text.isBlank()) continue // protected blank audio never takes part in cleanup
            val hasAudio = d.audio != null
            val needsNote = notes + extraNotes > KEEP_NOTES
            if (needsNote || !hasAudio) {
                recordingIds += d.id
                notes--
                if (hasAudio) { audio--; bytes -= d.audio?.length() ?: 0L }
            } else if (audio + extraAudio > KEEP_AUDIO || bytes > MAX_AUDIO_BYTES) {
                audioIds += d.id
                audio--
                bytes -= d.audio?.length() ?: 0L
            }
        }
        if (!fits()) {
            val reason = when {
                used.audioCount + extraAudio > KEEP_AUDIO || used.audioBytes > MAX_AUDIO_BYTES -> RecordingStorageBlock.PROTECTED_AUDIO
                else -> RecordingStorageBlock.NOTE_COUNT
            }
            return RecordingStorageDecision.Blocked(reason)
        }
        val reclaim = all.filter { it.id in audioIds || it.id in recordingIds }.sumOf { it.audio?.length() ?: 0L } +
            all.filter { it.id in recordingIds }.count { noteOf(it.id).isFile } * 1024L
        return RecordingStorageDecision.NeedsCleanup(RecordingCleanupPlan(audioIds, recordingIds, reclaim))
    }

    /** Runs a confirmed [plan]. A file that cannot be deleted throws: cleanup is never reported as complete on a lie. */
    fun applyCleanup(plan: RecordingCleanupPlan): RecordingUsage {
        val failed = ArrayList<String>()
        for (id in plan.audioIds) if (!deleteAudio(id)) failed += id
        for (id in plan.recordingIds) if (!forget(id)) failed += id
        if (failed.isNotEmpty()) throw java.io.IOException("Couldn't delete ${failed.size} recording file(s).")
        return usage()
    }

    /** Newest first. */
    fun list(): List<SavedDictation> {
        val ids = (dir.listFiles().orEmpty()).filter { it.name.endsWith(".wav") || it.name.endsWith(".json") }.map { it.name.substringBeforeLast('.') }.toSet()
        return ids.mapNotNull { get(it) }.sortedByDescending { it.startedAt }
    }

    /** After a restart: a dictation still marked as recording was cut off. Returns them. */
    fun closeInterrupted(activeId: String? = null): List<SavedDictation> =
        list().filter { it.state == "recording" && it.id != activeId }.map { d ->
            val n = d.copy(state = "interrupted")
            pendingNotes[d.id] = n
            saver.save(noteOf(d.id), toJson(n).toString())
            n
        }

    /**
     * Write a saved tape down again, piece by piece. Keeps the longer text: a fresh attempt that hears less changes nothing.
     * Returns the words it now holds. Throws when the transcriber can't be reached.
     */
    suspend fun transcribeAgain(id: String, transcribe: suspend (ByteArray) -> String, progress: (Int, Int) -> Unit = { _, _ -> }): String {
        val d = get(id) ?: throw java.io.IOException("That recording is gone.")
        val f = d.audio ?: throw java.io.IOException("The audio of this one is gone. Only its words are kept.")
        val parts = RandomAccessFile(f, "r").use { raf ->
            val bytes = (raf.length() - DictationTape.HEADER).coerceAtLeast(0) and 1L.inv()
            val levels = levelsOf(raf, bytes)
            val pieces = Quiet.split(levels, 0, bytes)
            val out = ArrayList<String>()
            pieces.forEachIndexed { i, p ->
                progress(i, pieces.size)
                if (Quiet.hasSpeech(levels, p.first, p.last + 1)) {
                    val pcm = ByteArray((p.last + 1 - p.first).toInt())
                    raf.seek(DictationTape.HEADER + p.first); raf.readFully(pcm)
                    var heard: String? = null
                    var last: Exception? = null
                    for (attempt in 0 until 3) {
                        try { heard = transcribe(pcm).trim(); break }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) { last = e }
                    }
                    out.add(heard ?: throw (last ?: java.io.IOException("Couldn't write that down.")))
                    // Nothing saved yet: the words show as they come, and a drop half way keeps them.
                    if (d.text.isBlank()) note(id, d.startedAt, d.durationMs, out.filter { it.isNotBlank() }.joinToString(" "), d.state, d.chat)
                }
            }
            progress(pieces.size, pieces.size)
            out
        }
        val text = parts.filter { it.isNotBlank() }.joinToString(" ")
        val keep = if (text.isBlank() || text.length < d.text.length) d.text else text
        note(id, d.startedAt, d.durationMs, keep, if (d.state == "audio" || d.state == "interrupted" || d.state == "kept") "done" else d.state, d.chat, flush = true)
        return keep
    }

    private fun levelsOf(raf: RandomAccessFile, bytes: Long): FloatArray {
        val n = (bytes / DictationTape.BLOCK).toInt()
        val out = FloatArray(n)
        val buf = ByteArray(DictationTape.BLOCK)
        raf.seek(DictationTape.HEADER)
        for (i in 0 until n) {
            raf.readFully(buf)
            var sum = 0.0
            var j = 0
            while (j + 1 < buf.size) { val s = ((buf[j + 1].toInt() shl 8) or (buf[j].toInt() and 0xff)).toShort().toInt(); sum += s.toDouble() * s; j += 2 }
            out[i] = Math.sqrt(sum / (buf.size / 2)).toFloat() / 32768f
        }
        return out
    }

    companion object {
        const val KEEP_AUDIO = 50
        const val KEEP_NOTES = 500
        const val MAX_AUDIO_BYTES = 600L * 1024 * 1024
        const val MAX_NAME_CODE_POINTS = 80
        const val WARN_AUDIO = 40
        const val WARN_NOTES = 400
        const val WARN_AUDIO_BYTES = 480L * 1024 * 1024
    }
}

/** The phone's own folder. */
object Dictations {
    @Volatile private var folder: DictationFolder? = null
    fun of(context: Context): DictationFolder = folder ?: synchronized(this) {
        folder ?: DictationFolder(File(context.applicationContext.filesDir, "dictation").apply { mkdirs() }).also { folder = it }
    }

    /** What the computer has of it: words and when, never the audio. Small, so it is fine on mobile data. */
    fun payload(d: SavedDictation): JSONObject = JSONObject().put("id", d.id).put("startedAt", d.startedAt).put("durationMs", d.durationMs)
        .put("text", d.text.take(200_000)).put("state", d.state).put("chat", d.chat)

    /** Everything the computer does not have yet, oldest first. An older computer without the method: stops, tried again next link. */
    suspend fun push(context: Context, call: suspend (JSONObject) -> Unit) {
        val f = of(context)
        for (d in f.list().filter { it.needsSync }.sortedBy { it.startedAt }.takeLast(50)) {
            try { call(payload(d)); f.synced(d) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { return }
        }
    }
}
