package com.past9.phoneaos.checkout

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/**
 * Assisted-checkout state machine. The agent may fill non-secret contact/address fields and navigate, but it can
 * never submit a purchase without a user approval card whose merchant, total and currency came from the page outside
 * the model plus a biometric confirmation. Navigation accepts only a same-origin path/URL, the captured URL, or an
 * explicitly user-confirmed http(s) URL. Without a card issuer partner there is no card form and no stored card.
 *
 * Canonical stages: CAPTURED -> APPROVED -> FILLED -> NAVIGATION -> AWAITING_MANUAL_PURCHASE -> RECEIPT.
 * Legacy stage/event names stay in the enums so older persisted snapshots remain readable; the flow itself always
 * produces the canonical stages.
 */
class CheckoutFlow(
    private val paused: () -> Boolean = { false },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Quote(
        val merchant: String, val totalCents: Int, val currency: String, val items: List<String>,
        val origin: String = "", val pageUrl: String = "", val capturedAt: Long = 0L, val domHash: String = "",
    )
    data class Approval(val id: String, val quote: Quote, val createdAt: Long, val expiresAt: Long, val biometricConfirmed: Boolean, val state: String = "pending")
    enum class Stage {
        FILL, REVIEW, AWAIT_APPROVAL, MANUAL_PURCHASE, DONE, BLOCKED,
        CAPTURED, APPROVED, FILLED, NAVIGATION, AWAITING_MANUAL_PURCHASE, RECEIPT,
    }
    enum class Event {
        FILL_NON_SECRET_DONE, QUOTE_CAPTURED, APPROVE, DENY, EXPIRE, CONFIRM_MANUAL_PURCHASE,
        NAVIGATE, NAVIGATION, NAVIGATION_DONE, NAVIGATION_COMPLETE, READY_MANUAL_PURCHASE, MANUAL_PURCHASE_READY,
    }

    private var stage = Stage.FILL
    private var quote: Quote? = null
    private var approval: Approval? = null
    private var blockedReason: String? = null
    private var navigationTarget: String? = null
    private var onChange: (() -> Unit)? = null

    val currentStage: Stage get() = if (paused()) Stage.BLOCKED else stage
    val currentQuote: Quote? get() = quote
    val currentApproval: Approval? get() = approval
    val navigationUrl: String? get() = navigationTarget

    /** Internal: the session store registers its persistence hook here. */
    internal fun bindOnChange(listener: () -> Unit) { onChange = listener }

    private fun changed() {
        runCatching { onChange?.invoke() }
    }

    /** True while a pending/approved approval is past its expiry (callers must not prompt biometrics again). */
    fun approvalExpired(): Boolean {
        val a = approval ?: return false
        val relevant = stage in setOf(
            Stage.AWAIT_APPROVAL, Stage.MANUAL_PURCHASE, Stage.CAPTURED, Stage.APPROVED,
            Stage.FILLED, Stage.NAVIGATION, Stage.AWAITING_MANUAL_PURCHASE,
        )
        return relevant && clock() > a.expiresAt
    }

    fun apply(
        event: Event,
        quote: Quote? = null,
        approvalId: String = "ap-1",
        biometric: Boolean = false,
        ttlMs: Long = 15 * 60_000,
        url: String? = null,
        userConfirmed: Boolean = false,
    ): Stage {
        try {
            if (paused()) { stage = Stage.BLOCKED; blockedReason = "paused"; return stage }
            when (event) {
                Event.FILL_NON_SECRET_DONE -> when (stage) {
                    Stage.FILL, Stage.REVIEW, Stage.APPROVED, Stage.FILLED -> stage = Stage.FILLED
                    else -> Unit
                }
                Event.QUOTE_CAPTURED -> if (quote != null && stage in setOf(Stage.FILL, Stage.REVIEW, Stage.FILLED, Stage.APPROVED)) {
                    this.quote = quote
                    approval = Approval(approvalId, quote, clock(), clock() + ttlMs, biometricConfirmed = false)
                    blockedReason = null
                    navigationTarget = null
                    stage = Stage.CAPTURED
                }
                Event.APPROVE -> {
                    if (stage == Stage.BLOCKED) return stage
                    val a = approval
                    if ((stage == Stage.CAPTURED || stage == Stage.AWAIT_APPROVAL) && a != null && !paused() && clock() <= a.expiresAt && biometric && a.quote == this.quote) {
                        approval = a.copy(state = "approved", biometricConfirmed = true); blockedReason = null; stage = Stage.APPROVED
                    } else if (a != null && clock() > a.expiresAt) {
                        approval = a.copy(state = "expired"); blockedReason = "expired"; stage = Stage.BLOCKED
                    } else {
                        approval = a?.copy(state = "denied"); blockedReason = "approval_invalid"; stage = Stage.BLOCKED
                    }
                }
                Event.DENY -> { approval = approval?.copy(state = "denied"); blockedReason = "denied"; stage = Stage.BLOCKED }
                Event.EXPIRE -> { approval = approval?.copy(state = "expired"); blockedReason = "expired"; stage = Stage.BLOCKED }
                Event.NAVIGATE, Event.NAVIGATION -> {
                    if (stage != Stage.FILLED) {
                        blockedReason = "navigation_invalid_stage"; stage = Stage.BLOCKED
                    } else {
                        val checked = validateNavigation(url.orEmpty(), userConfirmed)
                        val target = checked.first
                        val error = checked.second
                        if (target == null || error != null) {
                            blockedReason = error ?: "navigation_invalid_url"; stage = Stage.BLOCKED
                        } else {
                            navigationTarget = target
                            blockedReason = null
                            stage = Stage.NAVIGATION
                        }
                    }
                }
                Event.NAVIGATION_DONE, Event.NAVIGATION_COMPLETE, Event.READY_MANUAL_PURCHASE, Event.MANUAL_PURCHASE_READY -> if (stage == Stage.NAVIGATION) {
                    blockedReason = null
                    stage = Stage.AWAITING_MANUAL_PURCHASE
                }
                Event.CONFIRM_MANUAL_PURCHASE -> {
                    if (stage == Stage.BLOCKED) return stage
                    val a = approval
                    if (quote != null && a != null && quote != a.quote) { blockedReason = "quote_mismatch"; stage = Stage.BLOCKED }
                    else if (stage == Stage.AWAITING_MANUAL_PURCHASE || stage == Stage.MANUAL_PURCHASE) {
                        if (a != null && clock() > a.expiresAt) {
                            approval = a.copy(state = "expired"); blockedReason = "expired"; stage = Stage.BLOCKED
                        } else if (a?.state == "approved" && !paused() && clock() <= a.expiresAt && a.biometricConfirmed && biometric) {
                            blockedReason = null; stage = Stage.RECEIPT
                        }
                    }
                }
            }
            return stage
        } finally {
            changed()
        }
    }

    /** Validates and records a navigation target; same-origin path/URL, captured URL or user-confirmed URL only. */
    fun navigate(url: String, userConfirmed: Boolean = false): Stage =
        apply(Event.NAVIGATE, url = url, userConfirmed = userConfirmed)

    fun completeNavigation(): Stage = apply(Event.NAVIGATION_DONE)

    /** Validates [raw] against the captured origin; returns (resolvedUrl, errorCode). */
    fun validateNavigation(raw: String, userConfirmed: Boolean = false): Pair<String?, String?> {
        val target = raw.trim()
        if (target.isEmpty() || target.any { it.isWhitespace() } || target.any { it.isISOControl() }) return null to "navigation_invalid_url"
        if (CheckoutContact.looksLikeCardNumber(target)) return null to "navigation_invalid_url"
        val q = quote
        val capturedOrigin = normalizeOrigin(q?.origin.orEmpty()).lowercase(Locale.US)
        val capturedUrl = q?.pageUrl?.trim().orEmpty()
        if (target.startsWith("/")) {
            if (target.startsWith("//") || target.contains("\\")) return null to "navigation_invalid_url"
            val origin = capturedOrigin.takeIf { it.isNotBlank() } ?: originOf(capturedUrl).lowercase(Locale.US).takeIf { it.isNotBlank() }
                ?: return null to "navigation_invalid_url"
            return origin + target to null
        }
        val uri = runCatching { URI(target) }.getOrNull() ?: return null to "navigation_invalid_url"
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null to "navigation_invalid_url"
        if (scheme != "http" && scheme != "https") return null to "navigation_invalid_url"
        if (uri.rawUserInfo != null) return null to "navigation_invalid_url"
        val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return null to "navigation_invalid_url"
        val defaultPort = if (scheme == "https") 443 else 80
        val port = if (uri.port > 0 && uri.port != defaultPort) ":${uri.port}" else ""
        val targetOrigin = "$scheme://$host$port"
        if (capturedOrigin.isNotBlank() && targetOrigin == capturedOrigin) return target to null
        if (capturedUrl.isNotBlank() && target == capturedUrl) return target to null
        if (userConfirmed) return target to null
        return null to "navigation_cross_origin"
    }

    /** Non-secret snapshot used by encrypted session persistence; never contains contact/card values. */
    fun snapshotJson(): JSONObject {
        val out = JSONObject()
            .put("version", 1)
            .put("stage", stage.name)
            .put("navigationTarget", navigationTarget ?: JSONObject.NULL)
        blockedReason?.let { out.put("blocked", it) }
        quote?.let { q ->
            out.put("quote", JSONObject()
                .put("merchant", q.merchant).put("totalCents", q.totalCents).put("currency", q.currency)
                .put("items", JSONArray(q.items)).put("origin", q.origin).put("pageUrl", q.pageUrl)
                .put("capturedAt", q.capturedAt).put("domHash", q.domHash))
            out.put("quoteHash", q.domHash)
        }
        approval?.let { a ->
            out.put("approval", JSONObject()
                .put("id", a.id).put("createdAt", a.createdAt).put("expiresAt", a.expiresAt)
                .put("biometricConfirmed", a.biometricConfirmed).put("state", a.state)
                .put("quoteHash", a.quote.domHash))
        }
        return out
    }

    val blocked: String? get() = blockedReason
    val canAutoSubmitPayment: Boolean get() = false

    companion object {
        fun fromSnapshot(
            api: JSONObject?,
            paused: () -> Boolean = { false },
            clock: () -> Long = { System.currentTimeMillis() },
        ): CheckoutFlow? {
            if (api == null) return null
            val restoredStage = runCatching { Stage.valueOf(api.optString("stage", "FILL")) }.getOrNull() ?: return null
            val qJson = api.optJSONObject("quote")
            val restoredQuote = qJson?.let { q ->
                val merchant = q.optString("merchant").trim()
                val currency = q.optString("currency").trim()
                val origin = q.optString("origin").trim()
                val pageUrl = q.optString("pageUrl").trim()
                val domHash = q.optString("domHash").trim().lowercase(Locale.US)
                val cents = q.optInt("totalCents", 0)
                if (merchant.isEmpty() || currency.isEmpty() || origin.isEmpty() || pageUrl.isEmpty()) return null
                if (cents <= 0 || !Regex("^[0-9a-f]{64}$").matches(domHash)) return null
                val pageOrigin = originOf(pageUrl).lowercase(Locale.US)
                if (pageOrigin.isBlank() || pageOrigin != origin.lowercase(Locale.US)) return null
                if (api.optString("quoteHash").trim().lowercase(Locale.US) != domHash) return null
                Quote(
                    merchant = merchant,
                    totalCents = cents,
                    currency = currency,
                    items = strings(q.optJSONArray("items")),
                    origin = origin,
                    pageUrl = pageUrl,
                    capturedAt = q.optLong("capturedAt", 0L),
                    domHash = domHash,
                )
            }
            val aJson = api.optJSONObject("approval")
            val restoredApproval = if (aJson != null && restoredQuote != null) {
                if (aJson.optString("quoteHash").trim().lowercase(Locale.US) != restoredQuote.domHash) return null
                Approval(
                    id = aJson.optString("id", "ap-1"),
                    quote = restoredQuote,
                    createdAt = aJson.optLong("createdAt", 0L),
                    expiresAt = aJson.optLong("expiresAt", 0L),
                    biometricConfirmed = aJson.optBoolean("biometricConfirmed", false),
                    state = aJson.optString("state", "pending"),
                )
            } else null
            val flow = CheckoutFlow(paused = paused, clock = clock)
            flow.stage = restoredStage
            flow.quote = restoredQuote
            flow.approval = restoredApproval
            flow.blockedReason = api.optString("blocked").takeIf { it.isNotBlank() && !api.isNull("blocked") }
            flow.navigationTarget = api.optString("navigationTarget").takeIf { it.isNotBlank() && !api.isNull("navigationTarget") }
            return flow
        }

        private fun strings(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotEmpty() } }
        }

        private fun originOf(url: String): String = runCatching {
            val s = url.trim()
            if (s.isEmpty()) return@runCatching ""
            val uri = URI(if (s.contains("://")) s else "https://$s")
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return@runCatching ""
            if (scheme != "http" && scheme != "https") return@runCatching ""
            if (uri.rawUserInfo != null) return@runCatching ""
            val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return@runCatching ""
            val defaultPort = if (scheme == "https") 443 else 80
            if (uri.port > 0 && uri.port != defaultPort) "$scheme://$host:${uri.port}" else "$scheme://$host"
        }.getOrDefault("")

        private fun normalizeOrigin(raw: String): String {
            val s = raw.trim()
            if (s.isEmpty() || s.any { it.isWhitespace() }) return ""
            val uri = runCatching { URI(s) }.getOrNull() ?: return ""
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return ""
            if (scheme != "http" && scheme != "https") return ""
            if (uri.rawUserInfo != null) return ""
            val path = uri.rawPath.orEmpty()
            if (path.isNotEmpty() && path != "/") return ""
            if (uri.rawQuery != null || uri.rawFragment != null) return ""
            val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return ""
            val defaultPort = if (scheme == "https") 443 else 80
            if (uri.port > 0 && uri.port != defaultPort) return "$scheme://$host:${uri.port}"
            return "$scheme://$host"
        }
    }
}

