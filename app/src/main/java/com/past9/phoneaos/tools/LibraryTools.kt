package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import org.json.JSONObject
import java.net.URLEncoder

class LibrarySaveTool(private val route: ServerRoute, private val queue: com.past9.phoneaos.library.LibraryUploadQueue? = null,
                      private val scheduleUpload: () -> Unit = {}) : Tool {
    override val spec = ToolSpec("library_save", "Save text, a URL, a local file/photo path (persisted offline upload queue, multipart with idempotency key and retry backoff) or an existing server file id into the personal library; indexing (OCR/transcribe/embed) runs asynchronously and dedupes by sha256. Sensitive content is encrypted and retained briefly.",
        schema(emptyList(), "text" to str("Text to save"), "url" to str("URL to save"), "file_id" to str("Existing server file id"),
            "file_path" to str("Local file, photo or audio path to queue as a multipart upload"), "title" to str("Optional title"),
            "origin" to str("Where it came from: upload, email, meeting, camera, page, share, url, text"), "sensitive" to com.past9.phoneaos.agent.bool("Mark sensitive content for encryption and short retention")))
    private val sensitiveKeys = listOf("secret", "password", "passcode", "token", "api_key", "apikey", "cookie", "authorization", "credential", "card", "cvv", "cvc", "pin")
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (input.keys().asSequence().any { k -> val n = k.lowercase().replace("-", "_"); sensitiveKeys.any { n.contains(it) } || n == "pan" }) {
            return "forbidden: library_save never accepts secrets or credentials."
        }
        val filePath = input.optString("file_path").trim()
        if (filePath.isNotEmpty()) {
            val q = queue ?: return "not_configured: library upload queue is unavailable."
            val file = java.io.File(filePath)
            val title = input.optString("title").ifBlank { file.name }
            val origin = input.optString("origin").ifBlank { "upload" }
            val enqueued = q.enqueue(file, title, origin, mime = com.past9.phoneaos.library.LibraryUploadQueue.guessMime(file), sensitive = input.optBoolean("sensitive", false))
            return enqueued.fold(
                { e ->
                    if (route.configured() && e.localPath != null && e.state == "pending") {
                        var responseText: String? = null
                        val outcome = q.flushOnce { entry ->
                            val response = route.uploadMultipart(
                                "/library/items?async=1", file, entry.mime,
                                mapOf("title" to entry.title, "origin" to entry.origin, "mime" to entry.mime, "sensitive" to entry.sensitive.toString()),
                                entry.idempotencyKey,
                            )
                            responseText = response
                            uploadOutcome(response)
                        }
                        if (outcome.uploaded) {
                            val out = JSONObject().put("uploaded", true).put("queued", false)
                                .put("id", e.id).put("title", e.title).put("origin", e.origin)
                                .put("mime", e.mime).put("idempotencyKey", e.idempotencyKey)
                            runCatching { JSONObject(responseText.orEmpty()) }.getOrNull()?.let { parsed ->
                                parsed.optJSONObject("item")?.let { item ->
                                    out.put("item", item)
                                    item.optString("id").takeIf { it.isNotBlank() }?.let { out.put("itemId", it) }
                                }
                                parsed.optString("jobId").takeIf { it.isNotBlank() }?.let { out.put("jobId", it) }
                            }
                            return@fold out.toString()
                        }
                        if (outcome.failed && !outcome.retryable) {
                            return@fold JSONObject().put("uploaded", false).put("queued", false).put("failed", true)
                                .put("id", e.id).put("error", outcome.error ?: "upload_failed").toString()
                        }
                    }
                    scheduleUpload()
                    JSONObject().put("queued", true).put("uploaded", false).put("id", e.id).put("title", e.title).put("origin", e.origin)
                        .put("mime", e.mime).put("idempotencyKey", e.idempotencyKey).toString()
                },
                { "not_saved: ${it.message ?: "upload queue error"}" },
            )
        }
        val body = JSONObject()
        listOf("text", "url", "title", "origin", "sensitive", "content", "contentBase64", "data", "mime").forEach { key ->
            if (input.has(key)) body.put(key, input.get(key))
        }
        input.optString("file_id").takeIf { it.isNotBlank() }?.let { body.put("fileId", it) }
        if (!body.has("text") && !body.has("url") && !body.has("fileId") && !body.has("content") && !body.has("contentBase64") && !body.has("data")) {
            return "invalid_input: provide text, url, file_id, content, contentBase64 or data."
        }
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(input.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(32)
        val key = input.optString("idempotency_key").takeIf { it.isNotBlank() } ?: "lib-$hash"
            return route.call("POST", "/library/items", body, key = key)
    }

    private fun uploadOutcome(response: String): com.past9.phoneaos.library.LibraryUploadOutcome =
        com.past9.phoneaos.library.LibraryUploadResponse.outcome(response)
}

class LibrarySearchTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("library_search", "Search the personal library with hybrid keyword+semantic ranking, returning bounded excerpts, sources and citations (never a full dump).",
        schema(listOf("query"), "query" to str("Search text"), "mode" to str("Search mode: hybrid (default) or text"), "limit" to int("Max results, default 10, max 20")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val q = input.optString("query").trim(); if (q.isBlank()) return "invalid_input: query is required."
        val mode = input.optString("mode").ifBlank { "hybrid" }
        return route.call("GET", "/library/search?q=${URLEncoder.encode(q, "UTF-8")}&mode=${URLEncoder.encode(mode, "UTF-8")}&limit=${input.optInt("limit", 10).coerceIn(1, 20)}")
    }
}

class LibraryGetTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("library_get", "Read one personal library item's metadata and content (use only when the user asked for the content, not a full dump into every prompt).",
        schema(listOf("id"), "id" to str("Library item id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("GET", "/library/items/${URLEncoder.encode(input.optString("id"), "UTF-8")}")
}

class LibraryShareTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("library_share", "Create a private share link for a library item with a TTL; the token is shown once, stored hashed and can be revoked.",
        schema(listOf("id"), "id" to str("Library item id"), "ttl_seconds" to int("Link lifetime in seconds")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/library/items/${URLEncoder.encode(input.optString("id"), "UTF-8")}/share", JSONObject().put("ttlSeconds", input.optInt("ttl_seconds", 86400).coerceIn(60, 7 * 86400)))
}

class LibraryDeleteTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("library_delete", "Delete a library item and every derivative (original file, OCR/transcript, chunks, embeddings and share links). Destructive: reports the exact effect.",
        schema(listOf("id"), "id" to str("Library item id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optString("id"); if (id.isBlank()) return "invalid_input: id is required."
        val ok = ctx.ask("APPROVAL|Delete library item $id|This permanently removes the item, original file, OCR/transcript, chunks, embeddings and share links.", listOf("Approve", "Decline"))
        if (ok != "Approve") return if (ok == null) "approval_required: no interactive answer in a background run." else "policy_denied: the user declined."
        return route.call("DELETE", "/library/items/${URLEncoder.encode(id, "UTF-8")}")
    }
}
