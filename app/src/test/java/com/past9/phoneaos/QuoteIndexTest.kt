package com.past9.phoneaos

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.quoteMap
import com.past9.phoneaos.ui.screens.quotedFor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The indexed quote lookup answers exactly what the per-item rule answered, for every id. */
class QuoteIndexTest {
    private fun items(): List<ChatItem> = (1L..200L).map { id ->
        val kind = when (id % 7) {
            0L, 4L -> "user"
            1L -> "agent"
            2L -> "report"
            else -> if (id % 2 == 0L) "agent" else "user"
        }
        val replyTo = (id * 7) % 60 + 1
        val meta = JSONObject()
        if (replyTo < id) meta.put("replyTo", replyTo)
        if (id % 11 == 0L) meta.put("late", true)
        if (id % 13 == 0L) meta.put("branch", id - 1)
        ChatItem(id = id, kind = kind, text = "m$id", meta = meta.toString())
    }

    @Test
    fun theMapMatchesEveryPerItemAnswer() {
        val list = items()
        val byId = list.associateBy { it.id }
        val map = quoteMap(list, byId)
        for (item in list) {
            assertEquals("id ${item.id}", quotedFor(item, list, byId), map[item.id])
        }
        // Not a vacuous pass: at least one message really carries a quote.
        assertTrue(map.isNotEmpty())
    }
}
