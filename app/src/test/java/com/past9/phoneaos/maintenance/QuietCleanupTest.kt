package com.past9.phoneaos.maintenance

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.agent.IdleCompaction
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.data.TurnRow
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.FakePhone
import com.past9.phoneaos.ScriptedProvider
import com.past9.phoneaos.say
import com.past9.phoneaos.tools.RoutineRunTool
import com.past9.phoneaos.tools.ScheduleCreateTool
import com.past9.phoneaos.tools.ScheduleDeleteTool
import com.past9.phoneaos.tools.ScheduleListTool
import com.past9.phoneaos.tools.ScheduleUpdateTool
import com.past9.phoneaos.triggers.InternalHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuietCleanupTest {
    private lateinit var ctx: Context
    private lateinit var settings: SettingsStore
    private val toolCtx = object : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject) = 0L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings = App.graph(ctx).settings
        settings.resetAll()
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
    }

    private fun oldFile(dir: File, name: String, old: Boolean): File {
        dir.mkdirs()
        val f = File(dir, name).apply { writeText("x") }
        if (old) f.setLastModified(System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000)
        return f
    }

    @Test fun draftExpiryDeletesOnlyOldTxtDrafts() {
        val dir = File(ctx.filesDir, "drafts-test-${System.nanoTime()}").apply { mkdirs() }
        val oldDraft = oldFile(dir, "a.txt", true)
        val newDraft = oldFile(dir, "b.txt", false)
        val oldOther = oldFile(dir, "c.json", true)
        assertEquals(1, DraftExpiry.pruneOldDrafts(dir))
        assertFalse(oldDraft.exists())
        assertTrue(newDraft.exists())
        assertTrue(oldOther.exists())
        dir.deleteRecursively()
    }

    @Test fun cleanupPrunesOnlyAllowlistAndNeverMeetingCacheOrUserData() = runBlocking {
        val cache = File(ctx.cacheDir, "cleanup-test").apply { mkdirs() }
        val files = File(ctx.filesDir, "cleanup-user").apply { mkdirs() }
        val oldShot = oldFile(cache, "shot-1.png", true)
        val newShot = oldFile(cache, "shot-2.png", false)
        val oldMeeting = oldFile(File(cache, "meeting-recordings").apply { mkdirs() }, "m.m4a", true)
        val oldOutbox = oldFile(File(cache, "meeting-outbox").apply { mkdirs() }, "o.m4a", true)
        val oldUpload = oldFile(File(files, "uploads").apply { mkdirs() }, "u.jpg", true)
        val oldExtract = oldFile(File(cache, "extract-1").apply { mkdirs() }, "x.txt", true)
        val oldVoice = oldFile(File(cache, "voice").apply { mkdirs() }, "v.webm", true)
        val pruned = QuietCleanup.pruneTemp(cache, files, System.currentTimeMillis())
        assertTrue(pruned >= 3)
        assertFalse(oldShot.exists())
        assertTrue(newShot.exists())
        assertTrue("meeting recordings never touched", oldMeeting.exists())
        assertTrue("meeting outbox never touched", oldOutbox.exists())
        assertTrue("user uploads never touched", oldUpload.exists())
        assertFalse(oldExtract.exists())
        assertFalse(oldVoice.exists())
        // no premature prune of drafts dir itself via pruneTemp
        cleanupTempDirs(cache, files)
    }

    private fun cleanupTempDirs(vararg roots: File) { /* test artifacts live under Robolectric temp dirs */ }

    @Test fun settingsToggleOffMakesCleanupNoOpAndDailyGuardWorksOncePerDay() = runBlocking {
        settings.setUxHelpers(false)
        assertFalse(QuietCleanup.runIfDue(ctx, force = true).ran)
        settings.setUxHelpers(true)
        settings.setExtra("ux_cleanup_last", null)
        assertTrue(QuietCleanup.runIfDue(ctx, force = true).ran)
        val today = java.time.LocalDate.now().toString()
        assertEquals(today, settings.cleanupLastDate())
        assertFalse(QuietCleanup.runIfDue(ctx).ran)
    }

    @Test fun internalHelpersAreNotUserRoutinesAndRoutineRunIsGuarded() = runBlocking {
        assertTrue(InternalHelper.entries.all { !it.userVisible && !it.agentVisible })
        assertTrue(InternalHelper.QUIET_CLEANUP.gatedByUxHelpers && InternalHelper.RESUME_STRIP.gatedByUxHelpers)
        assertFalse(InternalHelper.INBOX_TRIAGE.gatedByUxHelpers)
        val dao = App.graph(ctx).db.triggers()
        val cardId = dao.upsert(com.past9.phoneaos.data.TriggerRow(name = "card", kind = com.past9.phoneaos.cards.CardScripts.KIND, spec = "x", prompt = "p"))
        val wakeId = dao.upsert(com.past9.phoneaos.data.TriggerRow(name = "wake", kind = com.past9.phoneaos.triggers.Wakes.KIND, spec = "2026-12-29T08:00", prompt = "p"))
        val dailyId = dao.upsert(com.past9.phoneaos.data.TriggerRow(name = "daily", kind = "daily", spec = "08:00", prompt = "p"))
        val listed = ScheduleListTool(dao).run(JSONObject(), toolCtx)
        assertTrue(listed.contains("daily"))
        assertFalse(listed.contains("card"))
        assertFalse(listed.contains("wake"))
        val onUpdate: suspend (com.past9.phoneaos.data.TriggerRow) -> Unit = {}
        val updCard = JSONObject(ScheduleUpdateTool(dao, onChange = onUpdate).run(JSONObject().put("id", cardId).put("prompt", "hacked"), toolCtx))
        assertTrue(updCard.has("error") && updCard.getString("error").contains("card_update"))
        assertEquals("p", dao.get(cardId)!!.prompt)
        val updWake = JSONObject(ScheduleUpdateTool(dao, onChange = onUpdate).run(JSONObject().put("id", wakeId).put("prompt", "hacked"), toolCtx))
        assertTrue(updWake.has("error") && updWake.getString("error").contains("wake_cancel"))
        val updKind = JSONObject(ScheduleUpdateTool(dao, onChange = onUpdate).run(JSONObject().put("id", dailyId).put("kind", "card"), toolCtx))
        assertTrue(updKind.has("error"))
        var deleted = -1L
        val delCard = JSONObject(ScheduleDeleteTool(dao) { deleted = it }.run(JSONObject().put("id", cardId), toolCtx))
        assertTrue(delCard.has("error") && delCard.getString("error").contains("card_delete"))
        assertEquals(-1L, deleted)
        assertNotNull(dao.get(cardId))
        val run = RoutineRunTool(ctx, dao)
        assertEquals("No such routine.", run.run(JSONObject().put("id", cardId), toolCtx))
        assertEquals("No such routine.", run.run(JSONObject().put("id", wakeId), toolCtx))
    }

    @Test fun idleCompactionRunsOncePerWindowAndMarksAttemptBeforeCalling() = runBlocking {
        val db = App.graph(ctx).db
        val now = System.currentTimeMillis()
        db.chat().clear(); db.chat().clearAllTurns()
        val userId = db.chat().insert(ChatItem(kind = "user", text = "hello", createdAt = now - 3 * 60 * 60 * 1000))
        db.chat().insertTurn(TurnRow(thread = "main", json = "{}"))
        settings.setIdleCompactSeenUserId(0) // not attempted yet (id 0 never matches)
        settings.setExtra("idle_compact_seen", null)
        settings.setUxHelpers(true)
        // failing/blank provider: no clear, no marker, attempt recorded
        var rt = AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { ScriptedProvider(say("")) })
        assertFalse(IdleCompaction.maybeCompact(rt, ctx, now))
        assertEquals(userId, settings.idleCompactSeenUserId())
        assertEquals(1, db.chat().turnCount("main"))
        // second call same window is a no-op even with a good provider
        rt = AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { ScriptedProvider(say("summary")) })
        assertFalse(IdleCompaction.maybeCompact(rt, ctx, now))
        // toggle off -> no op
        settings.setExtra("idle_compact_seen", null)
        settings.setUxHelpers(false)
        assertFalse(IdleCompaction.maybeCompact(rt, ctx, now))
        settings.setUxHelpers(true)
        // success: story saved, turns cleared, marker inserted, attempt recorded
        assertTrue(IdleCompaction.maybeCompact(rt, ctx, now))
        assertEquals("summary", settings.extra("story"))
        assertEquals(0, db.chat().turnCount("main"))
        assertTrue(db.chat().items().any { it.kind == "notice" && JSONObject(it.meta).optString("type") == "compact_marker" })
        assertEquals(userId, settings.idleCompactSeenUserId())
        // under 2h -> no op
        db.chat().clear(); db.chat().clearAllTurns()
        settings.setExtra("idle_compact_seen", null)
        db.chat().insert(ChatItem(kind = "user", text = "new", createdAt = now - 60 * 60 * 1000))
        db.chat().insertTurn(TurnRow(thread = "main", json = "{}"))
        assertFalse(IdleCompaction.maybeCompact(rt, ctx, now))
    }

    @Test fun expiredOpenCardsAreEndedAndTheirNotificationCanceled() = runBlocking {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        // Quiet hours default could suppress the post depending on wall-clock time; keep the post deterministic.
        settings.setExtraNow("quiet_hours", "off")
        settings.setExtra("ux_cleanup_last", java.time.LocalDate.now().toString())
        val result = com.past9.phoneaos.notify.NotificationGate.publish(ctx, com.past9.phoneaos.notify.CardSpec(
            key = "reminder:999001:1", type = "task", title = "Ghost task", text = "Body",
            category = com.past9.phoneaos.notify.CardCategory.REMINDERS, channelId = "test_expired_channel",
            urgency = com.past9.phoneaos.notify.Urgency.NORMAL,
            ref = JSONObject().put("reminderId", 999001L).put("taskId", 999001L),
        ))!!
        assertTrue(result.pushed)
        QuietCleanup.runNow(ctx, System.currentTimeMillis())
        val card = App.graph(ctx).db.chat().get(result.card.id)!!
        assertEquals("ended", JSONObject(card.meta).getString("state"))
        val idAfter = shadowOf(nm).allNotifications.count { it.extras.getLong(com.past9.phoneaos.notify.NotificationGate.EXTRA_CARD_ID) == result.card.id }
        assertEquals(0, idAfter)
    }
}
