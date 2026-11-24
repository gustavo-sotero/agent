package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.TurnRow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Starting fresh keeps what it cleared for the ten second undo: rows, both threads, branch turns and ids. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NewChatTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val g get() = App.graph(ctx)

    @Before fun clean() = runBlocking {
        g.db.chat().clear(); g.db.chat().clearTurns("main"); g.db.chat().clearBranchTurns()
        g.runtime.newChatOnComputer = { chat -> com.past9.phoneaos.remote.RemoteHub.session.value?.newChat(chat) ?: com.past9.phoneaos.remote.NewChatOutcome.NOT_LINKED }
    }

    @Test fun undoRestoresEveryRow() = runBlocking {
        g.db.chat().insert(ChatItem(kind = "user", text = "oi", createdAt = 1))
        g.db.chat().insert(ChatItem(kind = "agent", text = "olá", createdAt = 2))
        val snap = g.runtime.newConversation()!!
        assertEquals(0, g.db.chat().items().size)
        g.runtime.restoreConversation(snap)
        assertEquals(listOf("oi", "olá"), g.db.chat().items().map { it.text })
    }

    @Test fun undoKeepsIdsAndBothThreads() = runBlocking {
        val first = g.db.chat().insert(ChatItem(kind = "user", text = "oi", createdAt = 1))
        g.db.chat().insertTurn(TurnRow(thread = "main", json = "{\"role\":\"user\"}"))
        g.db.chat().insertTurn(TurnRow(thread = "branch-4", json = "{\"role\":\"agent\"}"))
        val snap = g.runtime.newConversation()!!
        assertEquals(0, g.db.chat().turns().size)
        g.runtime.restoreConversation(snap)
        assertEquals(first, g.db.chat().items().single().id)
        assertEquals(setOf("main", "branch-4"), g.db.chat().turns().map { it.thread }.toSet())
    }

    @Test fun aClearNoticeDoesNotSurviveTheUndo() = runBlocking {
        g.runtime.newChatOnComputer = { com.past9.phoneaos.remote.NewChatOutcome.UNREACHABLE }
        val snap = g.runtime.newConversation()!!
        assertEquals(1, g.db.chat().items().count { it.kind == "notice" })
        g.runtime.restoreConversation(snap)
        assertEquals(0, g.db.chat().items().count { it.kind == "notice" })
    }

    @Test fun aSecondNewChatReplacesTheFirstSnapshot() = runBlocking {
        g.db.chat().insert(ChatItem(kind = "user", text = "first", createdAt = 1))
        val first = g.runtime.newConversation()!!
        g.db.chat().insert(ChatItem(kind = "user", text = "second", createdAt = 2))
        g.runtime.newConversation()
        g.runtime.restoreConversation(first)
        // Still the first conversation: the second start's snapshot is the one now held by the live notice.
        assertEquals(listOf("first"), g.db.chat().items().map { it.text })
    }

    @Test fun allStillSeesTheRestoredConversation() = runBlocking {
        g.db.chat().insert(ChatItem(kind = "user", text = "oi", createdAt = 1))
        val snap = g.runtime.newConversation()!!
        assertEquals(0, g.db.chat().all().first().size)
        g.runtime.restoreConversation(snap)
        assertEquals(1, g.db.chat().all().first().size)
    }
}
