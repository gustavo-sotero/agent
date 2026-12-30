package com.past9.phoneaos.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.past9.phoneaos.App
import com.past9.phoneaos.MainActivity
import com.past9.phoneaos.R
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.system.Channels
import com.past9.phoneaos.system.Identity
import com.past9.phoneaos.triggers.QuietMode
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.QuietState
import com.past9.phoneaos.triggers.Wakes
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/**
 * Single dispatch gate: card upsert, quiet gate, lock-screen private generic public version, key-derived IDs,
 * four category groups with one silent summary, max 3 non-secondary actions and chat-card deep links.
 */
object NotificationGate {
    const val ACTION_CARD = "com.past9.phoneaos.CARD_ACTION"
    const val EXTRA_CARD_ID = "card_id"
    const val EXTRA_ACTION_ID = "action_id"
    const val EXTRA_NOTIFICATION_ID = "notification_id"
    private const val CH_GROUPS = "phoneaos_groups"

    fun quietAllows(context: Context, urgency: Urgency, now: Long = System.currentTimeMillis()): Boolean {
        val state = runCatching { Wakes.state(context) }.getOrDefault(QuietState())
        val at = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
        if (!state.hours.isQuiet(at)) return true
        return when (urgency) {
            Urgency.REPLY, Urgency.WAKE -> true
            Urgency.URGENT_RING, Urgency.FOCUS_URGENT, Urgency.URGENT_HABIT -> state.mode == QuietMode.URGENT
            Urgency.NORMAL -> false
        }
    }

    suspend fun publish(context: Context, spec: CardSpec, dbOverride: AppDb? = null): CardItemResult? {
        val card = try {
            CardStore.upsert(context, spec, dbOverride)
        } catch (e: Exception) {
            com.past9.phoneaos.agent.Crashes.record(context, "gate upsert: ${e::class.java.simpleName} ${e.message}", e)
            return null
        }
        val state = runCatching { JSONObject(card.meta).optString("state", "open") }.getOrDefault("open")
        if (CardMeta.closed(state)) {
            cancelNotification(context, spec.key)
            syncGroup(context, spec.category)
            return CardItemResult(card, pushed = false)
        }
        if (!quietAllows(context, spec.urgency)) return CardItemResult(card, pushed = false)
        val posted = runCatching { notifyCard(context, card, spec) }.onFailure {
            com.past9.phoneaos.agent.Crashes.record(context, "gate notify: ${it::class.java.simpleName} ${it.message}", it)
        }.isSuccess
        if (posted) syncGroup(context, spec.category)
        return CardItemResult(card, pushed = posted)
    }

    /** Existing ChatItem notifications (question, approval, self-check): attach chat_item, privacy, group, quiet. */
    suspend fun publishExistingItem(
        context: Context,
        item: ChatItem,
        channelId: String,
        category: CardCategory,
        actions: List<CardAction>,
        urgency: Urgency = Urgency.NORMAL,
        title: String = item.text.take(80),
        text: String = item.text,
    ): Boolean {
        val key = "item:${item.id}"
        val spec = CardSpec(key, "other", title, text, category, channelId, urgency, actions, inPlace = true)
        val row = runCatching {
            val dao = App.graph(context).db.chat()
            val current = dao.get(item.id) ?: item
            val meta = runCatching { JSONObject(current.meta) }.getOrDefault(JSONObject())
            meta.put("actions", org.json.JSONArray().apply { actions.forEach { put(it.toJson()) } })
            meta.put("notifyCategory", CardMeta.categoryWire(category))
            val updated = current.copy(meta = meta.toString())
            if (dao.get(item.id) != null) dao.update(updated)
            updated
        }.getOrDefault(item)
        if (!quietAllows(context, urgency)) return false
        val result = runCatching { notifyCard(context, row, spec, key = key) }.onFailure {
            com.past9.phoneaos.agent.Crashes.record(context, "gate existing: ${it::class.java.simpleName} ${it.message}", it)
        }.isSuccess
        if (result) syncGroup(context, category)
        return result
    }

