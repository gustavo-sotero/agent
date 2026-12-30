package com.past9.phoneaos.notify

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.DayPlanRow
import com.past9.phoneaos.plan.Block
import com.past9.phoneaos.tools.PlanTools
import com.past9.phoneaos.triggers.MorningSummary
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MorningCardTest {
    private lateinit var ctx: Context
    private val g get() = App.graph(ctx)
    private val today get() = LocalDate.now().toString()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        g.settings.setExtraNow("quiet_hours", "off")
        runBlocking { g.db.chat().clear(); g.db.plans().deleteFor(today) }
    }

    @After fun tearDown() {
        runBlocking { g.db.plans().deleteFor(today) }
        g.settings.setExtraNow("morning_summary", "false")
    }

    @Test fun disabledPostsNothingAndPlanOnlyUsesGenericBodyWithPlanIdeas() = runBlocking {
        g.db.plans().put(DayPlanRow(date = today, json = PlanTools.encode(listOf(
            Block(null, "Write spec", 1_000_000, 2_800_000),
            Block(null, "Review", 3_000_000, 4_800_000),
        )), createdAt = 1))
        g.settings.setExtraNow("morning_summary", "false")
        MorningSummary.run(ctx)
        assertTrue(g.db.chat().items().none { it.kind == CardMeta.KIND })

        g.settings.setExtraNow("morning_summary", "true")
        MorningSummary.run(ctx)
        val card = g.db.chat().items().single { it.kind == CardMeta.KIND }
        val meta = JSONObject(card.meta)
        assertEquals("morning", meta.optString("type"))
        assertEquals("morning:$today", meta.optString("key"))
        assertEquals("chat", meta.optString("category"))
        assertTrue(meta.getJSONArray("actions").length() == 0)
        // Generic morning line, never a bullet list of blocks in the body.
        assertTrue(meta.getString("text").contains(ctx.getString(R.string.morning_generic_line)))
        val ideas = meta.getJSONArray("ideas")
        assertEquals(2, ideas.length())
        assertEquals("Write spec", ideas.getString(0))
        assertEquals("Review", ideas.getString(1))
    }
}
