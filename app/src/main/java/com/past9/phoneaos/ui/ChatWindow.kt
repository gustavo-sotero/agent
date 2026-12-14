package com.past9.phoneaos.ui

import com.past9.phoneaos.data.ChatItem
import org.json.JSONObject

/** How much of a long history is drawn at once, and how far one Beginning/Earlier/Later step moves. */
const val CHAT_WINDOW_SIZE = 120

/** How many matches one search pass returns; a full page means at least one match was not drawn. */
const val SEARCH_LIMIT = 50

/**
 * The slice of the history on screen, as indexes into the full list: `[start, endExclusive)`.
 *
 * A page-sized window (`latest`, `beginning`, `around`) keeps `0 <= start <= endExclusive <= total` and is never wider
 * than one page, so a chat with thousands of messages composes at most 120 rows on arrival. Once the reader asks for
 * older messages the drawn slice grows to the newest row ([grownToNewest]): the page arithmetic below still describes
 * one step, but what is on screen is everything from the pin down.
 */
data class ChatWindow(val start: Int, val endExclusive: Int) {
    val size: Int get() = endExclusive - start

    /** One page above the current window; it ends where the current one starts. At the top it stays put. */
    fun earlier(page: Int = CHAT_WINDOW_SIZE): ChatWindow =
        if (start <= 0) this else ChatWindow((start - page).coerceAtLeast(0), start)

    /** One page below the current window; it starts where the current one ends. At the bottom it stays put. */
    fun later(total: Int, page: Int = CHAT_WINDOW_SIZE): ChatWindow {
        val from = endExclusive.coerceIn(0, total)
        return if (from >= total) this else ChatWindow(from, (from + page).coerceAtMost(total))
    }

    /** The first page of the chat. */
    fun beginning(total: Int, page: Int = CHAT_WINDOW_SIZE): ChatWindow =
        ChatWindow(0, total.coerceIn(0, page))

    /** The last page of the chat. */
    fun latest(total: Int, page: Int = CHAT_WINDOW_SIZE): ChatWindow {
        val end = total.coerceAtLeast(0)
        return ChatWindow((end - page).coerceAtLeast(0), end)
    }

    /** True only while the window reaches the newest message, so new arrivals replace it. */
    fun sticks(total: Int): Boolean = endExclusive >= total

    companion object {
        /**
         * The slice drawn once the reader asks for older messages: from [start] to the newest row. A one-page window
         * that only moves makes "Show older" change a counter and redraw the same rows, which reads as a dead button;
         * the drawn slice grows instead (plan step 25).
         */
        fun grownToNewest(start: Int, total: Int): ChatWindow {
            val end = total.coerceAtLeast(0)
            return ChatWindow(start.coerceIn(0, end), end)
        }

        /** A window centred on [index], never past either end of the chat. */
        fun around(index: Int, total: Int, page: Int = CHAT_WINDOW_SIZE): ChatWindow {
            val maxStart = (total - page).coerceAtLeast(0)
            val start = (index - page / 2).coerceIn(0, maxStart)
            return ChatWindow(start, (start + page).coerceAtMost(total))
        }
    }
}

/** The “1–120 of 900” line under the history controls. Empty chats read 0–0 of 0. */
data class ChatHistoryPosition(val first: Int, val last: Int, val total: Int)

fun chatHistoryPosition(total: Int, window: ChatWindow): ChatHistoryPosition {
    if (total <= 0 || window.size <= 0) return ChatHistoryPosition(0, 0, total.coerceAtLeast(0))
    return ChatHistoryPosition(window.start + 1, window.endExclusive, total)
}

/**
 * Where the chat opens: on the newest page, unless something is still unread, in which case it is anchored so the
 * reading starts a little above that message - still inside one bounded page.
 */
fun initialChatWindow(total: Int, unreadIndex: Int? = null, page: Int = CHAT_WINDOW_SIZE): ChatWindow =
    if (unreadIndex == null || unreadIndex !in 0 until total) ChatWindow(0, 0).latest(total, page)
    else ChatWindow.around((unreadIndex - 8).coerceAtLeast(0), total, page)

/** The user row a Regenerate resumes: the answer's quoted row when it has one, else the previous user row. */
fun regenerationPrompt(item: ChatItem, items: List<ChatItem>): ChatItem? {
    val byId = items.associateBy { it.id }
    val quoted = runCatching { JSONObject(item.meta).optLong("replyTo") }.getOrNull()
    val row = quoted?.takeIf { it > 0 }?.let { byId[it] }?.takeIf { it.kind == "user" }
    return row ?: items.lastOrNull { it.id < item.id && it.kind == "user" }
}

/**
 * History search over what is loaded: at most [limit] matches, in the order they were said. Bounded so a huge
 * transcript can never produce an unbounded result list; the screen discloses the cap.
 */
fun chatSearchMatches(items: List<ChatItem>, query: String, limit: Int = SEARCH_LIMIT): List<ChatItem> {
    val q = query.trim()
    if (q.isEmpty()) return emptyList()
    return items.asSequence().filter { it.kind == "user" || it.kind == "agent" || it.kind == "report" }
        .filter { it.text.contains(q, ignoreCase = true) }.take(limit).toList()
}

/**
 * A term for `ChatDao.search`, which runs a SQL `LIKE ... ESCAPE '\'`: the wildcards the user typed stay characters
 * instead of turning "100%" into everything. The backslash is doubled first so an escape stays one character.
 */
fun chatSearchTerm(term: String): String = term.trim()
    .replace("\\", "\\\\")
    .replace("%", "\\%")
    .replace("_", "\\_")