    private fun ensureChannel(context: Context, channelId: String, min: Boolean = false) {
        // Catalog channels carry their shipped labels/importance; never freeze a raw default before ensureAll.
        runCatching { Channels.ensureAll(context) }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(channelId) != null) return
        val ch = NotificationChannel(
            channelId, if (min) context.getString(R.string.notification_public_title) else context.getString(R.string.svc_messages_channel),
            if (min) NotificationManager.IMPORTANCE_MIN else NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            if (min) { setSound(null, null); enableVibration(false) }
        }
        runCatching { nm.createNotificationChannel(ch) }
    }

    private fun notifyCard(context: Context, card: ChatItem, spec: CardSpec, key: String = spec.key): Boolean {
        val g = App.graph(context)
        val st = g.settings.state.value
        val nid = CardIds.notificationId(key)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (spec.channelId == CH_GROUPS) ensureChannel(context, spec.channelId, min = true)
        else ensureChannel(context, spec.channelId)
        if (nm.getNotificationChannel(spec.channelId) == null) ensureChannel(context, "messages")
        val open = PendingIntent.getActivity(
            context, nid,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("open", "chat").putExtra("chat_item", card.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val primaryActions = spec.actions.filter { !it.secondary }.take(3)
        val b = NotificationCompat.Builder(context, spec.channelId)
            .setSmallIcon(Identity.statIcon(context, st.mascot))
            .setContentTitle(spec.title)
            .setContentText(spec.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(spec.text))
            .setAutoCancel(true)
            .setOnlyAlertOnce(spec.inPlace)
            .setCategory(
                if (spec.urgency in setOf(Urgency.URGENT_RING, Urgency.URGENT_HABIT, Urgency.FOCUS_URGENT)) NotificationCompat.CATEGORY_ALARM
                else NotificationCompat.CATEGORY_REMINDER
            )
            .setPriority(if (spec.urgency in setOf(Urgency.URGENT_RING, Urgency.URGENT_HABIT, Urgency.FOCUS_URGENT)) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(CardText.publicNotification(context, spec.channelId))
            .setContentIntent(open)
            .setGroup(spec.category.groupKey)
            .addExtras(android.os.Bundle().apply {
                putInt(EXTRA_CARD_ID, card.id.toInt())
                putLong(EXTRA_CARD_ID, card.id)
                putLong("chat_item", card.id)
                putString("card_key", key)
            })
        primaryActions.forEachIndexed { i, action ->
            val pi = PendingIntent.getBroadcast(
                context, CardIds.requestCode(key, i),
                Intent(context, CardActionReceiver::class.java).setAction(ACTION_CARD)
                    .setPackage(context.packageName)
                    .putExtra(EXTRA_CARD_ID, card.id).putExtra(EXTRA_ACTION_ID, action.id).putExtra(EXTRA_NOTIFICATION_ID, nid),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(0, action.label, pi)
        }
        return runCatching { NotificationManagerCompat.from(context).notify(nid, b.build()) }.isSuccess
    }

    /** Exactly one summary per category while any child of that category is posted; cancelled when none remain. */
    fun syncGroup(context: Context, category: CardCategory) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val children = runCatching {
            if (Build.VERSION.SDK_INT >= 23) nm.activeNotifications.count {
                it.notification.group == category.groupKey && !it.notification.flags.let { f -> (f and android.app.Notification.FLAG_GROUP_SUMMARY) != 0 }
            } else 0
        }.getOrDefault(0)
        val summaryId = CardIds.groupSummaryId(category)
        if (children <= 0) {
            runCatching { NotificationManagerCompat.from(context).cancel(summaryId) }
            return
        }
        ensureChannel(context, CH_GROUPS, min = true)
        val st = App.graph(context).settings.state.value
        val label = when (category) {
            CardCategory.HABITS -> context.getString(R.string.habits_title)
            CardCategory.REMINDERS -> context.getString(R.string.svc_reminders_channel)
            CardCategory.INBOX -> context.getString(R.string.inbox_title)
            CardCategory.CHAT -> context.getString(R.string.svc_messages_channel)
        }
        val summary = NotificationCompat.Builder(context, CH_GROUPS)
            .setSmallIcon(Identity.statIcon(context, st.mascot))
            .setContentTitle(label)
            .setGroup(category.groupKey)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(CardText.publicNotification(context, CH_GROUPS))
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(summaryId, summary) }
    }

    /** Reposts an existing card's notification from its stored meta (used after Undo/in-place updates, no new card). */
    suspend fun repostCard(context: Context, card: ChatItem, alert: Boolean = false): Boolean {
        val meta = runCatching { JSONObject(card.meta) }.getOrNull() ?: return false
        val spec = CardSpec(
            key = meta.optString("key"), type = meta.optString("type").ifBlank { "other" },
            title = meta.optString("title"), text = meta.optString("text"),
            category = CardMeta.categoryOf(meta.optString("category")),
            channelId = meta.optString("channel").ifBlank { "messages" },
            actions = CardMeta.actions(meta),
            ideas = meta.optJSONArray("ideas")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
            ref = meta.optJSONObject("ref") ?: JSONObject(),
            route = meta.optString("route").takeIf { it.isNotBlank() && it != "null" },
            inPlace = !alert,
        )
        val latest = CardStore.card(context, card.id) ?: card
        val state = runCatching { JSONObject(latest.meta) }.getOrNull()?.optString("state") ?: meta.optString("state")
        if (CardMeta.closed(state)) {
            cancelNotification(context, spec.key)
            syncGroup(context, spec.category)
            return false
        }
        val storedUrgency = runCatching { Urgency.valueOf(meta.optString("urgency", Urgency.NORMAL.name)) }.getOrDefault(Urgency.NORMAL)
        val urgency = if (storedUrgency == Urgency.NORMAL) Urgency.NORMAL else storedUrgency
        if (!quietAllows(context, urgency)) return false
        val ok = runCatching { notifyCard(context, latest, spec, key = spec.key) }.onFailure {
            com.past9.phoneaos.agent.Crashes.record(context, "gate repost: ${it::class.java.simpleName} ${it.message}", it)
        }.isSuccess
        if (ok) syncGroup(context, spec.category)
        return ok
    }

    fun cancelNotification(context: Context, key: String) {
        runCatching { NotificationManagerCompat.from(context).cancel(CardIds.notificationId(key)) }
    }

    /**
     * Cancels posted notifications whose card no longer exists or is closed, plus legacy status notices and
     * old reminder notifications whose reminder is no longer active. Unrelated notifications are untouched.
     */
    suspend fun cancelOrphanNotifications(context: Context): Int {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return 0
        val active = runCatching { if (Build.VERSION.SDK_INT >= 23) nm.activeNotifications.toList() else emptyList() }
            .getOrDefault(emptyList())
        var canceled = 0
        val dao = CardStore.visibleDao(context)
        val g = runCatching { App.graph(context) }.getOrNull()
        for (a in active) {
            val extras = a.notification.extras
            val cardId = cardIdOf(extras)
            val cardKey = extras?.getString("card_key")?.takeIf { it.isNotBlank() }
            val channel = a.notification.channelId.orEmpty()
            val shouldCancel = when {
                cardId > 0L -> {
                    val card = runCatching { dao.get(cardId) }.getOrNull()
                    val meta = card?.let { runCatching { JSONObject(it.meta) }.getOrNull() }
                    val state = meta?.optString("state") ?: ""
                    card == null || card.kind != CardMeta.KIND || CardMeta.closed(state)
                }
                cardKey != null -> {
                    val card = runCatching {
                        dao.notificationCards().firstOrNull { row ->
                            runCatching { JSONObject(row.meta).optString("key") }.getOrNull() == cardKey
                        }
                    }.getOrNull()
                    val meta = card?.let { runCatching { JSONObject(it.meta) }.getOrNull() }
                    val state = meta?.optString("state") ?: ""
                    card == null || card.kind != CardMeta.KIND || CardMeta.closed(state)
                }
                channel == "reminders_status" && a.id in 300_000..300_999 -> true
                channel == "reminders" || (channel.startsWith("reminders_") && channel != "reminders_status") -> {
                    if (g == null) false else {
                        val legacyId = a.id.toLong() - 200_000L
                        if (legacyId < 0) false else {
                            val state = runCatching { g.db.reminders().state(legacyId) }.getOrNull()
                            state == null || !ReminderEscalation.active(state)
                        }
                    }
                }
                else -> false
            }
            if (shouldCancel) {
                runCatching { NotificationManagerCompat.from(context).cancel(a.id) }
                canceled++
            }
        }
        if (canceled > 0) CardCategory.entries.forEach { syncGroup(context, it) }
        return canceled
    }

    fun activeCardNotificationIds(context: Context): List<Pair<Int, Long>> {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return emptyList()
        return runCatching {
            if (Build.VERSION.SDK_INT >= 23) nm.activeNotifications.toList() else emptyList()
        }.getOrDefault(emptyList()).map { it.id to cardIdOf(it.notification.extras) }
            .filter { it.second > 0L }
    }

    private fun cardIdOf(extras: android.os.Bundle?): Long = when (val raw = extras?.get(EXTRA_CARD_ID)) {
        is Long -> raw
        is Int -> raw.toLong()
        else -> 0L
    }
}
