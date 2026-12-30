package com.past9.phoneaos.library

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.ServerRoute
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Processes exactly one due library outbox entry per WorkManager run, oldest first, and schedules the next
 * due item. File entries upload as multipart; JSON entries (text/url/file_id/raw) upload as JSON to
 * `POST /v1/library/items` with their stable Idempotency-Key.
 */
class LibraryUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): androidx.work.ListenableWorker.Result {
        val settings = SettingsStore(applicationContext)
        val link = ServerLink(settings)
        if (!link.configured) return androidx.work.ListenableWorker.Result.success()
        val route = ServerRoute(link)
        val queue = LibraryUploadQueue(applicationContext)
        val fromNext = inputData.getBoolean(LibraryUploads.KEY_FROM_NEXT, false)

        val outcome = queue.flushOnce(force = false) { entry ->
            when (entry.kind) {
                LibraryUploadKind.FILE -> uploadFile(route, entry, applicationContext.filesDir)
                LibraryUploadKind.JSON -> uploadJson(route, entry)
            }
        }
        if (outcome.paused) return androidx.work.ListenableWorker.Result.success()
        // A successful, failed or retryable run never drains another item in this run; schedule the next item.
        LibraryUploads.scheduleNext(applicationContext, queue, fromNext = fromNext)
        return androidx.work.ListenableWorker.Result.success()
    }

    companion object {
        internal suspend fun uploadJson(route: ServerRoute, entry: LibraryOutboxEntry): LibraryUploadOutcome =
            com.past9.phoneaos.library.uploadJson(route, entry)

        fun scheduleNext(context: Context, queue: LibraryUploadQueue = LibraryUploads.queue(context), fromNext: Boolean = false) =
            LibraryUploads.scheduleNext(context, queue, fromNext)
    }
}

/** Multipart upload for file-kind entries. Throws a typed non-secret code for terminal 4xx failures. */
internal suspend fun uploadFile(route: ServerRoute, entry: LibraryOutboxEntry, filesDir: File): LibraryUploadOutcome {
    val file = entry.materializeForUpload(filesDir) ?: throw LibraryUploadException("uri_unavailable")
    val raw = route.uploadMultipart(
        "/library/items?async=1",
        file,
        entry.mime,
        mapOf(
            "title" to entry.title,
            "origin" to entry.origin,
            "sensitive" to entry.sensitive.toString(),
            "mime" to entry.mime,
        ),
        entry.idempotencyKey,
    )
    val outcome = LibraryUploadResponse.outcome(raw)
    if (outcome == LibraryUploadOutcome.FAILED) {
        // Keep the concrete 4xx code (e.g. too_large, validation_error) instead of collapsing it.
        throw LibraryUploadException(LibraryUploadResponse.errorCode(raw) ?: "upload_failed")
    }
    return outcome
}

/**
 * Builds the JSON body for a JSON-kind entry. The queued body is preserved; missing metadata is filled
 * from the entry and text/url payloads also carry the UTF-8 `content` field the JSON route accepts.
 */
internal fun libraryJsonUploadBody(entry: LibraryOutboxEntry): JSONObject {
    val body = entry.body?.let { JSONObject(it.toString()) } ?: JSONObject()
    if (!body.has("title") && entry.title.isNotBlank()) body.put("title", entry.title)
    if (!body.has("origin") && entry.origin.isNotBlank()) body.put("origin", entry.origin)
    if (!body.has("mime") && entry.mime.isNotBlank()) body.put("mime", entry.mime)
    if (!body.has("sensitive")) body.put("sensitive", entry.sensitive)
    if (entry.contentBase64 != null && !body.has("contentBase64") && !body.has("content") && !body.has("fileId") && !body.has("data")) {
        body.put("contentBase64", entry.contentBase64)
    }
    if (!body.has("fileId") && !body.has("content") && !body.has("contentBase64") && !body.has("data")) {
        val text = body.optString("text")
        val url = body.optString("url")
        val raw = body.opt("raw")
        when {
            text.isNotBlank() -> {
                body.put("content", text)
                if (!body.has("mime")) body.put("mime", "text/plain")
            }
            url.isNotBlank() -> {
                body.put("content", url)
                if (!body.has("mime")) body.put("mime", "text/uri-list")
            }
            raw is String && raw.isNotBlank() -> {
                body.put("content", raw)
                if (!body.has("mime")) body.put("mime", "text/plain")
            }
        }
    }
    return body
}

/** JSON upload for JSON-kind entries to `POST /v1/library/items` (no `?async=1` query mismatch). */
internal suspend fun uploadJson(route: ServerRoute, entry: LibraryOutboxEntry): LibraryUploadOutcome {
    val raw = route.call(
        "POST",
        "/library/items",
        libraryJsonUploadBody(entry),
        key = entry.idempotencyKey,
    )
    val outcome = LibraryUploadResponse.outcome(raw)
    if (outcome == LibraryUploadOutcome.FAILED) {
        throw LibraryUploadException(LibraryUploadResponse.errorCode(raw) ?: "upload_failed")
    }
    return outcome
}

