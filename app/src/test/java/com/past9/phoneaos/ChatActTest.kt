package com.past9.phoneaos

import com.past9.phoneaos.agent.ActState
import com.past9.phoneaos.agent.ChatAct
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** One button, one identity, one state: what a tap records and how it reads back. */
class ChatActTest {
    private val key = ChatAct.key("1/0/2", "Book a viewing")

    @Test fun anUnknownKeyHasNoState() {
        assertNull(ChatAct.state("", key))
        assertNull(ChatAct.state("""{"acted":{}}""", key))
        assertNull(ChatAct.state("""{"acted":{"other":"x"}}""", key))
    }

    @Test fun malformedMetaHasNoState() {
        assertNull(ChatAct.state("not json", key))
        assertNull(ChatAct.state("""{"acted":"a string"}""", key))
    }

    @Test fun markPreservesEveryOtherKey() {
        val before = JSONObject().put("answer", "Yes").put("dismissed", true).toString()
        val after = JSONObject(ChatAct.mark(before, key, ChatAct.SENT, 1_765_100_000_000L))
        assertEquals("Yes", after.getString("answer"))
        assertTrue(after.getBoolean("dismissed"))
        val st = ChatAct.state(after.toString(), key)
        assertEquals(ActState(ChatAct.SENT, 1_765_100_000_000L), st)
    }

    @Test fun twoButtonsCoexistInOneItem() {
        val a = ChatAct.key("0/1", "Details")
        val b = ChatAct.key("0/2", "Details")
        var meta = ChatAct.mark("{}", a, ChatAct.SENT, 10L)
        meta = ChatAct.mark(meta, b, ChatAct.FAILED, 20L)
        assertEquals(ChatAct.SENT, ChatAct.state(meta, a)?.state)
        assertEquals(ChatAct.FAILED, ChatAct.state(meta, b)?.state)
    }

    @Test fun aLabelWithAColonStaysOneKey() {
        val k = ChatAct.key("0/1", "Move: later")
        val meta = ChatAct.mark("{}", k, ChatAct.SENT, 5L)
        assertEquals(ChatAct.SENT, ChatAct.state(meta, k)?.state)
        assertNull(ChatAct.state(meta, ChatAct.key("0/1", "Move")))
    }

    @Test fun aStaleSendingReadsAsFailed() {
        val fresh = ActState(ChatAct.SENDING, 1_000_000L)
        assertEquals(ChatAct.SENDING, ChatAct.effective(fresh, 1_000_000L + ChatAct.STALE_SENDING_MS))
        assertEquals(ChatAct.FAILED, ChatAct.effective(fresh, 1_000_000L + ChatAct.STALE_SENDING_MS + 1))
        assertNull(ChatAct.effective(null, 1_000_000L))
        assertEquals(ChatAct.SENT, ChatAct.effective(ActState(ChatAct.SENT, 1L), Long.MAX_VALUE))
    }

    @Test fun theStaleCeilingOutlastsTheLongestTurn() {
        // The turn's own watchdog stops it at 45 minutes (TurnWatchdog, AgentLoop): a shorter ceiling would show a
        // live button as failed and let a second tap fork work the first one is still doing.
        assertTrue(ChatAct.STALE_SENDING_MS > 45 * 60_000L)
    }

    @Test fun choiceTextIsTheRawLabel() {
        assertEquals("Book a viewing", ChatAct.choiceText("  Book a viewing "))
    }
}
