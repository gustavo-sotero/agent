package com.past9.phoneaos.notify

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.ChatItem
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationGateTest {
    private lateinit var ctx: Context
    private val db get() = App.graph(ctx).db
    private val nm get() = ctx.getSystemService(NotificationManager::class.java)

    @Before fun setUp() {
        runBlocking {
            ctx = ApplicationProvider.getApplicationContext()
            db.chat().clear()
            App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
            App.graph(ctx).settings.setExtraNow("quiet_mode", null)
            ctx.getSharedPreferences("notify_text_variants", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun spec(key: String = "habit:1:2026-12-28:100", type: String = "habit", category: CardCategory = CardCategory.HABITS,
                     urgency: Urgency = Urgency.NORMAL, actions: List<CardAction> = emptyList(), text: String = "Body text") =
        CardSpec(key, type, "Title text", text, category, "messages", urgency, actions)

    @Test fun publishUpsertsOneCardAndPostsPrivateGenericNotificationWithChatItem() = runBlocking {
        val actions = listOf(
            CardAction("a", "A", "done"), CardAction("b", "B", "later"), CardAction("c", "C", "snooze"),
            CardAction("d", "D", "silence", secondary = true),
        )
        val first = NotificationGate.publish(ctx, spec(actions = actions))!!
        assertTrue(first.pushed)
        assertEquals(CardMeta.KIND, first.card.kind)
        val meta = JSONObject(first.card.meta)
        assertEquals("habit:1:2026-12-28:100", meta.getString("key"))
        assertEquals("habits", meta.getString("category"))
        assertEquals("open", meta.getString("state"))
        val posted = shadowOf(nm).allNotifications.single { it.extras.getLong(NotificationGate.EXTRA_CARD_ID) == first.card.id }
        assertEquals(first.card.id, posted.extras.getLong("chat_item"))
        assertEquals(3, posted.actions.size)
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        val pub = posted.publicVersion
        assertNotNull(pub)
        assertEquals(ctx.getString(R.string.notification_public_title), pub.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertFalse(pub.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Body text"))
        assertEquals("phoneaos.habits", posted.group)
        assertEquals(CardIds.notificationId("habit:1:2026-12-28:100"), shadowOf(nm).activeNotifications.first { it.notification == posted }.id)

        // update same key: same card row and same notification id in place (no duplicate card/action event)
        val second = NotificationGate.publish(ctx, spec(actions = actions, text = "Updated body").copy(inPlace = true))!!
        assertEquals(first.card.id, second.card.id)
        assertEquals(1, db.chat().items().count { it.kind == CardMeta.KIND })
        assertEquals(1, db.chat().items().single().let { JSONObject(it.meta).getJSONArray("events").length() })
        assertEquals("Updated body", db.chat().get(first.card.id)!!.text)

        // new key: new card
        val third = NotificationGate.publish(ctx, spec(key = "habit:1:2026-12-28:200"))!!
        assertNotEquals(first.card.id, third.card.id)
        assertEquals(2, db.chat().items().count { it.kind == CardMeta.KIND })
    }

    @Test fun quietSuppressesPushButKeepsCardAndUrgentExceptionsFollowTheMode() = runBlocking {
        val settings = App.graph(ctx).settings
        val hour = java.time.LocalTime.now().minusHours(1)
        val start = hour.withSecond(0).withNano(0)
        val end = java.time.LocalTime.now().plusHours(1).withSecond(0).withNano(0)
        settings.setExtraNow("quiet_hours", "$start-$end")
        settings.setExtraNow("quiet_mode", "urgent")
        val normal = NotificationGate.publish(ctx, spec(key = "quiet:normal", text = "quiet body"))!!
        assertFalse(normal.pushed)
        assertTrue(db.chat().get(normal.card.id) != null)
        val urgent = NotificationGate.publish(ctx, spec(key = "quiet:urgent", urgency = Urgency.URGENT_RING))!!
        assertTrue(urgent.pushed)
        val reply = NotificationGate.publish(ctx, spec(key = "quiet:reply", urgency = Urgency.REPLY))!!
        assertTrue(reply.pushed)
        val wake = NotificationGate.publish(ctx, spec(key = "quiet:wake", urgency = Urgency.WAKE))!!
        assertTrue(wake.pushed)
        settings.setExtraNow("quiet_mode", "all")
        val silencedUrgent = NotificationGate.publish(ctx, spec(key = "quiet:urgent2", urgency = Urgency.URGENT_RING))!!
        assertFalse(silencedUrgent.pushed)
        // no deferred push: leaving the window does not post the suppressed one
        settings.setExtraNow("quiet_hours", "off")
        assertTrue(shadowOf(nm).allNotifications.none { it.extras.getString("card_key") == "quiet:normal" })
    }

    @Test fun idsAreDeterministicDistinctAndOutsideLegacyRanges() {
        val a = CardIds.notificationId("habit:1:2026-12-28:1")
        assertEquals(a, CardIds.notificationId("habit:1:2026-12-28:1"))
        assertNotEquals(a, CardIds.notificationId("habit:1:2026-12-28:2"))
        assertTrue(a in 1_600_000_000 until 1_700_000_000)
        assertTrue(CardIds.groupSummaryId(CardCategory.HABITS) in 1_590_000_000 until 1_600_000_000)
        val codes = (0..2).map { CardIds.requestCode("habit:1:2026-12-28:1", it) }
        assertEquals(3, codes.toSet().size)
    }

    @Test fun cardTextRotatesVariantsNeverRepeatsImmediatelyAndPublicIsGeneric() {
        val t1 = CardText.template(ctx, "task", "k", "Water")
        val t2 = CardText.template(ctx, "task", "k", "Water")
        val t3 = CardText.template(ctx, "task", "k", "Water")
        val t4 = CardText.template(ctx, "task", "k", "Water")
        assertTrue(t1.contains("Water"))
        assertNotEquals(t1, t2)
        assertNotEquals(t2, t3)
        assertEquals(t1, t4)
        assertTrue(CardText.publicNotification(ctx, "messages").extras.getCharSequence(Notification.EXTRA_TITLE).toString() == CardText.publicTitle(ctx))
        assertTrue(CardText.publicText(ctx) == CardText.publicNotification(ctx).extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        // provider seam
        CardText.provider = object : CardTextProvider {
            override fun render(context: Context, type: String, variant: Int, args: Array<out Any>): String? = "provider-$type-$variant"
        }
        assertTrue(CardText.template(ctx, "task", "k", "x").startsWith("provider-task-"))
        CardText.provider = null
    }

    @Test fun closedCardIsNeverRepostedAndExistingItemMetadataUpdatesWhileQuiet() = runBlocking {
        val first = NotificationGate.publish(ctx, spec(key = "closed:test"))!!
        assertTrue(first.pushed)
        CardStore.updateMeta(ctx, first.card.id) { it.put("state", "done") }
        val again = NotificationGate.publish(ctx, spec(key = "closed:test", text = "Updated after close"))!!
        assertFalse(again.pushed)
        assertTrue(shadowOf(nm).allNotifications.none { it.extras.getLong(NotificationGate.EXTRA_CARD_ID) == first.card.id })
        assertEquals("Updated after close", db.chat().get(first.card.id)!!.text)

        val settings = App.graph(ctx).settings
        val hour = java.time.LocalTime.now().minusHours(1)
        val start = hour.withSecond(0).withNano(0)
        val end = java.time.LocalTime.now().plusHours(1).withSecond(0).withNano(0)
        settings.setExtraNow("quiet_hours", "$start-$end")
        settings.setExtraNow("quiet_mode", "all")
        val questionId = db.chat().insert(ChatItem(kind = "question", text = "Which?"))
        val question = db.chat().get(questionId)!!
        val shown = NotificationGate.publishExistingItem(
            ctx, question, "messages", CardCategory.CHAT,
            listOf(CardAction("answer_0", "A", "answer")),
        )
        assertFalse(shown)
        val meta = JSONObject(db.chat().get(questionId)!!.meta)
        assertEquals(1, meta.getJSONArray("actions").length())
        assertEquals("chat", meta.getString("notifyCategory"))
        assertTrue(shadowOf(nm).allNotifications.none { it.extras.getLong("chat_item") == questionId })
    }

    @Test fun orphanCleanupCancelsClosedAndMissingCardsOnly() = runBlocking {
        val open = NotificationGate.publish(ctx, spec(key = "orphan:open"))!!
        val closed = NotificationGate.publish(ctx, spec(key = "orphan:closed"))!!
        CardStore.updateMeta(ctx, closed.card.id) { it.put("state", "done") }
        val missing = NotificationGate.publish(ctx, spec(key = "orphan:missing"))!!
        db.chat().delete(missing.card.id)
        val canceled = NotificationGate.cancelOrphanNotifications(ctx)
        assertEquals(2, canceled)
        val keys = shadowOf(nm).allNotifications.mapNotNull { it.extras.getString("card_key") }
        assertTrue(keys.contains("orphan:open"))
        assertFalse(keys.contains("orphan:closed"))
        assertFalse(keys.contains("orphan:missing"))
        assertNotNull(db.chat().get(open.card.id))
    }

    @Test fun orphanCleanupHandlesCardKeyOnlyAndLegacyReminderNotifications() = runBlocking {
        com.past9.phoneaos.system.Channels.ensureAll(ctx)
        db.reminders().all().forEach { db.reminders().delete(it.taskId) }
        val shadow = shadowOf(nm)
        shadow.allNotifications.clear()
        CardStore.upsert(ctx, spec(key = "keyonly:open"))
        CardStore.upsert(ctx, spec(key = "keyonly:closed"))
        CardStore.updateMeta(ctx, CardStore.findByKey(ctx, "keyonly:closed")!!.id) { it.put("state", "done") }
        val now = System.currentTimeMillis()
        db.reminders().put(com.past9.phoneaos.data.ReminderStateRow(taskId = 17, dueAt = now, ack = "pending"))
        db.reminders().put(com.past9.phoneaos.data.ReminderStateRow(taskId = 18, dueAt = now, ack = "done"))
        listOf("reminders", "reminders_status", "reminders_normal_soft").forEach {
            nm.createNotificationChannel(android.app.NotificationChannel(it, it, NotificationManager.IMPORTANCE_DEFAULT))
        }
        fun post(id: Int, channel: String, cardKey: String? = null) {
            val b = Notification.Builder(ctx, channel).setSmallIcon(android.R.drawable.ic_dialog_info)
            if (cardKey != null) b.addExtras(android.os.Bundle().apply { putString("card_key", cardKey) })
            nm.notify(id, b.build())
        }
        post(1001, "messages", "keyonly:open")
        post(1002, "messages", "keyonly:closed")
        post(1003, "messages", "keyonly:missing")
        post(300100, "reminders_status")
        post(301000, "reminders_status") // outside id range -> unrelated legacy kept
        post(200017, "reminders_normal_soft") // active reminder kept
        post(200018, "reminders_normal_soft") // inactive reminder cancelled
        post(200099, "reminders_normal_soft") // missing reminder cancelled
        post(4401, "messages") // unrelated legacy without card extra kept
        val canceled = NotificationGate.cancelOrphanNotifications(ctx)
        assertEquals(5, canceled)
        assertNotNull(shadow.getNotification(1001))
        assertNull(shadow.getNotification(1002))
        assertNull(shadow.getNotification(1003))
        assertNull(shadow.getNotification(300100))
        assertNotNull(shadow.getNotification(301000))
        assertNotNull(shadow.getNotification(200017))
        assertNull(shadow.getNotification(200018))
        assertNull(shadow.getNotification(200099))
        assertNotNull(shadow.getNotification(4401))
    }

    @Test fun catalogChannelsArePrivateAndGenericSummaryChannelIsMin() {
        com.past9.phoneaos.system.Channels.ensureAll(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        listOf("messages", "focus", "inbox", "places", "morning", "people").forEach {
            val ch = nm.getNotificationChannel(it)
            assertNotNull("$it channel created", ch)
            assertEquals("$it private", Notification.VISIBILITY_PRIVATE, ch!!.lockscreenVisibility)
        }
        assertEquals(NotificationManager.IMPORTANCE_MIN, nm.getNotificationChannel("work").importance)
        assertEquals(NotificationManager.IMPORTANCE_MIN, nm.getNotificationChannel("phoneaos_groups").importance)
    }

    @Test fun cleanupRemovesObsoleteChannelsButKeepsCatalogActiveAndPosted() {
        val channels = com.past9.phoneaos.system.Channels
        channels.ensureAll(ctx)
        val obsolete = listOf("reminders", "reminders_status", "reminders_insistent_high", "habits_insistent_high")
        obsolete.forEach { nm.createNotificationChannel(android.app.NotificationChannel(it, it, NotificationManager.IMPORTANCE_DEFAULT)) }
        val active = "test_active_channel"
        nm.createNotificationChannel(android.app.NotificationChannel(active, active, NotificationManager.IMPORTANCE_HIGH))
        val posted = "posted_legacy"
        nm.createNotificationChannel(android.app.NotificationChannel(posted, posted, NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(5, Notification.Builder(ctx, posted).setSmallIcon(android.R.drawable.ic_dialog_info).build())
        val removed = channels.cleanup(ctx, setOf(active))
        assertTrue(removed >= obsolete.size)
        listOf("messages", "work", "focus", "inbox", "places", "morning", "people", "phoneaos_groups", active, posted).forEach {
            assertNotNull("kept $it", nm.getNotificationChannel(it))
        }
        obsolete.forEach { assertNull("removed $it", nm.getNotificationChannel(it)) }
        assertEquals(0, channels.cleanup(ctx, setOf(active)))
        nm.cancel(5)
    }

    @Test fun habitsPostAnAgentCardWithHonestActionsForTargetOneAndMany() = runBlocking {
        val g = App.graph(ctx)
        val id = g.db.habits().insert(com.past9.phoneaos.data.HabitRow(title = "Water", frequency = "daily", dailyTarget = 1, createdAt = System.currentTimeMillis()))
        com.past9.phoneaos.triggers.HabitReminders.fire(ctx, id, System.currentTimeMillis())
        val card = db.chat().items().single { it.kind == CardMeta.KIND }
        val meta = JSONObject(card.meta)
        assertEquals("habit", meta.getString("type"))
        assertTrue(meta.getString("text").contains("Water"))
        val actions = CardMeta.actions(meta)
        assertEquals(listOf("done", "later", "silence"), actions.map { it.id })
        assertEquals(listOf("Done", "Later", "Silence today"), actions.map { it.label })
        assertTrue(actions.none { it.secondary })
        val posted = shadowOf(nm).allNotifications.single { it.extras.getLong(NotificationGate.EXTRA_CARD_ID) == card.id }
        assertEquals(3, posted.actions.size)
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
    }
}