/** Parameter-order alias used by callers/tests that pass the entry first. */
internal suspend fun uploadJson(entry: LibraryOutboxEntry, route: ServerRoute): LibraryUploadOutcome = uploadJson(route, entry)

/** Top-level alias for callers/tests that schedule the next due item directly. */
internal fun scheduleNext(context: Context, queue: LibraryUploadQueue, fromNext: Boolean = false) =
    LibraryUploads.scheduleNext(context, queue, fromNext)

internal data class DrainPlan(val retry: Boolean = false, val nextDelayMs: Long? = null, val paused: Boolean = false)

/**
 * Single-item scheduling plan: attempts at most one due entry and returns the delay until the next pending
 * item should run (0 when another item is due now). Kept as [planDrain] for existing worker tests.
 */
internal suspend fun planDrain(
    queue: LibraryUploadQueue,
    upload: suspend (LibraryOutboxEntry) -> LibraryUploadOutcome,
): DrainPlan {
    val res = queue.flushOnce(force = false, upload = upload)
    if (res.paused) return DrainPlan(paused = true)
    val now = queue.now()
    val entries = queue.list()
    val pending = entries.filter { it.state == "pending" }
    if (pending.isEmpty()) return DrainPlan()
    val nextAt = pending.minOfOrNull { it.nextAttemptAt } ?: return DrainPlan()
    if (nextAt <= now) return DrainPlan(retry = true, nextDelayMs = 0L)
    return DrainPlan(nextDelayMs = (nextAt - now).coerceAtLeast(1_000L))
}

object LibraryUploads {
    internal const val WORK = "library-upload"
    internal const val NEXT_WORK = "library-upload-next"
    internal const val KEY_FROM_NEXT = "from_next"
    private const val OUTBOX = "library-outbox"

    fun outboxDir(context: Context): File =
        File(context.applicationContext.filesDir, OUTBOX).apply { mkdirs() }

    fun queue(context: Context): LibraryUploadQueue = LibraryUploadQueue(context)

