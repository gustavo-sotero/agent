package com.past9.phoneaos

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.ChatItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The chat's bounded window and targeted queries: protected rows always survive the limit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatRetentionDaoTest {
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db
    private val day = 24L * 60 * 60 * 1_000
    private val now = 1_800_000_000_000L
    private val old get() = now - 100 * day

    @Before fun clean() = runBlocking { db.chat().clear(); db.chat().clearAllTurns() }
    @After fun tidy() = runBlocking { db.chat().clear(); db.chat().clearAllTurns() }

    @Test
    fun theWindowKeepsTheNewestRowsAndProtectedOnes() = runBlocking {
        db.chat().insert(ChatItem(kind = "user", text = "plain-1", createdAt = old))
        db.chat().insert(ChatItem(kind = "user", text = "plain-2", createdAt = old + 1))
        db.chat().insert(ChatItem(kind = "user", text = "plain-3", createdAt = old + 2))
        val question = db.chat().insert(ChatItem(kind = "question", text = "q", createdAt = old))
        val branch = db.chat().insert(ChatItem(kind = "branch", text = "b", meta = "{\"merged\":false}", createdAt = old))
        db.chat().insert(ChatItem(kind = "branch", text = "merged", meta = "{\"merged\":true}", createdAt = old))
        val answered = db.chat().insert(ChatItem(kind = "notice", text = "a", meta = "{\"autoAnswer\":true}", createdAt = old))
        val recent1 = db.chat().insert(ChatItem(kind = "user", text = "recent-1", createdAt = now))
        val recent2 = db.chat().insert(ChatItem(kind = "agent", text = "recent-2", createdAt = now + 1))

        val window = db.chat().chatWindow(2).first().map { it.id }.toSet()
        assertEquals(setOf(recent1, recent2, question, branch, answered), window)

        // Ordinary old rows behind the window: three plain + the merged branch.
        assertEquals(4, db.chat().olderCount(2).first())
    }

    @Test
    fun targetedQueriesDoNotLoadTheWholeTable() = runBlocking {
        val helper = db.chat().insert(ChatItem(kind = "helper", text = "h", meta = "{\"state\":\"working\"}", createdAt = old))
        db.chat().insert(ChatItem(kind = "activity", text = "step", meta = "{\"helper\":$helper}", createdAt = old))
        db.chat().insert(ChatItem(kind = "user", text = "between", createdAt = old + 5))
        db.chat().insert(ChatItem(kind = "user", text = "branching", meta = "{\"branch\":$helper}", createdAt = old + 6))

        assertEquals(listOf("h"), db.chat().recentHelpers(1).map { it.text })
        assertEquals(listOf("step"), db.chat().activityFor("%\"helper\":$helper%", 5).map { it.text })
        assertEquals(listOf("between"), db.chat().itemsBetween(helper + 1, helper + 3).map { it.text })
        assertEquals(listOf("branching"), db.chat().withMetaLike("%\"branch\":$helper%").map { it.text })
        assertEquals(listOf("h"), db.chat().resumableHelpers().map { it.text })
    }
}
