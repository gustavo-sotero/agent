package com.past9.phoneaos.meetings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.past9.phoneaos.runtime.RuntimePacks
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerException
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Shared meeting upload helpers (A7.3). Notes and audio are sent as multipart/form-data with explicit consent and
 * the consent timestamp; content is never logged. The server accepts either a file part or text fields.
 */
object MeetingTransfers {
    const val MAX_MEDIA_BYTES = 500L * 1024 * 1024
    const val MAX_LOCAL_AUDIO_BYTES = 16L * 1024 * 1024
    const val MAX_LOCAL_AUDIO_MS = 60_000L
    const val CODE_LOCAL_UNAVAILABLE = "local_transcription_unavailable"
    const val CODE_LOCAL_TOO_LONG = "local_transcription_too_long"
    const val CODE_LOCAL_FAILED = "local_transcription_failed"

    data class PickedAudio(val file: File, val name: String, val mime: String, val size: Long)

    fun mimeFor(name: String, fallback: String? = null): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        val known = when (ext) {
            "opus", "ogg", "oga" -> "audio/ogg"
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "aac" -> "audio/aac"
            "amr" -> "audio/amr"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "webm" -> "audio/webm"
            "txt" -> "text/plain"
            "md", "markdown" -> "text/markdown"
            "json" -> "application/json"
            else -> ""
        }
        return known.ifBlank { fallback?.takeIf { it.isNotBlank() && it != "*/*" && it != "application/octet-stream" } ?: "application/octet-stream" }
    }

    /** Null when the file is usable; otherwise an explicit machine-readable code. */
    fun validateFile(file: File, maxBytes: Long = MAX_MEDIA_BYTES): String? = when {
        !file.isFile -> "invalid_input: file does not exist"
        file.length() <= 0L -> "invalid_input: file is empty"
        file.length() > maxBytes -> "too_large: file exceeds the ${maxBytes / (1024 * 1024)} MiB meeting media limit"
        else -> null
    }

    fun multipartFields(consentAtIso: String, mime: String, name: String, consent: Boolean): Map<String, String> {
        if (!consent) throw ServerException("consent_required", "Explicit consent is required before uploading meeting notes or audio.")
        return mapOf(
            "consent" to "true",
            "consent_at" to consentAtIso,
            "mime" to mime,
            "name" to name,
            "kind" to if (mime.startsWith("audio/") || mime.startsWith("video/")) "audio" else "notes",
        )
    }

    /** Stable per-content idempotency key so retries of the same upload do not create duplicates. */
    fun idempotencyKey(meetingId: String, material: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest((meetingId + "\n" + material).toByteArray(Charsets.UTF_8))
        return "meeting-" + digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    /** Copies one picked content:// or file:// uri into app cache, enforcing the 500 MiB server limit. */
    fun copyUri(context: Context, uri: Uri, maxBytes: Long = MAX_MEDIA_BYTES): Result<PickedAudio> {
        val resolver = context.contentResolver
        var name = runCatching { uri.lastPathSegment }.getOrNull()?.substringAfterLast('/')?.take(120).orEmpty().ifBlank { "audio.bin" }
        var mime = runCatching { resolver.getType(uri) }.getOrNull().orEmpty()
        var sizeHint = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0) c.getString(ni)?.takeIf { it.isNotBlank() }?.let { name = it.take(120) }
                    if (si >= 0) sizeHint = c.getLong(si)
                }
            }
        }
        if (sizeHint > maxBytes) return Result.failure(IllegalArgumentException("too_large: file exceeds the ${maxBytes / (1024 * 1024)} MiB meeting media limit"))
        val dir = File(context.cacheDir, "meeting-outbox").apply { mkdirs() }
        val safe = name.replace(Regex("[^A-Za-z0-9._-]+"), "_").ifBlank { "audio.bin" }
        val dest = File(dir, java.util.UUID.randomUUID().toString().take(8) + "-" + safe)
        return runCatching {
            val input = resolver.openInputStream(uri) ?: error("invalid_input: could not open the picked audio")
            input.use { inp -> dest.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) error("too_large: file exceeds the ${maxBytes / (1024 * 1024)} MiB meeting media limit")
                    out.write(buf, 0, n)
                }
            } }
            val resolvedMime = mimeFor(name, mime.takeIf { it.isNotBlank() && it != "*/*" && it != "application/octet-stream" })
            PickedAudio(dest, name, resolvedMime, dest.length())
        }.onFailure { dest.delete() }
    }

    /** Uploads text notes as a multipart text/plain file part so the server treats it as consented notes. */
    fun uploadTextNotes(
        client: ServerClient, base: String, token: String, meetingId: String, text: String,
        consentAtIso: String, consent: Boolean, tempDir: File? = null, idempotencyKey: String? = null,
    ): JSONObject {
        val fields = multipartFields(consentAtIso, "text/plain", "notes.txt", consent)
        val dir = (tempDir ?: File(System.getProperty("java.io.tmpdir") ?: ".", "meeting-notes")).apply { mkdirs() }
        val file = File(dir, "notes-${System.nanoTime()}.txt")
        try {
            file.writeText(text, Charsets.UTF_8)
            return client.uploadMultipart(
                base, token, "/meetings/${java.net.URLEncoder.encode(meetingId, "UTF-8")}/notes",
                file, "text/plain", fields,
                idempotencyKey ?: idempotencyKey(meetingId, "notes:" + text),
            )
        } finally {
            file.delete()
        }
    }

    /** Uploads one picked/copied audio or notes file as multipart with consent + consent_at. */
    fun uploadFile(
        client: ServerClient, base: String, token: String, meetingId: String, file: File, mime: String,
        consentAtIso: String, consent: Boolean, idempotencyKey: String? = null,
    ): JSONObject {
        val resolved = mimeFor(file.name, mime)
        val fields = multipartFields(consentAtIso, resolved, file.name, consent)
        return client.uploadMultipart(
            base, token, "/meetings/${java.net.URLEncoder.encode(meetingId, "UTF-8")}/notes",
            file, resolved, fields,
            idempotencyKey ?: idempotencyKey(meetingId, "file:${file.name}:${file.length()}"),
        )
    }

    fun isoNow(now: Long = System.currentTimeMillis()): String = Instant.ofEpochMilli(now).toString()
}

