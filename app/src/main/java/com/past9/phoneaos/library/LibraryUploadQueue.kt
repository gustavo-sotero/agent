package com.past9.phoneaos.library

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.ServerRoute
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * Persistent offline upload queue for the personal library (file/photo/audio uploads). Entries hold only the local
 * path, non-secret metadata and a stable idempotency key; retries reuse that key so the server never duplicates an
 * item. Bounded: 50 entries, 100 MiB per file, 1 GiB total, 5 attempts with exponential backoff.
 */
class LibraryUploadQueue(private val settings: SettingsStore, private val clock: () -> Long = { System.currentTimeMillis() }) {
    data class Entry(
        val id: String, val path: String, val name: String, val mime: String, val title: String,
        val origin: String, val sensitive: Boolean, val idempotencyKey: String,
        val attempts: Int, val nextAttemptAt: Long, val createdAt: Long, val lastError: String = "",
    ) {
        val failed: Boolean get() = attempts >= MAX_ATTEMPTS
        fun json(): JSONObject = JSONObject().put("id", id).put("path", path).put("name", name).put("mime", mime)
            .put("title", title).put("origin", origin).put("sensitive", sensitive).put("idempotencyKey", idempotencyKey)
            .put("attempts", attempts).put("nextAttemptAt", nextAttemptAt).put("createdAt", createdAt).put("lastError", lastError)
    }

    data class Summary(val attempted: Int = 0, val uploaded: Int = 0, val failed: Int = 0, val remaining: Int = 0, val retryable: Int = 0)

    fun list(): List<Entry> = synchronized(LOCK) { entries(read()) }

    fun enqueue(file: File, title: String = file.name, origin: String = "upload", mime: String = guessMime(file), sensitive: Boolean = false): Result<Entry> {
        if (!file.isFile) return Result.failure(IllegalArgumentException("invalid_input: file does not exist"))
        val size = file.length()
        if (size <= 0L) return Result.failure(IllegalArgumentException("invalid_input: file is empty"))
        if (size > MAX_FILE_BYTES) return Result.failure(IllegalArgumentException("too_large: file exceeds the 100 MiB upload queue limit"))
        val safeTitle = title.trim().take(120).ifBlank { file.name.take(120) }
        val safeOrigin = origin.trim().lowercase().takeIf { it in ORIGINS } ?: "upload"
        val key = "lib-" + sha256(file).take(32)
        return synchronized(LOCK) {
            val raw = read()
            val existing = entries(raw).firstOrNull { it.idempotencyKey == key }
            if (existing != null && File(existing.path).isFile) return Result.success(existing)
            if (raw.length() >= MAX_ENTRIES) return Result.failure(IllegalStateException("queue_full: remove pending uploads first"))
            val total = entries(raw).sumOf { e -> File(e.path).length().coerceAtLeast(0L) }
            if (total + size > MAX_TOTAL_BYTES) return Result.failure(IllegalStateException("queue_full: upload queue exceeds 1 GiB"))
            val entry = Entry(
                id = "up-" + java.util.UUID.randomUUID().toString().take(10), path = file.absolutePath, name = file.name,
                mime = mime.ifBlank { guessMime(file) }, title = safeTitle, origin = safeOrigin, sensitive = sensitive,
                idempotencyKey = key, attempts = 0, nextAttemptAt = clock(), createdAt = clock(),
            )
            raw.put(entry.json())
            write(raw)
            Result.success(entry)
        }
    }

    fun remove(id: String): Boolean = synchronized(LOCK) {
        val raw = read()
        val keep = JSONArray(); var removed = false
        for (i in 0 until raw.length()) {
            val o = raw.optJSONObject(i) ?: continue
            if (o.optString("id") == id) removed = true else keep.put(o)
        }
        if (removed) write(keep)
        removed
    }

    /** Drops failed entries after max attempts, or all entries when [includeActive] is true (clear state). */
    fun clearFailed(includeActive: Boolean = false): Int = synchronized(LOCK) {
        val raw = read()
        val keep = JSONArray(); var removed = 0
        for (i in 0 until raw.length()) {
            val e = parse(raw.optJSONObject(i) ?: continue)
            if (includeActive || e.failed) removed++ else keep.put(e.json())
        }
        if (removed > 0) write(keep)
        removed
    }

    /**
     * Uploads due entries in order. Each failure raises attempts and sets exponential backoff; a retry keeps the same
     * idempotency key. Successful entries are removed only after the server accepted them.
     */
    suspend fun drain(force: Boolean = false, upload: suspend (Entry) -> Boolean): Summary {
        val now = clock()
        var attempted = 0; var uploaded = 0; var failedCount = 0
        for (entry in list()) {
            if (entry.failed) { failedCount++; continue }
            if (!force && entry.nextAttemptAt > now) continue
            if (!File(entry.path).isFile) {
                markFailure(entry, "file_missing"); failedCount++; continue
            }
            attempted++
            val ok = runCatching { upload(entry) }.getOrElse { false }
            if (ok) {
                remove(entry.id); uploaded++
            } else {
                markFailure(entry, "upload_failed")
                if (entry.attempts + 1 >= MAX_ATTEMPTS) failedCount++
            }
        }
        val entries = list()
        return Summary(attempted, uploaded, failedCount, entries.size, entries.count { !it.failed })
    }