    private fun constraints() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    private fun requestBuilder() = OneTimeWorkRequestBuilder<LibraryUploadWorker>()
        .setConstraints(constraints())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)

    /** Enqueues unique one-time work with a network constraint; appends if a drain is already running. */
    fun schedule(context: Context, replace: Boolean = false) {
        val req = requestBuilder().build()
        runCatching {
            val wm = WorkManager.getInstance(context.applicationContext)
            // A fresh immediate drain supersedes any older delayed wake computed from stale backoff state.
            wm.cancelUniqueWork(NEXT_WORK)
            wm.enqueueUniqueWork(
                WORK,
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE,
                req,
            )
        }
    }

    /** Schedules the next delayed wake at the earliest pending entry's nextAttemptAt. */
    internal fun scheduleAt(context: Context, delayMs: Long, appendToNext: Boolean = false) {
        val req = requestBuilder()
            .setInitialDelay(delayMs.coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
            .setInputData(Data.Builder().putBoolean(KEY_FROM_NEXT, true).build())
            .build()
        runCatching {
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                NEXT_WORK,
                if (appendToNext) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,
                req,
            )
        }
    }

    /**
     * Schedules the next pending item: immediately when one is due now, delayed until the earliest
     * nextAttemptAt otherwise, and does nothing when paused or empty.
     */
    fun scheduleNext(context: Context, queue: LibraryUploadQueue = queue(context), fromNext: Boolean = false) {
        if (queue.isPaused()) return
        val now = queue.now()
        val pending = queue.list().filter { it.state == "pending" }
        if (pending.isEmpty()) return
        val nextAt = pending.minOf { it.nextAttemptAt }
        if (nextAt <= now) schedule(context, replace = false)
        else scheduleAt(context, (nextAt - now).coerceAtLeast(1_000L), appendToNext = fromNext)
    }

    fun discard(context: Context, id: String): Boolean = queue(context).remove(id)

    fun clearFailed(context: Context): Int = queue(context).clearFailed()

    fun retry(context: Context, id: String? = null): Int {
        val changed = queue(context).retry(id)
        schedule(context, replace = true)
        return changed
    }

    /** Resumes a queue paused by a 401 after the user signs in again and drains pending entries if configured. */
    fun resume(context: Context) {
        val queue = queue(context)
        val pending = queue.list().any { it.state == "pending" || it.state == "uploading" }
        val wasPaused = queue.resume()
        if ((wasPaused || pending) && ServerLink(SettingsStore(context.applicationContext)).configured) {
            schedule(context, replace = false)
        }
    }

    fun cameraTempDir(context: Context): File = File(context.cacheDir, "library-camera").apply { mkdirs() }

    /** A fresh private file for TakePicture; covered by the app FileProvider's cache-path. */
    fun newCameraTemp(context: Context): File {
        val dir = cameraTempDir(context)
        dir.listFiles()?.forEach { it.delete() }
        return File(dir, "photo-${System.currentTimeMillis()}.jpg")
    }

    /**
     * Copies a content:// file or private camera capture into filesDir/library-outbox, enqueues it owned by the app and
     * schedules upload. Source streams are read once; nothing is logged.
     */
    fun enqueueUri(
        context: Context,
        uri: Uri,
        origin: String = "upload",
        title: String? = null,
        sourceRef: String? = null,
        idempotencyKey: String? = null,
    ): Result<LibraryOutboxEntry> {
        val appContext = context.applicationContext
        val resolver = appContext.contentResolver
        var name = (uri.lastPathSegment ?: uri.path?.substringAfterLast('/'))?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.take(80) ?: "upload.bin"
        var sizeHint = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0) c.getString(ni)?.takeIf { it.isNotBlank() }?.let { name = it.take(80) }
                    if (si >= 0) sizeHint = c.getLong(si)
                }
            }
        }
        if (sizeHint > LibraryUploadQueue.MAX_FILE_BYTES) {
            return Result.failure(IllegalArgumentException("too_large: file exceeds the 100 MiB upload queue limit"))
        }
        val dir = outboxDir(appContext)
        val safe = name.replace(Regex("[^A-Za-z0-9._-]+"), "_").ifBlank { "upload.bin" }
        val dest = File(dir, UUID.randomUUID().toString().take(8) + "-" + safe)
        return runCatching {
            val input = resolver.openInputStream(uri) ?: error("invalid_input: could not open the picked file")
            input.use { inp ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > LibraryUploadQueue.MAX_FILE_BYTES) error("too_large: file exceeds the 100 MiB upload queue limit")
                        out.write(buf, 0, n)
                    }
                }
            }
            val mime = listOf(name, dest.name, uri.toString().substringBefore('?').substringBefore('#'))
                .map { LibraryUploadQueue.guessMime(File(it.substringBefore('?').substringBefore('#'))) }
                .firstOrNull { it != "application/octet-stream" }
                ?: runCatching { resolver.getType(uri) }.getOrNull()
                ?: "application/octet-stream"
            val entry = queue(appContext).enqueue(
                dest,
                title?.takeIf { it.isNotBlank() } ?: name,
                origin,
                mime,
                sensitive = false,
                owned = true,
                idempotencyKey = idempotencyKey,
                sourceRef = sourceRef,
            ).getOrThrow()
            if (entry.localPath != dest.absolutePath) dest.delete()
            entry
        }.onFailure { dest.delete() }.map { entry ->
            schedule(appContext)
            entry
        }
    }

    /** Enqueues a structured JSON content payload (text/url/file_id/raw) and schedules the worker. */
    fun enqueueJson(
        context: Context,
        body: JSONObject,
        title: String = "",
        origin: String = "upload",
        mime: String = "",
        sensitive: Boolean = false,
        sourceRef: String? = null,
        idempotencyKey: String? = null,
    ): Result<LibraryOutboxEntry> = queue(context).enqueueJson(body, title, origin, mime, sensitive, idempotencyKey, sourceRef)
        .onSuccess { schedule(context) }

    /** Enqueues text/URL bytes directly into the outbox without creating a share-time temp file. */
    fun enqueueContent(
        context: Context,
        bytes: ByteArray,
        title: String,
        origin: String = "share",
        mime: String = "text/plain",
        sourceRef: String? = null,
        idempotencyKey: String? = null,
    ): Result<LibraryOutboxEntry> = queue(context).enqueueContent(bytes, title, origin, mime, idempotencyKey, sourceRef)
        .onSuccess { schedule(context) }

    /** Enqueues a private camera capture as origin=camera and removes the temp file in every outcome. */
    fun enqueueCamera(context: Context, captured: File, title: String? = null): Result<LibraryOutboxEntry> =
        enqueueUri(context, Uri.fromFile(captured), "camera", title ?: captured.name)
            .also { captured.delete() }

    /** Deletes private outbox files no queue entry references; never touches files outside our outbox directory. */
    fun pruneOrphans(context: Context): Int {
        val appContext = context.applicationContext
        val referenced = queue(appContext).list().mapNotNull { it.localPath }.toSet()
        val dir = outboxDir(appContext)
        var removed = 0
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.absolutePath !in referenced && f.delete()) removed++
        }
        return removed
    }
}
