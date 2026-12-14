package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.chatSearchTerm
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Whole-chat search runs a SQL `LIKE ... ESCAPE '\'` (plan step 25). These cases pin the two rules the UI promises: what
 * the user typed is a phrase, not a pattern, and only messages are searched (button records, notices and questions are
 * not "the chat" the search range talks about).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatSearchEscapeTest {
    private fun db() = AppDb.inMemory(ApplicationProvider.getApplicationContext<android.content.Context>())

    @Test fun aPercentMatchesTheSignItselfNotEveryMessage() = runBlocking {
        val db = db()
        db.chat().insert(ChatItem(kind = "user", text = "how much is 100% cotton"))
        db.chat().insert(ChatItem(kind = "agent", text = "the discount reached 100% today"))
        db.chat().insert(ChatItem(kind = "user", text = "only 100 cotton, no blend"))
        val hits = db.chat().search(chatSearchTerm("100%"))
        assertEquals(2, hits.size)
        assertTrue(hits.all { it.text.contains("100%") })
    }

    @Test fun anUnderscoreStaysACharacter() = runBlocking {
        val db = db()
        db.chat().insert(ChatItem(kind = "user", text = "where is file_name kept"))
        db.chat().insert(ChatItem(kind = "agent", text = "fileName lives in the export"))
        val hits = db.chat().search(chatSearchTerm("file_name"))
        assertEquals(1, hits.size)
        assertEquals("where is file_name kept", hits.single().text)
    }

    @Test fun aBackslashIsSearchedAsABackslash() = runBlocking {
        val db = db()
        db.chat().insert(ChatItem(kind = "user", text = "open C:\\temp for me"))
        db.chat().insert(ChatItem(kind = "agent", text = "opened C:temp instead"))
        val hits = db.chat().search(chatSearchTerm("C:\\temp"))
        assertEquals(1, hits.size)
        assertEquals("open C:\\temp for me", hits.single().text)
    }

    @Test fun onlyMessagesAreSearchedNotUiRecords() = runBlocking {
        val db = db()
        db.chat().insert(ChatItem(kind = "user", text = "the rota for next week"))
        db.chat().insert(ChatItem(kind = "agent", text = "here is the rota"))
        db.chat().insert(ChatItem(kind = "report", text = "rota report: 3 shifts"))
        db.chat().insert(ChatItem(kind = "choice", text = "the rota for next week"))
        db.chat().insert(ChatItem(kind = "activity", text = "rota run finished"))
        db.chat().insert(ChatItem(kind = "branch", text = "rota branch"))
        db.chat().insert(ChatItem(kind = "question", text = "which rota?"))
        val hits = db.chat().search(chatSearchTerm("rota"))
        assertEquals(listOf("user", "agent", "report"), hits.map { it.kind })
    }

    @Test fun theLimitCapsTheNewestMatches() = runBlocking {
        val db = db()
        repeat(5) { i -> db.chat().insert(ChatItem(kind = "user", text = "note $i about rent")) }
        val hits = db.chat().search(chatSearchTerm("rent"), limit = 3)
        assertEquals(listOf("note 2 about rent", "note 3 about rent", "note 4 about rent"), hits.map { it.text })
    }
}
