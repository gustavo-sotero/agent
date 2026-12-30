package com.past9.phoneaos.checkout

import com.past9.phoneaos.data.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Assisted-checkout sessions. Bounded, and persisted to encrypted settings as a versioned JSON document with only
 * non-secret session ids, card row ids, quote metadata/hashes, stage and approval expiry. Restoring a session never
 * bypasses the biometric gate: approval and manual-purchase confirmation still require a fresh biometric proof.
 * Card data is never accepted or stored.
 */
class CheckoutSessionStore(
    settings: SettingsStore? = null,
    private val max: Int = 16,
    private val idGen: () -> String = { "co-" + UUID.randomUUID().toString().take(8) },
    private val paused: () -> Boolean = { false },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val sessions = ConcurrentHashMap<String, CheckoutFlow>()
    private val cardItems = ConcurrentHashMap<String, Long>()
    private val order = ArrayDeque<String>()
    @Volatile private var bound: SettingsStore? = settings
    @Volatile private var pauseCheck: () -> Boolean = paused

    init { restore() }

    /** Rebinds the kill-switch check used by this store's new and restored flow sessions. */
    fun bindPaused(provider: () -> Boolean) {
        pauseCheck = provider
    }

    /**
     * Attaches the encrypted settings store used for persistence (the process-wide shared store is bound by the
     * runtime/UI). Re-binding to another store reloads sessions from that store.
     */
    @Synchronized
    fun attach(settings: SettingsStore) {
        if (bound === settings) return
        bound = settings
        sessions.clear(); cardItems.clear(); order.clear()
        restore()
    }

    @Synchronized
    fun newSession(flow: CheckoutFlow): String {
        val id = idGen()
        flow.bindOnChange { persist() }
        sessions[id] = flow
        order.addLast(id)
        while (sessions.size > max) {
            val old = order.pollFirst() ?: break
            sessions.remove(old)
            cardItems.remove(old)
        }
        persist()
        return id
    }

    fun get(id: String): CheckoutFlow? = sessions[id]

    /** Chat activity row id for the visible checkout approval card; kept with the encrypted session record. */
    @Synchronized
    fun setCardItem(id: String, itemId: Long) {
        if (itemId > 0) { cardItems[id] = itemId; persist() }
    }
    fun cardItem(id: String): Long? = cardItems[id]
    fun size(): Int = sessions.size

    @Synchronized
    fun clear() {
        sessions.clear(); cardItems.clear(); order.clear()
        bound?.let { runCatching { it.setSecretNow(PERSIST_KEY, null) }.onFailure { e -> if (e is kotlinx.coroutines.CancellationException) throw e } }
        bound?.setSecret(PERSIST_KEY, null)
    }

    @Synchronized
    private fun persist() {
        val store = bound ?: return
        val root = JSONObject().put("version", 1)
        val arr = JSONArray()
        val seen = LinkedHashSet<String>()
        for (id in order) if (sessions.containsKey(id)) seen += id
        for (id in sessions.keys) if (id !in seen) seen += id
        for (id in seen) {
            val flow = sessions[id] ?: continue
            val record = JSONObject().put("id", id).put("flow", flow.snapshotJson())
            cardItems[id]?.let { record.put("cardItemId", it) }
            arr.put(record)
        }
        root.put("sessions", arr)
        runCatching { store.setSecretNow(PERSIST_KEY, root.toString()) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }

    @Synchronized
    private fun restore() {
        val store = bound ?: return
        val raw = runCatching { store.secret(PERSIST_KEY) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (root.optInt("version", 1) != 1) return
        val arr = root.optJSONArray("sessions") ?: return
        for (i in 0 until arr.length()) {
            if (sessions.size >= max) break
            val rec = arr.optJSONObject(i) ?: continue
            val id = rec.optString("id").takeIf { it.isNotBlank() } ?: continue
            if (sessions.containsKey(id)) continue
            val flow = CheckoutFlow.fromSnapshot(rec.optJSONObject("flow"), paused = { pauseCheck() }, clock = clock) ?: continue
            flow.bindOnChange { persist() }
            sessions[id] = flow
            order.addLast(id)
            val card = rec.optLong("cardItemId", 0L)
            if (card > 0L) cardItems[id] = card
        }
    }

    fun snapshotJson(): JSONObject = JSONObject().put("version", 1).put("sessions", JSONArray().also { arr ->
        for ((id, flow) in sessions) {
            val rec = JSONObject().put("id", id).put("flow", flow.snapshotJson())
            cardItems[id]?.let { rec.put("cardItemId", it) }
            arr.put(rec)
        }
    })

    companion object {
        const val PERSIST_KEY = "checkout_sessions_v1"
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
