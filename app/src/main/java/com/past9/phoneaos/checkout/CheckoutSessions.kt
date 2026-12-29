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
    private val cardItems = ConcurrentHashMap<String, Long>()
    private val order = ArrayDeque<String>()

    @Synchronized
    fun newSession(flow: CheckoutFlow): String {
        val id = idGen()
        sessions[id] = flow
        order.addLast(id)
        while (sessions.size > max) {
            val old = order.pollFirst() ?: break
            sessions.remove(old)
            cardItems.remove(old)
        }
        return id
    }

    fun get(id: String): CheckoutFlow? = sessions[id]

    /** Chat activity row id for the visible checkout approval card; kept in memory with the session only. */
    fun setCardItem(id: String, itemId: Long) { if (itemId > 0) cardItems[id] = itemId }
    fun cardItem(id: String): Long? = cardItems[id]
    fun size(): Int = sessions.size

    @Synchronized
    fun clear() {
        sessions.clear(); cardItems.clear(); order.clear()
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

    fun totalLine(quote: CheckoutFlow.Quote): String = MoneyFormat.formatMoney(quote.totalCents, quote.currency)
}
