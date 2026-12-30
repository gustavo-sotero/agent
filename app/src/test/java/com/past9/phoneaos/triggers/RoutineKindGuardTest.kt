package com.past9.phoneaos.triggers

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.cards.CardScripts
import com.past9.phoneaos.tools.RoutineRunTool
import com.past9.phoneaos.tools.ScheduleDeleteTool
import com.past9.phoneaos.tools.ScheduleListTool
import com.past9.phoneaos.tools.ScheduleUpdateTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B6/B-G13: routine tools never touch card/wake/nightly/watch kinds; routine_run only accepts real routines. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoutineKindGuardTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val toolCtx = object : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject) = 0L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Test fun listHidesInternalKindsAndUpdateDeleteRunRefuseThem() = runBlocking {
        val dao = App.graph(ctx).db.triggers()
        val cardId = dao.upsert(com.past9.phoneaos.data.TriggerRow(name = "card", kind = CardScripts.KIND, spec = "x", prompt = "p"))
        val wakeId = dao.upsert(com.past9.phoneaos.data.TriggerRow(name = "wake", kind = Wakes.KIND, spec = "2026-12-29T08:00", prompt = "p"))
        val dailyId = dao.upsert(com.past9.phoneaos.data.TriggerRow(name = "daily", kind = "daily", spec = "08:00", prompt = "p"))
        val nightlyId = dao.upsert(com.past9.phoneaos.data.TriggerRow(name = "nightly", kind = "nightly", spec = "02:00", prompt = "p"))
        val watchId = dao.upsert(com.past9.phoneaos.data.TriggerRow(name = "watch", kind = Watchers.KIND, spec = "x", prompt = "p"))
        val guardianId = dao.upsert(com.past9.phoneaos.data.TriggerRow(name = "guardian", kind = "guardian", spec = "x", prompt = "p"))
        try {
            val listed = ScheduleListTool(dao).run(JSONObject(), toolCtx)
            assertTrue(listed.contains("daily"))
            assertTrue("nightly stays listed", listed.contains("nightly"))
            assertTrue("user watch stays listed", listed.contains("watch"))
            assertFalse(listed.contains("card"))
            assertFalse(listed.contains("wake"))
            val onChange: suspend (com.past9.phoneaos.data.TriggerRow) -> Unit = {}
            val updCard = JSONObject(ScheduleUpdateTool(dao, onChange = onChange).run(JSONObject().put("id", cardId).put("prompt", "hacked"), toolCtx))
            assertTrue(updCard.has("error") && updCard.getString("error").contains("card_update"))
            assertEquals("p", dao.get(cardId)!!.prompt)
            val updWake = JSONObject(ScheduleUpdateTool(dao, onChange = onChange).run(JSONObject().put("id", wakeId).put("prompt", "hacked"), toolCtx))
            assertTrue(updWake.has("error") && updWake.getString("error").contains("wake_cancel"))
            val updNightly = ScheduleUpdateTool(dao, onChange = onChange).run(JSONObject().put("id", nightlyId).put("prompt", "night prompt"), toolCtx)
            assertFalse(updNightly.contains("\"error\""))
            assertEquals("night prompt", dao.get(nightlyId)!!.prompt)
            var deleted = -1L
            val delCard = JSONObject(ScheduleDeleteTool(dao) { deleted = it }.run(JSONObject().put("id", cardId), toolCtx))
            assertTrue(delCard.has("error") && delCard.getString("error").contains("card_delete"))
            assertEquals(-1L, deleted)
            assertNotNull(dao.get(cardId))
            val run = RoutineRunTool(ctx, dao)
            assertEquals("No such routine.", run.run(JSONObject().put("id", cardId), toolCtx))
            assertEquals("No such routine.", run.run(JSONObject().put("id", wakeId), toolCtx))
            assertEquals("No such routine.", run.run(JSONObject().put("id", dailyId), toolCtx))
            assertEquals("No such routine.", run.run(JSONObject().put("id", nightlyId), toolCtx))
            assertEquals("No such routine.", run.run(JSONObject().put("id", watchId), toolCtx))
            assertEquals("No such routine.", run.run(JSONObject().put("id", guardianId), toolCtx))
        } finally {
            dao.delete(cardId); dao.delete(wakeId); dao.delete(dailyId)
            dao.delete(nightlyId); dao.delete(watchId); dao.delete(guardianId)
        }
    }
}