    private fun markFailure(entry: Entry, reason: String) = synchronized(LOCK) {
        val raw = read()
        val out = JSONArray()
        for (i in 0 until raw.length()) {
            val o = raw.optJSONObject(i) ?: continue
            if (o.optString("id") == entry.id) {
                val attempts = entry.attempts + 1
                val delay = min(5_000L * (1L shl min(attempts - 1, 10)), 3_600_000L)
                out.put(entry.copy(attempts = attempts, nextAttemptAt = clock() + delay, lastError = reason.take(80)).json())
            } else out.put(o)
        }
        write(out)
    }

    private fun read(): JSONArray = runCatching { JSONArray(settings.extra(EXTRA) ?: "[]") }.getOrElse { JSONArray() }
    private fun entries(raw: JSONArray): List<Entry> = (0 until raw.length()).mapNotNull { i -> raw.optJSONObject(i)?.let(::parse) }
    private fun write(arr: JSONArray) { settings.setExtra(EXTRA, arr.toString()) }
    private fun parse(o: JSONObject) = Entry(
        o.optString("id"), o.optString("path"), o.optString("name"), o.optString("mime"), o.optString("title"),
        o.optString("origin").ifBlank { "upload" }, o.optBoolean("sensitive"), o.optString("idempotencyKey"),
        o.optInt("attempts"), o.optLong("nextAttemptAt"), o.optLong("createdAt"), o.optString("lastError"),
    )

    companion object {
        private const val EXTRA = "library_upload_queue"
        private val LOCK = Any()
        const val MAX_ENTRIES = 50
        const val MAX_FILE_BYTES = 100L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
        const val MAX_ATTEMPTS = 5
        val ORIGINS = setOf("email", "upload", "meeting", "camera", "page")

        fun guessMime(file: File): String = when (file.extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"
            "pdf" -> "application/pdf"; "txt", "md" -> "text/plain"; "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"
            "wav" -> "audio/wav"; "ogg" -> "audio/ogg"; "mp4" -> "video/mp4"; "json" -> "application/json"
            else -> "application/octet-stream"
        }

        private fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { inp ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = inp.read(buf); if (n <= 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

/** Drains the persisted library upload queue through the configured server link (multipart + idempotency key). */
class LibraryUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): androidx.work.ListenableWorker.Result {
        val settings = SettingsStore(applicationContext)
        val link = ServerLink(settings)
        if (!link.configured) return androidx.work.ListenableWorker.Result.success()
        val route = ServerRoute(link)
        val queue = LibraryUploadQueue(settings)
        val upload: suspend (LibraryUploadQueue.Entry) -> Boolean = { entry ->
            val file = File(entry.path)
            if (!file.isFile) false else {
                val raw = route.uploadMultipart(
                    "/library/items?async=1", file, entry.mime,
                    mapOf("title" to entry.title, "origin" to entry.origin, "sensitive" to entry.sensitive.toString(), "mime" to entry.mime),
                    entry.idempotencyKey,
                )
                val parsed = runCatching { JSONObject(raw) }.getOrNull()
                parsed != null && !parsed.has("error")
            }
        }
        val summary = queue.drain(upload = upload)
        return if (summary.retryable > 0) androidx.work.ListenableWorker.Result.retry() else androidx.work.ListenableWorker.Result.success()
    }
}

object LibraryUploads {
    private const val WORK = "library-upload"

    fun schedule(context: Context) {
        val req = OneTimeWorkRequestBuilder<LibraryUploadWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        runCatching { WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, req) }
    }

    /** Copies a content:// pick (camera/gallery/file) into app-private storage, queues it and schedules upload. */
    fun enqueueUri(context: Context, uri: android.net.Uri, origin: String = "upload", title: String? = null): Result<LibraryUploadQueue.Entry> {
        val resolver = context.contentResolver
        var name = uri.lastPathSegment?.substringAfterLast('/')?.take(80) ?: "upload.bin"
        var sizeHint = -1L
        runCatching {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (ni >= 0) c.getString(ni)?.takeIf { it.isNotBlank() }?.let { name = it.take(80) }
                    if (si >= 0) sizeHint = c.getLong(si)
                }
            }
        }
        if (sizeHint > LibraryUploadQueue.MAX_FILE_BYTES) return Result.failure(IllegalArgumentException("too_large: file exceeds the 100 MiB upload queue limit"))
        val dir = File(context.cacheDir, "library-outbox").apply { mkdirs() }
        val safe = name.replace(Regex("[^A-Za-z0-9._-]+"), "_").ifBlank { "upload.bin" }
        val dest = File(dir, java.util.UUID.randomUUID().toString().take(8) + "-" + safe)
        return runCatching {
            val input = resolver.openInputStream(uri) ?: error("invalid_input: could not open the picked file")
            input.use { inp -> dest.outputStream().use { out ->
                val buf = ByteArray(64 * 1024); var total = 0L
                while (true) {
                    val n = inp.read(buf); if (n <= 0) break
                    total += n
                    if (total > LibraryUploadQueue.MAX_FILE_BYTES) error("too_large: file exceeds the 100 MiB upload queue limit")
                    out.write(buf, 0, n)
                }
            } }
            val queue = LibraryUploadQueue(SettingsStore(context))
            queue.enqueue(dest, title?.takeIf { it.isNotBlank() } ?: name, origin, LibraryUploadQueue.guessMime(dest), false).getOrThrow()
        }.onFailure { dest.delete() }.map { entry ->
            schedule(context)
            entry
        }
    }
}
