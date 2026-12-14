package com.past9.phoneaos.inbox

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.room.withTransaction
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
        // One transaction: the task and the item's new state land together, so a crash cannot leave a task
        // whose item still says "new" and be created twice.
        return db.withTransaction {
            val taskId = db.tasks().insertTask(
                TaskRow(
                    title = item.title, notes = item.body, owner = "user", status = "todo",
                    source = "inbox", sourceRef = item.id.toString(), createdAt = now, updatedAt = now,
                )
            )
            db.inbox().update(item.copy(state = "actioned", taskId = taskId, triagedAt = item.triagedAt.takeIf { it > 0 } ?: now))
            taskId
        }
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
        db.inbox().update(item.copy(state = "dismissed", snoozedUntil = null))
        ExactAlarms.cancel(context, ExactAlarms.ACTION_INBOX, id)
    }

    /** The notice's undo for [archive]: the row waits again, with no stale snooze time. */
    suspend fun restore(id: Long) {
        val item = db.inbox().byId(id) ?: return
        db.inbox().update(item.copy(state = "new", snoozedUntil = null))
        ExactAlarms.cancel(context, ExactAlarms.ACTION_INBOX, id)
    }

    /** The whole app goes quiet, including the next notifications that have not arrived yet. */
    suspend fun mute(id: Long) {
        val item = db.inbox().byId(id) ?: return
        val settings = App.graph(context).settings
        val pkg = InboxRules.packageOf(item.sourceRef)
            ?: item.sourceRef.toLongOrNull()?.let { db.notifications().byId(it)?.pkg }
            ?: item.app
        settings.setInboxMuted(settings.inboxMuted() + pkg)
        db.inbox().update(item.copy(state = "dismissed", snoozedUntil = null))
        ExactAlarms.cancel(context, ExactAlarms.ACTION_INBOX, id)
    }

    companion object {
        private const val NOTIFICATION = 420_000

        /**
         * Alarms do not survive a reboot. A snoozed row is either re-armed at its saved time, or — when that time
         * passed while the phone was off — put back in the inbox now. Idempotent: a row whose state changed is skipped.
         */
        suspend fun rearm(context: Context, database: AppDb = App.graph(context).db, now: Long = System.currentTimeMillis()) {
            for (item in database.inbox().snoozed()) {
                val at = item.snoozedUntil ?: continue
                runCatching {
                    if (at > now) ExactAlarms.set(context, ExactAlarms.ACTION_INBOX, item.id, at)
                    else unsnooze(context, item.id, database)
                }
            }
        }

        /** The alarm's end: the row is new again, and the phone says so once. */
        suspend fun unsnooze(context: Context, itemId: Long, database: AppDb = App.graph(context).db) {
            val item = database.inbox().byId(itemId) ?: return
            if (item.state != "snoozed" || item.snoozedUntil == null) return
            database.inbox().update(item.copy(state = "new", snoozedUntil = null))
            val manager = NotificationManagerCompat.from(context)
            if (!manager.areNotificationsEnabled()) return
            val channel = Channels.inbox(context)
            val open = android.app.PendingIntent.getActivity(
                context,
                NOTIFICATION + itemId.toInt(),
                android.content.Intent(context, com.past9.phoneaos.MainActivity::class.java)
                    .putExtra("open", "inbox")
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = NotificationCompat.Builder(context, channel)
                .setSmallIcon(Identity.statIcon(context, App.graph(context).settings.state.value.mascot))
                .setContentTitle(item.title)
                .setContentText(context.getString(R.string.inbox_back))
                .setStyle(NotificationCompat.BigTextStyle().bigText(item.body.ifBlank { context.getString(R.string.inbox_back) }))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            runCatching { manager.notify(NOTIFICATION + itemId.toInt(), notification) }
        }
    }
}
