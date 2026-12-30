package com.past9.phoneaos.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.FakePhone
import com.past9.phoneaos.ScriptedProvider
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.TurnRow
import com.past9.phoneaos.say
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdleCompactionTest {
    private lateinit var ctx: Context
    private val settings get() = App.graph(ctx).settings
    private val db get() = App.graph(ctx).db

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings.resetAll()
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
        settings.setExtra("idle_compact_seen", null)
        runBlocking { db.chat().clear(); db.chat().clearAllTurns() }
    }

    private fun runtime(reply: String) = AgentRuntime(ctx, db, settings,
        CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { ScriptedProvider(say(reply)) })

    @Test fun tooRecentOrToggleOffDoesNothing() = runBlocking {
        val now = System.currentTimeMillis()
        db.chat().insert(ChatItem(kind = "user", text = "hi", createdAt = now - 60 * 60_000L))
        db.chat().insertTurn(TurnRow(thread = "main", json = "{}"))
        assertFalse(IdleCompaction.maybeCompact(runtime("summary"), ctx, now))
        db.chat().clear(); db.chat().insert(ChatItem(kind = "user", text = "old", createdAt = now - 3 * 60 * 60_000L))
        db.chat().insertTurn(TurnRow(thread = "main", json = "{}"))
        settings.setUxHelpers(false)
        assertFalse(IdleCompaction.maybeCompact(runtime("summary"), ctx, now))
    }

    @Test fun successSavesStoryClearsTurnsAndWritesMarkerOncePerWindow() = runBlocking {
        val now = System.currentTimeMillis()
        val userId = db.chat().insert(ChatItem(kind = "user", text = "old", createdAt = now - 3 * 60 * 60_000L))
        db.chat().insertTurn(TurnRow(thread = "main", json = "{}"))
        val rt = runtime("summary")
        assertTrue(IdleCompaction.maybeCompact(rt, ctx, now))
        assertEquals("summary", settings.extra("story"))
        assertEquals(0, db.chat().turnCount("main"))
        assertEquals(userId, settings.idleCompactSeenUserId())
        assertTrue(db.chat().items().any { it.kind == "notice" && JSONObject(it.meta).optString("type") == "compact_marker" })
        assertFalse("one attempt per user window", IdleCompaction.maybeCompact(rt, ctx, now))
    }
}