/** Shared user-visible checkout wording, outside the model and free of contact/card values. */
object CheckoutCopy {
    fun capturedAtText(ms: Long): String =
        if (ms > 0) runCatching { java.time.Instant.ofEpochMilli(ms).toString() }.getOrDefault(ms.toString()) else "unknown"

    fun approvalCard(quote: CheckoutFlow.Quote): List<String> {
        val items = if (quote.items.isEmpty()) "-" else quote.items.joinToString(", ")
        return listOf(
            "Purchase at ${quote.merchant}.",
            "Total ${CheckoutQuotes.totalLine(quote)}; items: $items.",
            "Captured from ${quote.origin.ifBlank { quote.pageUrl }} at ${capturedAtText(quote.capturedAt)} (page DOM SHA-256 ${quote.domHash.ifBlank { "unavailable" }}).",
            "The agent never submits a payment or stores card data. Approving lets you complete the payment yourself in the merchant's private form.",
        )
    }

    fun confirmCard(quote: CheckoutFlow.Quote): List<String> {
        val items = if (quote.items.isEmpty()) "-" else quote.items.joinToString(", ")
        return listOf(
            "Confirm you paid ${quote.merchant} ${CheckoutQuotes.totalLine(quote)} yourself in the merchant's private form.",
            "Captured from ${quote.origin.ifBlank { quote.pageUrl }} at ${capturedAtText(quote.capturedAt)}; items: $items.",
            "The agent never submits payments; this only records a manual-purchase receipt.",
        )
    }
}
