package com.past9.phoneaos

import com.past9.phoneaos.system.Gate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shared connection gate admits at most its cap and gives every slot back. */
class GateTest {
    @Test
    fun admitsAtMostTheCapAndReusesTheSlot() {
        val gate = Gate(2)
        assertTrue(gate.enter())
        assertTrue(gate.enter())
        assertFalse(gate.enter())
        gate.leave()
        assertTrue(gate.enter())
        gate.leave()
        gate.leave()
        gate.leave()
        assertTrue(gate.enter())
        gate.leave()
        assertTrue(gate.enter())
    }
}
