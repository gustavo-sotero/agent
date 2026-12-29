package com.past9.phoneaos.meetings

import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.net.Uri
import android.provider.OpenableColumns
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerException
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * Meeting audio capture/pick/upload. Recording files live only in app cache and are deleted in a finally block after
 * upload (success or failure). Consent is mandatory and checked before any network call; content is never logged.
 */
object MeetingNotesUpload {
    const val MAX_BYTES = MeetingTransfers.MAX_MEDIA_BYTES

    class Recording(val meetingId: String, val file: File) {
        private var recorder: MediaRecorder? = null
        private var started = false
        private var released = false

        /** Starts AAC in an MPEG-4 (m4a) container; requires RECORD_AUDIO permission granted by the UI. */
        @Suppress("DEPRECATION")
        fun start() {
            if (started) return
            val r = MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(64_000)
            r.setAudioSamplingRate(44_100)
            r.setOutputFile(file.absolutePath)
            try {
                r.prepare()
                r.start()
                recorder = r
                started = true
            } catch (t: Throwable) {
                runCatching { r.release() }
                file.delete()
                throw t
            }
        }

        /** Stops recording and returns the finished temp file, or null if nothing was recorded. */
        fun stop(): File? {
            val r = recorder
            recorder = null
            if (r != null) {
                try {
                    if (started) r.stop()
                } catch (t: Throwable) {
                    runCatching { r.release() }
                    file.delete()
                    throw t
                } finally {
                    runCatching { r.release() }
                    released = true
                }
            }
            started = false
            val ok = file.isFile && file.length() > 0L
            if (!ok) file.delete()
            return file.takeIf { ok }
        }

        /** Aborts capture and always removes the private temp file. */
        fun cancel() {
            val r = recorder
            recorder = null
            if (r != null) {
                if (started) runCatching { r.stop() }
                runCatching { r.release() }
                released = true
            }
            started = false
            file.delete()
        }

        fun cleanup() {
            if (!released) {
                val r = recorder
                recorder = null
                if (r != null) {
                    if (started) runCatching { r.stop() }
                    runCatching { r.release() }
                    released = true
                }
                started = false
            }
            file.delete()
        }
    }

    /** A fresh private temp file in cacheDir for one meeting recording; never exposed by a public path. */
    fun recordingFile(context: Context, meetingId: String): File {
        val dir = File(context.applicationContext.cacheDir, "meeting-recordings").apply { mkdirs() }
        val safe = meetingId.replace(Regex("[^A-Za-z0-9_-]+"), "_").take(32).ifBlank { "meeting" }
        return File(dir, "meeting-$safe-${UUID.randomUUID().toString().take(8)}.m4a")
    }

    fun startRecording(context: Context, meetingId: String): Recording {
        val rec = Recording(meetingId, recordingFile(context, meetingId))
        rec.start()
        return rec
    }

    /** Public helper alias matching the contract name `record`: starts AAC m4a capture to a private cache file. */
    fun record(context: Context, meetingId: String): Recording = startRecording(context, meetingId)

    /** Intent for the system OpenDocument audio picker. */
    fun pickAudioIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "audio/*"
    }

    data class PickedAudio(val file: File, val name: String, val mime: String, val temporary: Boolean)

    /** Copies a chosen audio URI into cacheDir (bounded 500 MiB) and deletes the temp copy if validation fails. */
    fun pickAudio(context: Context, uri: Uri): Result<PickedAudio> =
        MeetingTransfers.copyUri(context, uri, MAX_BYTES).map { picked ->
            PickedAudio(picked.file, picked.name, picked.mime, temporary = true)
        }

    /** Contract alias for [pickAudio]. */
    fun pick(context: Context, uri: Uri): Result<PickedAudio> = pickAudio(context, uri)

    fun deleteQuietly(file: File?) {
        if (file != null) runCatching { file.delete() }
    }

    /**
     * Uploads an audio recording/pick with explicit consent. Refuses missing consent without touching the network.
     * The temp file is removed in finally when [temporary] is true.
     */
    suspend fun upload(
        client: ServerClient,
        base: String,
        token: String,
        meetingId: String,
        file: File,
        name: String = file.name,
        mime: String = MeetingTransfers.mimeFor(file.name),
        consent: Boolean,
        consentAtMs: Long = System.currentTimeMillis(),
        idempotencyKey: String? = null,
        temporary: Boolean = true,
    ): JSONObject {
        if (!consent) throw ServerException("consent_required", "Explicit consent is required before uploading meeting audio.")
        try {
            val error = MeetingTransfers.validateFile(file, MAX_BYTES)
            if (error != null) throw ServerException(error.substringBefore(':'), error.substringAfter(':').trim())
            val resolved = MeetingTransfers.mimeFor(name, mime)
            val fields = MeetingTransfers.multipartFields(Instant.ofEpochMilli(consentAtMs).toString(), resolved, name, consent)
            return client.uploadMultipart(
                base, token, "/meetings/${java.net.URLEncoder.encode(meetingId, "UTF-8")}/notes",
                ServerClient.UploadPart(fileName = name, mime = resolved, contentLength = file.length(), open = { file.inputStream() }),
                fields,
                idempotencyKey ?: ("meeting-" + meetingId + "-" + name.hashCode().toString()),
            )
        } finally {
            if (temporary) deleteQuietly(file)
        }
    }

    /** Uploads a picked/recorded source through [MeetingAudioSource] without ever encoding audio as base64. */
    suspend fun uploadSource(
        context: Context,
        client: ServerClient,
        base: String,
        token: String,
        meetingId: String,
        source: MeetingAudioSourceValue,
        consent: Boolean,
        idempotencyKey: String? = null,
    ): JSONObject {
        if (!consent) throw ServerException("consent_required", "Explicit consent is required before uploading meeting audio.")
        val path = source.path
        if (!path.isNullOrBlank()) {
            val f = File(path)
            return upload(client, base, token, meetingId, f, source.name.ifBlank { f.name }, source.mime, consent,
                idempotencyKey = idempotencyKey, temporary = false)
        }
        val uri = Uri.parse(source.uri ?: throw ServerException("invalid_input", "No audio selected."))
        val picked = pickAudio(context, uri).getOrThrow()
        return upload(client, base, token, meetingId, picked.file, picked.name, picked.mime, consent,
            idempotencyKey = idempotencyKey, temporary = true)
    }

    data class MeetingAudioSourceValue(val uri: String? = null, val path: String? = null, val name: String = "", val mime: String = "")
}
