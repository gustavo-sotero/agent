package com.past9.phoneaos.checkout

import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.guardian.LocalGuardian
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.ServerRoute
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/**
 * Persists a user-confirmed manual checkout receipt. The receipt is stored locally as an encrypted manual
 * guardian entry (source `user_confirmed_manual_purchase`); when a personal server is configured it is also
 * indexed as plain text metadata in the personal library with a stable idempotency key. Only non-secret quote
 * metadata is accepted: card/PAN/CVV/expiry/OTP fields and card-like values are rejected, never stored/logged.
 */
class CheckoutReceipts(
    private val settings: SettingsStore,
    private val link: ServerLink? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Saved(
        val localId: String? = null,
        val libraryIndexed: Boolean = false,
        val receipt: JSONObject? = null,
        val error: String? = null,
        /** Explicit non-secret tracking record shown on the order tracking card. */
        val tracking: JSONObject? = null,
    ) {
        val ok: Boolean get() = localId != null && receipt != null && error == null
    }

    suspend fun save(receipt: JSONObject): Saved {
        val clean = sanitize(receipt) ?: return Saved(error = if (CheckoutQuotes.hasSecretArg(receipt)) "sensitive_data_rejected" else "invalid_receipt")
        val merchant = clean.optString("merchant")
        val cents = clean.optInt("totalCents")
        val currency = clean.optString("currency")
        val items = strings(clean.optJSONArray("items"))
        val source = clean.optString("source")
        val amount = MoneyFormat.formatAmount(cents, currency)
        val note = buildString {
            append("source=").append(source)
            append("; total=").append(amount).append(' ').append(currency)
            clean.optString("origin").takeIf { it.isNotBlank() }?.let { append("; origin=").append(it.take(200)) }
            clean.optString("pageUrl").takeIf { it.isNotBlank() }?.let { append("; page=").append(it.take(300)) }
            clean.optString("domHash").takeIf { it.isNotBlank() }?.let { append("; domHash=").append(it) }
            if (items.isNotEmpty()) append("; items=").append(items.joinToString(", ").take(360))
            append("; cardDataStored=false")
        }.take(900)
        // LocalGuardian parses its amount as a 2-decimal string into minor units; keep amountCents equal to the
        // quote's minor units while the note/total text uses the currency's real exponent.
        val guardianAmount = String.format(Locale.US, "%d.%02d", cents / 100, cents % 100)
        val entry = LocalGuardian(settings, clock).add(
            kind = "receipt",
            name = merchant,
            amount = guardianAmount,
            currency = currency,
            note = note,
        ).getOrElse { return Saved(error = it.message ?: "guardian_save_failed") }
        var indexed = false
        var libraryItemId: String? = null
        val server = link
        if (server != null && server.configured) {
            val body = libraryBody(clean, items)
            val raw = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    ServerRoute(server).call("POST", "/library/items", body, key = libraryKey(clean))
                }
            }.getOrNull()
            val parsed = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            indexed = parsed != null && !parsed.has("error") && parsed.optBoolean("ok", true)
            if (indexed) {
                libraryItemId = parsed?.optJSONObject("item")?.optString("id")?.takeIf { it.isNotBlank() }
                    ?: parsed?.optString("id")?.takeIf { it.isNotBlank() }
            }
        }
        val receiptId = libraryKey(clean)
        val tracking = trackingRecord(clean, receiptId, entry.id, libraryItemId)
        clean.put("receiptId", receiptId)
        clean.put("tracking", tracking)
        return Saved(localId = entry.id, libraryIndexed = indexed, receipt = clean, error = null, tracking = tracking)
    }

    /** Explicit tracking card record; only non-secret quote/provenance metadata and local/server ids. */
    fun trackingRecord(clean: JSONObject, receiptId: String, guardianId: String?, libraryItemId: String?): JSONObject {
        val out = JSONObject()
            .put("source", clean.optString("source"))
            .put("merchant", clean.optString("merchant"))
            .put("totalMinor", clean.optInt("totalCents"))
            .put("currency", clean.optString("currency"))
            .put("capturedOrigin", clean.optString("origin"))
            .put("receiptId", receiptId)
        if (!libraryItemId.isNullOrBlank()) out.put("libraryItemId", libraryItemId)
        if (!guardianId.isNullOrBlank()) out.put("guardianId", guardianId)
        return out
    }

    /** Allowlisted receipt fields only; refuses secret/card arguments and card-like values. */
    fun sanitize(receipt: JSONObject): JSONObject? {
        if (CheckoutQuotes.hasSecretArg(receipt)) return null
        val merchant = receipt.optString("merchant").trim().take(200)
        if (merchant.isEmpty()) return null
        val cents = receipt.optInt("totalCents", -1)
        if (cents <= 0) return null
        val currency = receipt.optString("currency").trim().uppercase(Locale.US)
        if (!Regex("^[A-Z]{3}$").matches(currency)) return null
        val items = strings(receipt.optJSONArray("items")).map { CheckoutContact.clean(it, 120) }.filter { it.isNotEmpty() }.distinct().take(40)
        val source = receipt.optString("source").trim()
        if (source != SOURCE) return null
        val origin = receipt.optString("origin").trim().take(300)
        val normalizedOrigin = normalizeOrigin(origin) ?: return null
        if (normalizedOrigin != origin.lowercase(Locale.US)) return null
        val pageUrl = receipt.optString("pageUrl").trim().take(2000)
        val pageOrigin = originOf(pageUrl) ?: return null
        if (pageOrigin != origin.lowercase(Locale.US)) return null
        val capturedAtRaw = receipt.optLong("capturedAt", 0L)
        if (capturedAtRaw <= 0L || capturedAtRaw > clock() + 5 * 60_000L) return null
        val domHashRaw = receipt.optString("domHash").trim().lowercase(Locale.US)
        if (!Regex("^[0-9a-f]{64}$").matches(domHashRaw)) return null
        val values = listOf(merchant, currency, source, origin, pageUrl, domHashRaw) + items
        if (values.any { CheckoutContact.looksLikeCardNumber(it) }) return null
        val quote = CheckoutFlow.Quote(merchant, cents, currency, items, origin, pageUrl, capturedAtRaw, domHashRaw)
        val out = JSONObject()
            .put("merchant", merchant)
            .put("total", CheckoutQuotes.totalLine(quote))
            .put("totalCents", cents)
            .put("currency", currency)
            .put("items", JSONArray(items))
            .put("source", source)
            .put("manual", true)
            .put("cardDataStored", false)
        out.put("origin", origin)
        out.put("pageUrl", pageUrl)
        out.put("capturedAt", capturedAtRaw)
        out.put("domHash", domHashRaw)
        return out
    }

    fun libraryBody(clean: JSONObject, items: List<String> = strings(clean.optJSONArray("items"))): JSONObject {
        val lines = buildList {
            add("Order receipt")
            add("Merchant: ${clean.optString("merchant")}")
            add("Total: ${clean.optString("total")}")
            add("Source: ${clean.optString("source")}")
            clean.optString("origin").takeIf { it.isNotBlank() }?.let { add("Origin: $it") }
            clean.optString("pageUrl").takeIf { it.isNotBlank() }?.let { add("Page: $it") }
            if (clean.optLong("capturedAt", 0L) > 0L) add("Captured: ${clean.optLong("capturedAt")}")
            clean.optString("domHash").takeIf { it.isNotBlank() }?.let { add("DOM SHA-256: $it") }
            if (items.isNotEmpty()) add("Items: ${items.joinToString(", ")}")
            add("Card data stored: false")
        }
        return JSONObject()
            .put("text", lines.joinToString("\n").take(4000))
            .put("title", ("Receipt: " + clean.optString("merchant")).take(120))
            .put("origin", "page")
            .put("sensitive", false)
    }

    private fun strings(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optString(i).trim().takeIf { it.isNotEmpty() } }
    }

    companion object {
        const val SOURCE = "user_confirmed_manual_purchase"

        /** Builds the plain receipt payload for a captured quote; caller still persists it via [save]. */
        fun receiptFor(quote: CheckoutFlow.Quote): JSONObject = JSONObject()
            .put("merchant", quote.merchant).put("total", CheckoutQuotes.totalLine(quote))
            .put("totalCents", quote.totalCents).put("currency", quote.currency)
            .put("items", JSONArray(quote.items)).put("source", SOURCE)
            .put("origin", quote.origin).put("pageUrl", quote.pageUrl)
            .put("capturedAt", quote.capturedAt).put("domHash", quote.domHash)

        private fun originOf(url: String): String? = runCatching {
            if (!url.startsWith("http://") && !url.startsWith("https://")) return@runCatching null
            val uri = java.net.URI(url)
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return@runCatching null
            if (scheme != "http" && scheme != "https") return@runCatching null
            if (uri.rawUserInfo != null) return@runCatching null
            val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return@runCatching null
            val defaultPort = if (scheme == "https") 443 else 80
            val port = if (uri.port > 0 && uri.port != defaultPort) ":${uri.port}" else ""
            "$scheme://$host$port"
        }.getOrNull()

        private fun normalizeOrigin(raw: String): String? {
            val s = raw.trim().lowercase(Locale.US)
            if (s.any { it.isWhitespace() }) return null
            val u = originOf(s) ?: return null
            val uri = runCatching { java.net.URI(s) }.getOrNull() ?: return null
            if (uri.rawQuery != null || uri.rawFragment != null) return null
            val path = uri.rawPath.orEmpty()
            if (path.isNotEmpty() && path != "/") return null
            return u
        }

        fun libraryKey(clean: JSONObject): String {
            val stable = JSONObject()
                .put("merchant", clean.optString("merchant"))
                .put("totalCents", clean.optInt("totalCents"))
                .put("currency", clean.optString("currency"))
                .put("items", clean.optJSONArray("items") ?: JSONArray())
                .put("source", clean.optString("source"))
                .toString()
            val digest = MessageDigest.getInstance("SHA-256").digest(stable.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            return "checkout-receipt-" + digest.take(32)
        }
    }
}
