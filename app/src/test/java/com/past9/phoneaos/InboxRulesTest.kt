package com.past9.phoneaos

import com.past9.phoneaos.data.NotificationRow
import com.past9.phoneaos.inbox.InboxRules
import com.past9.phoneaos.inbox.InboxVerdict
import org.junit.Assert.assertEquals
import org.junit.Test

class InboxRulesTest {

    private fun bank(pkg: String) = NotificationRow(pkg = pkg, app = "Bank", title = "Payment", text = "You paid 20")

    @Test fun mutedAppProducesNoRow() {
        assertEquals(InboxVerdict.Drop, InboxRules.decide(bank("bradesco"), muted = setOf("bradesco")))
    }

    @Test fun anAllowedAppKeepsTheNormalPriority() {
        assertEquals(InboxVerdict.Keep(priority = "normal", why = ""), InboxRules.decide(bank("bradesco"), muted = emptySet()))
    }

    @Test fun muteIsByPackageNotByLabel() {
        assertEquals(InboxVerdict.Keep(priority = "normal", why = ""), InboxRules.decide(bank("com.bradesco"), muted = setOf("bradesco")))
    }

    /**
     * A mute taken from an item whose raw notification row was already pruned stores the label; the
     * same app must still be silenced when it posts again.
     */
    @Test fun aMuteStoredAsTheDisplayLabelStillDrops() {
        assertEquals(InboxVerdict.Drop, InboxRules.decide(bank("com.bradesco"), muted = setOf("Bank")))
    }

    @Test fun theStoredReferenceKeepsThePackage() {
        val n = bank("com.bradesco")
        assertEquals("com.bradesco", InboxRules.packageOf(InboxRules.ref(n)))
    }
}
