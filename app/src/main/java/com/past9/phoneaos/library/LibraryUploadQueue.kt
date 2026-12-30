package com.past9.phoneaos.library

import android.content.Context
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.server.ServerException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * File-backed persisted outbox for library uploads. Writes are serialized by a process mutex and committed through a
 * temp file + atomic rename. Entries carry only local paths/content and non-secret metadata; retries reuse the stable
 * idempotency key. Bounded to 50 entries, 100 MiB/file, 1 GiB total, 5 attempts.
 */
class LibraryUploadQueue(
    private val file: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    constructor(settings: SettingsStore, clock: () -> Long = { System.currentTimeMillis() }) :
        this(File(settings.filesDir, OUTBOX_FILE), clock)
    constructor(context: Context, clock: () -> Long = { System.currentTimeMillis() }) :
        this(File(context.applicationContext.filesDir, OUTBOX_FILE), clock)

    data class Summary(
        val attempted: Int = 0,
        val uploaded: Int = 0,
        val failed: Int = 0,
        val remaining: Int = 0,
        val retryable: Int = 0,
    )

    data class FlushOutcome(
        val uploaded: Boolean = false,
        val retryable: Boolean = false,
        val failed: Boolean = false,
        val paused: Boolean = false,
        val remaining: Int = 0,
        val entry: LibraryOutboxEntry? = null,
        val error: String? = null,
    )

    /** One process-wide lock so worker instances/foreground calls never interleave outbox writes. */
    private val mutex: Mutex get() = sharedMutex

    fun now(): Long = clock()

    private fun <T> locked(block: () -> T): T = runBlocking { mutex.withLock(action = block) }

    private fun read(): LibraryOutboxFile {
        val raw = runCatching { file.readText() }.getOrNull()
        val parsed = LibraryOutboxFile.parse(raw)
        // v1 JSON outbox migration is persisted on first load so the file on disk is v2 from then on.
        if (!raw.isNullOrBlank()) {
            val originalVersion = runCatching { JSONObject(raw).optInt("version", 1) }.getOrDefault(1)
            if (originalVersion < LibraryOutboxLimits.VERSION) runCatching { write(parsed) }
        }
        // A process crash mid-upload leaves "uploading" on disk; recover it on load so it is retried (or failed
        // at the attempt cap) instead of being invisible to both flushOnce and retry.
        if (parsed.entries.none { it.state == "uploading" }) return parsed
        return parsed.copy(entries = parsed.entries.map { e ->
            if (e.state != "uploading") e
            else e.copy(state = if (e.attempts >= MAX_ATTEMPTS) "failed" else "pending")
        })
    }

    private fun write(model: LibraryOutboxFile) {
        val parent = file.absoluteFile.parentFile
        parent?.mkdirs()
        val tmp = File(parent, file.name + ".tmp-" + UUID.randomUUID().toString().take(8))
        val bytes = model.json().toString().toByteArray(Charsets.UTF_8)
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    /** Reloads from disk on every call so restarts and external deletes observe the persisted state. */
    fun list(): List<LibraryOutboxEntry> = locked { read().entries }

    fun isPaused(): Boolean = locked { read().paused }

    fun pause() = locked { write(read().copy(paused = true)) }

    fun resume(): Boolean = locked {
        val cur = read()
        if (cur.paused) write(cur.copy(paused = false))
        cur.paused
    }

    fun enqueue(
        file: File,
        title: String = file.name,
        origin: String = "upload",
        mime: String = guessMime(file),
        sensitive: Boolean = false,
        owned: Boolean = false,
        idempotencyKey: String? = null,
        sourceRef: String? = null,
    ): Result<LibraryOutboxEntry> {
        if (!file.isFile) return Result.failure(IllegalArgumentException("invalid_input: file does not exist"))
        val size = file.length()
        if (size <= 0L) return Result.failure(IllegalArgumentException("invalid_input: file is empty"))
        if (size > MAX_FILE_BYTES) return Result.failure(IllegalArgumentException("too_large: file exceeds the 100 MiB upload queue limit"))
        val safeTitle = title.trim().take(120).ifBlank { file.name.take(120) }
        val safeOrigin = origin.trim().lowercase().takeIf { it in ORIGINS } ?: "upload"
        val key = idempotencyKey?.trim()?.takeIf { it.isNotBlank() }?.take(120) ?: ("lib-" + sha256(file).take(32))
        return locked {
            val cur = read()
            val existing = cur.entries.firstOrNull { it.idempotencyKey == key }
            if (existing != null) return@locked Result.success(existing)
            if (cur.entries.size >= MAX_ENTRIES) return@locked Result.failure(IllegalStateException("queue_full: remove pending uploads first"))
            val total = cur.entries.sumOf { entrySize(it) }
            if (total + size > MAX_TOTAL_BYTES) return@locked Result.failure(IllegalStateException("queue_full: upload queue exceeds 1 GiB"))
            val entry = LibraryOutboxEntry(
                id = "up-" + UUID.randomUUID().toString().take(10),
                idempotencyKey = key,
                title = safeTitle,
                origin = safeOrigin,
                sourceKind = "file",
                localPath = file.absolutePath,
                mime = if (mime.isBlank()) guessMime(file) else mime,
                size = size,
                createdAt = clock(),
                state = "pending",
                sensitive = sensitive,
                owned = owned,
                sourceRef = sourceRef?.take(200),
                kind = LibraryUploadKind.FILE,
            )
            write(cur.copy(entries = cur.entries + entry))
            Result.success(entry)
        }
    }

    /**
     * Enqueues a structured JSON content payload (text, url, file_id, raw content) as a v2 JSON-kind entry.
     * Bounded to 1 MiB; duplicate bodies share the deterministic idempotency key.
     */
    fun enqueueJson(
        body: JSONObject,
        title: String = "",
        origin: String = "upload",
        mime: String = "",
        sensitive: Boolean = false,
        idempotencyKey: String? = null,
        sourceRef: String? = null,
        owned: Boolean = true,
    ): Result<LibraryOutboxEntry> {
        if (body.length() == 0) return Result.failure(IllegalArgumentException("invalid_input: JSON content is empty"))
        val copy = JSONObject(body.toString())
        val serialized = copy.toString()
        val bytes = serialized.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) return Result.failure(IllegalArgumentException("invalid_input: JSON content is empty"))
        if (bytes.size.toLong() > MAX_JSON_BYTES) return Result.failure(IllegalArgumentException("too_large: JSON payload exceeds the 1 MiB upload queue limit"))
        val safeTitle = title.trim().take(120).ifBlank {
            copy.optString("title").takeIf { it.isNotBlank() }?.take(120)
                ?: copy.optString("text").takeIf { it.isNotBlank() }?.take(60)
                ?: copy.optString("url").takeIf { it.isNotBlank() }?.take(120)
                ?: copy.optString("fileId").takeIf { it.isNotBlank() }?.take(120)
                ?: "content"
        }
        val safeOrigin = origin.trim().lowercase().takeIf { it in ORIGINS } ?: "upload"
        val key = idempotencyKey?.trim()?.takeIf { it.isNotBlank() }?.take(120) ?: ("lib-" + sha256(serialized.toByteArray(Charsets.UTF_8)).take(32))
        return locked {
            val cur = read()
            val existing = cur.entries.firstOrNull { it.idempotencyKey == key }
            if (existing != null) return@locked Result.success(existing)
            if (cur.entries.size >= MAX_ENTRIES) return@locked Result.failure(IllegalStateException("queue_full: remove pending uploads first"))
            val total = cur.entries.sumOf { entrySize(it) }
            if (total + bytes.size > MAX_TOTAL_BYTES) return@locked Result.failure(IllegalStateException("queue_full: upload queue exceeds 1 GiB"))
            val entry = LibraryOutboxEntry(
                id = "up-" + UUID.randomUUID().toString().take(10),
                idempotencyKey = key,
                title = safeTitle,
                origin = safeOrigin,
                sourceKind = "json",
                contentBase64 = null,
                mime = mime.ifBlank { defaultJsonMime(copy) },
                size = bytes.size.toLong(),
                createdAt = clock(),
                state = "pending",
                sensitive = sensitive,
                owned = owned,
                sourceRef = sourceRef?.take(200),
                kind = LibraryUploadKind.JSON,
                body = copy,
            )
            write(cur.copy(entries = cur.entries + entry))
            Result.success(entry)
        }
    }

    /** Enqueues in-memory text/URL bytes as base64 JSON content so the outbox can flush after the share sheet is gone. */
    fun enqueueContent(
        bytes: ByteArray,
        title: String,
        origin: String = "upload",
        mime: String = "text/plain",
        idempotencyKey: String? = null,
        sourceRef: String? = null,
        sensitive: Boolean = false,
    ): Result<LibraryOutboxEntry> {
        if (bytes.isEmpty()) return Result.failure(IllegalArgumentException("invalid_input: content is empty"))
        if (bytes.size.toLong() > MAX_JSON_BYTES) return Result.failure(IllegalArgumentException("too_large: JSON payload exceeds the 1 MiB upload queue limit"))
        val safeTitle = title.trim().take(120).ifBlank { "content" }
        val safeOrigin = origin.trim().lowercase().takeIf { it in ORIGINS } ?: "upload"
        val key = idempotencyKey?.trim()?.takeIf { it.isNotBlank() }?.take(120) ?: ("lib-" + sha256(bytes).take(32))
        return locked {
            val cur = read()
            val existing = cur.entries.firstOrNull { it.idempotencyKey == key }
            if (existing != null) return@locked Result.success(existing)
            if (cur.entries.size >= MAX_ENTRIES) return@locked Result.failure(IllegalStateException("queue_full: remove pending uploads first"))
            val total = cur.entries.sumOf { entrySize(it) }
            if (total + bytes.size > MAX_TOTAL_BYTES) return@locked Result.failure(IllegalStateException("queue_full: upload queue exceeds 1 GiB"))
            val entry = LibraryOutboxEntry(
                id = "up-" + UUID.randomUUID().toString().take(10),
                idempotencyKey = key,
                title = safeTitle,
                origin = safeOrigin,
                sourceKind = "content",
                contentBase64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP),
                mime = mime.ifBlank { "text/plain" },
                size = bytes.size.toLong(),
                createdAt = clock(),
                state = "pending",
                sensitive = sensitive,
                owned = true,
                sourceRef = sourceRef?.take(200),
                kind = LibraryUploadKind.JSON,
                body = null,
            )
            write(cur.copy(entries = cur.entries + entry))
            Result.success(entry)
        }
    }

    fun remove(id: String): Boolean = locked {
        val cur = read()
        val target = cur.entries.firstOrNull { it.id == id }
        if (target == null) false else {
            val keep = cur.entries.filter { it.id != id }
            write(cur.copy(entries = keep))
            deleteOwnedLocal(target)
            true
        }
    }

    fun delete(id: String): Boolean = remove(id)

    /** Drops failed entries, or all entries when [includeActive] is true. */
    fun clearFailed(includeActive: Boolean = false): Int = locked {
        val cur = read()
        val remove = cur.entries.filter { includeActive || it.state == "failed" }
        if (remove.isEmpty()) 0 else {
            write(cur.copy(entries = cur.entries.filter { !(includeActive || it.state == "failed") }))
            remove.forEach { deleteOwnedLocal(it) }
            remove.size
        }
    }

    /** Resets attempts/backoff so entries can be retried with their stable idempotency key; also resumes paused flush. */
    fun retry(id: String? = null): Int = locked {
        val cur = read()
        var changed = 0
        val out = cur.entries.map { e ->
            if ((id == null || e.id == id) && (e.attempts > 0 || e.lastError != null || e.state == "failed" || e.state == "uploading")) {
                changed++
                e.copy(attempts = 0, nextAttemptAt = clock(), lastError = "", state = "pending")
            } else e
        }
        if (changed > 0 || cur.paused) write(cur.copy(paused = false, entries = out))
        changed
    }

    private fun entrySize(e: LibraryOutboxEntry): Long {
        val p = e.localPath
        if (!p.isNullOrBlank()) {
            val f = File(p)
            if (f.isFile) return f.length()
        }
        e.body?.let { return it.toString().toByteArray(Charsets.UTF_8).size.toLong() }
        return e.size.coerceAtLeast(0L)
    }

    private fun deleteOwnedLocal(entry: LibraryOutboxEntry) {
        if (!entry.owned) return
        entry.localPath?.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
        if (entry.contentBase64 != null || entry.sourceKind == "content") {
            file.absoluteFile.parentFile?.let { filesDir -> runCatching { entry.materializedFile(filesDir).delete() } }
        }
    }

    private fun failureCode(t: Throwable): String = when (t) {
        is ServerException -> t.code.take(80)
        is LibraryUploadException -> t.code.take(80)
        else -> (t.message ?: "upload_failed").substringBefore(':').take(80).ifBlank { "upload_failed" }
    }

    /**
     * Flushes one due pending entry, oldest first. 401/unauthorized pauses subsequent flushes (without burning attempts);
     * 4xx policy/validation errors fail non-retryable; 5xx/network/rate-limit errors retry with bounded backoff.
     */
    suspend fun flushOnce(
        force: Boolean = false,
        onlyId: String? = null,
        upload: suspend (LibraryOutboxEntry) -> LibraryUploadOutcome,
    ): FlushOutcome {
        val now = clock()
        val candidates = mutex.withLock {
            val cur = read()
            if (cur.paused) return FlushOutcome(paused = true, remaining = cur.entries.size)
            cur.entries.filter { (onlyId == null || it.id == onlyId) && it.state == "pending" && (force || it.nextAttemptAt <= now) }
        }
        val chosen = candidates.firstOrNull() ?: return FlushOutcome(remaining = list().count { it.state != "failed" })
        val marked = mutex.withLock {
            val cur = read()
            val live = cur.entries.firstOrNull { it.id == chosen.id } ?: return FlushOutcome(remaining = cur.entries.size)
            write(cur.copy(entries = cur.entries.map { if (it.id == chosen.id) it.copy(state = "uploading") else it }))
            live
        }
        val outcome: LibraryUploadOutcome
        val errorCode: String?
        try {
            outcome = upload(marked)
            errorCode = if (outcome == LibraryUploadOutcome.UPLOADED) null else "upload_${outcome.name.lowercase()}"
            return finishFlush(marked, outcome, errorCode)
        } catch (e: kotlinx.coroutines.CancellationException) {
            mutex.withLock {
                val cur = read()
                write(cur.copy(entries = cur.entries.map { if (it.id == marked.id && it.state == "uploading") it.copy(state = "pending") else it }))
            }
            throw e
        } catch (e: Throwable) {
            val code = failureCode(e)
            val mapped = when (code) {
                "unauthorized", "401" -> LibraryUploadOutcome.UNAUTHORIZED
                "rate_limited", "network_error", "timeout", "server_error", "internal_error", "408" -> LibraryUploadOutcome.RETRY
                else -> if (code.startsWith("http_5") || code.startsWith("5")) LibraryUploadOutcome.RETRY else LibraryUploadOutcome.FAILED
            }
            return finishFlush(marked, mapped, code)
        }
    }

    private suspend fun finishFlush(entry: LibraryOutboxEntry, outcome: LibraryUploadOutcome, errorCode: String?): FlushOutcome = mutex.withLock {
        val cur = read()
        val current = cur.entries.firstOrNull { it.id == entry.id } ?: return FlushOutcome(remaining = cur.entries.size)
        var next = cur
        when (outcome) {
            LibraryUploadOutcome.UPLOADED -> {
                write(cur.copy(entries = cur.entries.filter { it.id != entry.id }))
                deleteOwnedLocal(current)
                return FlushOutcome(uploaded = true, remaining = read().entries.count { it.state != "failed" }, entry = current)
            }
            LibraryUploadOutcome.UNAUTHORIZED -> {
                next = cur.copy(paused = true, entries = cur.entries.map { if (it.id == entry.id) it.copy(state = "pending", lastError = errorCode) else it })
            }
            LibraryUploadOutcome.FAILED -> {
                next = cur.copy(entries = cur.entries.map {
                    if (it.id == entry.id) it.copy(state = "failed", lastError = errorCode, nextAttemptAt = clock()) else it
                })
            }
            LibraryUploadOutcome.RETRY -> {
                val attempts = current.attempts + 1
                val failed = attempts >= MAX_ATTEMPTS
                val delay = RETRY_DELAYS_MS[(attempts - 1).coerceIn(0, RETRY_DELAYS_MS.size - 1)]
                next = cur.copy(entries = cur.entries.map {
                    if (it.id == entry.id) it.copy(
                        attempts = attempts,
                        state = if (failed) "failed" else "pending",
                        lastError = errorCode,
                        nextAttemptAt = clock() + delay,
                    ) else it
                })
            }
        }
        write(next)
        val updated = next.entries.firstOrNull { it.id == entry.id }
        FlushOutcome(
            retryable = outcome == LibraryUploadOutcome.RETRY && updated?.state != "failed",
            failed = outcome == LibraryUploadOutcome.FAILED || updated?.state == "failed",
            paused = next.paused,
            remaining = next.entries.count { it.state != "failed" },
            entry = updated,
            error = errorCode,
        )
    }

    /** Flushes all eligible pending entries in order, stopping on pause/failure to preserve oldest-first semantics. */
    suspend fun flush(force: Boolean = false, upload: suspend (LibraryOutboxEntry) -> LibraryUploadOutcome): Summary {
        var attempted = 0
        var uploaded = 0
        var failed = 0
        var retryable = 0
        val limit = list().size + 1
        while (attempted < limit) {
            val res = flushOnce(force = force, upload = upload)
            if (res.entry == null) {
                if (res.paused || res.remaining == 0) break
                break
            }
            attempted++
            if (res.uploaded) uploaded++
            if (res.failed) failed++
            if (res.retryable) retryable++
            if (res.paused || res.failed || res.retryable) break
            if (!force) {
                // Continue with other due entries only; flushOnce picks the oldest due pending one.
            }
        }
        val left = list()
        return Summary(attempted, uploaded, failed, left.size, left.count { it.state == "pending" })
    }

    data class DrainResult(
        val attempted: Int = 0,
        val uploaded: Int = 0,
        val failed: Int = 0,
        val retryable: Int = 0,
        val remaining: Int = 0,
        val paused: Boolean = false,
        val nextAttemptAt: Long? = null,
    )

    /** Drains every currently due pending entry (oldest first), respecting nextAttemptAt/pause state. */
    suspend fun drainDue(upload: suspend (LibraryOutboxEntry) -> LibraryUploadOutcome): DrainResult {
        var attempted = 0
        var uploaded = 0
        var failed = 0
        var retryable = 0
        var paused = false
        val limit = list().size + 1
        while (attempted < limit) {
            val res = flushOnce(force = false, upload = upload)
            if (res.entry == null) {
                paused = res.paused
                break
            }
            attempted++
            if (res.uploaded) uploaded++
            if (res.failed) failed++
            if (res.retryable) retryable++
            if (res.paused) {
                paused = true
                break
            }
        }
        val left = list()
        val pausedNow = paused || isPaused()
        val nextAt = if (pausedNow) null else left.filter { it.state == "pending" }.minOfOrNull { it.nextAttemptAt }
        return DrainResult(
            attempted = attempted,
            uploaded = uploaded,
            failed = failed,
            retryable = retryable,
            remaining = left.size,
            paused = pausedNow,
            nextAttemptAt = nextAt,
        )
    }

    /** Compatibility API for callers/tests using a boolean upload callback; true means accepted. */
    suspend fun drain(force: Boolean = false, upload: suspend (LibraryOutboxEntry) -> Boolean): Summary =
        flush(force) { entry ->
            try {
                if (upload(entry)) LibraryUploadOutcome.UPLOADED else LibraryUploadOutcome.RETRY
            } catch (e: Throwable) {
                throw e
            }
        }

    companion object {
        private val sharedMutex = Mutex()
        const val OUTBOX_FILE = "server-library-outbox.json"
        const val VERSION = LibraryOutboxLimits.VERSION
        const val MAX_ENTRIES = LibraryOutboxLimits.MAX_ENTRIES
        const val MAX_FILE_BYTES = LibraryOutboxLimits.MAX_FILE_BYTES
        const val MAX_JSON_BYTES = LibraryOutboxLimits.MAX_JSON_BYTES
        const val MAX_TOTAL_BYTES = LibraryOutboxLimits.MAX_TOTAL_BYTES
        const val MAX_ATTEMPTS = LibraryOutboxLimits.MAX_ATTEMPTS
        val RETRY_DELAYS_MS: LongArray get() = LibraryOutboxLimits.RETRY_DELAYS_MS
        val ORIGINS = setOf("email", "upload", "meeting", "camera", "page", "share", "url", "text")

        internal fun defaultJsonMime(body: JSONObject): String {
            val explicit = body.optString("mime").trim()
            if (explicit.isNotEmpty()) return explicit
            if (body.has("url") && !body.has("text")) return "text/uri-list"
            if (body.has("text")) return "text/plain"
            if (body.has("fileId")) return "application/octet-stream"
            return "application/json"
        }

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

        private fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/** Deterministic outbox path for a content entry's materialized bytes (deleted with the entry when owned). */
fun LibraryOutboxEntry.materializedFile(filesDir: File): File {
    val name = title.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(60).ifBlank { id }
    return File(File(filesDir, "library-outbox"), id + "-" + name)
}

/** Materializes an entry's bytes into a readable File for multipart upload; content entries decode into the outbox. */
fun LibraryOutboxEntry.materializeForUpload(filesDir: File): File? {
    localPath?.takeIf { it.isNotBlank() }?.let { p -> File(p).takeIf { it.isFile }?.let { return it } }
    val b64 = contentBase64 ?: return null
    val bytes = runCatching { android.util.Base64.decode(b64, android.util.Base64.DEFAULT) }.getOrNull() ?: return null
    materializedFile(filesDir).parentFile?.mkdirs()
    val out = materializedFile(filesDir)
    if (!out.isFile) out.writeBytes(bytes)
    return out
}
