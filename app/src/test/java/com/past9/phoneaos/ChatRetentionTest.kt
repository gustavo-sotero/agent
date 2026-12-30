package com.past9.phoneaos

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.ChatRetention
import com.past9.phoneaos.data.TurnRow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Retention deletes ordinary chatter and nothing a feature still needs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatRetentionTest {
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db
    private val day = 24L * 60 * 60 * 1_000
    private val now = 1_800_000_000_000L
    private val old get() = now - 100 * day

    @Before fun clean() = runBlocking { db.chat().clear(); db.chat().clearAllTurns() }
    @After fun tidy() = runBlocking { db.chat().clear(); db.chat().clearAllTurns() }

    @Test
    fun cutoffIsNullWhenRetentionIsOff() {
        assertNull(ChatRetention.cutoff(now, 0))
        assertNull(ChatRetention.cutoff(now, -1))
        assertEquals(now - 90 * day, ChatRetention.cutoff(now, 90))
    }

    @Test
    fun pruneKeepsQuestionsBranchesHelpersAndAnsweredForYou() = runBlocking {
        val keep = listOf(
            ChatItem(kind = "question", text = "q", createdAt = old),
            ChatItem(kind = "approval", text = "a", createdAt = old),
            ChatItem(kind = "branch", text = "unmerged", meta = "{\"merged\":false}", createdAt = old),
            ChatItem(kind = "helper", text = "working", meta = "{\"state\":\"working\"}", createdAt = old),
            ChatItem(kind = "helper", text = "interrupted", meta = "{\"state\":\"interrupted\"}", createdAt = old),
            ChatItem(kind = "notice", text = "answered", meta = "{\"autoAnswer\":true}", createdAt = old),
            ChatItem(kind = "user", text = "recent", createdAt = now),
        )
        val gone = listOf(
            ChatItem(kind = "user", text = "old chatter", createdAt = old),
            ChatItem(kind = "branch", text = "merged away", meta = "{\"merged\":true}", createdAt = old),
            ChatItem(kind = "notice", text = "compacted", meta = "{\"v\":1,\"type\":\"compact_marker\"}", createdAt = old),
        )
        (keep + gone).forEach { db.chat().insert(it) }

        assertEquals(3, ChatRetention.prune(db, now, 90))

        val left = db.chat().items()
        assertEquals(keep.size, left.size)
        assertTrue(left.none { it.text == "old chatter" || it.text == "merged away" })
    }

    @Test
    fun pruneKeepsTurnsOfUnmergedBranchesOnly() = runBlocking {
        val unmerged = db.chat().insert(ChatItem(kind = "branch", text = "u", meta = "{\"merged\":false}", createdAt = old))
        val merged = db.chat().insert(ChatItem(kind = "branch", text = "m", meta = "{\"merged\":true}", createdAt = old))
        db.chat().insertTurn(TurnRow(thread = "main", json = "{}", createdAt = old))
        db.chat().insertTurn(TurnRow(thread = "branch-$unmerged", json = "{}", createdAt = old))
        db.chat().insertTurn(TurnRow(thread = "branch-$merged", json = "{}", createdAt = old))

        ChatRetention.prune(db, now, 90)

        val threads = db.chat().turns().map { it.thread }.toSet()
        assertEquals(setOf("branch-$unmerged"), threads)
    }
}
