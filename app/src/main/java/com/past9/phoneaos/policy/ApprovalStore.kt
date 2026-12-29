package com.past9.phoneaos.policy

import com.past9.phoneaos.data.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Local approval records for actions that ask (offline and no-server use). An approval is hash-bound to the exact
 * redacted action, expires (default 900s, timeout deny unless cancel), and a grant is consumed once at execution.
 * Nothing secret is ever stored or rendered here: secret-shaped fields are rejected before the record is created.
 */
class ApprovalStore(private val settings: SettingsStore, private val clock: () -> Long = { System.currentTimeMillis() }) {
    data class Approval(val id: String, val tool: String, val action: String, val actionHash: String, val state: String, val nonce: String, val createdAt: Long, val expiresAt: Long, val decidedAt: Long? = null, val consumedAt: Long? = null)

    @Synchronized fun list(state: String? = null): List<Approval> {
        val now = clock()
        val all = load().map { if (it.state == "pending" && it.expiresAt <= now) it.copy(state = "expired") else it }
        save(all)
        return all.filter { state == null || it.state == state }
    }

    @Synchronized fun create(tool: String, action: JSONObject, ttlSeconds: Int = 900): Result<Approval> {
        if (containsSecret(action)) return Result.failure(IllegalArgumentException("secret_forbidden: approval payloads never carry secrets"))
        val ttl = ttlSeconds.coerceIn(60, 86400)
        val now = clock()
        val redacted = action.toString()
        val id = "ap-" + java.util.UUID.randomUUID().toString().take(12)
        val nonce = java.util.UUID.randomUUID().toString()
        val hash = hash(id, tool, redacted)
        val a = Approval(id, tool, redacted, hash, "pending", nonce, now, now + ttl * 1000L)
        save(load() + a)
        return Result.success(a)
    }

    @Synchronized fun respond(id: String, decision: String, now: Long = clock()): Result<Approval> {
        if (decision != "approve" && decision != "deny") return Result.failure(IllegalArgumentException("invalid_input: decision must be approve or deny"))
        val all = load().toMutableList()
        val i = all.indexOfFirst { it.id == id }
        if (i < 0) return Result.failure(IllegalArgumentException("not_found: no such approval"))
        val a = all[i]
        if (a.state != "pending") return Result.failure(IllegalArgumentException("conflict: approval is ${a.state}"))
        val updated = if (a.expiresAt <= now) a.copy(state = "expired") else a.copy(state = if (decision == "approve") "approved" else "denied", decidedAt = now)
        all[i] = updated; save(all)
        return if (updated.state == "expired") Result.failure(IllegalArgumentException("approval_expired: approval expired")) else Result.success(updated)
    }

    /** Consumes an approved grant once; the action hash must match exactly. */
    @Synchronized fun consume(id: String, action: JSONObject, now: Long = clock()): Boolean {
        val all = load().toMutableList()
        val i = all.indexOfFirst { it.id == id }
        if (i < 0) return false
        val a = all[i]
        if (a.state != "approved" || a.expiresAt <= now || a.consumedAt != null) return false
        if (a.actionHash != hash(a.id, a.tool, action.toString())) return false
        all[i] = a.copy(state = "consumed", consumedAt = now); save(all)
        return true
    }

    private fun isSecretKey(k: String): Boolean {
        val words = k.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        val banned = setOf("password", "passwd", "passphrase", "secret", "token", "cvv", "cvc", "csc", "pan", "otp", "totp", "card", "pin")
        if (words.any { it in banned }) return true
        val compact = k.lowercase()
        return listOf("password", "passphrase", "secret", "token", "creditcard", "cardnumber", "securitycode", "onetimecode", "cvv", "cvc").any { compact.contains(it) } ||
            compact == "pan" || compact == "otp" || compact == "totp" || compact == "pin"
    }

    private fun containsSecret(o: JSONObject): Boolean {
        for (k in o.keys()) {
            if (isSecretKey(k)) return true
            when (val v = o.opt(k)) {
                is JSONObject -> if (containsSecret(v)) return true
                is JSONArray -> for (i in 0 until v.length()) {
                    val item = v.opt(i)
                    if (item is JSONObject && containsSecret(item)) return true
                }
            }
        }
        return false
    }

    /** Copy of an action with every secret-shaped key removed or masked, safe to persist as a redacted approval action. */
    fun redacted(o: JSONObject): JSONObject {
        val out = JSONObject()
        for (k in o.keys()) {
            if (isSecretKey(k)) continue
            if (k.lowercase() in setOf("headers", "env", "environment") && o.opt(k) is JSONObject) {
                out.put(k, maskContainer(o.optJSONObject(k)!!))
                continue
            }
            val v = o.opt(k)
            out.put(k, when (v) {
                is JSONObject -> redacted(v)
                is JSONArray -> JSONArray().also { a ->
                    for (i in 0 until v.length()) a.put(redactValue(v.opt(i)))
                }
                else -> v
            })
        }
        return out
    }

    private fun maskContainer(o: JSONObject): JSONObject = JSONObject().also { out ->
        for (k in o.keys()) out.put(k, "***")
    }

    private fun redactValue(v: Any?): Any? = when (v) {
        is JSONObject -> redacted(v)
        is JSONArray -> JSONArray().also { a -> for (i in 0 until v.length()) a.put(redactValue(v.opt(i))) }
        else -> v
    }

    private fun hash(id: String, tool: String, action: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest("$id|$tool|$action".toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun load(): List<Approval> {
        val arr = runCatching { JSONArray(settings.extra(KEY) ?: "[]") }.getOrElse { JSONArray() }
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                Approval(o.optString("id"), o.optString("tool"), o.optString("action"), o.optString("actionHash"), o.optString("state"), o.optString("nonce"),
                    o.optLong("createdAt"), o.optLong("expiresAt"), o.optLong("decidedAt").takeIf { it > 0 }, o.optLong("consumedAt").takeIf { it > 0 })
            }
        }
    }

    private fun save(all: List<Approval>) {
        val arr = JSONArray()
        for (a in all) arr.put(JSONObject().put("id", a.id).put("tool", a.tool).put("action", a.action).put("actionHash", a.actionHash).put("state", a.state)
            .put("nonce", a.nonce).put("createdAt", a.createdAt).put("expiresAt", a.expiresAt).put("decidedAt", a.decidedAt ?: 0).put("consumedAt", a.consumedAt ?: 0))
        settings.setExtra(KEY, arr.toString())
    }

    companion object { private const val KEY = "autonomy_approvals" }
}
