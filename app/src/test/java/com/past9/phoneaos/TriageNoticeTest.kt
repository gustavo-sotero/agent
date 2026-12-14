package com.past9.phoneaos

import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.inbox.InboxTriage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TriageNoticeTest {
    private fun item(id: Long, title: String) = InboxItemRow(id = id, source = "notification", sourceRef = "n$id", title = title, receivedAt = 1L, createdAt = 1L)

    @Test fun `blank why says nothing`() {
        val items = listOf(item(1, "Bank"))
        val advice = mapOf(1L to InboxTriage.Advice("normal", "  ", ""))
        assertNull(InboxTriage.notice(items, advice))
    }

    @Test fun `the first human reason becomes one notification`() {
        val items = listOf(item(1, "Bank"), item(2, "Shop"))
        val advice = mapOf(2L to InboxTriage.Advice("high", "Payment due today", "Pay it"))
        assertEquals("Shop" to "Payment due today", InboxTriage.notice(items, advice))
    }

    @Test fun `unparsed items are ignored`() {
        val items = listOf(item(1, "Bank"))
        assertNull(InboxTriage.notice(items, emptyMap()))
    }
}
