package com.past9.phoneaos

import com.past9.phoneaos.checkout.CheckoutFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CheckoutFlowTest {
    private val quote = CheckoutFlow.Quote("Loja X", 12990, "BRL", listOf("Café"))

    @Test fun purchaseNeedsBiometricApprovalWithExactQuoteAndNeverAutoSubmits() {
        var now = 1000L
        val f = CheckoutFlow(clock = { now })
        assertFalse(f.canAutoSubmitPayment)
        f.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE); f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = false)
        assertEquals(CheckoutFlow.Stage.AWAIT_APPROVAL, f.currentStage)
        assertEquals(false, f.currentApproval?.biometricConfirmed)
        // A failed APPROVE without biometric blocks and does not leave a stale AWAIT_APPROVAL reason.
        assertEquals(CheckoutFlow.Stage.BLOCKED, f.apply(CheckoutFlow.Event.APPROVE))
        assertEquals("approval_invalid", f.blocked)
        assertEquals(CheckoutFlow.Stage.BLOCKED, f.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        assertEquals("approval_invalid", f.blocked)

        val g = CheckoutFlow(clock = { now })
        g.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE); g.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = false)
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE, g.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        assertEquals(true, g.currentApproval?.biometricConfirmed)
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE, g.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE))
        assertEquals(CheckoutFlow.Stage.DONE, g.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
    }

    @Test fun quoteCapturedForcesBiometricFalseAndManualConfirmNeedsFreshBiometricArgument() {
        val f = CheckoutFlow(clock = { 1000L })
        f.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
        f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        assertEquals(CheckoutFlow.Stage.AWAIT_APPROVAL, f.currentStage)
        assertEquals(false, f.currentApproval?.biometricConfirmed)
        assertEquals(CheckoutFlow.Stage.BLOCKED, f.apply(CheckoutFlow.Event.APPROVE, biometric = false))
        assertEquals("approval_invalid", f.blocked)

        val g = CheckoutFlow(clock = { 1000L })
        g.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
        g.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE, g.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE, g.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE))
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE, g.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = false))
        assertEquals(CheckoutFlow.Stage.DONE, g.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
    }

    @Test fun deniedExpiredMismatchedQuoteAndKillSwitchBlock() {
        var now = 1000L
        val f = CheckoutFlow(clock = { now })
        f.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE); f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        assertEquals(CheckoutFlow.Stage.BLOCKED, f.apply(CheckoutFlow.Event.DENY))
        assertEquals("denied", f.blocked)
        now = 1000L
        val e = CheckoutFlow(clock = { now })
        e.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE); e.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true, ttlMs = 10)
        now += 20
        assertEquals(CheckoutFlow.Stage.BLOCKED, e.apply(CheckoutFlow.Event.APPROVE))
        assertEquals("expired", e.blocked)
        var pause = false
        val k = CheckoutFlow(paused = { pause }, clock = { now })
        k.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE); k.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        pause = true
        assertEquals(CheckoutFlow.Stage.BLOCKED, k.apply(CheckoutFlow.Event.APPROVE))
        val m = CheckoutFlow(clock = { now })
        m.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE); m.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        m.apply(CheckoutFlow.Event.APPROVE, biometric = true)
        assertEquals(CheckoutFlow.Stage.BLOCKED, m.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, quote = CheckoutFlow.Quote("Other", 1, "BRL", listOf()), biometric = true))
        assertEquals("quote_mismatch", m.blocked)
    }

    @Test fun deniedExpiredAndPausedFlowsCannotReachDone() {
        var now = 1000L
        val denied = CheckoutFlow(clock = { now })
        denied.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
        denied.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        assertEquals(CheckoutFlow.Stage.BLOCKED, denied.apply(CheckoutFlow.Event.DENY))
        assertEquals(CheckoutFlow.Stage.BLOCKED, denied.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
        assertEquals("denied", denied.blocked)
        assertFalse(denied.canAutoSubmitPayment)

        val expired = CheckoutFlow(clock = { now })
        expired.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
        expired.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true, ttlMs = 10)
        now += 20
        assertEquals(CheckoutFlow.Stage.BLOCKED, expired.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        assertEquals("expired", expired.blocked)
        assertEquals(CheckoutFlow.Stage.BLOCKED, expired.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
        assertFalse(expired.canAutoSubmitPayment)

        var pause = false
        val paused = CheckoutFlow(paused = { pause }, clock = { now })
        paused.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE); paused.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE, paused.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        pause = true
        assertEquals(CheckoutFlow.Stage.BLOCKED, paused.currentStage)
        assertEquals(CheckoutFlow.Stage.BLOCKED, paused.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
        assertFalse(paused.canAutoSubmitPayment)
    }

    @Test fun expiredApprovedManualPurchaseTransitionsToBlockedExpired() {
        var now = 1000L
        val f = CheckoutFlow(clock = { now })
        f.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
        f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true, ttlMs = 10)
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE, f.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        now += 20
        assertEquals(true, f.approvalExpired())
        assertEquals(CheckoutFlow.Stage.BLOCKED, f.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true))
        assertEquals("expired", f.blocked)
        assertFalse(f.canAutoSubmitPayment)
    }
}
