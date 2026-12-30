package com.past9.phoneaos.notify

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardEventsTest {
    private lateinit var ctx: Context
    private val db get() = App.graph(ctx).db

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        runBlocking { db.chat().clear() }
    }

    @Test fun eventsListAtMostSixFromTheLastDayNewestFirst() = runBlocking {
        val now = System.currentTimeMillis()
        val card = CardStore.upsert(ctx, CardSpec("k1", "habit", "Water", "Time for Water", CardCategory.HABITS, "messages"))
        val many = org.json.JSONArray()
        // exactly 6 recent events plus an older one and a future skipped
        for (i in 1..8) many.put(JSONObject().put("at", now - i * 60_000L).put("kind", "done").put("label", "Done $i"))
        many.put(JSONObject().put("at", now - 30L * 60 * 60 * 1_000).put("kind", "old").put("label", "Old"))
        db.chat().update(card.copy(meta = JSONObject(card.meta).put("events", many).toString()))
        val out = CardEvents.recent(ctx, now)
        assertEquals(6, out.size)
        assertTrue(out.first(), out.first().contains("Done 1"))
        assertTrue(out.none { it.contains("Old") })
        assertTrue(out.all { it.startsWith("Water:") || it.contains("Water") })
    }
}
