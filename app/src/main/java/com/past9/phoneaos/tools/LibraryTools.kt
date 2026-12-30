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
    override val spec = ToolSpec("library_save", "Save text, a URL, an existing server file id, a raw JSON payload or a local file/photo path (persisted offline upload queue with idempotency key and retry backoff) into the personal library; indexing (OCR/transcribe/embed) runs asynchronously and dedupes by sha256. Sensitive content is encrypted and retained briefly.",
        schema(emptyList(), "text" to str("Text to save"), "url" to str("URL to save"), "file_id" to str("Existing server file id"),
            "raw" to str("Raw JSON payload or raw text content to save"),
            "file_path" to str("Local file, photo or audio path to queue as a multipart upload"), "title" to str("Optional title"),
            "origin" to str("Where it came from: upload, email, meeting, camera, page, share, url, text"), "sensitive" to com.past9.phoneaos.agent.bool("Mark sensitive content for encryption and short retention")))
    private val sensitiveKeys = listOf(
        "secret", "password", "passcode", "passphrase", "token", "bearer", "jwt", "session_key",
        "api_key", "apikey", "access_key", "accesskey", "private_key", "privatekey", "ssh_key",
        "signing_key", "encryption_key", "key_material", "cookie", "authorization", "credential",
        "card", "cvv", "cvc", "pin",
    )
    private val maxJsonBytes = com.past9.phoneaos.library.LibraryOutboxLimits.MAX_JSON_BYTES

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (hasSecret(input)) return "forbidden: library_save never accepts secrets or credentials."
        val q = queue ?: return "not_configured: library upload queue is unavailable."
        val filePath = input.optString("file_path").trim()
        val origin = input.optString("origin").trim().ifBlank { "upload" }
        val title = input.optString("title").trim()
        val sensitive = input.optBoolean("sensitive", false)
        val idem = input.optString("idempotency_key").trim().takeIf { it.isNotBlank() }
        val explicitSourceRef = input.optString("source_ref").trim().ifBlank { input.optString("sourceRef").trim() }.takeIf { it.isNotBlank() }

        val enqueued: Result<com.past9.phoneaos.library.LibraryOutboxEntry> = if (filePath.isNotEmpty()) {
            val file = java.io.File(filePath)
            val resolvedTitle = title.ifBlank { file.name }
            val hash = if (file.isFile) sha256(file) else ""
            val sourceRef = explicitSourceRef ?: hash.takeIf { it.isNotEmpty() }?.let { "sha256:$it" }
            q.enqueue(file, resolvedTitle, origin, mime = com.past9.phoneaos.library.LibraryUploadQueue.guessMime(file),
                sensitive = sensitive, owned = false, idempotencyKey = idem, sourceRef = sourceRef)
        } else {
            val built = buildJsonBody(input)
            if (built == null) return "invalid_input: provide text, url, file_id, raw, content, contentBase64 or data."
            val body = built
            if (hasSecret(body)) return "forbidden: library_save never accepts secrets or credentials."
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            if (bytes.size.toLong() > maxJsonBytes) return "not_saved: too_large: JSON payload exceeds the 1 MiB upload queue limit."
            val hash = sha256(bytes)
            val sourceRef = explicitSourceRef ?: "sha256:$hash"
            val resolvedTitle = title.ifBlank { derivedTitle(body) }
            q.enqueueJson(body, resolvedTitle, origin, mime = body.optString("mime"), sensitive = sensitive,
                idempotencyKey = idem, sourceRef = sourceRef)
        }
        return enqueued.fold(
            { e ->
                if (route.configured() && e.state == "pending") {
                    var responseText: String? = null
                    val outcome = q.flushOnce(force = false, onlyId = e.id) { entry ->
                        val response: String
                        if (entry.kind == com.past9.phoneaos.library.LibraryUploadKind.FILE) {
                            val file = java.io.File(entry.localPath ?: throw com.past9.phoneaos.library.LibraryUploadException("uri_unavailable"))
                            if (!file.isFile) throw com.past9.phoneaos.library.LibraryUploadException("uri_unavailable")
                            response = route.uploadMultipart(
                                "/library/items?async=1", file, entry.mime,
                                mapOf("title" to entry.title, "origin" to entry.origin, "mime" to entry.mime, "sensitive" to entry.sensitive.toString()),
                                entry.idempotencyKey,
                            )
                        } else {
                            response = route.call(
                                "POST", "/library/items",
                                com.past9.phoneaos.library.libraryJsonUploadBody(entry),
                                key = entry.idempotencyKey,
                            )
                        }
                        responseText = response
                        val out = uploadOutcome(response)
                        if (out == com.past9.phoneaos.library.LibraryUploadOutcome.FAILED) {
                            throw com.past9.phoneaos.library.LibraryUploadException(
                                com.past9.phoneaos.library.LibraryUploadResponse.errorCode(response) ?: "upload_failed",
                            )
                        }
                        out
                    }
                    if (outcome.uploaded) {
                        val out = JSONObject().put("uploaded", true).put("queued", false)
                            .put("id", e.id).put("title", e.title).put("origin", e.origin)
                            .put("mime", e.mime).put("idempotencyKey", e.idempotencyKey)
                            .put("kind", e.kind.wire)
                        e.sourceRef?.let { out.put("sourceRef", it) }
                        runCatching { JSONObject(responseText.orEmpty()) }.getOrNull()?.let { parsed ->
                            parsed.optJSONObject("item")?.let { item ->
                                out.put("item", item)
                                item.optString("id").takeIf { it.isNotBlank() }?.let { out.put("itemId", it) }
                            }
                            parsed.optString("jobId").takeIf { it.isNotBlank() }?.let { out.put("jobId", it) }
                        }
                        if (outcome.remaining > 0) scheduleUpload()
                        return@fold out.toString()
                    }
                    if (outcome.failed && !outcome.retryable) {
                        return@fold JSONObject().put("uploaded", false).put("queued", false).put("failed", true)
                            .put("id", e.id).put("kind", e.kind.wire)
                            .put("error", outcome.error ?: "upload_failed").toString()
                    }
                }
                scheduleUpload()
                JSONObject().put("queued", true).put("uploaded", false).put("id", e.id).put("title", e.title)
                    .put("origin", e.origin).put("mime", e.mime).put("idempotencyKey", e.idempotencyKey)
                    .put("kind", e.kind.wire).apply { e.sourceRef?.let { put("sourceRef", it) } }.toString()
            },
            { "not_saved: ${it.message ?: "upload queue error"}" },
        )
    }

    private fun hasSecret(o: JSONObject): Boolean {
        for (k in o.keys()) {
            val n = k.lowercase().replace("-", "_")
            if (sensitiveKeys.any { n.contains(it) } || n == "pan") return true
            if (hasSecretValue(o.opt(k))) return true
        }
        return false
    }

    private fun hasSecretValue(v: Any?): Boolean = when (v) {
        is JSONObject -> hasSecret(v)
        is org.json.JSONArray -> (0 until v.length()).any { hasSecretValue(v.opt(it)) }
        is String -> {
            val t = v.trim()
            if ((t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"))) {
                val parsed = runCatching { if (t.startsWith("{")) JSONObject(t) else org.json.JSONArray(t) }.getOrNull()
                parsed != null && hasSecretValue(parsed)
            } else false
        }
        else -> false
    }

    private fun buildJsonBody(input: JSONObject): JSONObject? {
        val body = JSONObject()
        input.optString("file_id").trim().takeIf { it.isNotBlank() }?.let { body.put("fileId", it) }
        input.optString("text").takeIf { it.isNotBlank() }?.let { body.put("text", it) }
        input.optString("url").trim().takeIf { it.isNotBlank() }?.let { body.put("url", it) }
        listOf("content", "contentBase64", "data", "mime").forEach { key ->
            if (input.has(key) && !input.isNull(key)) body.put(key, input.get(key))
        }
        if (input.has("raw") && !input.isNull("raw")) {
            when (val raw = input.opt("raw")) {
                is JSONObject -> raw.keys().forEach { k -> body.put(k, raw.get(k)) }
                is String -> if (raw.isNotBlank()) body.put("raw", raw)
                else -> raw?.let { body.put("raw", it) }
            }
        }
        val hasContent = body.has("text") || body.has("url") || body.has("fileId") || body.has("raw") ||
            body.has("content") || body.has("contentBase64") || body.has("data") || body.has("mime") && body.length() > 1
        return if (hasContent) body else null
    }

    private fun derivedTitle(body: JSONObject): String {
        body.optString("text").takeIf { it.isNotBlank() }?.let { return it.take(60) }
        body.optString("url").takeIf { it.isNotBlank() }?.let { return it.take(120) }
        body.optString("fileId").takeIf { it.isNotBlank() }?.let { return it.take(120) }
        body.optString("raw").takeIf { it.isNotBlank() }?.let { return it.take(60) }
        body.optString("title").takeIf { it.isNotBlank() }?.let { return it.take(120) }
        return "content"
    }

    private fun uploadOutcome(response: String): com.past9.phoneaos.library.LibraryUploadOutcome =
        com.past9.phoneaos.library.LibraryUploadResponse.outcome(response)

    private fun sha256(file: java.io.File): String = try {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { inp ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = inp.read(buf); if (n <= 0) break; md.update(buf, 0, n) }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) { "" }

    private fun sha256(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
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

class LibraryShareListTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("library_share_list",
        "List the private share links created for library items (optionally one item), with views and revocation state. Token and hash are never returned. Requires a configured server.",
        schema(emptyList(), "item_id" to str("Only shares for this library item")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val itemId = input.optString("item_id").trim()
        val path = "/library/shares" + if (itemId.isNotBlank()) "?itemId=${URLEncoder.encode(itemId, "UTF-8")}" else ""
        val raw = route.call("GET", path)
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
        if (obj.has("error")) return raw
        val source = obj.optJSONArray("shares") ?: return JSONObject().put("shares", org.json.JSONArray()).toString()
        val out = org.json.JSONArray()
        for (i in 0 until source.length()) {
            val s = source.optJSONObject(i) ?: continue
            out.put(JSONObject()
                .put("id", s.optString("id"))
                .put("item_id", s.optString("itemId"))
                .put("expires_at", s.opt("expiresAt") ?: JSONObject.NULL)
                .put("revoked_at", s.opt("revokedAt") ?: JSONObject.NULL)
                .put("views", s.optInt("views", 0))
                .put("created_at", s.opt("createdAt") ?: JSONObject.NULL))
        }
        return JSONObject().put("shares", out).toString()
    }
}

class LibraryShareRevokeTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("library_share_revoke",
        "Revoke one library share link by its id or token hash. Needs exactly one of id or token_hash; revocation cannot be undone. Requires a configured server.",
        schema(emptyList(), "id" to str("Share id from library_share_list"), "token_hash" to str("The share's token hash")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optString("id").trim()
        val hash = input.optString("token_hash").trim()
        if (id.isBlank() == hash.isBlank()) return JSONObject().put("error", "provide id or token_hash").toString()
        val target = id.ifBlank { hash }
        val raw = route.call("DELETE", "/library/shares/${URLEncoder.encode(target, "UTF-8")}")
        val obj = runCatching { JSONObject(raw) }.getOrNull()
        if (obj != null && obj.has("error")) return raw
        if (raw.startsWith("server_not_configured")) return raw
        return "Revoked share."
    }
}

class LibraryDeleteTool(private val route: ServerRoute, private val gate: com.past9.phoneaos.vaultgate.BiometricGate = com.past9.phoneaos.vaultgate.BiometricGate.Unavailable) : Tool {
    override val spec = ToolSpec("library_delete", "Delete a library item and every derivative (original file, OCR/transcript, chunks, embeddings and share links). Destructive; requires user confirmation and local platform confirmation and reports the exact effect.",
        schema(listOf("id"), "id" to str("Library item id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optString("id"); if (id.isBlank()) return "invalid_input: id is required."
        highRiskConfirmed(
            gate,
            "APPROVAL|Delete library item $id|This permanently removes the item, original file, OCR/transcript, chunks, embeddings and share links.",
            listOf("Approve", "Decline"),
            "Delete library item",
            listOf("Item $id and all its derivatives will be removed permanently."),
            ctx,
        )?.let { return it }
        return routeCallWithApproval(route, "DELETE", "/library/items/${URLEncoder.encode(id, "UTF-8")}", JSONObject())
    }
}
