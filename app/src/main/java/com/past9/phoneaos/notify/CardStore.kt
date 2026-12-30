package com.past9.phoneaos.notify

import android.content.Context
import android.content.Context as AndroidContext
import androidx.core.app.NotificationManagerCompat
import com.past9.phoneaos.App
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatDao
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.RemoteHub
import org.json.JSONArray
import org.json.JSONObject

/**
 * The durable agent cards in the visible chat (linked.db when paired, else g.db). Paired local cards carry
 * meta.local=true and are kept across mirror replacement by RemoteSession.reloadAll.
 */
object CardStore {
    fun visibleDb(context: Context): AppDb = RemoteHub.session.value?.db ?: App.graph(context).db
    fun visibleDao(context: Context): ChatDao = visibleDb(context).chat()

    suspend fun upsert(context: Context, spec: CardSpec, dbOverride: AppDb? = null): ChatItem {
        val session = RemoteHub.session.value
        val db = dbOverride ?: session?.db ?: App.graph(context).db
        val dao = db.chat()
        val now = System.currentTimeMillis()
        val existing = findByKey(context, spec.key, dbOverride)
        if (existing != null) {
            val meta = runCatching { JSONObject(existing.meta) }.getOrDefault(JSONObject())
            fillMeta(meta, spec, paired = session != null, now, first = false)
            val updated = existing.copy(text = spec.text, meta = meta.toString())
            dao.update(updated)
            return updated
        }
        val meta = JSONObject().put("v", 1).put("key", spec.key).put("state", "open")
            .put("createdAt", now).put("events", JSONArray())
        fillMeta(meta, spec, paired = session != null, now, first = true)
        val localId = if (session != null && dbOverride == null) session.ids.local("phoneaos-local-notify:${spec.key}", now) else 0L
        val row = ChatItem(id = localId, kind = CardMeta.KIND, text = spec.text, meta = meta.toString(), createdAt = now)
        val inserted = dao.insert(row)
        return if (localId != 0L) row else row.copy(id = inserted)
    }

    private fun fillMeta(meta: JSONObject, spec: CardSpec, paired: Boolean, now: Long, first: Boolean) {
        meta.put("v", 1).put("key", spec.key).put("type", spec.type).put("local", paired)
            .put("title", spec.title).put("text", spec.text)
            .put("category", CardMeta.categoryWire(spec.category))
            .put("channel", spec.channelId)
            .put("urgency", spec.urgency.name)
            .put("actions", JSONArray().apply { spec.actions.forEach { put(it.toJson()) } })
            .put("ideas", JSONArray().apply { spec.ideas.forEach { put(it) } })
            .put("ref", spec.ref).put("route", spec.route ?: JSONObject.NULL)
            .put("updatedAt", now)
        if (first) {
            val events = meta.optJSONArray("events") ?: JSONArray().also { meta.put("events", it) }
            events.put(JSONObject().put("at", now).put("kind", "shown").put("label", ""))
        }
    }

    suspend fun findByKey(context: Context, key: String, dbOverride: AppDb? = null): ChatItem? {
        val dao = (dbOverride ?: visibleDb(context)).chat()
        return dao.notificationCards().firstOrNull { row ->
            val meta = runCatching { JSONObject(row.meta) }.getOrNull()
            meta != null && meta.optString("key") == key
        }
    }

    suspend fun card(context: Context, id: Long): ChatItem? =
        visibleDao(context).get(id) ?: runCatching { App.graph(context).db.chat().get(id) }.getOrNull()

    suspend fun updateMeta(context: Context, cardId: Long, transform: (JSONObject) -> Unit): ChatItem? {
        val visible = visibleDao(context)
        val fallback = runCatching { App.graph(context).db.chat() }.getOrNull()
        val row = visible.get(cardId) ?: fallback?.get(cardId) ?: return null
        val dao = if (visible.get(cardId) != null || fallback == null) visible else fallback
        val meta = runCatching { JSONObject(row.meta) }.getOrDefault(JSONObject())
        transform(meta)
        meta.put("updatedAt", System.currentTimeMillis())
        val updated = row.copy(meta = meta.toString())
        dao.update(updated)
        return updated
    }

    suspend fun localNotificationIds(dao: ChatDao): List<Long> = dao.localNotificationIds()

    suspend fun cancelNotification(context: Context, cardId: Long, key: String? = null) {
        val resolved = key?.takeIf { it.isNotBlank() }
            ?: card(context, cardId)?.let { row -> runCatching { JSONObject(row.meta).optString("key") }.getOrNull() }
            ?: return
        runCatching { NotificationManagerCompat.from(context).cancel(CardIds.notificationId(resolved)) }
    }
}
