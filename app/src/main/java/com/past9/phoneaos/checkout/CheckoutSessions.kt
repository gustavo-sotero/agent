package com.past9.phoneaos.checkout

import org.json.JSONObject
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory assisted-checkout sessions. Bounded and never persisted: only non-secret quote metadata and the
 * flow stage live here; card data is never accepted or stored.
 */
class CheckoutSessionStore(private val max: Int = 16, private val idGen: () -> String = { "co-" + UUID.randomUUID().toString().take(8) }) {
    private val sessions = ConcurrentHashMap<String, CheckoutFlow>()
    private val order = ArrayDeque<String>()

    @Synchronized
    fun newSession(flow: CheckoutFlow): String {
        val id = idGen()
        sessions[id] = flow
        order.addLast(id)
        while (sessions.size > max) {
            val old = order.pollFirst() ?: break
            sessions.remove(old)
        }
        return id
    }

    fun get(id: String): CheckoutFlow? = sessions[id]
    fun size(): Int = sessions.size

    @Synchronized
    fun clear() {
        sessions.clear(); order.clear()
    }

    companion object {
        val shared = CheckoutSessionStore()
    }
}

object CheckoutQuotes {
    private val SECRET_WORDS = listOf("secret", "password", "passcode", "card", "pan", "cvv", "cvc", "csc", "expiry", "expiration", "security_code", "pin", "payment_token", "card_token", "token")

    /** Refuse any model-supplied secret/card argument: checkout only accepts non-secret quote metadata. */
    fun hasSecretArg(input: JSONObject): Boolean = input.keys().asSequence().any { key ->
        val k = key.lowercase().replace("-", "_")
        k in SECRET_WORDS || SECRET_WORDS.any { w -> w != "pan" && k.contains(w) } || k == "pan"
    }

    fun parseQuote(input: JSONObject): Pair<CheckoutFlow.Quote?, String?> {
        val merchant = input.optString("merchant").trim()
        if (merchant.isEmpty()) return null to "invalid_input: merchant is required."
        val cents = input.optInt("total_cents", -1)
        if (cents <= 0) return null to "invalid_input: total_cents must be a positive integer."
        val currency = input.optString("currency", "USD").trim().uppercase().ifBlank { "USD" }
        if (!Regex("^[A-Z]{3}$").matches(currency)) return null to "invalid_input: currency must be a 3-letter code."
        val itemsRaw = input.opt("items")
        val items = when (itemsRaw) {
            is org.json.JSONArray -> (0 until itemsRaw.length()).mapNotNull { i -> itemsRaw.optString(i).trim().takeIf { it.isNotEmpty() } }
            is String -> itemsRaw.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
            else -> emptyList()
        }.take(40).map { it.take(120) }
        return CheckoutFlow.Quote(merchant.take(200), cents, currency, items) to null
    }

    fun totalLine(quote: CheckoutFlow.Quote): String = String.format(java.util.Locale.US, "%.2f %s", quote.totalCents / 100.0, quote.currency)
}
