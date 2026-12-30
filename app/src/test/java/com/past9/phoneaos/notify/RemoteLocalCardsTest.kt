package com.past9.phoneaos.notify

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.data.ChatItem
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B3a: only cards marked meta.local=true are kept across mirror replacement; ordinary local cards are not marked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteLocalCardsTest {
    private lateinit var ctx: Context
    private val db get() = App.graph(ctx).db

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        runBlocking { db.chat().clear() }
    }

    @Test fun localNotificationIdsKeepsOnlyCardsMarkedLocal() = runBlocking {
        val remote = CardStore.upsert(ctx, CardSpec("remote:1", "task", "Remote", "Body", CardCategory.REMINDERS, "messages"))
        val meta = JSONObject(CardStore.card(ctx, remote.id)!!.meta)
        assertFalse(meta.optBoolean("local", true))
        assertTrue(CardStore.localNotificationIds(db.chat()).isEmpty())
        val localRow = db.chat().insert(ChatItem(kind = CardMeta.KIND, text = "Local",
            meta = JSONObject().put("v", 1).put("key", "local:1").put("type", "task").put("local", true).toString()))
        val ids = CardStore.localNotificationIds(db.chat())
        assertTrue(ids.contains(localRow))
        assertFalse(ids.contains(remote.id))
    }
}
