package com.past9.phoneaos

import com.past9.phoneaos.checkout.CheckoutFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckoutFlowTest {
    private val quote = CheckoutFlow.Quote(
        "Loja X", 12990, "BRL", listOf("Café"),
        origin = "https://loja.example", pageUrl = "https://loja.example/checkout",
        capturedAt = 1_700_000_000_000L, domHash = "a".repeat(64),
    )

    @Test fun purchaseFlowsThroughCapturedApprovedFilledNavigationAwaitingAndReceiptStages() {
        var now = 1000L
        val f = CheckoutFlow(clock = { now })
        assertFalse(f.canAutoSubmitPayment)
        assertEquals(CheckoutFlow.Stage.CAPTURED, f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true))
        assertEquals(false, f.currentApproval?.biometricConfirmed)
        assertEquals(CheckoutFlow.Stage.APPROVED, f.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        assertEquals(true, f.currentApproval?.biometricConfirmed)
        assertEquals(CheckoutFlow.Stage.FILLED, f.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE))
        assertEquals(CheckoutFlow.Stage.NAVIGATION, f.navigate("/payment", userConfirmed = false))
        assertEquals("https://loja.example/payment", f.navigationUrl)
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE, f.completeNavigation())
        // Fresh biometric is still required at the manual-purchase confirmation step.
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE, f.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = false))
        assertEquals(CheckoutFlow.Stage.RECEIPT, f.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
        assertFalse(f.canAutoSubmitPayment)
    }

    @Test fun purchaseNeedsBiometricApprovalWithExactQuoteAndNeverAutoSubmits() {
        val now = 1000L
        val f = CheckoutFlow(clock = { now })
        f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = false)
        assertEquals(CheckoutFlow.Stage.CAPTURED, f.currentStage)
        assertEquals(false, f.currentApproval?.biometricConfirmed)
        // A failed APPROVE without biometric blocks and does not leave a stale pending approval reason.
        assertEquals(CheckoutFlow.Stage.BLOCKED, f.apply(CheckoutFlow.Event.APPROVE))
        assertEquals("approval_invalid", f.blocked)
        assertEquals(CheckoutFlow.Stage.BLOCKED, f.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        assertEquals("approval_invalid", f.blocked)

        val g = CheckoutFlow(clock = { now })
        g.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = false)
        assertEquals(CheckoutFlow.Stage.APPROVED, g.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        assertEquals(true, g.currentApproval?.biometricConfirmed)
        assertEquals(CheckoutFlow.Stage.FILLED, g.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE))
        // Direct confirmation before navigating/awaiting manual purchase is not a bypass.
        assertEquals(CheckoutFlow.Stage.FILLED, g.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
    }

    @Test fun quoteCapturedForcesBiometricFalseAndManualConfirmNeedsFreshBiometricArgument() {
        val f = CheckoutFlow(clock = { 1000L })
        f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        assertEquals(CheckoutFlow.Stage.CAPTURED, f.currentStage)
        assertEquals(false, f.currentApproval?.biometricConfirmed)
        assertEquals(CheckoutFlow.Stage.BLOCKED, f.apply(CheckoutFlow.Event.APPROVE, biometric = false))
        assertEquals("approval_invalid", f.blocked)

        val g = CheckoutFlow(clock = { 1000L })
        g.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        assertEquals(CheckoutFlow.Stage.APPROVED, g.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        g.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
        assertEquals(CheckoutFlow.Stage.NAVIGATION, g.navigate(quote.pageUrl))
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE, g.completeNavigation())
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE, g.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE))
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE, g.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = false))
        assertEquals(CheckoutFlow.Stage.RECEIPT, g.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
    }

    @Test fun navigationAllowsSameOriginCapturedUrlAndExplicitUserConfirmedUrlOnly() {
        fun filled(): CheckoutFlow {
            val f = CheckoutFlow(clock = { 1000L })
            f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote)
            f.apply(CheckoutFlow.Event.APPROVE, biometric = true)
            f.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
            return f
        }
        assertEquals(CheckoutFlow.Stage.NAVIGATION, filled().navigate("/cart/payment?step=2"))
        val captured = filled()
        assertEquals(CheckoutFlow.Stage.NAVIGATION, captured.navigate("https://loja.example/checkout"))
        assertEquals("https://loja.example/checkout", captured.navigationUrl)
        val cross = filled()
        assertEquals(CheckoutFlow.Stage.BLOCKED, cross.navigate("https://evil.example/pay"))
        assertEquals("navigation_cross_origin", cross.blocked)
        val confirmed = filled()
        assertEquals(CheckoutFlow.Stage.NAVIGATION, confirmed.navigate("https://other.example/pay", userConfirmed = true))
        assertEquals("https://other.example/pay", confirmed.navigationUrl)
        val proto = filled()
        assertEquals(CheckoutFlow.Stage.BLOCKED, proto.navigate("//evil.example/pay"))
        assertEquals("navigation_invalid_url", proto.blocked)
        val script = filled()
        assertEquals(CheckoutFlow.Stage.BLOCKED, script.navigate("javascript:alert(1)"))
        assertEquals("navigation_invalid_url", script.blocked)
        val card = filled()
        assertEquals(CheckoutFlow.Stage.BLOCKED, card.navigate("/pay?pan=4111111111111111"))
        assertEquals("navigation_invalid_url", card.blocked)
        // Navigation is only available after approval + fill.
        val early = CheckoutFlow(clock = { 1000L })
        early.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote)
        assertEquals(CheckoutFlow.Stage.BLOCKED, early.navigate("/pay"))
        assertEquals("navigation_invalid_stage", early.blocked)
        assertNull(filled().navigationUrl)
    }

    @Test fun deniedExpiredMismatchedQuoteAndKillSwitchBlock() {
        var now = 1000L
        val f = CheckoutFlow(clock = { now })
        f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        assertEquals(CheckoutFlow.Stage.BLOCKED, f.apply(CheckoutFlow.Event.DENY))
        assertEquals("denied", f.blocked)
        now = 1000L
        val e = CheckoutFlow(clock = { now })
        e.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true, ttlMs = 10)
        now += 20
        assertEquals(CheckoutFlow.Stage.BLOCKED, e.apply(CheckoutFlow.Event.APPROVE))
        assertEquals("expired", e.blocked)
        var pause = false
        val k = CheckoutFlow(paused = { pause }, clock = { now })
        k.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        pause = true
        assertEquals(CheckoutFlow.Stage.BLOCKED, k.apply(CheckoutFlow.Event.APPROVE))
        val m = CheckoutFlow(clock = { now })
        m.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        m.apply(CheckoutFlow.Event.APPROVE, biometric = true)
        m.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
        m.navigate(quote.pageUrl)
        m.completeNavigation()
        assertEquals(CheckoutFlow.Stage.BLOCKED, m.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, quote = CheckoutFlow.Quote("Other", 1, "BRL", listOf()), biometric = true))
        assertEquals("quote_mismatch", m.blocked)
    }

    @Test fun deniedExpiredAndPausedFlowsCannotReachReceipt() {
        var now = 1000L
        val denied = CheckoutFlow(clock = { now })
        denied.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        assertEquals(CheckoutFlow.Stage.BLOCKED, denied.apply(CheckoutFlow.Event.DENY))
        assertEquals(CheckoutFlow.Stage.BLOCKED, denied.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
        assertEquals("denied", denied.blocked)
        assertFalse(denied.canAutoSubmitPayment)

        val expired = CheckoutFlow(clock = { now })
        expired.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true, ttlMs = 10)
        now += 20
        assertEquals(CheckoutFlow.Stage.BLOCKED, expired.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        assertEquals("expired", expired.blocked)
        assertEquals(CheckoutFlow.Stage.BLOCKED, expired.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
        assertFalse(expired.canAutoSubmitPayment)

        var pause = false
        val paused = CheckoutFlow(paused = { pause }, clock = { now })
        paused.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        assertEquals(CheckoutFlow.Stage.APPROVED, paused.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        paused.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
        paused.navigate(quote.pageUrl)
        paused.completeNavigation()
        pause = true
        assertEquals(CheckoutFlow.Stage.BLOCKED, paused.currentStage)
        assertEquals(CheckoutFlow.Stage.BLOCKED, paused.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
        assertFalse(paused.canAutoSubmitPayment)
    }

    @Test fun expiredApprovedManualPurchaseTransitionsToBlockedExpired() {
        var now = 1000L
        val f = CheckoutFlow(clock = { now })
        f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true, ttlMs = 10)
        assertEquals(CheckoutFlow.Stage.APPROVED, f.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        f.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
        f.navigate(quote.pageUrl)
        f.completeNavigation()
        now += 20
        assertEquals(true, f.approvalExpired())
        assertEquals(CheckoutFlow.Stage.BLOCKED, f.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
        assertEquals("expired", f.blocked)
        assertFalse(f.canAutoSubmitPayment)
    }

    @Test fun snapshotRoundTripPreservesQuoteStagesExpiryAndNavigationWithoutSecrets() {
        val f = CheckoutFlow(clock = { 1000L })
        f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, ttlMs = 60_000)
        f.apply(CheckoutFlow.Event.APPROVE, biometric = true)
        f.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
        f.navigate("/pay")
        val snap = f.snapshotJson()
        assertFalse(snap.toString().contains("Ana"))
        assertFalse(snap.toString().contains("4111111111111111"))
        val restored = CheckoutFlow.fromSnapshot(snap, clock = { 1000L })!!
        assertEquals(CheckoutFlow.Stage.NAVIGATION, restored.currentStage)
        assertEquals(quote, restored.currentQuote)
        assertEquals("https://loja.example/pay", restored.navigationUrl)
        assertEquals("approved", restored.currentApproval?.state)
        // Restored approval still requires a fresh biometric argument for manual confirmation.
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE, restored.completeNavigation())
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE, restored.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = false))
        assertEquals(CheckoutFlow.Stage.RECEIPT, restored.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
    }

    @Test fun snapshotWithTamperedQuoteOrApprovalHashIsRejected() {
        val f = CheckoutFlow(clock = { 1000L })
        f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, ttlMs = 60_000)
        f.apply(CheckoutFlow.Event.APPROVE, biometric = true)
        val snap = f.snapshotJson()
        assertNotNull(CheckoutFlow.fromSnapshot(snap, clock = { 1000L }))

        val wrongQuoteHash = org.json.JSONObject(snap.toString()).put("quoteHash", "0".repeat(64))
        assertNull(CheckoutFlow.fromSnapshot(wrongQuoteHash, clock = { 1000L }))

        val wrongApproval = org.json.JSONObject(snap.toString())
        wrongApproval.getJSONObject("approval").put("quoteHash", "1".repeat(64))
        assertNull(CheckoutFlow.fromSnapshot(wrongApproval, clock = { 1000L }))

        val wrongDom = org.json.JSONObject(snap.toString())
        wrongDom.getJSONObject("quote").put("domHash", "2".repeat(64))
        assertNull(CheckoutFlow.fromSnapshot(wrongDom, clock = { 1000L }))
    }
}
