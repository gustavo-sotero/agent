package com.past9.phoneaos.automation

import com.past9.phoneaos.data.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class WebhookRecord(
    val id: String,
    val name: String,
    val kind: String,
    val routineId: Long? = null,
    val routineName: String? = null,
    val instruction: String? = null,
    val events: List<String> = emptyList(),
    val filterJson: String? = null,
    val enabled: Boolean = true,
    val createdAt: Long = 0L,
)

data class WebhookCreated(val record: WebhookRecord, val url: String, val secret: String)

sealed interface WebhookVerify {
    data class Ok(val record: WebhookRecord) : WebhookVerify
    data class Rejected(val code: String, val reason: String) : WebhookVerify
}

/** Filter operations matching the server's webhook_delivery contract: event_type and JSON Pointer conditions. */
object WebhookFilter {
    const val MAX_POINTER_LENGTH = 128
    const val MAX_CONDITIONS = 16

    fun normalize(raw: JSONObject?): JSONObject? {
        if (raw == null) return null
        for (key in raw.keys()) {
            if (key != "event_type" && key != "pointers") throw IllegalArgumentException("filter has unsupported field \"$key\"")
        }
        val out = JSONObject()
        if (raw.has("event_type")) {
            val v = raw.opt("event_type")
            when (v) {
                is String -> {
                    if (v.isBlank() || v.length > 128) throw IllegalArgumentException("filter.event_type is invalid")
                    out.put("event_type", v)
                }
                is JSONArray -> {
                    if (v.length() == 0 || v.length() > MAX_CONDITIONS) throw IllegalArgumentException("filter.event_type array has invalid length")
                    val types = JSONArray()
                    for (i in 0 until v.length()) {
                        val item = v.opt(i)
                        if (item !is String || item.isBlank() || item.length > 128) throw IllegalArgumentException("filter.event_type entries must be non-empty strings")
                        types.put(item)
                    }
                    out.put("event_type", types)
                }
                else -> throw IllegalArgumentException("filter.event_type must be a string or array of strings")
            }
        }
        if (raw.has("pointers")) {
            val arr = raw.opt("pointers") as? JSONArray ?: throw IllegalArgumentException("filter.pointers must be an array")
            if (arr.length() > MAX_CONDITIONS) throw IllegalArgumentException("filter.pointers allows at most $MAX_CONDITIONS entries")
            val normalized = JSONArray()
            for (i in 0 until arr.length()) {
                val cond = arr.optJSONObject(i) ?: throw IllegalArgumentException("filter pointer condition must be an object")
                for (key in cond.keys()) {
                    if (key !in setOf("pointer", "equals", "exists", "contains")) throw IllegalArgumentException("filter pointer has unsupported field \"$key\"")
                }
                val pointer = cond.optString("pointer")
                if (!pointer.startsWith("/")) throw IllegalArgumentException("filter pointer must start with \"/\"")
                if (pointer.length > MAX_POINTER_LENGTH) throw IllegalArgumentException("filter pointer exceeds $MAX_POINTER_LENGTH characters")
                val o = JSONObject().put("pointer", pointer)
                if (cond.has("exists") && cond.opt("exists") !is Boolean) throw IllegalArgumentException("pointer.exists must be boolean")
                if (cond.has("exists")) o.put("exists", cond.optBoolean("exists"))
                if (cond.has("equals")) o.put("equals", cond.opt("equals"))
                if (cond.has("contains")) {
                    val c = cond.opt("contains")
                    if (c !is String) throw IllegalArgumentException("pointer.contains must be a string")
                    o.put("contains", c)
                }
                if (!cond.has("equals") && !cond.has("exists") && !cond.has("contains")) o.put("exists", true)
                normalized.put(o)
            }
            out.put("pointers", normalized)
        }
        return if (out.length() == 0) null else out
    }

    private fun resolve(doc: JSONObject, pointer: String): Pair<Boolean, Any?> {
        var current: Any? = doc
        if (pointer.isEmpty()) return true to current
        for (raw in pointer.removePrefix("/").split("/")) {
            val token = raw.replace("~1", "/").replace("~0", "~")
            current = when (val c = current) {
                is JSONObject -> if (c.has(token)) c.opt(token) else return false to null
                is JSONArray -> {
                    if (!Regex("^(0|[1-9]\\d*)$").matches(token)) return false to null
                    val idx = token.toInt()
                    if (idx >= c.length()) return false to null
                    c.opt(idx)
                }
                else -> return false to null
            }
        }
        return true to current
    }

    private fun valuesEqual(a: Any?, b: Any?): Boolean {
        fun clean(v: Any?): Any? = if (v == JSONObject.NULL) null else v
        val x = clean(a); val y = clean(b)
        return when {
            x == null && y == null -> true
            x is Number && y is Number -> x.toDouble() == y.toDouble()
            x is JSONObject && y is JSONObject -> x.toString() == y.toString()
            x is JSONArray && y is JSONArray -> x.toString() == y.toString()
            else -> x == y || x?.toString() == y?.toString()
        }
    }