/** On-device transcription seam: no network, no Gemini key and no linked computer required. */
interface LocalSpeechEngine {
    /** Must throw [LocalTranscriptionUnavailable] when no engine/model is installed; empty output is a failure. */
    suspend fun transcribe(file: File): String
}

class LocalTranscriptionUnavailable(message: String = "local_transcription_unavailable") : IllegalStateException(message)

/**
 * Looks for an on-device whisper binary/model already unpacked under the app's runtime folder. The APK ships no
 * speech model today, so this honestly reports [MeetingTransfers.CODE_LOCAL_UNAVAILABLE] instead of inventing text.
 */
class RuntimeWhisperEngine(private val context: Context) : LocalSpeechEngine {
    override suspend fun transcribe(file: File): String {
        val bin = listOf("whisper", "whisper-cli").map { RuntimePacks.bin(context, it) }.firstOrNull { it.isFile && it.canExecute() }
            ?: throw LocalTranscriptionUnavailable()
        val model = File(context.filesDir, "whisper").listFiles()?.firstOrNull { it.isFile && it.name.startsWith("ggml") && it.name.endsWith(".bin") }
            ?: throw LocalTranscriptionUnavailable()
        val outDir = java.nio.file.Files.createTempDirectory("meeting-whisper").toFile()
        try {
            val base = File(outDir, "take")
            val process = ProcessBuilder(bin.path, "-m", model.path, "-f", file.path, "-otxt", "-of", base.path, "-nt")
                .redirectErrorStream(true).redirectOutput(File(outDir, "whisper.log")).start()
            try {
                if (!process.waitFor(90, TimeUnit.SECONDS)) { process.destroyForcibly(); throw LocalTranscriptionUnavailable() }
            } finally { runCatching { process.inputStream.close() } }
            if (process.exitValue() != 0) throw LocalTranscriptionUnavailable()
            val text = File(outDir, "take.txt").takeIf { it.isFile }?.readText()?.trim().orEmpty()
            if (text.isEmpty()) throw LocalTranscriptionUnavailable()
            return text
        } finally {
            runCatching { outDir.deleteRecursively() }
        }
    }

    companion object {
        fun available(context: Context): Boolean =
            listOf("whisper", "whisper-cli").any { RuntimePacks.bin(context, it).let { f -> f.isFile && f.canExecute() } } &&
                File(context.filesDir, "whisper").listFiles()?.any { it.isFile && it.name.startsWith("ggml") && it.name.endsWith(".bin") } == true
    }
}

sealed interface LocalTranscribeOutcome {
    data class Ok(val text: String) : LocalTranscribeOutcome
    data class Failed(val code: String) : LocalTranscribeOutcome
}

/** Short, consent-gated local transcription fallback used by the screen and the tool. */
object MeetingLocalTranscribe {
    suspend fun transcribe(
        file: File,
        consent: Boolean,
        engine: LocalSpeechEngine?,
        durationMs: Long = -1L,
        maxBytes: Long = MeetingTransfers.MAX_LOCAL_AUDIO_BYTES,
        maxMs: Long = MeetingTransfers.MAX_LOCAL_AUDIO_MS,
    ): LocalTranscribeOutcome {
        if (!consent) return LocalTranscribeOutcome.Failed("consent_required")
        MeetingTransfers.validateFile(file)?.let { return LocalTranscribeOutcome.Failed(it.substringBefore(':')) }
        if (file.length() > maxBytes) return LocalTranscribeOutcome.Failed(MeetingTransfers.CODE_LOCAL_TOO_LONG)
        if (durationMs > maxMs) return LocalTranscribeOutcome.Failed(MeetingTransfers.CODE_LOCAL_TOO_LONG)
        val e = engine ?: return LocalTranscribeOutcome.Failed(MeetingTransfers.CODE_LOCAL_UNAVAILABLE)
        return try {
            val text = e.transcribe(file).trim()
            if (text.isEmpty()) LocalTranscribeOutcome.Failed(MeetingTransfers.CODE_LOCAL_FAILED)
            else LocalTranscribeOutcome.Ok(text)
        } catch (e: LocalTranscriptionUnavailable) {
            LocalTranscribeOutcome.Failed(MeetingTransfers.CODE_LOCAL_UNAVAILABLE)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            LocalTranscribeOutcome.Failed(MeetingTransfers.CODE_LOCAL_FAILED)
        }
    }

    fun durationMs(file: File): Long = runCatching {
        val r = android.media.MediaMetadataRetriever()
        try { r.setDataSource(file.path); r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: -1L } finally { r.release() }
    }.getOrDefault(-1L)
}
