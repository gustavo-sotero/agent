package com.past9.phoneaos.inbox

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.system.Channels
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.system.Identity

/** What a person does with one item; nothing here reads the model's triage verdict. */
class InboxActions(private val context: Context, private val db: AppDb) {
    /** One task per item, even after two taps: the second call returns the first task. */
    suspend fun toTask(id: Long): Long? {
        val item = db.inbox().byId(id) ?: return null
        val existing = item.taskId
        if (existing != null && db.tasks().task(existing) != null) {
            if (item.state != "actioned") db.inbox().update(item.copy(state = "actioned"))
            return existing
        }
        val now = System.currentTimeMillis()
        val taskId = db.tasks().insertTask(
            TaskRow(title = item.title, notes = item.body, owner = "user", status = "todo", createdAt = now, updatedAt = now)
        )
        db.inbox().update(item.copy(state = "actioned", taskId = taskId, triagedAt = item.triagedAt.takeIf { it > 0 } ?: now))
        return taskId
    }

    /** Back to new at [at], with the alarm that will do it when the app is closed. */
    suspend fun snooze(id: Long, minutes: Int) {
        val item = db.inbox().byId(id) ?: return
        val at = System.currentTimeMillis() + minutes.coerceAtLeast(1) * 60_000L
        db.inbox().update(item.copy(state = "snoozed", snoozedUntil = at))
        ExactAlarms.set(context, ExactAlarms.ACTION_INBOX, id, at)
    }

    suspend fun archive(id: Long) {
        val item = db.inbox().byId(id) ?: return
        db.inbox().update(item.copy(state = "dismissed"))
    }

    /** The whole app goes quiet, including the next notifications that have not arrived yet. */
    suspend fun mute(id: Long) {
        val item = db.inbox().byId(id) ?: return
        val settings = App.graph(context).settings
        settings.setInboxMuted(settings.inboxMuted() + item.app)
        db.inbox().update(item.copy(state = "dismissed"))
    }

    companion object {
        private const val NOTIFICATION = 420_000

        /** The alarm's end: the row is new again, and the phone says so once. */
        suspend fun unsnooze(context: Context, itemId: Long, database: AppDb = App.graph(context).db) {
            val item = database.inbox().byId(itemId) ?: return
            if (item.snoozedUntil == null) return
            database.inbox().update(item.copy(state = "new", snoozedUntil = null))
            val manager = NotificationManagerCompat.from(context)
            if (!manager.areNotificationsEnabled()) return
            val channel = Channels.inbox(context)
            val notification = NotificationCompat.Builder(context, channel)
                .setSmallIcon(Identity.statIcon(context, App.graph(context).settings.state.value.mascot))
                .setContentTitle(item.title)
                .setContentText(context.getString(R.string.inbox_back))
                .setStyle(NotificationCompat.BigTextStyle().bigText(item.body.ifBlank { context.getString(R.string.inbox_back) }))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            runCatching { manager.notify(NOTIFICATION + itemId.toInt(), notification) }
        }
    }
}
