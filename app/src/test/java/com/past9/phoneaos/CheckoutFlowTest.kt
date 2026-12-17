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
        assertEquals(CheckoutFlow.Stage.AWAIT_APPROVAL, f.apply(CheckoutFlow.Event.APPROVE))
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE, f.apply(CheckoutFlow.Event.APPROVE, biometric = true))
        assertEquals(CheckoutFlow.Stage.DONE, f.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE))
    }

    @Test fun deniedExpiredMismatchedQuoteAndKillSwitchBlock() {
        var now = 1000L
        val f = CheckoutFlow(clock = { now })
        f.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE); f.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        assertEquals(CheckoutFlow.Stage.BLOCKED, f.apply(CheckoutFlow.Event.DENY))
        now = 1000L
        val e = CheckoutFlow(clock = { now })
        e.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE); e.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true, ttlMs = 10)
        now += 20
        assertEquals(CheckoutFlow.Stage.BLOCKED, e.apply(CheckoutFlow.Event.APPROVE))
        var pause = false
        val k = CheckoutFlow(paused = { pause }, clock = { now })
        k.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE); k.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        pause = true
        assertEquals(CheckoutFlow.Stage.BLOCKED, k.apply(CheckoutFlow.Event.APPROVE))
        val m = CheckoutFlow(clock = { now })
        m.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE); m.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote, biometric = true)
        m.apply(CheckoutFlow.Event.APPROVE)
        assertEquals(CheckoutFlow.Stage.BLOCKED, m.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, quote = CheckoutFlow.Quote("Other", 1, "BRL", listOf())))
    }
}