    fun matches(filterJson: String?, payload: JSONObject): Boolean {
        if (filterJson.isNullOrBlank()) return true
        val filter = runCatching { JSONObject(filterJson) }.getOrNull() ?: return false
        if (filter.has("event_type")) {
            val raw = payload.opt("event_type") ?: payload.opt("eventType")
            if (raw !is String) return false
            val expected = filter.opt("event_type")
            val ok = when (expected) {
                is String -> raw == expected
                is JSONArray -> (0 until expected.length()).any { expected.optString(it) == raw }
                else -> false
            }
            if (!ok) return false
        }
        filter.optJSONArray("pointers")?.let { pointers ->
            for (i in 0 until pointers.length()) {
                val cond = pointers.optJSONObject(i) ?: return false
                val (found, value) = resolve(payload, cond.optString("pointer"))
                if (cond.has("exists") && found != cond.optBoolean("exists")) return false
                if (cond.has("equals")) {
                    if (!found) return false
                    if (!valuesEqual(value, cond.opt("equals"))) return false
                }
                if (cond.has("contains")) {
                    if (!found || value !is String || !value.contains(cond.optString("contains"))) return false
                }
            }
        }
        return true
    }
}

/**
 * App-side webhook records (plain metadata in settings extras) and their HMAC secrets (EncryptedSharedPreferences).
 * Secrets are returned only once at creation, never listed, and cleared when the webhook is removed.
 * Receipt dedupe remembers (webhookId, deliveryId) for 7 days, optionally persisted to a small JSON file.
 */
