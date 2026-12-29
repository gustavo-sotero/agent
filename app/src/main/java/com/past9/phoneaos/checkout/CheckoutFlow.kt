package com.past9.phoneaos.checkout

/**
 * Assisted-checkout state machine. The agent may fill non-secret contact/address fields and navigate, but it can
 * never submit a purchase without a user approval card whose merchant, total and currency came from the page outside
 * the model plus a biometric confirmation. Without a card issuer partner there is no card form and no stored card.
 */
class CheckoutFlow(private val paused: () -> Boolean = { false }, private val clock: () -> Long = { System.currentTimeMillis() }) {
    data class Quote(
        val merchant: String, val totalCents: Int, val currency: String, val items: List<String>,
        val origin: String = "", val pageUrl: String = "", val capturedAt: Long = 0L, val domHash: String = "",
    )
    data class Approval(val id: String, val quote: Quote, val createdAt: Long, val expiresAt: Long, val biometricConfirmed: Boolean, val state: String = "pending")
    enum class Stage { FILL, REVIEW, AWAIT_APPROVAL, MANUAL_PURCHASE, DONE, BLOCKED }
    enum class Event { FILL_NON_SECRET_DONE, QUOTE_CAPTURED, APPROVE, DENY, EXPIRE, CONFIRM_MANUAL_PURCHASE }

    private var stage = Stage.FILL
    private var quote: Quote? = null
    private var approval: Approval? = null
    private var blockedReason: String? = null
    val currentStage: Stage get() = if (paused()) Stage.BLOCKED else stage
    val currentQuote: Quote? get() = quote
    val currentApproval: Approval? get() = approval

    /** True while a pending/approved approval is past its expiry (callers must not prompt biometrics again). */
    fun approvalExpired(): Boolean {
        val a = approval ?: return false
        return (stage == Stage.AWAIT_APPROVAL || stage == Stage.MANUAL_PURCHASE) && clock() > a.expiresAt
    }

    fun apply(event: Event, quote: Quote? = null, approvalId: String = "ap-1", biometric: Boolean = false, ttlMs: Long = 15 * 60_000): Stage {
        if (paused()) { stage = Stage.BLOCKED; blockedReason = "paused"; return stage }
        when (event) {
            Event.FILL_NON_SECRET_DONE -> if (stage == Stage.FILL) stage = Stage.REVIEW
            Event.QUOTE_CAPTURED -> if (stage == Stage.REVIEW && quote != null) {
                this.quote = quote
                approval = Approval(approvalId, quote, clock(), clock() + ttlMs, biometricConfirmed = false)
                blockedReason = null
                stage = Stage.AWAIT_APPROVAL
            }
            Event.APPROVE -> {
                if (stage == Stage.BLOCKED) return stage
                val a = approval
                if (stage == Stage.AWAIT_APPROVAL && a != null && !paused() && clock() <= a.expiresAt && biometric && a.quote == this.quote) {
                    approval = a.copy(state = "approved", biometricConfirmed = true); blockedReason = null; stage = Stage.MANUAL_PURCHASE
                } else if (a != null && clock() > a.expiresAt) {
                    approval = a.copy(state = "expired"); blockedReason = "expired"; stage = Stage.BLOCKED
                } else {
                    approval = a?.copy(state = "denied"); blockedReason = "approval_invalid"; stage = Stage.BLOCKED
                }
            }
            Event.DENY -> { approval = approval?.copy(state = "denied"); blockedReason = "denied"; stage = Stage.BLOCKED }
            Event.EXPIRE -> { approval = approval?.copy(state = "expired"); blockedReason = "expired"; stage = Stage.BLOCKED }
            Event.CONFIRM_MANUAL_PURCHASE -> {
                if (stage == Stage.BLOCKED) return stage
                val a = approval
                if (quote != null && a != null && quote != a.quote) { blockedReason = "quote_mismatch"; stage = Stage.BLOCKED }
                else if (stage == Stage.MANUAL_PURCHASE && a != null && clock() > a.expiresAt) {
                    approval = a.copy(state = "expired"); blockedReason = "expired"; stage = Stage.BLOCKED
                } else if (stage == Stage.MANUAL_PURCHASE && a?.state == "approved" && !paused() && clock() <= a.expiresAt && a.biometricConfirmed && biometric) {
                    blockedReason = null; stage = Stage.DONE
                }
            }
        }
        return stage
    }

    val blocked: String? get() = blockedReason
    val canAutoSubmitPayment: Boolean get() = false
}
