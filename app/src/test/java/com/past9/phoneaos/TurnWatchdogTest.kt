package com.past9.phoneaos

import com.past9.phoneaos.agent.Stall
import com.past9.phoneaos.agent.TurnWatchdog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TurnWatchdogTest {
    private var now = 1_000L
    private val watchdog = TurnWatchdog(stallMs = 4 * 60_000, ceilingMs = 45 * 60_000) { now }

    @Test
    fun `no stall before the limit`() {
        watchdog.start()
        now += 4 * 60_000 - 1
        assertNull(watchdog.stall())
    }

    @Test
    fun `stall exactly at the limit`() {
        watchdog.start()
        now += 4 * 60_000
        assertEquals(Stall.NO_PROGRESS, watchdog.stall())
    }

    @Test
    fun `a pulse resets the stall timer`() {
        watchdog.start()
        now += 3 * 60_000
        watchdog.pulse()
        now += 3 * 60_000
        assertNull(watchdog.stall())
    }

    @Test
    fun `the ceiling wins over no progress`() {
        watchdog.start()
        now += 45 * 60_000
        assertEquals(Stall.TOO_LONG, watchdog.stall())
    }

    @Test
    fun `a pause shifts both clocks`() {
        watchdog.start()
        now += 2 * 60_000
        watchdog.pause()
        now += 10 * 60_000
        assertNull(watchdog.stall())
        watchdog.resume()
        assertNull(watchdog.stall())
        now += 2 * 60_000
        assertEquals(Stall.NO_PROGRESS, watchdog.stall())
    }

    @Test
    fun `the ceiling does not count paused time`() {
        watchdog.start()
        now += 44 * 60_000
        watchdog.pause()
        now += 60 * 60_000
        watchdog.resume()
        watchdog.pulse()
        now += 30_000
        assertNull(watchdog.stall())
        now += 31_000
        assertEquals(Stall.TOO_LONG, watchdog.stall())
    }
}