class WebhookStore(
    private val settings: SettingsStore,
    private val receiptsFile: File? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val receiptLock = Any()
    private val receipts = HashMap<String, Long>()

    init { loadReceipts() }

    fun list(): List<WebhookRecord> = metadata().mapNotNull { recordFrom(it) }

    fun get(ref: String): WebhookRecord? {
        val key = ref.trim()
        if (key.isEmpty()) return null
        return list().firstOrNull { it.id == key || it.name.equals(key, true) }
    }

    fun secretFor(id: String): String? = settings.secret("webhook_$id")?.takeIf { it.isNotBlank() }

    fun create(
        name: String,
        kind: String,
        routineId: Long? = null,
        routineName: String? = null,
        instruction: String? = null,
        events: List<String> = emptyList(),
        filterJson: String? = null,
        baseUrl: String = "http://127.0.0.1:${AutomationServer.PORT}",
        enabled: Boolean = true,
    ): WebhookCreated {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || cleanName.length > 80) throw IllegalArgumentException("name is required (1-80 characters)")
        val cleanKind = kind.trim().lowercase().ifEmpty { if (routineId != null || !routineName.isNullOrBlank()) "routine" else "instruction" }
        if (cleanKind !in setOf("routine", "instruction")) throw IllegalArgumentException("kind must be routine or instruction")
        if (cleanKind == "routine" && (routineId == null || routineId <= 0) && routineName.isNullOrBlank()) {
            throw IllegalArgumentException("routine requires routine id or routine name")
        }
        val fixedInstruction = instruction?.trim().orEmpty()
        if (cleanKind == "instruction" && fixedInstruction.isEmpty()) throw IllegalArgumentException("instruction requires a declared prompt")
        if (fixedInstruction.length > 4000) throw IllegalArgumentException("instruction is too long")
        if (list().any { it.name.equals(cleanName, true) }) throw IllegalArgumentException("a webhook named \"$cleanName\" already exists")

        val eventList = events.map { it.trim() }.filter { it.isNotEmpty() }
        if (eventList.size > WebhookFilter.MAX_CONDITIONS) throw IllegalArgumentException("too many event filters")
        if (eventList.any { it.length > 128 }) throw IllegalArgumentException("event type is too long")
        val baseFilter = filterJson?.takeIf { it.isNotBlank() }?.let {
            val parsed = runCatching { JSONObject(it) }.getOrNull() ?: throw IllegalArgumentException("filter must be a JSON object")
            WebhookFilter.normalize(parsed)
        }
        val merged = if (baseFilter != null) JSONObject(baseFilter.toString()) else JSONObject()
        if (eventList.isNotEmpty()) {
            if (eventList.size == 1) merged.put("event_type", eventList[0])
            else merged.put("event_type", JSONArray(eventList))
        }
        val normalizedFilter = WebhookFilter.normalize(if (merged.length() == 0) null else merged)
        val id = "wh_" + UUID.randomUUID().toString().replace("-", "").take(16)
        val secret = freshSecret()
        val record = WebhookRecord(
            id = id, name = cleanName, kind = cleanKind,
            routineId = routineId?.takeIf { it > 0 }, routineName = routineName?.trim()?.takeIf { it.isNotEmpty() },
            instruction = if (cleanKind == "instruction") fixedInstruction else null,
            events = eventList,
            filterJson = normalizedFilter?.toString(),
            enabled = enabled,
            createdAt = clock(),
        )
        val items = metadata()
        items += recordToJson(record)
        val secretOk = settings.setSecretNow("webhook_$id", secret)
        if (!secretOk) throw IllegalStateException("could not store the webhook secret")
        settings.setExtraNow(KEY, JSONArray(items).toString())
        val url = baseUrl.trim().trimEnd('/') + "/v1/webhooks/$id"
        return WebhookCreated(record, url, secret)
    }

    /** Removes the record and clears its secret. Returns false when no such record exists. */
    fun remove(ref: String): Boolean {
        val key = ref.trim()
        if (key.isEmpty()) return false
        val items = metadata()
        val found = items.firstOrNull { it.optString("id") == key || it.optString("name").equals(key, true) } ?: return false
        val id = found.optString("id")
        val kept = items.filterNot { it.optString("id") == id }
        settings.setExtraNow(KEY, JSONArray(kept).toString())
        settings.setSecretNow("webhook_$id", null)
        return true
    }

    /** Verifies Standard Webhooks style headers: webhook-id, webhook-timestamp, webhook-signature. */
    fun verify(id: String, headers: Map<String, String?>, rawBody: String, nowMs: Long = clock()): WebhookVerify {
        val record = get(id) ?: return WebhookVerify.Rejected("unknown_webhook", "no such webhook")
        if (!record.enabled) return WebhookVerify.Rejected("webhook_disabled", "this webhook is disabled")
        val h = headers.entries.associate { (k, v) -> k.lowercase() to v?.trim().orEmpty() }
        val deliveryId = h["webhook-id"].orEmpty().ifEmpty { h["x-webhook-id"].orEmpty() }.ifEmpty { h["x-delivery-id"].orEmpty() }.ifEmpty { h["delivery-id"].orEmpty() }
        val timestamp = h["webhook-timestamp"].orEmpty().ifEmpty { h["x-webhook-timestamp"].orEmpty() }.ifEmpty { h["x-timestamp"].orEmpty() }
        val signature = h["webhook-signature"].orEmpty().ifEmpty { h["x-webhook-signature"].orEmpty() }.ifEmpty { h["x-signature"].orEmpty() }
        if (deliveryId.isEmpty() || timestamp.isEmpty() || signature.isEmpty()) {
            return WebhookVerify.Rejected("missing_headers", "webhook-id, webhook-timestamp and webhook-signature are required")
        }
        if (!Regex("^\\d+$").matches(timestamp)) return WebhookVerify.Rejected("invalid_timestamp", "webhook-timestamp must be seconds")
        val ts = timestamp.toLongOrNull() ?: return WebhookVerify.Rejected("invalid_timestamp", "webhook-timestamp must be seconds")
        val tsMs = if (timestamp.length >= 13) ts else ts * 1000L
        if (kotlin.math.abs(nowMs - tsMs) > WINDOW_MS) {
            return WebhookVerify.Rejected("timestamp_out_of_range", "webhook timestamp is outside the 5 minute window")
        }
        val secret = secretFor(record.id) ?: return WebhookVerify.Rejected("webhook_disabled", "this webhook has no secret")
        val expected = "sha256=" + Base64.getEncoder().encodeToString(
            hmac(secret, "$timestamp.$deliveryId.$rawBody".toByteArray(Charsets.UTF_8)))
        val matched = signature.split(Regex("\\s+")).filter { it.isNotBlank() }.any { candidate ->
            candidate.startsWith("sha256=") && MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), candidate.toByteArray(Charsets.UTF_8))
        }
        return if (matched) WebhookVerify.Ok(record) else WebhookVerify.Rejected("invalid_signature", "webhook signature did not match")
    }

    /** Returns true when this delivery was already received inside the 7-day window (never re-fire). */
    fun recordReceipt(webhookId: String, deliveryId: String, nowMs: Long = clock()): Boolean = synchronized(receiptLock) {
        pruneReceipts(nowMs)
        val key = "$webhookId|$deliveryId"
        if (receipts.containsKey(key)) return true
        receipts[key] = nowMs
        saveReceipts()
        false
    }

    /** Releases a reserved receipt when dispatch fails transiently, so a retry can be delivered. */
    fun releaseReceipt(webhookId: String, deliveryId: String) = synchronized(receiptLock) {
        val key = "$webhookId|$deliveryId"
        if (receipts.remove(key) != null) saveReceipts()
    }

    private fun pruneReceipts(nowMs: Long) {
        val cutoff = nowMs - RECEIPT_WINDOW_MS
        receipts.entries.removeAll { it.value < cutoff }
    }

    private fun loadReceipts() {
        val f = receiptsFile ?: return
        runCatching {
            if (!f.exists()) return
            val root = JSONObject(f.readText())
            val entries = root.optJSONObject("entries") ?: return
            val cutoff = clock() - RECEIPT_WINDOW_MS
            for (key in entries.keys()) {
                val at = entries.optLong(key, 0L)
                if (at >= cutoff) receipts[key] = at
            }
        }
    }

    private fun saveReceipts() {
        val f = receiptsFile ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val entries = JSONObject()
            receipts.forEach { (k, v) -> entries.put(k, v) }
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(JSONObject().put("version", 1).put("entries", entries).toString())
            if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
        }
    }

    private fun metadata(): MutableList<JSONObject> {
        val arr = runCatching { JSONArray(settings.extra(KEY) ?: "[]") }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.toMutableList()
    }

    private fun freshSecret(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun hmac(secret: String, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(data)
    }

    companion object {
        private const val KEY = "webhooks"
        const val WINDOW_MS = 5 * 60 * 1000L
        const val RECEIPT_WINDOW_MS = 7 * 24 * 60 * 60 * 1000L

        fun recordToJson(r: WebhookRecord): JSONObject = JSONObject()
            .put("id", r.id).put("name", r.name).put("kind", r.kind)
            .put("routineId", r.routineId ?: JSONObject.NULL).put("routineName", r.routineName ?: JSONObject.NULL)
            .put("instruction", r.instruction ?: JSONObject.NULL)
            .put("events", JSONArray(r.events)).put("filter", r.filterJson ?: JSONObject.NULL)
            .put("enabled", r.enabled).put("createdAt", r.createdAt)

        fun recordFrom(o: JSONObject): WebhookRecord? {
            val id = o.optString("id").trim().takeIf { it.isNotEmpty() } ?: return null
            val events = o.optJSONArray("events")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            return WebhookRecord(
                id = id,
                name = o.optString("name").trim().ifEmpty { id },
                kind = o.optString("kind", "instruction"),
                routineId = o.optLong("routineId", 0L).takeIf { it > 0 },
                routineName = o.optString("routineName").takeIf { it.isNotBlank() && o.opt("routineName") != JSONObject.NULL },
                instruction = o.optString("instruction").takeIf { it.isNotBlank() && o.opt("instruction") != JSONObject.NULL },
                events = events,
                filterJson = o.optString("filter").takeIf { it.isNotBlank() && o.opt("filter") != JSONObject.NULL },
                enabled = o.optBoolean("enabled", true),
                createdAt = o.optLong("createdAt", 0L),
            )
        }

        /** Parses a tool/HTTP create payload (accepting common aliases) and creates the webhook with secret shown once. */
        fun createFromJson(store: WebhookStore, input: JSONObject, baseUrl: String): WebhookCreated {
            val name = input.optString("name").trim()
            val routineIdRaw = input.opt("routine_id") ?: input.opt("routineId")
            val routineId = when (routineIdRaw) {
                is Number -> routineIdRaw.toLong()
                is String -> routineIdRaw.trim().toLongOrNull()
                else -> input.optString("routine").trim().toLongOrNull()
            }
            val routineName = input.optString("routine_name").trim().takeIf { it.isNotEmpty() }
                ?: input.optString("routineName").trim().takeIf { it.isNotEmpty() }
                ?: input.optString("routine").trim().takeIf { it.isNotEmpty() && routineIdRaw !is Number && input.optString("routine").trim().toLongOrNull() == null }
            val kind = input.optString("kind").trim().ifEmpty { input.optString("target_kind").trim() }.ifEmpty {
                if (routineId != null || routineName != null) "routine" else "instruction"
            }
            val instruction: String? = listOf("instruction", "prompt", "text").map { input.optString(it).trim() }.firstOrNull { it.isNotEmpty() }
            val events = input.optJSONArray("events")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                ?: input.optJSONArray("event_types")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                ?: input.optString("event_type").trim().takeIf { it.isNotEmpty() }?.let { listOf(it) }
                ?: emptyList()
            val filterJson: String? = when (val f = input.opt("filter")) {
                null, JSONObject.NULL -> null
                is JSONObject -> f.toString()
                is String -> if (f.isBlank()) null else (runCatching { JSONObject(f) }.getOrNull() ?: throw IllegalArgumentException("filter must be a JSON object")).toString()
                else -> throw IllegalArgumentException("filter must be a JSON object")
            }
            return store.create(
                name = name, kind = kind, routineId = routineId, routineName = routineName,
                instruction = instruction, events = events, filterJson = filterJson,
                baseUrl = baseUrl, enabled = input.optBoolean("enabled", true),
            )
        }
    }
}
