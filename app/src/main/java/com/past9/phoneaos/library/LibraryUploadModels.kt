package com.past9.phoneaos.library

import org.json.JSONArray
import org.json.JSONObject

/**
 * Persisted library outbox models. The outbox file holds only local paths/content and non-secret library metadata;
 * never tokens, consent material, or arbitrary user secrets.
 */
object LibraryOutboxLimits {
    const val VERSION = 1
    const val MAX_ENTRIES = 50
    const val MAX_FILE_BYTES = 100L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
    const val MAX_ATTEMPTS = 5
    val RETRY_DELAYS_MS = longArrayOf(5_000L, 15_000L, 60_000L, 300_000L, 900_000L)
}

enum class LibraryUploadOutcome { UPLOADED, RETRY, FAILED, UNAUTHORIZED }

/** Carries a typed, non-secret failure code through the outbox flush so `lastError` keeps the real reason. */
class LibraryUploadException(val code: String) : Exception(code)

/** Parses the server route response envelope (`{error:{code}}`, `{error:"code: message"}` or plain route errors). */
object LibraryUploadResponse {
    fun errorCode(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return "empty_response"
        val obj = runCatching { JSONObject(text) }.getOrNull()
        if (obj == null) {
            val first = text.lineSequence().firstOrNull().orEmpty().trim()
            val token = first.substringBefore(':').trim().lowercase()
            if (token == "server_not_configured") return token
            // A plain non-JSON body is never a successful upload receipt.
            return if (token.isNotEmpty() && !token.contains(' ') && token.length <= 64) token else "invalid_response"
        }
        val err = obj.opt("error")
        if (err == null || err == JSONObject.NULL) return null
        val code = when (err) {
            is JSONObject -> err.optString("code").takeIf { it.isNotBlank() }
                ?: err.optString("message").substringBefore(':').trim().takeIf { it.isNotBlank() }
            is String -> err.substringBefore(':').trim().takeIf { it.isNotBlank() }
            else -> err.toString().substringBefore(':').trim().takeIf { it.isNotBlank() }
        }
        return code?.take(80) ?: "error"
    }

    fun outcome(raw: String?): LibraryUploadOutcome {
        val code = (errorCode(raw) ?: return LibraryUploadOutcome.UPLOADED).lowercase()
        return when {
            code == "unauthorized" || code == "401" || code == "server_not_configured" -> LibraryUploadOutcome.UNAUTHORIZED
            code == "network_error" || code == "timeout" || code == "rate_limited" || code == "server_error" ||
                code == "internal_error" || code == "http_5xx" ||
                code.startsWith("http_5") || code.startsWith("5") || code == "empty_response" -> LibraryUploadOutcome.RETRY
            else -> LibraryUploadOutcome.FAILED
        }
    }
}

data class LibraryOutboxEntry(
    val id: String,
    val idempotencyKey: String,
    val title: String,
    val origin: String,
    val sourceKind: String,
    val localPath: String? = null,
    val uri: String? = null,
    val contentBase64: String? = null,
    val mime: String,
    val size: Long,
    val createdAt: Long,
    val attempts: Int = 0,
    val lastError: String? = null,
    val state: String = "pending",
    val nextAttemptAt: Long = 0,
    val sensitive: Boolean = false,
    val owned: Boolean = true,
    val sourceRef: String? = null,
) {
    val failed: Boolean get() = state == "failed"
    val pending: Boolean get() = state == "pending"
    val uploading: Boolean get() = state == "uploading"

    /** Compatibility aliases used by UI/tools/tests written against the earlier in-memory queue. */
    val path: String get() = localPath ?: ""
    val name: String get() = title

    fun json(): JSONObject = JSONObject()
        .put("id", id).put("idempotencyKey", idempotencyKey).put("title", title).put("origin", origin)
        .put("sourceKind", sourceKind)
        .put("localPath", localPath ?: JSONObject.NULL)
        .put("uri", uri ?: JSONObject.NULL)
        .put("contentBase64", contentBase64 ?: JSONObject.NULL)
        .put("mime", mime).put("size", size).put("createdAt", createdAt).put("attempts", attempts)
        .put("lastError", lastError ?: JSONObject.NULL).put("state", state)
        .put("nextAttemptAt", nextAttemptAt).put("sensitive", sensitive).put("owned", owned)
        .put("sourceRef", sourceRef ?: JSONObject.NULL)

    companion object {
        fun parse(o: JSONObject): LibraryOutboxEntry {
            val lastError = if (o.isNull("lastError")) null else o.optString("lastError").takeIf { it.isNotBlank() }
            return LibraryOutboxEntry(
                id = o.optString("id"),
                idempotencyKey = o.optString("idempotencyKey"),
                title = o.optString("title"),
                origin = o.optString("origin").ifBlank { "upload" },
                sourceKind = o.optString("sourceKind").ifBlank { "file" },
                localPath = if (o.isNull("localPath")) null else o.optString("localPath").takeIf { it.isNotBlank() },
                uri = if (o.isNull("uri")) null else o.optString("uri").takeIf { it.isNotBlank() },
                contentBase64 = if (o.isNull("contentBase64")) null else o.optString("contentBase64").takeIf { it.isNotBlank() },
                mime = o.optString("mime").ifBlank { "application/octet-stream" },
                size = o.optLong("size"),
                createdAt = o.optLong("createdAt"),
                attempts = o.optInt("attempts"),
                lastError = lastError,
                state = o.optString("state").ifBlank { if (o.optInt("attempts") >= LibraryOutboxLimits.MAX_ATTEMPTS) "failed" else "pending" },
                nextAttemptAt = o.optLong("nextAttemptAt"),
                sensitive = o.optBoolean("sensitive"),
                owned = o.optBoolean("owned", true),
                sourceRef = if (o.isNull("sourceRef")) null else o.optString("sourceRef").takeIf { it.isNotBlank() },
            )
        }
    }
}

internal data class LibraryOutboxFile(val version: Int = LibraryOutboxLimits.VERSION, val paused: Boolean = false, val entries: List<LibraryOutboxEntry> = emptyList()) {
    fun json(): JSONObject {
        val arr = JSONArray()
        entries.forEach { arr.put(it.json()) }
        return JSONObject().put("version", version).put("paused", paused).put("entries", arr)
    }
    companion object {
        fun parse(raw: String?): LibraryOutboxFile {
            if (raw.isNullOrBlank()) return LibraryOutboxFile()
            return runCatching {
                val o = JSONObject(raw)
                val arr = o.optJSONArray("entries") ?: JSONArray()
                val entries = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { LibraryOutboxEntry.parse(it) } }
                LibraryOutboxFile(o.optInt("version", LibraryOutboxLimits.VERSION), o.optBoolean("paused"), entries)
            }.getOrElse { LibraryOutboxFile() }
        }
    }
}
