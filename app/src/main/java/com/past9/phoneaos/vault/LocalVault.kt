package com.past9.phoneaos.vault

import com.past9.phoneaos.data.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Phone-only vault core: secrets live encrypted in the app's EncryptedSharedPreferences and are never returned to
 * the model or written to logs/cards. A fill only returns the secret to the local autofill bridge after an exact
 * registered-domain match and first-use per-origin consent; card PAN/CVV data is refused by design.
 */
class LocalVault(private val settings: SettingsStore, private val clock: () -> Long = { System.currentTimeMillis() }) {
    data class Meta(val id: String, val label: String, val origin: String, val kind: String, val createdAt: Long)

    fun list(): List<Meta> = runCatching { JSONArray(settings.extra(META) ?: "[]") }.getOrElse { JSONArray() }.let { arr ->
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { Meta(it.optString("id"), it.optString("label"), it.optString("origin"), it.optString("kind"), it.optLong("createdAt")) } }
    }

    fun put(label: String, origin: String, kind: String, secret: String): Result<Meta> {
        val host = host(origin) ?: return Result.failure(IllegalArgumentException("invalid_input: origin must be an http(s) URL"))
        val k = kind.trim().lowercase().ifBlank { "generic" }
        if (k.any { it.isLetter() } && listOf("card", "pan", "cvv", "cvc", "payment", "credit", "debit").any { it in k }) {
            return Result.failure(IllegalArgumentException("forbidden: card data is never stored"))
        }
        if (k !in ALLOWED_KINDS) return Result.failure(IllegalArgumentException("invalid_input: kind must be login, generic, password, secret or totp"))
        if (secret.isBlank()) return Result.failure(IllegalArgumentException("invalid_input: secret is blank"))
        if (looksLikePan(secret)) return Result.failure(IllegalArgumentException("forbidden: card numbers are never stored"))
        val id = "v-" + java.util.UUID.randomUUID().toString().take(10)
        val m = Meta(id, label, host, k, clock())
        settings.setSecret("vault_secret_$id", secret)
        val arr = JSONArray(settings.extra(META) ?: "[]")
        arr.put(JSONObject().put("id", id).put("label", label).put("origin", host).put("kind", k).put("createdAt", m.createdAt))
        settings.setExtra(META, arr.toString())
        return Result.success(m)
    }

    /** Exact host equality (no substring/suffix trick), otherwise null. First use requires confirmed=true. */
    fun secretForFill(id: String, pageOrigin: String, confirmed: Boolean = false): String? {
        val m = list().firstOrNull { it.id == id } ?: return null
        val h = host(pageOrigin) ?: return null
        if (h != m.origin) return null
        val consent = settings.extra("vault_consent_$h") == "true"
        if (!consent) {
            if (!confirmed) return null
            settings.setExtra("vault_consent_$h", "true")
        }
        return settings.secret("vault_secret_$id")
    }

    /** Records first-use consent for the exact host after the user approved on the phone. */
    fun grantConsent(origin: String): Boolean {
        val h = host(origin) ?: return false
        settings.setExtra("vault_consent_$h", "true")
        return true
    }

    fun hasConsent(origin: String): Boolean = host(origin)?.let { settings.extra("vault_consent_$it") == "true" } == true

    /** TOTP code is born on the phone from the encrypted seed; never stored or sent to a server. */
    fun totp(id: String, nowMs: Long = clock(), periodSec: Int = 30): String? {
        val seed = settings.secret("vault_secret_$id") ?: return null
        val key = base32(seed) ?: return null
        val counter = nowMs / 1000 / periodSec
        val data = ByteArray(8) { if (it == 7) counter.toByte() else (counter shr (8 * (7 - it))).toByte() }
        val mac = Mac.getInstance("HmacSHA1"); mac.init(SecretKeySpec(key, "HmacSHA1"))
        val h = mac.doFinal(data); val o = h[h.size - 1].toInt() and 0x0f
        val binary = ((h[o].toInt() and 0x7f) shl 24) or ((h[o + 1].toInt() and 0xff) shl 16) or
            ((h[o + 2].toInt() and 0xff) shl 8) or (h[o + 3].toInt() and 0xff)
        val code = (binary and 0x7fffffff) % 1_000_000
        return code.toString().padStart(6, '0')
    }

    fun revoke(id: String): Boolean {
        val arr = JSONArray(settings.extra(META) ?: "[]")
        val keep = JSONArray(); var removed = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == id) removed = true else keep.put(o)
        }
        if (!removed) return false
        settings.setExtra(META, keep.toString()); settings.setSecret("vault_secret_$id", null)
        return true
    }

    private fun host(raw: String): String? = hostOf(raw)

    private fun base32(s: String): ByteArray? {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val clean = s.uppercase().replace(" ", "").replace("=", "")
        var buffer = 0; var bits = 0; val out = ArrayList<Byte>()
        for (c in clean) {
            val v = alphabet.indexOf(c); if (v < 0) return null
            buffer = (buffer shl 5) or v; bits += 5
            if (bits >= 8) { bits -= 8; out += ((buffer shr bits) and 0xff).toByte() }
        }
        return out.toByteArray()
    }

    companion object {
        private const val META = "vault_local_meta"
        private val ALLOWED_KINDS = setOf("login", "generic", "password", "secret", "totp")

        /** Exact normalized top-level host of an http(s) URL, or null. Shared with the local fill tool. */
        fun hostOf(raw: String): String? = runCatching {
            val u = URI(raw.trim())
            val scheme = u.scheme?.lowercase()
            if (scheme != "https" && scheme != "http") return null
            u.host?.lowercase()?.trimEnd('.')?.takeIf { it.isNotBlank() }
        }.getOrNull()

        /** A 13-19 digit Luhn-valid number looks like a card PAN and is never accepted as a vault secret. */
        private fun looksLikePan(secret: String): Boolean {
            val digits = secret.filter { it.isDigit() || it == ' ' || it == '-' }.trim()
            if (digits.any { it !in '0'..'9' && it != ' ' && it != '-' }) return false
            val compact = digits.filter { it.isDigit() }
            if (compact.length !in 13..19) return false
            var sum = 0
            var alt = false
            for (i in compact.indices.reversed()) {
                var n = compact[i] - '0'
                if (alt) { n *= 2; if (n > 9) n -= 9 }
                sum += n; alt = !alt
            }
            return sum % 10 == 0
        }
    }
}
