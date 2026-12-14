package com.past9.phoneaos

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.CHAT_WINDOW_SIZE
import com.past9.phoneaos.ui.ChatWindow
import com.past9.phoneaos.ui.chatHistoryPosition
import com.past9.phoneaos.ui.chatSearchMatches
import com.past9.phoneaos.ui.initialChatWindow
import com.past9.phoneaos.ui.regenerationPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A long chat is read through a bounded window: no control can widen it past one page, no jump can leave the
 * history, and the position line always tells the truth.
 */
class ChatHistoryTest {
    private fun item(id: Long, kind: String = if (id % 2 == 0L) "user" else "agent", text: String = "message $id") =
        ChatItem(id = id, kind = kind, text = text)

    @Test
    fun windowNeverExceedsOnePageAndStaysInsideTheHistory() {
        val latest = ChatWindow(0, 0).latest(900)
        assertEquals(780, latest.start)
        assertEquals(900, latest.endExclusive)
        assertEquals(CHAT_WINDOW_SIZE, latest.size)
        assertTrue(latest.sticks(900))

        val beginning = latest.beginning(900)
        assertEquals(0, beginning.start)
        assertEquals(CHAT_WINDOW_SIZE, beginning.endExclusive)
        assertFalse(beginning.sticks(900))

        // Earlier and Later meet in the middle without overlapping or leaving a gap.
        val middle = beginning.later(900)
        assertEquals(120, middle.start)
        assertEquals(240, middle.endExclusive)
        val back = middle.earlier()
        assertEquals(0, back.start)
        assertEquals(120, back.endExclusive)

        // Both ends clamp.
        assertEquals(ChatWindow(0, 120), back.earlier())
        assertEquals(ChatWindow(780, 900), ChatWindow(780, 900).later(900))
    }

    @Test
    fun emptyAndShortChatsAreExact() {
        assertEquals(ChatWindow(0, 0), ChatWindow(0, 0).latest(0))
        assertEquals(ChatWindow(0, 0), ChatWindow(0, 0).beginning(0))
        assertEquals(0, ChatWindow(0, 0).later(0).size)
        val short = ChatWindow(0, 0).latest(7)
        assertEquals(ChatWindow(0, 7), short)
        assertEquals(ChatWindow(0, 7), short.beginning(7))
    }

    @Test
    fun aroundIsCentredAndClampedToBothEnds() {
        assertEquals(ChatWindow(440, 560), ChatWindow.around(500, 900))
        assertEquals(ChatWindow(0, 120), ChatWindow.around(10, 900))
        assertEquals(ChatWindow(780, 900), ChatWindow.around(890, 900))
        // Never wider than a page, never outside a short history.
        val tiny = ChatWindow.around(3, 5)
        assertEquals(0, tiny.start)
        assertEquals(5, tiny.endExclusive)
        assertEquals(CHAT_WINDOW_SIZE, ChatWindow.around(500, 900).size)
    }

    @Test
    fun unreadAnchorOpensABoundedWindowNearTheUnreadMessage() {
        val at = initialChatWindow(total = 900, unreadIndex = 500)
        assertEquals(CHAT_WINDOW_SIZE, at.size)
        assertTrue("the unread message is inside the opening window", 500 in at.start until at.endExclusive)
        assertFalse("an unread anchor does not stick to the tail", at.sticks(900))

        val oldest = initialChatWindow(total = 900, unreadIndex = 0)
        assertEquals(ChatWindow(0, 120), oldest)

        // Nothing unread: the newest page, sticking so arrivals show up.
        val newest = initialChatWindow(total = 900)
        assertEquals(ChatWindow(780, 900), newest)
        assertTrue(newest.sticks(900))

        // An out-of-range anchor is ignored rather than crashing the screen.
        assertEquals(newest, initialChatWindow(total = 900, unreadIndex = 900))
    }

    @Test
    fun positionLineNamesTheShownSlice() {
        assertEquals(781, chatHistoryPosition(900, ChatWindow(780, 900)).first)
        assertEquals(900, chatHistoryPosition(900, ChatWindow(780, 900)).last)
        assertEquals(900, chatHistoryPosition(900, ChatWindow(780, 900)).total)
        val empty = chatHistoryPosition(0, ChatWindow(0, 0))
        assertEquals(0, empty.first)
        assertEquals(0, empty.last)
    }

    @Test
    fun searchIsBoundedAndKeepsTheOrderOfTheChat() {
        val items = (1L..400L).map { item(it, text = if (it % 3 == 0L) "the gate again $it" else "something else $it") }
        val hits = chatSearchMatches(items, "GATE")
        assertEquals(50, hits.size)
        assertEquals(listOf(3L, 6L, 9L), hits.take(3).map { it.id })
        assertTrue("matches come in the order they were said", hits.zipWithNext().all { (a, b) -> a.id < b.id })

        assertEquals(emptyList<ChatItem>(), chatSearchMatches(items, "   "))
        assertEquals(1, chatSearchMatches(items, "gate again 399").size)
    }

    /**
     * Step 25: what is drawn grows with the loaded rows. A window that only moves one page would keep drawing the same
     * rows under a control that promises more, which is exactly the dead button the audit found.
     */
    @Test
    fun growingTheSliceReachesTheNewestRowAndClamps() {
        assertEquals(ChatWindow(280, 900), ChatWindow.grownToNewest(280, 900))
        assertEquals(ChatWindow(0, 900), ChatWindow.grownToNewest(-40, 900))
        assertEquals(ChatWindow(0, 0), ChatWindow.grownToNewest(12, 0))
        val grown = ChatWindow.grownToNewest(780, 900)
        assertTrue(780 in grown.start until grown.endExclusive)
        assertTrue("the newest row stays reachable", 899 in grown.start until grown.endExclusive)
        assertEquals(900 - 780, grown.size)
    }

    @Test
    fun regenerationUsesTheLatestEarlierUserMessageWithoutTouchingHistory() {
        val items = listOf(item(1, "user", "first"), item(2, "agent", "answer"), item(3, "user", "second"),
            item(4, "agent", "answer again"), item(5, "agent", "helper says hi"))
        val reply = items[3]
        assertEquals(3L, regenerationPrompt(reply, items)?.id)
        assertEquals(null, regenerationPrompt(items[0], items))
        // The list is untouched: regenerate sends the old words again, it never removes the old answer.
        assertEquals(5, items.size)
    }
}
