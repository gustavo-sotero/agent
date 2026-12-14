package com.past9.phoneaos.capture

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The one capture destination: an ask is taken exactly once, so the sheet cannot reopen by itself. */
class CaptureNavTest {
    @After fun clear() {
        CaptureNav.take()
    }

    @Test
    fun takingAnAskConsumesIt() {
        CaptureNav.ask("Milk", 1_788_000_000_000)
        val ask = CaptureNav.take()!!
        assertEquals("Milk", ask.text)
        assertEquals(1_788_000_000_000, ask.dueAt)
        assertNull(CaptureNav.take())
    }

    @Test
    fun anEmptyAskIsStillAnAsk() {
        CaptureNav.ask()
        assertEquals(CaptureNav.Ask(), CaptureNav.take())
    }

    @Test
    fun theTextIsCappedAndTheDueIsKept() {
        CaptureNav.ask("x".repeat(5_000), 42)
        val ask = CaptureNav.take()!!
        assertEquals(CaptureNav.MAX_TEXT, ask.text.length)
        assertEquals(42L, ask.dueAt)
    }
}
